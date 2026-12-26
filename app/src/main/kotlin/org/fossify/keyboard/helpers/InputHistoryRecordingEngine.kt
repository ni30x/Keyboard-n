package org.fossify.keyboard.helpers

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.util.Log
import org.fossify.keyboard.BuildConfig
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession

object InputHistoryRecordingEngine {

    const val STATUS_SENT = "SENT"
    const val STATUS_LEFT_FIELD = "LEFT_FIELD"
    const val STATUS_DISCARDED = "DISCARDED"
    const val STATUS_CLEARED_UNKNOWN = "CLEARED_UNKNOWN"
    const val STATUS_RECOVERED = "RECOVERED"
    const val STATUS_DRAFT = "DRAFT"
    const val STATUS_SEND_FAILED_SUSPECTED = "SEND_FAILED_SUSPECTED"
    const val STATUS_SUBMITTED_QUERY = "SUBMITTED_QUERY"
    const val STATUS_RETRY_SUSPECTED = "RETRY_SUSPECTED"

    const val RECORD_KIND_VERSION = "VERSION"
    const val RECORD_KIND_SNAPSHOT = "SNAPSHOT"
    const val RECORD_KIND_CHECKPOINT = "CHECKPOINT"
    const val RECORD_KIND_TERMINAL = "TERMINAL"
    const val RECORD_KIND_LEGACY = "LEGACY"

    fun normalizeForCompare(text: String): String {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC)
    }

    val processStartTime: Long = System.currentTimeMillis()
    val engineLock = Any()

    var mainDispatcher: CoroutineDispatcher = Dispatchers.Main
    var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    enum class LiveState {
        ACTIVE,
        PENDING_EMPTY
    }

    @Volatile
    var liveState: LiveState = LiveState.ACTIVE
        private set

    data class PendingDeletion(
        val char_or_word: String,
        val position: Int,
        val deleted_at: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var currentLifecycleId: String = "legacy"
        private set

    @Volatile
    var lastVersionAt: Long = 0L
        private set

    @Volatile
    var lastVersionText: String = ""
        private set

    @Volatile
    var currentCheckpointRowId: Long = 0L
        private set

    @Volatile
    var lastTerminalNormalizedText: String? = null
        private set

    val lastTerminalText: String?
        get() = lastTerminalNormalizedText

    @Volatile
    var lastTerminalRowId: Long? = null
        private set

    @Volatile
    var lastTerminalTimestamp: Long = 0L
        private set

    val lastTerminalAt: Long
        get() = lastTerminalTimestamp

    var snapshotGracePeriodMs: Long = 2000L
    private var pendingSnapshotJob: Job? = null
    private var pendingVersionDebounceJob: Job? = null

    var onVersionCommittedForTest: ((session: InputHistorySession) -> Unit)? = null
    var onSnapshotCommittedForTest: ((session: InputHistorySession) -> Unit)? = null
    val testCommittedSessions = ArrayList<InputHistorySession>()

    @Volatile
    var isRecordingActive: Boolean = false
        private set

    @Volatile
    var currentPackage: String = "unknown"
        private set

    @Volatile
    var currentAppLabel: String = "unknown"
        private set

    @Volatile
    private var sessionStartTimestamp: Long = 0L

    @Volatile
    var charCounter: Int = 0
        private set

    @Volatile
    private var sawSelectionDelete: Boolean = false

    // Non-destructive working buffer: characters are never removed on deletion
    private var workingBuffer: StringBuilder? = null

    // Tracks indices in workingBuffer of characters that are currently live/un-deleted
    private val liveCharIndices = ArrayList<Int>()

    // Deletion ledger tracking deleted spans and original positions
    private val pendingDeletions = ArrayList<PendingDeletion>()

    @Volatile
    private var isSequentialDeletion: Boolean = false

    @Volatile
    var lastKeystrokeTimestamp: Long = 0L
        private set

    @Volatile
    private var lastActionTimestamp: Long = 0L

    @Volatile
    private var lastActionWasSubmit: Boolean = false

    // Sub-phase 3.4: Single constant for delayed empty check
    const val EMPTY_CHECK_DELAY_MS = 300L

    var emptyCheckDelayMs: Long = EMPTY_CHECK_DELAY_MS

    private var pendingEmptyJob: Job? = null

    @Volatile
    var currentSessionRowId: Long = 0L
        private set

    @Volatile
    private var persistedDeletionsCount: Int = 0

    @Volatile
    private var needsDeletionResync: Boolean = false

    @Volatile
    var isAccessibilityServiceConnected: Boolean = false
        private set

    @Volatile
    private var isAccessibilitySessionActive: Boolean = false

    @Volatile
    var accessibilityConfirmedForSession: Boolean = false
        private set

    @Volatile
    var currentAccessibilityFieldKey: String? = null
        internal set

    @Volatile
    var isAccessibilityFieldUnexposed: Boolean = false
        internal set

    @Volatile
    var isCurrentTextUncertain: Boolean = false
        internal set

    @Volatile
    var currentCaptureConfidence: Float = 1.0f
        internal set

    @Volatile
    var lastObservedAccessibilityText: String? = null
        private set

    @Volatile
    var currentFieldContext: CaptureDiagnostics.FieldContext? = null
        private set

    @Volatile
    var currentRecipientContext: RecipientContext = RecipientContext.UNKNOWN
        private set

    @Volatile
    private var currentImeMetadata: ImeFieldMetadata? = null

    @Volatile
    private var currentWindowId: Int = -1

    @Volatile
    private var activeImeFieldKey: String? = null

    @Volatile
    private var activeImeInputPackage: String? = null

    @Volatile
    private var lastImeStartInputAtMs: Long = 0L

    @Volatile
    private var lastAccessibilityStartAtMs: Long = 0L

    @Volatile
    private var accessibilityTextConfirmedInSession: Boolean = false

    @Volatile
    private var hadFullSelectionBeforeClear: Boolean = false

    @Volatile
    var isIncognitoImeActive: Boolean = false
        private set

    sealed class PendingImeEdit {
        data class Insert(val text: String, val timestamp: Long) : PendingImeEdit()
        data class Backspace(val timestamp: Long) : PendingImeEdit()
        data class WordDelete(val count: Int, val timestamp: Long) : PendingImeEdit()
        data class ReplaceBefore(val deleteCount: Int, val newText: String, val timestamp: Long) : PendingImeEdit()
        data class SelectionReplace(val deletedLength: Int, val newText: String, val timestamp: Long) : PendingImeEdit()
        data class ExternalInsert(val text: String, val timestamp: Long) : PendingImeEdit()
    }

    /**
     * Immutable owner identity captured when a suppressed IME edit is queued.
     * Prevents delayed flushes or watchdog timers from replaying edits into a different session.
     */
    internal data class PendingEditOwner(
        val operationId: Long,
        val lifecycleId: String,
        val sessionToken: Long,
        val fieldKey: String,
        val packageName: String,
        val monotonicTimestampMs: Long,
        val transitionGeneration: Long
    )

    private data class OwnedPendingImeEdit(
        val edit: PendingImeEdit,
        val owner: PendingEditOwner
    )

    /**
     * Monotonic identity representing the latest accepted app/window/field transition.
     */
    internal data class ActiveTransition(
        val generation: Long,
        val packageName: String,
        val windowId: Int,
        val fieldKey: String,
        val lifecycleId: String,
        val eventTimeMs: Long
    )

    private val transitionGenerationCounter = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    internal var activeTransition: ActiveTransition? = null
        private set

    @Volatile
    private var lastAcceptedAccessibilityEventTimeMs: Long = 0L

    internal var monotonicEventClockMs: () -> Long = {
        try {
            val uptime = android.os.SystemClock.uptimeMillis()
            if (uptime > 0L) uptime else System.nanoTime() / 1_000_000L
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }

    internal val currentTransitionGeneration: Long
        get() = activeTransition?.generation ?: transitionGenerationCounter.get()

    private val pendingSuppressedImeEdits = ArrayList<OwnedPendingImeEdit>()
    private var pendingImeWatchdogJob: Job? = null
    var imeWatchdogDelayMs: Long = 350L

    private var lastCheckpointKeystrokeCount: Int = 0
    private var lastCheckpointTimestamp: Long = 0L
    const val CHECKPOINT_INTERVAL_MS = 5000L
    const val CHECKPOINT_KEYSTROKE_INTERVAL = 30

    @Volatile
    var initialText: String = ""
        private set

    @Volatile
    var composingText: String = ""
        private set

    @Volatile
    var cursorPosition: Int = 0
        private set

    val recentPackageRing = RecentPackageRing(5)

    @Volatile
    var currentInputBinding: android.view.inputmethod.InputBinding? = null

    @Volatile
    var currentUserId: Int? = null
        private set

    @Volatile
    var currentAttributionConfidence: Float = 1.0f
        private set

    @Volatile
    var currentAttributionEvidence: String? = null
        private set

    @Volatile
    var currentFieldFingerprint: String = "legacy"
        private set

    @Volatile
    var isCurrentSessionPassword: Boolean = false
        private set

    @Volatile
    var currentVaultEntryId: String? = null
        private set

    @Volatile
    private var sessionFieldKey: String = ""

    @Volatile
    var surroundingTextWindowOffset: Int = 0
        private set

    @Volatile
    var isSurroundingTextTruncated: Boolean = false
        private set

    @Volatile
    var isSessionPaused: Boolean = false
        private set

    @Volatile
    var lastClosedSessionKey: String = ""
        private set

    @Volatile
    var lastClosedSessionRowId: Long = 0L
        private set

    @Volatile
    var lastClosedSessionTimestamp: Long = 0L
        private set

    @Volatile
    var lastClosedSessionFinalText: String = ""
        private set

    @Volatile
    var lastClosedSessionLifecycleId: String = ""
        private set

    private val closeSequenceCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val operationSequenceCounter = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var lastClosedSessionSequence: Long = 0L

    @Volatile
    private var lastTerminalRowSequence: Long = 0L

    @Volatile
    var mergedFromSessionId: Long = 0L
        private set

    @Volatile
    var mergedPrefixText: String = ""
        private set

    /**
     * Immutable ownership context captured when a persistence task is created.
     * Ensures stale async writes still persist their own session row without mutating a newer active session.
     */
    internal data class SessionOperationContext(
        val operationId: Long,
        val capturedLifecycleId: String,
        val capturedSessionToken: Long,
        val capturedRowId: Long,
        val monotonicSequence: Long
    )

    data class FieldLifecycleEntry(
        val lifecycleId: String,
        val rowId: Long,
        val startTimestamp: Long,
        val lastText: String,
        val status: String,
        val updatedAt: Long,
        val isPasswordEntry: Boolean = false,
        val vaultEntryId: String? = null,
        val monotonicSequence: Long = 0L
    )

    private const val MAX_FIELD_LIFECYCLE_CACHE = 200
    private val fieldLifecycleCache = object : LinkedHashMap<String, FieldLifecycleEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FieldLifecycleEntry>?): Boolean {
            return size > MAX_FIELD_LIFECYCLE_CACHE
        }
    }
    private val lifecycleAliasMap = HashMap<String, String>()
    private val serialDbExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "IH-SerialDbWriter").apply { isDaemon = true }
    }
    @Volatile
    private var activeSessionToken: Long = 0L
    @Volatile
    private var hasCompletedStartupCompaction: Boolean = false
    @Volatile
    private var hasCompletedOldDraftRecovery: Boolean = false
    @Volatile
    private var isStartupRecoveryInFlight: Boolean = false

    private val saveOpIdCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val dbTaskLock = Any()
    val dbWriteFailureCount = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Optional interceptor for automated reliability testing (e.g. simulating SQLiteException or CancellationException).
     * Production leaves this null.
     */
    @Volatile
    var dbWriteInterceptor: ((opId: Long, label: String, block: () -> Unit) -> Unit)? = null

    fun flushPendingDbWrites(timeoutMs: Long = 5000L): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        return try {
            serialDbExecutor.execute { latch.countDown() }
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun enqueueDbTask(
        opLabel: String = "db_write",
        sessionId: String = currentLifecycleId,
        fieldFingerprint: String? = currentFieldFingerprint,
        onSuccess: (() -> Unit)? = null,
        onFailure: ((Throwable) -> Unit)? = null,
        block: () -> Unit
    ): Long {
        val opId = saveOpIdCounter.incrementAndGet()
        val executeBlock: () -> Unit = {
            try {
                val interceptor = dbWriteInterceptor
                if (interceptor != null) {
                    interceptor.invoke(opId, opLabel, block)
                } else {
                    block()
                }
                onSuccess?.invoke()
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                        eventType = "${opLabel}_succeeded",
                        sessionId = sessionId,
                        fieldFingerprint = fieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.PERSISTENCE,
                        saveOperationId = opId,
                        persistenceResult = CaptureDiagnostics.PersistenceResult.SUCCEEDED,
                        failureCategory = CaptureDiagnostics.FailureCategory.NONE,
                        pendingChangesRemained = false,
                        decisionReason = CaptureDiagnostics.ReasonCode.SAVE_SUCCEEDED
                    )
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                dbWriteFailureCount.incrementAndGet()
                onFailure?.invoke(ce)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                        eventType = "${opLabel}_cancelled",
                        sessionId = sessionId,
                        fieldFingerprint = fieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.ERROR,
                        saveOperationId = opId,
                        persistenceResult = CaptureDiagnostics.PersistenceResult.CANCELLED,
                        failureCategory = CaptureDiagnostics.FailureCategory.COROUTINE_CANCELLED,
                        exceptionCategory = ce.javaClass.simpleName,
                        pendingChangesRemained = true,
                        decisionReason = CaptureDiagnostics.ReasonCode.SAVE_FAILED
                    )
                )
                AppLogManager.log("IH_PERSIST", "CANCELLED op=$opId label=$opLabel sid=$sessionId exc=${ce.javaClass.simpleName}")
                throw ce
            } catch (e: Throwable) {
                dbWriteFailureCount.incrementAndGet()
                onFailure?.invoke(e)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                        eventType = "${opLabel}_failed",
                        sessionId = sessionId,
                        fieldFingerprint = fieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.ERROR,
                        saveOperationId = opId,
                        persistenceResult = CaptureDiagnostics.PersistenceResult.FAILED,
                        failureCategory = CaptureDiagnostics.FailureCategory.PERSISTENCE_FAILURE,
                        exceptionCategory = e.javaClass.simpleName,
                        pendingChangesRemained = true,
                        decisionReason = CaptureDiagnostics.ReasonCode.SAVE_FAILED
                    )
                )
                if (BuildConfig.DEBUG) {
                    Log.e("IHDBG", "DB writer error op=$opId label=$opLabel: ${e.javaClass.simpleName}", e)
                }
                AppLogManager.logError("IH_PERSIST", "FAILED op=$opId label=$opLabel sid=$sessionId exc=${e.javaClass.simpleName}")
            }
        }

        if (ioDispatcher === Dispatchers.IO) {
            serialDbExecutor.execute {
                synchronized(dbTaskLock) {
                    executeBlock()
                }
            }
        } else {
            scope.launch(ioDispatcher) {
                synchronized(dbTaskLock) {
                    executeBlock()
                }
            }
        }
        return opId
    }

    private fun resolveCanonicalLifecycleIdLocked(lifecycleId: String): String {
        var resolved = lifecycleId
        val visited = HashSet<String>()
        while (lifecycleAliasMap.containsKey(resolved) && visited.add(resolved)) {
            resolved = lifecycleAliasMap[resolved] ?: resolved
        }
        return resolved
    }

    private fun recordFieldLifecycleCacheLocked(
        key: String,
        lifecycleId: String,
        rowId: Long,
        startTimestamp: Long,
        lastText: String,
        status: String,
        updatedAt: Long,
        isPasswordEntry: Boolean = false,
        vaultEntryId: String? = null,
        monotonicSequence: Long = 0L
    ) {
        if (key.isEmpty() || lifecycleId == "legacy" || lifecycleId.isEmpty()) return
        val existing = fieldLifecycleCache[key]
        val effectiveSeq = if (monotonicSequence > 0L) {
            if (existing != null && existing.monotonicSequence > monotonicSequence && existing.lifecycleId != lifecycleId) {
                return
            }
            maxOf(monotonicSequence, if (existing?.lifecycleId == lifecycleId) existing.monotonicSequence else 0L)
        } else {
            existing?.monotonicSequence ?: 0L
        }
        val effectiveRowId = if (rowId != 0L) rowId else (if (existing?.lifecycleId == lifecycleId) existing.rowId else 0L)
        val effectiveStart = if (existing?.lifecycleId == lifecycleId && existing.startTimestamp > 0L) {
            minOf(existing.startTimestamp, startTimestamp)
        } else {
            startTimestamp
        }
        val storedText = if (isPasswordEntry && lastText.isNotEmpty()) {
            HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
        } else {
            lastText
        }
        fieldLifecycleCache[key] = FieldLifecycleEntry(
            lifecycleId = lifecycleId,
            rowId = effectiveRowId,
            startTimestamp = effectiveStart,
            lastText = storedText,
            status = status,
            updatedAt = updatedAt,
            isPasswordEntry = isPasswordEntry,
            vaultEntryId = vaultEntryId ?: existing?.vaultEntryId,
            monotonicSequence = effectiveSeq
        )
    }

    internal fun isDraftOrEditableLifecycleMatch(
        candidateStatus: String,
        candidateText: String,
        initialFieldText: String?
    ): Boolean {
        if (initialFieldText.isNullOrEmpty()) return false
        // Never revive a finalized discarded session as an editable draft
        if (candidateStatus == STATUS_DISCARDED) return false
        val terminalCompletedStatuses = setOf(
            STATUS_SENT,
            STATUS_DISCARDED,
            STATUS_SUBMITTED_QUERY,
            STATUS_CLEARED_UNKNOWN,
            STATUS_LEFT_FIELD,
            STATUS_SEND_FAILED_SUSPECTED
        )
        if (candidateStatus !in terminalCompletedStatuses) {
            return true
        }
        if (candidateText.isEmpty()) return false
        val normInit = normalizeForCompare(initialFieldText)
        val normCand = normalizeForCompare(candidateText)
        if (normInit == normCand) return true
        if (normInit.length >= 4 && normCand.length >= 4) {
            val prefixInit = normInit.take(6)
            val prefixCand = normCand.take(6)
            if (normInit.contains(prefixCand) || normCand.contains(prefixInit)) {
                return true
            }
        }
        return false
    }

    internal fun getFieldLifecycleCacheSizeForTest(): Int = synchronized(engineLock) { fieldLifecycleCache.size }

    internal fun seedFieldLifecycleCacheForTest(
        userId: Int?,
        packageName: String,
        fieldFingerprint: String,
        entry: FieldLifecycleEntry
    ) {
        synchronized(engineLock) {
            val key = "($userId,$packageName,$fieldFingerprint)"
            fieldLifecycleCache[key] = entry
        }
    }

    internal fun scheduleStartupMaintenanceIfNeeded(
        appContext: Context,
        now: Long,
        resolvedFingerprint: String
    ): Long? {
        val (activeId, shouldCompact, shouldRecover, runRecoveryNow) = synchronized(engineLock) {
            val needCompact = !hasCompletedStartupCompaction
            val needRecover = !hasCompletedOldDraftRecovery
            val needRecovery = (needCompact || needRecover) && !isStartupRecoveryInFlight
            if (needRecovery) {
                isStartupRecoveryInFlight = true
            }
            StartupRecoveryDecision(
                activeRowId = currentSessionRowId,
                shouldCompact = needCompact,
                shouldRecover = needRecover,
                shouldRunRecovery = needRecovery
            )
        }

        if (runRecoveryNow) {
            return enqueueDbTask(
                opLabel = "startup_recovery",
                sessionId = currentLifecycleId,
                fieldFingerprint = resolvedFingerprint,
                onFailure = {
                    synchronized(engineLock) {
                        isStartupRecoveryInFlight = false
                    }
                }
            ) {
                try {
                    val db = InputHistoryDatabase.getInstance(appContext)
                    if (shouldCompact) {
                        compactAllDuplicateLifecyclesInDb(db)
                        synchronized(engineLock) {
                            hasCompletedStartupCompaction = true
                        }
                    }
                    if (shouldRecover) {
                        db.inputHistoryDao().markOldDraftsAsRecovered(activeId, processStartTime)
                        synchronized(engineLock) {
                            hasCompletedOldDraftRecovery = true
                        }
                    }
                    runRetentionCleanupIfEnabled(db, appContext, now)
                } finally {
                    synchronized(engineLock) {
                        isStartupRecoveryInFlight = false
                    }
                }
            }
        }

        // Recovery already completed or is in flight; still keep retention cleanup responsive
        // to live settings changes without scheduling redundant recovery queries.
        val isRecoveryStillInFlight = synchronized(engineLock) { isStartupRecoveryInFlight }
        if (isRecoveryStillInFlight) {
            return null
        }

        val shouldRunRetention = try {
            val config = Config.newInstance(appContext)
            val retentionDays = config.historyRetentionDays
            retentionDays > 0 && config.isRetentionAcknowledged(retentionDays)
        } catch (_: Exception) {
            false
        }
        if (!shouldRunRetention) {
            return null
        }

        return enqueueDbTask(
            opLabel = "retention_cleanup",
            sessionId = currentLifecycleId,
            fieldFingerprint = resolvedFingerprint
        ) {
            val db = InputHistoryDatabase.getInstance(appContext)
            runRetentionCleanupIfEnabled(db, appContext, now)
        }
    }

    private data class StartupRecoveryDecision(
        val activeRowId: Long,
        val shouldCompact: Boolean,
        val shouldRecover: Boolean,
        val shouldRunRecovery: Boolean
    )

    private fun runRetentionCleanupIfEnabled(
        db: InputHistoryDatabase,
        appContext: Context,
        now: Long
    ) {
        val config = Config.newInstance(appContext)
        val retentionDays = config.historyRetentionDays
        if (retentionDays > 0 && config.isRetentionAcknowledged(retentionDays)) {
            val cutoff = now - (retentionDays.toLong() * 86_400_000L)
            val deletedCount = db.inputHistoryDao().deleteOlderThan(cutoff)
            if (deletedCount > 0) {
                AppLogManager.log("RETENTION", "Deleted $deletedCount rows older than $retentionDays days (cutoff=$cutoff)")
            }
        }
    }

    internal fun isStartupRecoveryCompletedForTest(): Boolean = synchronized(engineLock) {
        hasCompletedStartupCompaction && hasCompletedOldDraftRecovery
    }

    internal fun isStartupRecoveryInFlightForTest(): Boolean = synchronized(engineLock) {
        isStartupRecoveryInFlight
    }

    fun compactExistingLifecycleDuplicates(context: Context) {
        if (isTestMode) return
        val appContext = context.applicationContext
        enqueueDbTask {
            val db = InputHistoryDatabase.getInstance(appContext)
            compactAllDuplicateLifecyclesInDb(db)
        }
    }

    private fun compactAllDuplicateLifecyclesInDb(db: InputHistoryDatabase) {
        db.runInTransaction {
            val dao = db.inputHistoryDao()
            val delDao = db.deletionEventDao()
            val corrDao = db.attributionCorrectionDao()
            val dupLifecycles = dao.getLifecycleIdsWithDuplicates()
            for (lid in dupLifecycles) {
                val rows = dao.getSessionsByLifecycleId(lid)
                if (rows.size > 1) {
                    val canonical = rows.first()
                    val redundants = rows.drop(1)
                    val redundantIds = redundants.map { it.id }
                    delDao.reparentDeletions(redundantIds, canonical.id)
                    corrDao.reparentCorrections(redundantIds, canonical.id)
                    val earliestStart = rows.minOf { it.start_timestamp }
                    val correctedRow = rows.firstOrNull { it.corrected_at != null }
                    val merged = canonical.copy(
                        start_timestamp = minOf(canonical.start_timestamp, earliestStart),
                        effective_user_id = canonical.effective_user_id ?: correctedRow?.effective_user_id,
                        effective_package_name = canonical.effective_package_name ?: correctedRow?.effective_package_name,
                        corrected_at = canonical.corrected_at ?: correctedRow?.corrected_at
                    )
                    if (merged != canonical) {
                        dao.updateSession(merged)
                    }
                    dao.deleteByIds(redundantIds)
                }
            }
        }
    }

    fun updateActiveAttributionPackage(newPackageName: String) {
        synchronized(engineLock) {
            currentPackage = newPackageName
        }
    }

    @Volatile
    var testSpy: RecordingEngineTestSpy? = null

    @Volatile
    private var lastAuditPath: String = ""

    @Volatile
    private var lastAuditTextDelta: String = ""

    @Volatile
    private var lastAuditShadowText: String = ""

    @Volatile
    private var lastAuditSessionKey: String = ""

    fun recordAuditEvent(path: String, textDelta: String) {
        if (isCurrentSessionPassword) return
        val shadow = getLiveShadowText()
        val key = sessionFieldKey
        lastAuditPath = path
        lastAuditTextDelta = textDelta
        lastAuditShadowText = shadow
        lastAuditSessionKey = key

        testSpy?.onEventRecorded(path, textDelta, shadow, key)

        if (BuildConfig.DEBUG) {
            Log.d("AuditEngine", "$path | deltaLen=${textDelta.length} | shadowLen=${shadow.length} | key=$key")
        }
    }

    fun auditLastEvent(): String {
        return "$lastAuditPath | delta='$lastAuditTextDelta' | shadow='$lastAuditShadowText' | key=$lastAuditSessionKey"
    }

    data class DriftRecord(
        val expected: String,
        val actual: String,
        val sessionKey: String,
        val actionTaken: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    val driftHistory: MutableList<DriftRecord> = java.util.Collections.synchronizedList(ArrayList<DriftRecord>())

    fun getWorkingBufferLength(): Int {
        synchronized(engineLock) {
            return workingBuffer?.length ?: 0
        }
    }

    fun onShadowDrift(actual: CharSequence, expected: String, context: Context? = null) {
        synchronized(engineLock) {
            if (!isRecordingActive) return

            val actualStr = actual.toString()
            val key = sessionFieldKey
            val now = System.currentTimeMillis()
            if (BuildConfig.DEBUG && !isCurrentSessionPassword) {
                Log.d("ShadowDrift", "expectedLen=${expected.length} actualLen=${actualStr.length} sessionKey=$key")
            }

            var actionTaken = "reconcile"

            if (actualStr.isEmpty() && expected.isNotEmpty()) {
                // Host field was cleared externally (e.g. select-all cut or clear button)
                actionTaken = "checkpoint_and_restart"
                val prevLifecycle = currentLifecycleId
                if (context != null) {
                    saveCheckpoint(context, STATUS_DRAFT)
                }
                // Rotate lifecycle ID AND session token so old async DB callbacks cannot contaminate the new lifecycle
                activeSessionToken++
                currentLifecycleId = java.util.UUID.randomUUID().toString()
                workingBuffer?.clear()
                liveCharIndices.clear()
                pendingDeletions.clear()
                persistedDeletionsCount = 0
                needsDeletionResync = false
                charCounter = 0
                cursorPosition = 0
                surroundingTextWindowOffset = 0
                isSurroundingTextTruncated = false
                currentSessionRowId = 0L
                currentCheckpointRowId = 0L
                sessionStartTimestamp = now
                lastCheckpointTimestamp = 0L
                lastCheckpointKeystrokeCount = 0
                lastVersionText = ""
                lastVersionAt = now
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "shadow_drift_external_clear",
                        sessionId = prevLifecycle,
                        timestamp = now,
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.PRESERVED_PREVIOUS_STATE,
                        failureCategory = CaptureDiagnostics.FailureCategory.NONE,
                        captureConfidence = currentCaptureConfidence,
                        finalizationReason = "external_field_clear",
                        decisionReason = "rotated_lifecycle_to_preserve_prior_draft"
                    )
                )
            } else if (actualStr.startsWith(expected) && expected.isNotEmpty()) {
                // Clean append / paste at end
                actionTaken = "reconcile"
                val added = actualStr.substring(expected.length)
                val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
                val insertStart = buf.length
                buf.append(added)
                for (i in 0 until added.length) {
                    liveCharIndices.add(insertStart + i)
                }
                charCounter = liveCharIndices.size
                cursorPosition = buf.length
                checkAndCommitVersion(context, true)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "shadow_drift_append",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RECONCILED_APPEND,
                        captureConfidence = currentCaptureConfidence
                    )
                )
            } else if (expected.isEmpty() && actualStr.isNotEmpty()) {
                // External paste into empty field
                actionTaken = "reconcile"
                val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
                val insertStart = buf.length
                buf.append(actualStr)
                for (i in 0 until actualStr.length) {
                    liveCharIndices.add(insertStart + i)
                }
                charCounter = liveCharIndices.size
                cursorPosition = buf.length
                checkAndCommitVersion(context, true)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "shadow_drift_empty_to_text",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RECONCILED_APPEND,
                        captureConfidence = currentCaptureConfidence
                    )
                )
            } else if (actualStr.contains(expected) && expected.isNotEmpty()) {
                // Actual contains expected: try contiguous middle/prefix insertion without wiping deletions
                actionTaken = "reconcile"
                val matchIdx = actualStr.indexOf(expected)
                val prefixAdded = actualStr.substring(0, matchIdx)
                val suffixAdded = actualStr.substring(matchIdx + expected.length)
                val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }

                if (prefixAdded.isNotEmpty()) {
                    val insertPos = mapLiveIndexToBufferIndexLocked(0)
                    buf.insert(insertPos, prefixAdded)
                    for (i in 0 until liveCharIndices.size) {
                        if (liveCharIndices[i] >= insertPos) {
                            liveCharIndices[i] += prefixAdded.length
                        }
                    }
                    shiftDeletionsForInsertLocked(insertPos, prefixAdded.length)
                    for (i in 0 until prefixAdded.length) {
                        liveCharIndices.add(i, insertPos + i)
                    }
                }
                if (suffixAdded.isNotEmpty()) {
                    val insertStart = buf.length
                    buf.append(suffixAdded)
                    for (i in 0 until suffixAdded.length) {
                        liveCharIndices.add(insertStart + i)
                    }
                }
                charCounter = liveCharIndices.size
                cursorPosition = buf.length
                checkAndCommitVersion(context, true)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "shadow_drift_contains_reconcile",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RECONCILED_EDIT,
                        captureConfidence = currentCaptureConfidence
                    )
                )
            } else {
                // Ambiguous diff: preserve previous reliable checkpoint, rotate lifecycle, and reconcile cleanly
                actionTaken = "checkpoint_and_restart"
                val prevLifecycle = currentLifecycleId
                if (context != null) {
                    saveCheckpoint(context, STATUS_DRAFT)
                }
                activeSessionToken++
                currentLifecycleId = java.util.UUID.randomUUID().toString()
                workingBuffer?.clear()
                val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
                buf.append(actualStr)
                liveCharIndices.clear()
                for (i in 0 until actualStr.length) {
                    liveCharIndices.add(i)
                }
                charCounter = actualStr.length
                cursorPosition = buf.length
                pendingDeletions.clear()
                persistedDeletionsCount = 0
                needsDeletionResync = false
                currentSessionRowId = 0L
                currentCheckpointRowId = 0L
                sessionStartTimestamp = now
                lastCheckpointTimestamp = 0L
                lastCheckpointKeystrokeCount = 0
                lastVersionText = actualStr
                lastVersionAt = now
                isCurrentTextUncertain = true
                currentCaptureConfidence = minOf(currentCaptureConfidence, 0.65f)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "shadow_drift_ambiguous",
                        sessionId = prevLifecycle,
                        timestamp = now,
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RESET_AMBIGUOUS_DRIFT,
                        failureCategory = CaptureDiagnostics.FailureCategory.RECONCILIATION_FAILURE,
                        captureConfidence = currentCaptureConfidence,
                        finalizationReason = "ambiguous_shadow_drift",
                        decisionReason = CaptureDiagnostics.ReasonCode.DELETION_UNCERTAIN
                    )
                )
            }

            if (!isCurrentSessionPassword) {
                val record = DriftRecord(expected, actualStr, key, actionTaken)
                synchronized(driftHistory) {
                    if (driftHistory.size >= 20) {
                        driftHistory.removeAt(0)
                    }
                    driftHistory.add(record)
                }

                AppLogManager.log("IHDBG", "ShadowDrift: key='$key' action='$actionTaken' expectedLen=${expected.length} actualLen=${actualStr.length}")
            }
        }
    }

    fun isPasswordInputType(inputType: Int): Boolean {
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) {
                return true
            }
        } else if (inputClass == InputType.TYPE_CLASS_NUMBER) {
            if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
                return true
            }
        }
        return false
    }

    private val SENSITIVE_AUTOFILL_HINTS = setOf(
        "password", "password_new", "new_password", "current_password",
        "credit_card_number", "creditcardnumber", "credit_card_security_code",
        "creditcardsecuritycode", "cvv", "cvc", "security_code", "securitycode",
        "otp", "2fa", "one_time_code", "one-time-code", "verification_code", "pin"
    )

    private val SENSITIVE_WORD_REGEX = Regex(
        """\b(otp|2fa|cvv|cvc|pin|pin\s*code|one\s*[-_]?\s*time\s*[-_]?\s*code|card\s*number|credit\s*card|verification\s*code)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Sub-phase 3.6 item 1 / Round 2 item 4: OTP, PIN, Card and sensitive field detection heuristics.
     * Matches exact autofill hint tokens and whole words only, never substrings.
     */
    fun isSensitiveField(attribute: EditorInfo?): Boolean {
        if (attribute == null) return false
        val inputType = attribute.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        if (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return true
        }

        if (inputClass == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) {
            return true
        }

        val extrasHints = attribute.extras?.getStringArray("android.view.autofill.extra.HINTS")
        if (extrasHints != null) {
            for (hint in extrasHints) {
                val normalized = hint.lowercase().trim()
                if (normalized in SENSITIVE_AUTOFILL_HINTS) {
                    return true
                }
            }
        }

        val fieldName = attribute.fieldName ?: ""
        val hintText = attribute.hintText?.toString() ?: ""
        val combined = "$fieldName $hintText".replace('_', ' ').replace('-', ' ')
        if (SENSITIVE_WORD_REGEX.containsMatchIn(combined)) {
            return true
        }

        return false
    }

    /**
     * Updates candidate composing text (Sub-phase 3.3).
     */
    fun onComposingUpdate(text: String) {
        composingText = text
    }

    /**
     * Reconstructs the live shadow text (visible text in the field) from liveCharIndices.
     * Round 2 item 3: Compare returning field text with this, NOT the append-only workingBuffer.
     */
    fun getLiveShadowText(): String {
        synchronized(engineLock) {
            val buf = workingBuffer ?: return ""
            val sb = StringBuilder()
            for (idx in liveCharIndices) {
                if (idx in 0 until buf.length) {
                    sb.append(buf[idx])
                }
            }
            return sb.toString()
        }
    }

    /**
     * Inspects EditorInfo on onStartInput().
     * Captures initial text snapshot (3.3.a).
     * Handles Session Identity & Resume across keyboard hide/reshow in same field (3.4.c / Round 2 item 3).
     * Resolves attribution and field fingerprint composite key (userId, packageName, fieldFingerprint).
     */
    fun onStartInput(
        context: Context,
        attribute: EditorInfo?,
        initialFieldText: String? = null,
        initialCursorPos: Int? = null,
        isCoordinatedAccessibility: Boolean = false,
        windowStartOffset: Int = 0,
        isTruncatedWindow: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val ownPkg = try { context.packageName } catch (e: Exception) { "" }

        // 1. Resolve Attribution FIRST (includes sensitive-field & beta password-capture check)
        val allowPasswordCapture = PasswordCaptureService.canCapturePasswords(context)
        val attribution = AttributionResolver.resolveAttribution(
            attribute = attribute,
            binding = currentInputBinding,
            recentRing = recentPackageRing,
            contextPackageName = ownPkg,
            allowPasswordCapture = allowPasswordCapture
        )

        val uidLog = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            currentInputBinding?.uid
        } else null
        Log.d("AttrResolver", "pkg=${attribution.packageName} uid=$uidLog conf=${attribution.confidence} evidence=${attribution.evidence}")

        val isIncognitoFlag = attribute != null && ((attribute.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0)
        synchronized(engineLock) {
            isIncognitoImeActive = isIncognitoFlag
        }

        // If sensitive field or skip requested: do NOT create a session at all
        if (attribution.skip) {
            IhDebug.log("onStartInput_sensitive_skipped", now, pkg = attribution.packageName)
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "start_input_sensitive_skipped",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    eventCategory = CaptureDiagnostics.EventCategory.PRIVACY,
                    failureCategory = CaptureDiagnostics.FailureCategory.SENSITIVE_FIELD_EXCLUSION,
                    captureConfidence = 0f,
                    decisionReason = CaptureDiagnostics.ReasonCode.SENSITIVE_EDITOR_SKIPPED,
                    detail = if (isIncognitoFlag) {
                        "pkg=${attribution.packageName} flag=ime_no_personalized_learning"
                    } else {
                        "pkg=${attribution.packageName} flag=sensitive_editor"
                    }
                )
            )
            stopRecording()
            return
        }

        // Record real package to RecentPackageRing if not a system host/unknown
        if (attribute?.packageName != null && attribute.packageName !in setOf("com.android.systemui", "android", ownPkg)) {
            recentPackageRing.recordPackage(attribute.packageName, now)
        }

        val resolvedPkg = attribution.packageName
        val resolvedUserId = attribution.userId
        val resolvedFingerprint = AttributionResolver.fieldFingerprint(attribute)
        val newSessionCompositeKey = "($resolvedUserId,$resolvedPkg,$resolvedFingerprint)"

        // Background task on keyboard start: compact duplicate lifecycles and mark old unfinished drafts
        // as RECOVERED once per process (marking complete only after success so failures retry),
        // while keeping retention cleanup responsive to live settings changes.
        if (!isTestMode) {
            val appContext = context.applicationContext
            CaptureDiagnostics.init(appContext)
            scheduleStartupMaintenanceIfNeeded(appContext, now, resolvedFingerprint)
        }

        val isIncognito = attribute != null && ((attribute.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0)
        if (isIncognito) {
            IhDebug.log("onStartInput_incognito_skipped", now, pkg = resolvedPkg)
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "start_input_incognito_skipped",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    eventCategory = CaptureDiagnostics.EventCategory.PRIVACY,
                    failureCategory = CaptureDiagnostics.FailureCategory.SENSITIVE_FIELD_EXCLUSION,
                    captureConfidence = 0f,
                    decisionReason = CaptureDiagnostics.ReasonCode.SENSITIVE_EDITOR_SKIPPED,
                    detail = "pkg=$resolvedPkg flag=ime_no_personalized_learning"
                )
            )
            synchronized(engineLock) {
                isIncognitoImeActive = true
            }
            stopRecording()
            return
        }

        val enabledForPkg = isRecordingEnabledForPackage(context, resolvedPkg)
        if (!enabledForPkg) {
            IhDebug.log("onStartInput_blocked_or_disabled", now, pkg = resolvedPkg)
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "start_input_user_opt_out",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    eventCategory = CaptureDiagnostics.EventCategory.PRIVACY,
                    failureCategory = CaptureDiagnostics.FailureCategory.SENSITIVE_FIELD_EXCLUSION,
                    captureConfidence = 0f,
                    decisionReason = CaptureDiagnostics.ReasonCode.USER_OPT_OUT,
                    detail = "pkg=$resolvedPkg"
                )
            )
            stopRecording()
            return
        }

        val imeMeta = InputContextExtractor.toImeFieldMetadata(attribute)
        val (fieldTypeClass, fieldTypeConf) = CaptureDiagnostics.classifyFromEditorInfo(attribute)
        val editorHint = attribute?.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedLabel = resolveAppLabel(context, resolvedPkg)

        synchronized(engineLock) {
            isIncognitoImeActive = false
            activeImeInputPackage = resolvedPkg
            lastImeStartInputAtMs = now
            currentImeMetadata = imeMeta

            val isEmptyShellEditorInfo = attribute != null &&
                attribute.inputType == InputType.TYPE_NULL &&
                attribute.fieldId == 0 &&
                attribute.fieldName.isNullOrEmpty() &&
                attribute.hintText.isNullOrEmpty() &&
                attribute.imeOptions == 0

            if (!attribution.isPasswordField) {
                IhDebug.log(
                    event = "onStartInput",
                    sessionId = now,
                    charCounter = charCounter,
                    bufferLen = workingBuffer?.length ?: 0,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = resolvedPkg,
                    extra = "isRecordingActive=$isRecordingActive currentPkg=$currentPackage paused=$isSessionPaused key=$newSessionCompositeKey"
                )
            }

            // Coordinated Accessibility path: if Accessibility ALREADY started a non-password session
            // for this exact package in this same interaction, attach EditorInfo metadata rather than splitting.
            val canAttachCoordinated = isCoordinatedAccessibility &&
                isRecordingActive &&
                isAccessibilitySessionActive &&
                !attribution.isPasswordField &&
                !isCurrentSessionPassword &&
                currentPackage == resolvedPkg &&
                (
                    activeImeFieldKey == null ||
                        activeImeFieldKey == newSessionCompositeKey ||
                        isEmptyShellEditorInfo ||
                        (currentImeMetadata?.inputType == InputType.TYPE_NULL) ||
                        (charCounter == 0 && pendingSuppressedImeEdits.isEmpty() && (now - lastAccessibilityStartAtMs) < 1000L)
                    )

            if (canAttachCoordinated) {
                if (!isEmptyShellEditorInfo && pendingSuppressedImeEdits.isNotEmpty()) {
                    promoteSuppressedImeEditsLocked(context)
                }
                if (!isEmptyShellEditorInfo || activeImeFieldKey == null) {
                    activeImeFieldKey = newSessionCompositeKey
                    currentFieldFingerprint = resolvedFingerprint
                    sessionFieldKey = newSessionCompositeKey
                }
                currentUserId = resolvedUserId ?: currentUserId
                accessibilityConfirmedForSession = true
                val existingCtx = currentFieldContext
                val mergedType = resolveCombinedFieldTypeLocked(
                    accType = existingCtx?.fieldType ?: CaptureDiagnostics.FieldClassification.UNKNOWN,
                    imeType = fieldTypeClass,
                    pkg = resolvedPkg
                )
                val mergedConf = maxOf(existingCtx?.contextConfidence ?: 0f, maxOf(attribution.confidence, fieldTypeConf))
                val mergedStatus = when {
                    mergedType == CaptureDiagnostics.FieldClassification.UNKNOWN -> CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE
                    existingCtx?.detectionSource == CaptureDiagnostics.ContextDetectionSource.ACCESSIBILITY ||
                        existingCtx?.detectionSource == CaptureDiagnostics.ContextDetectionSource.COMBINED -> {
                        if (mergedConf >= 0.75f) CaptureDiagnostics.FieldIdentityStatus.VERIFIED else CaptureDiagnostics.FieldIdentityStatus.PARTIAL
                    }
                    else -> if (mergedConf >= 0.85f) CaptureDiagnostics.FieldIdentityStatus.VERIFIED else CaptureDiagnostics.FieldIdentityStatus.PARTIAL
                }
                currentFieldContext = CaptureDiagnostics.FieldContext(
                    packageName = resolvedPkg,
                    appLabel = resolvedLabel,
                    fieldLabel = existingCtx?.fieldLabel ?: imeMeta?.label ?: editorHint,
                    fieldHint = editorHint ?: existingCtx?.fieldHint,
                    fieldType = mergedType,
                    viewIdName = existingCtx?.viewIdName ?: imeMeta?.fieldName,
                    sessionId = currentLifecycleId,
                    contextConfidence = mergedConf,
                    inputType = attribute?.inputType ?: existingCtx?.inputType ?: 0,
                    detectionSource = if (existingCtx != null && existingCtx.detectionSource != CaptureDiagnostics.ContextDetectionSource.IME) {
                        CaptureDiagnostics.ContextDetectionSource.COMBINED
                    } else {
                        CaptureDiagnostics.ContextDetectionSource.IME
                    },
                    lastConfirmedTimestamp = now,
                    identityStatus = mergedStatus,
                    fieldKey = currentAccessibilityFieldKey ?: resolvedFingerprint
                )
                isSessionPaused = false
                liveState = LiveState.ACTIVE
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "coordinated_ime_attached_to_accessibility",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        captureConfidence = maxOf(currentCaptureConfidence, attribution.confidence),
                        detail = "pkg=$resolvedPkg fieldType=${mergedType.name} status=${mergedStatus.name}"
                    )
                )
                return
            }

            // Do not let a transient unfocused TYPE_NULL window rebind wipe an active same-package IME session
            if (isRecordingActive &&
                isEmptyShellEditorInfo &&
                currentPackage == resolvedPkg &&
                (charCounter > 0 || pendingSuppressedImeEdits.isNotEmpty())
            ) {
                isSessionPaused = false
                liveState = LiveState.ACTIVE
                return
            }

            // Composite key resume check (userId, packageName, fieldFingerprint)
            val isSameField = (newSessionCompositeKey == sessionFieldKey) && (attribution.isPasswordField == isCurrentSessionPassword)
            var resumed = false

            // Always promote any queued suppressed IME edits before closing/replacing/re-arming any session
            if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }

            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "session_start_requested",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    contextTransition = "pkg=$resolvedPkg",
                    fieldFingerprint = resolvedFingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                    decisionReason = CaptureDiagnostics.ReasonCode.SESSION_START_REQUESTED,
                    detail = "rebound=${isSameField} paused=$isSessionPaused"
                )
            )

            if (isSameField) {
                cancelPendingEmpty()
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
            }

            var switchedFromPkg: String? = null
            var switchedFromLifecycle: String? = null

            if (isSessionPaused && isRecordingActive && isSameField && charCounter > 0) {
                val liveShadow = getLiveShadowTextLocked()
                if (!initialFieldText.isNullOrEmpty()) {
                    if (initialFieldText != liveShadow) {
                        // External edit happened while keyboard was hidden: reconcile workingBuffer and keep same lifecycle
                        workingBuffer = StringBuilder(initialFieldText)
                        liveCharIndices.clear()
                        for (i in 0 until initialFieldText.length) {
                            liveCharIndices.add(i)
                        }
                        charCounter = initialFieldText.length
                        pendingDeletions.clear()
                        persistedDeletionsCount = 0
                        needsDeletionResync = false
                        cursorPosition = when {
                            initialCursorPos != null -> initialCursorPos.coerceIn(0, initialFieldText.length)
                            attribute != null && attribute.initialSelStart > 0 -> attribute.initialSelStart.coerceIn(0, initialFieldText.length)
                            else -> initialFieldText.length
                        }
                    }
                    isSessionPaused = false
                    liveState = LiveState.ACTIVE
                    resumed = true
                    Log.d("SessionKey", "key=($resolvedUserId,$resolvedPkg,$resolvedFingerprint) resume=$resumed")
                    if (!attribution.isPasswordField) {
                        IhDebug.log("onStartInput_resumed_session", now, pkg = resolvedPkg)
                    }
                    return
                } else if (!isTestMode && initialFieldText == null) {
                    // Transient null InputConnection during fast app/window switch: resume safely without false close
                    isSessionPaused = false
                    liveState = LiveState.ACTIVE
                    resumed = true
                    Log.d("SessionKey", "key=($resolvedUserId,$resolvedPkg,$resolvedFingerprint) resume=$resumed (transient-null-ic)")
                    return
                } else {
                    val status = if (lastActionWasSubmit) {
                        STATUS_SENT
                    } else {
                        STATUS_LEFT_FIELD
                    }
                    closeSession(context, status, finalizationReason = "same_field_reopened_empty")
                }
            } else if (isSessionPaused && charCounter > 0) {
                // Field or app changed while paused: single canonical finalization avoids duplicate deletion writes
                switchedFromPkg = currentPackage
                switchedFromLifecycle = currentLifecycleId
                cancelPendingEmpty()
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
                val status = if (lastActionWasSubmit) {
                    STATUS_SENT
                } else {
                    STATUS_LEFT_FIELD
                }
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "session_switch_started",
                        sessionId = switchedFromLifecycle,
                        timestamp = now,
                        contextTransition = "$switchedFromPkg->$resolvedPkg",
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                        previousLifecycleState = "PAUSED",
                        newLifecycleState = status,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_SWITCH_STARTED
                    )
                )
                closeSession(context, status, finalizationReason = "paused_session_field_or_app_switch")
            }

            Log.d("SessionKey", "key=($resolvedUserId,$resolvedPkg,$resolvedFingerprint) resume=$resumed")

            // Detect foreground app or field changes while an active session exists (even if previous was "unknown")
            val isAppOrFieldSwitch = isRecordingActive && !isSameField

            if (isAppOrFieldSwitch && charCounter > 0) {
                val prevPkg = currentPackage
                val prevLid = currentLifecycleId
                switchedFromPkg = prevPkg
                switchedFromLifecycle = prevLid
                cancelPendingEmpty()
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
                val status = if (lastActionWasSubmit) {
                    STATUS_SENT
                } else {
                    STATUS_LEFT_FIELD
                }
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "session_switch_started",
                        sessionId = prevLid,
                        timestamp = now,
                        contextTransition = "$prevPkg->$resolvedPkg",
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                        previousLifecycleState = "ACTIVE",
                        newLifecycleState = status,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_SWITCH_STARTED
                    )
                )
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "session_switched",
                        sessionId = prevLid,
                        timestamp = now,
                        contextTransition = "$prevPkg->$resolvedPkg",
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                        previousLifecycleState = "ACTIVE",
                        newLifecycleState = status,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_SWITCHED
                    )
                )
                // In production, closeSession() performs a single atomic terminal write (no duplicate DeletionEvent rows).
                if (isTestMode) {
                    commitSnapshotRow(context)
                }
                closeSession(context, status, finalizationReason = "app_or_field_switch")
            } else if (isAppOrFieldSwitch) {
                cancelPendingEmpty()
                pendingVersionDebounceJob?.cancel()
                pendingVersionDebounceJob = null
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
            }

            // Open or resume session scoped to (userId, packageName, fieldFingerprint)
            val cachedLifecycle = fieldLifecycleCache[newSessionCompositeKey]
            val shouldReuseCachedLifecycle = !attribution.isPasswordField &&
                cachedLifecycle != null &&
                !cachedLifecycle.isPasswordEntry &&
                isDraftOrEditableLifecycleMatch(cachedLifecycle.status, cachedLifecycle.lastText, initialFieldText)

            isRecordingActive = true
            isAccessibilitySessionActive = false
            accessibilityConfirmedForSession = false
            accessibilityTextConfirmedInSession = false
            pendingSuppressedImeEdits.clear()
            pendingImeWatchdogJob?.cancel()
            pendingImeWatchdogJob = null
            currentAccessibilityFieldKey = null
            isAccessibilityFieldUnexposed = false
            isCurrentTextUncertain = false
            currentCaptureConfidence = attribution.confidence
            lastObservedAccessibilityText = null
            activeImeFieldKey = newSessionCompositeKey
            currentPackage = resolvedPkg
            currentAppLabel = resolvedLabel
            currentUserId = resolvedUserId
            currentAttributionConfidence = attribution.confidence
            currentAttributionEvidence = encodeEvidence(attribution.evidence)
            currentFieldFingerprint = resolvedFingerprint
            isCurrentSessionPassword = attribution.isPasswordField

            val isRetryWindow = !attribution.isPasswordField &&
                lastTerminalNormalizedText != null &&
                (now - lastTerminalTimestamp <= 30_000L)
            mergedFromSessionId = 0L
            mergedPrefixText = ""

            var needsAsyncDbLifecycleLookup = false
            var startTsToUse = now
            var rowIdToUse = 0L

            if (shouldReuseCachedLifecycle) {
                currentLifecycleId = cachedLifecycle!!.lifecycleId
                rowIdToUse = cachedLifecycle.rowId
                startTsToUse = cachedLifecycle.startTimestamp
                currentVaultEntryId = cachedLifecycle.vaultEntryId
                lastTerminalNormalizedText = null
                lastTerminalRowId = null
                lastTerminalTimestamp = 0L
            } else if (isRetryWindow && newSessionCompositeKey == lastClosedSessionKey) {
                // Keep existing currentLifecycleId & lastTerminal* strictly for exact same-field 30s retry chaining
                currentVaultEntryId = null
            } else {
                currentLifecycleId = java.util.UUID.randomUUID().toString()
                currentVaultEntryId = if (attribution.isPasswordField) {
                    java.util.UUID.randomUUID().toString()
                } else {
                    null
                }
                lastTerminalNormalizedText = null
                lastTerminalRowId = null
                lastTerminalTimestamp = 0L
                if (!isTestMode && !initialFieldText.isNullOrEmpty() && !attribution.isPasswordField) {
                    needsAsyncDbLifecycleLookup = true
                }
            }

            currentRecipientContext = RecipientContext.UNKNOWN
            currentWindowId = -1
            pendingSuppressedImeEdits.clear()
            pendingImeWatchdogJob?.cancel()
            pendingImeWatchdogJob = null
            accessibilityTextConfirmedInSession = false
            val imeFieldConf = minOf(attribution.confidence, fieldTypeConf)
            val imeFieldStatus = when {
                attribution.isPasswordField -> CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE
                fieldTypeClass == CaptureDiagnostics.FieldClassification.UNKNOWN || imeFieldConf < 0.30f -> CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE
                imeFieldConf >= 0.85f -> CaptureDiagnostics.FieldIdentityStatus.VERIFIED
                imeFieldConf >= 0.55f -> CaptureDiagnostics.FieldIdentityStatus.PARTIAL
                else -> CaptureDiagnostics.FieldIdentityStatus.UNCERTAIN
            }
            currentFieldContext = CaptureDiagnostics.FieldContext(
                packageName = resolvedPkg,
                appLabel = resolvedLabel,
                fieldLabel = if (attribution.isPasswordField) null else (imeMeta?.label ?: editorHint),
                fieldHint = if (attribution.isPasswordField) null else editorHint,
                fieldType = if (attribution.isPasswordField) CaptureDiagnostics.FieldClassification.UNKNOWN else fieldTypeClass,
                viewIdName = if (attribution.isPasswordField) null else attribute?.fieldName,
                sessionId = currentLifecycleId,
                contextConfidence = imeFieldConf,
                inputType = if (attribution.isPasswordField) 0 else (attribute?.inputType ?: 0),
                detectionSource = CaptureDiagnostics.ContextDetectionSource.IME,
                lastConfirmedTimestamp = now,
                identityStatus = imeFieldStatus,
                fieldKey = resolvedFingerprint
            )

            activeSessionToken++
            val sessionToken = activeSessionToken
            val newGen = transitionGenerationCounter.incrementAndGet()
            val transitionEventTime = monotonicEventClockMs()
            activeTransition = ActiveTransition(
                generation = newGen,
                packageName = resolvedPkg,
                windowId = -1,
                fieldKey = newSessionCompositeKey,
                lifecycleId = currentLifecycleId,
                eventTimeMs = transitionEventTime
            )

            val initialStr = initialFieldText ?: ""
            lastVersionAt = now
            lastVersionText = if (attribution.isPasswordField) "" else initialStr
            currentCheckpointRowId = rowIdToUse
            currentSessionRowId = rowIdToUse
            sessionStartTimestamp = startTsToUse
            sessionFieldKey = newSessionCompositeKey
            isSessionPaused = false
            liveState = LiveState.ACTIVE
            lastActionWasSubmit = false
            lastActionTimestamp = 0L
            lastKeystrokeTimestamp = 0L
            lastCheckpointKeystrokeCount = 0
            lastCheckpointTimestamp = 0L
            persistedDeletionsCount = 0
            needsDeletionResync = false
            isSequentialDeletion = false
            sawSelectionDelete = false
            hadFullSelectionBeforeClear = false
            composingText = ""

            // Sub-phase 3.3.a: Initial text snapshot
            initialText = if (attribution.isPasswordField) "" else initialStr
            liveCharIndices.clear()
            pendingDeletions.clear()

            surroundingTextWindowOffset = windowStartOffset.coerceAtLeast(0)
            isSurroundingTextTruncated = isTruncatedWindow

            if (initialStr.isNotEmpty()) {
                workingBuffer = StringBuilder(initialStr)
                charCounter = initialStr.length
                for (i in 0 until initialStr.length) {
                    liveCharIndices.add(i)
                }
                cursorPosition = when {
                    initialCursorPos != null -> initialCursorPos.coerceIn(0, initialStr.length)
                    attribute != null && attribute.initialSelStart > 0 ->
                        (attribute.initialSelStart - surroundingTextWindowOffset).coerceIn(0, initialStr.length)
                    else -> initialStr.length
                }
            } else {
                workingBuffer = StringBuilder()
                charCounter = 0
                cursorPosition = 0
            }

            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "session_started",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    contextTransition = "pkg=$resolvedPkg",
                    captureConfidence = currentCaptureConfidence,
                    fieldFingerprint = resolvedFingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                    previousLifecycleState = "IDLE",
                    newLifecycleState = "ACTIVE",
                    saveOperationId = sessionToken,
                    decisionReason = CaptureDiagnostics.ReasonCode.SESSION_INITIALIZED,
                    detail = if (shouldReuseCachedLifecycle) "reused_cached_lifecycle" else "new_lifecycle"
                )
            )
            if (switchedFromLifecycle != null) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "session_switch_completed",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        contextTransition = "$switchedFromPkg->$resolvedPkg",
                        captureConfidence = currentCaptureConfidence,
                        fieldFingerprint = resolvedFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                        previousLifecycleState = switchedFromLifecycle,
                        newLifecycleState = "ACTIVE",
                        saveOperationId = sessionToken,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_SWITCH_COMPLETED
                    )
                )
            }
            if (attribution.confidence < 0.5f) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "attribution_low_confidence",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        captureConfidence = attribution.confidence,
                        fieldFingerprint = resolvedFingerprint,
                        decisionReason = CaptureDiagnostics.ReasonCode.ATTRIBUTION_UNAVAILABLE,
                        detail = "pkg=$resolvedPkg src=${attribution.attributionSource}"
                    )
                )
            }

            if (needsAsyncDbLifecycleLookup) {
                val appContext = context.applicationContext
                val provisionalLifecycleId = currentLifecycleId
                val lookupOpSeq = operationSequenceCounter.incrementAndGet()
                enqueueDbTask(
                    opLabel = "lifecycle_lookup",
                    sessionId = provisionalLifecycleId,
                    fieldFingerprint = resolvedFingerprint
                ) {
                    val db = InputHistoryDatabase.getInstance(appContext)
                    val found = db.inputHistoryDao().findLatestSessionForField(
                        appPackage = resolvedPkg,
                        userId = resolvedUserId,
                        fieldFingerprint = resolvedFingerprint
                    )
                    if (found != null && !found.is_password_entry && isDraftOrEditableLifecycleMatch(found.status, found.final_text, initialFieldText)) {
                        synchronized(engineLock) {
                            if (activeSessionToken != sessionToken) {
                                CaptureDiagnostics.record(
                                    CaptureDiagnostics.CaptureDiagnosticEvent(
                                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                                        eventType = "lifecycle_lookup_token_mismatch",
                                        sessionId = provisionalLifecycleId,
                                        fieldFingerprint = resolvedFingerprint,
                                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                                        saveOperationId = lookupOpSeq,
                                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                                        detail = "capturedToken=$sessionToken activeToken=$activeSessionToken"
                                    )
                                )
                                return@enqueueDbTask
                            }
                            lifecycleAliasMap[provisionalLifecycleId] = found.lifecycle_id
                            currentLifecycleId = found.lifecycle_id
                            currentSessionRowId = found.id
                            currentCheckpointRowId = found.id
                            sessionStartTimestamp = minOf(sessionStartTimestamp, found.start_timestamp)
                            recordFieldLifecycleCacheLocked(
                                key = newSessionCompositeKey,
                                lifecycleId = found.lifecycle_id,
                                rowId = found.id,
                                startTimestamp = found.start_timestamp,
                                lastText = initialStr.ifEmpty { found.final_text },
                                status = found.status,
                                updatedAt = found.end_timestamp,
                                isPasswordEntry = found.is_password_entry,
                                vaultEntryId = found.vault_entry_id,
                                monotonicSequence = lookupOpSeq
                            )
                        }
                    }
                }
            }
        }
    }

    private fun lastClosedSessionPackage(): String {
        val key = lastClosedSessionKey
        val parts = key.removePrefix("(").removeSuffix(")").split(",")
        return if (parts.size >= 2) parts[1] else ""
    }

    private fun encodeEvidence(evidence: List<String>): String {
        return evidence.joinToString(prefix = "[\"", separator = "\",\"", postfix = "\"]")
    }

    fun setAccessibilityServiceConnected(connected: Boolean) {
        synchronized(engineLock) {
            isAccessibilityServiceConnected = connected
            if (!connected) {
                if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                    promoteSuppressedImeEditsLocked(null)
                    CaptureDiagnostics.record(
                        CaptureDiagnostics.CaptureDiagnosticEvent(
                            source = CaptureDiagnostics.CaptureSource.RECONCILER,
                            eventType = "accessibility_disconnected_fallback_to_ime",
                            sessionId = currentLifecycleId,
                            timestamp = System.currentTimeMillis(),
                            reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.FALLBACK_TO_IME,
                            decisionReason = CaptureDiagnostics.ReasonCode.IME_FALLBACK_USED
                        )
                    )
                }
                isAccessibilitySessionActive = false
                accessibilityConfirmedForSession = false
                currentAccessibilityFieldKey = null
                isAccessibilityFieldUnexposed = false
            }
        }
    }

    fun saveCheckpointIfAccessible(context: Context) {
        synchronized(engineLock) {
            if (!isRecordingActive || charCounter == 0) return
            if (pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }
            flushPendingVersion(context)
            saveCheckpoint(context, STATUS_DRAFT)
        }
    }

    private fun getLiveShadowTextLocked(): String {
        val buf = workingBuffer ?: return ""
        val sb = StringBuilder(liveCharIndices.size)
        for (idx in liveCharIndices) {
            if (idx in 0 until buf.length) {
                sb.append(buf[idx])
            }
        }
        return sb.toString()
    }

    private fun isRecordingEnabledForPackage(context: Context, packageName: String): Boolean {
        return if (isTestMode) {
            testRecordInputHistory && !testBlockedPackages.contains(packageName)
        } else {
            val config = Config.newInstance(context)
            config.recordInputHistory && !config.blockedHistoryPackages.contains(packageName)
        }
    }

    fun isAccessibilityPrimaryActive(context: Context): Boolean {
        if (!isAccessibilityServiceConnected) return false
        return try {
            if (isTestMode) testRecordInputHistory else Config.newInstance(context).recordInputHistory
        } catch (_: Exception) {
            false
        }
    }

    fun isImeFallbackSuppressedForAccessibility(context: Context): Boolean {
        return synchronized(engineLock) {
            isAccessibilityPrimaryActive(context) &&
                !isCurrentSessionPassword &&
                accessibilityConfirmedForSession &&
                !isAccessibilityFieldUnexposed
        }
    }

    fun updateImeContextForAccessibility(context: Context, attribute: EditorInfo?) {
        val now = System.currentTimeMillis()
        val ownPkg = try { context.packageName } catch (_: Exception) { "" }
        if (attribute?.packageName != null && attribute.packageName !in setOf("com.android.systemui", "android", ownPkg)) {
            recentPackageRing.recordPackage(attribute.packageName, now)
        }
        val isIncognito = attribute != null && ((attribute.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0)
        val imeMeta = if (isIncognito) null else InputContextExtractor.toImeFieldMetadata(attribute)
        synchronized(engineLock) {
            isIncognitoImeActive = isIncognito
            currentImeMetadata = imeMeta
        }
        if (isIncognito) {
            stopRecording()
        }
    }

    fun getCurrentImeMetadataForContext(): ImeFieldMetadata? {
        return synchronized(engineLock) {
            if (isIncognitoImeActive || isCurrentSessionPassword) null else currentImeMetadata
        }
    }

    fun onAccessibilityBlockedOrSensitive(
        context: Context? = null,
        packageName: String? = null,
        reason: String = "sensitive_or_excluded"
    ) {
        synchronized(engineLock) {
            val isPasswordOnlyAccessibilityReason = reason in setOf(
                "password_field",
                "event_password",
                "focus_password",
                "selection_password",
                "content_change_password"
            )
            val matchesCurrentOrUnknown = packageName == null || packageName == currentPackage
            val preserveOptInImePasswordSession = isPasswordOnlyAccessibilityReason &&
                matchesCurrentOrUnknown &&
                isRecordingActive &&
                isCurrentSessionPassword &&
                !isIncognitoImeActive &&
                context != null &&
                PasswordCaptureService.canCapturePasswords(context)

            if (preserveOptInImePasswordSession) {
                // Accessibility never reads password text; keep the user's explicit opt-in,
                // consent-gated, encrypted IME password session running undisturbed.
                isAccessibilitySessionActive = false
                accessibilityConfirmedForSession = false
                currentRecipientContext = RecipientContext.UNKNOWN
                currentWindowId = -1
                return
            }

            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                    eventType = "blocked_or_sensitive",
                    sessionId = currentLifecycleId,
                    timestamp = System.currentTimeMillis(),
                    failureCategory = CaptureDiagnostics.FailureCategory.SENSITIVE_FIELD_EXCLUSION,
                    captureConfidence = 0f,
                    decisionReason = if (reason == "excluded_package") {
                        CaptureDiagnostics.ReasonCode.USER_OPT_OUT
                    } else {
                        CaptureDiagnostics.ReasonCode.SENSITIVE_EDITOR_SKIPPED
                    },
                    detail = "pkg=${packageName ?: currentPackage} reason=$reason"
                )
            )
            if (isRecordingActive && (isAccessibilitySessionActive || matchesCurrentOrUnknown)) {
                if (context != null && charCounter > 0 && !isCurrentSessionPassword && packageName != currentPackage) {
                    closeSession(context, STATUS_LEFT_FIELD)
                } else {
                    stopRecording()
                }
            }
            isAccessibilitySessionActive = false
            accessibilityConfirmedForSession = false
            currentRecipientContext = RecipientContext.UNKNOWN
            currentWindowId = -1
        }
    }

    fun onAccessibilityFieldUnexposed(packageName: String, fieldKey: String) {
        synchronized(engineLock) {
            if (isRecordingActive && currentPackage == packageName) {
                isAccessibilityFieldUnexposed = true
                accessibilityConfirmedForSession = false
                currentCaptureConfidence = minOf(currentCaptureConfidence, 0.7f)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                        eventType = "field_not_exposed_fallback_to_ime",
                        sessionId = currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.FALLBACK_TO_IME,
                        failureCategory = CaptureDiagnostics.FailureCategory.FIELD_NOT_EXPOSED,
                        captureConfidence = currentCaptureConfidence,
                        decisionReason = CaptureDiagnostics.ReasonCode.IME_FALLBACK_USED,
                        detail = "pkg=$packageName fieldKey=$fieldKey"
                    )
                )
            }
        }
    }

    fun getActiveImePackageWithin(windowMs: Long): String? {
        synchronized(engineLock) {
            val pkg = activeImeInputPackage ?: return null
            if ((System.currentTimeMillis() - lastImeStartInputAtMs) <= windowMs) {
                return pkg
            }
            return null
        }
    }

    fun getLastAccessibilityStartElapsedWithin(windowMs: Long): Boolean {
        synchronized(engineLock) {
            return (System.currentTimeMillis() - lastAccessibilityStartAtMs) <= windowMs
        }
    }

    fun ensureRecordingActiveFromIme(
        context: Context,
        attribute: EditorInfo?,
        initialFieldText: String? = null,
        initialCursorPos: Int? = null,
        windowStartOffset: Int = 0,
        isTruncatedWindow: Boolean = false
    ) {
        if (isRecordingActive || attribute == null) return
        val pkg = attribute.packageName?.trim().orEmpty()
        if (pkg.isNotEmpty() && pkg == context.packageName) return
        val accessibilityPrimary = isAccessibilityPrimaryActive(context)
        val allowPasswordCapture = PasswordCaptureService.canCapturePasswords(context)
        val isPasswordSessionForIme = if (accessibilityPrimary && allowPasswordCapture) {
            AttributionResolver.resolveAttribution(
                attribute = attribute,
                binding = currentInputBinding,
                recentRing = recentPackageRing,
                contextPackageName = context.packageName,
                allowPasswordCapture = true
            ).isPasswordField
        } else {
            false
        }
        onStartInput(
            context = context,
            attribute = attribute,
            initialFieldText = initialFieldText,
            initialCursorPos = initialCursorPos,
            isCoordinatedAccessibility = accessibilityPrimary && !isPasswordSessionForIme,
            windowStartOffset = windowStartOffset,
            isTruncatedWindow = isTruncatedWindow
        )
    }

    private fun recordStaleRejectedEventLocked(
        eventType: String,
        packageName: String,
        sourceWindowId: Int,
        rootWindowId: Int,
        eventTimeMs: Long,
        reason: String
    ) {
        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                eventType = eventType,
                sessionId = currentLifecycleId,
                timestamp = System.currentTimeMillis(),
                monotonicTimestampMs = if (eventTimeMs > 0L) eventTimeMs else monotonicEventClockMs(),
                eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                detail = "pkg=$packageName srcWin=$sourceWindowId rootWin=$rootWindowId gen=${currentTransitionGeneration} stale=true reason=$reason"
            )
        )
    }

    private fun shouldRejectStaleAccessibilityEventLocked(
        eventType: String,
        packageName: String,
        windowId: Int,
        rootWindowId: Int,
        eventTimeMs: Long,
        expectedTransitionGeneration: Long?
    ): Boolean {
        val current = activeTransition
        if (expectedTransitionGeneration != null && expectedTransitionGeneration < currentTransitionGeneration) {
            recordStaleRejectedEventLocked(eventType, packageName, windowId, rootWindowId, eventTimeMs, "obsolete_transition_gen")
            return true
        }
        if (sourceWindowMismatch(windowId, rootWindowId)) {
            recordStaleRejectedEventLocked(eventType, packageName, windowId, rootWindowId, eventTimeMs, "source_root_window_mismatch")
            return true
        }
        if (eventTimeMs > 0L && current != null) {
            if (isRecordingActive && currentPackage.isNotEmpty() && packageName != currentPackage && eventTimeMs < current.eventTimeMs) {
                recordStaleRejectedEventLocked(eventType, packageName, windowId, rootWindowId, eventTimeMs, "event_before_active_transition")
                return true
            }
            if (windowId != -1 && current.windowId != -1 && windowId != current.windowId && eventTimeMs < current.eventTimeMs) {
                recordStaleRejectedEventLocked(eventType, packageName, windowId, rootWindowId, eventTimeMs, "window_before_active_transition")
                return true
            }
        }
        if (eventTimeMs > 0L && isRecordingActive && packageName == currentPackage && lastAcceptedAccessibilityEventTimeMs > 0L && eventTimeMs < lastAcceptedAccessibilityEventTimeMs) {
            recordStaleRejectedEventLocked(eventType, packageName, windowId, rootWindowId, eventTimeMs, "out_of_order_event_time")
            return true
        }
        return false
    }

    private fun sourceWindowMismatch(sourceWindowId: Int, rootWindowId: Int): Boolean {
        return sourceWindowId != -1 && rootWindowId != -1 && sourceWindowId != rootWindowId
    }

    private fun currentOwnerMatchesLocked(owner: PendingEditOwner): Boolean {
        return owner.sessionToken == activeSessionToken &&
            owner.lifecycleId == currentLifecycleId &&
            owner.packageName == currentPackage &&
            owner.fieldKey == sessionFieldKey
    }

    private fun filterOwnedPendingEditsLocked(): List<PendingImeEdit> {
        if (pendingSuppressedImeEdits.isEmpty()) return emptyList()
        val matched = ArrayList<PendingImeEdit>(pendingSuppressedImeEdits.size)
        val rejected = pendingSuppressedImeEdits.filterNot { currentOwnerMatchesLocked(it.owner) }
        for (entry in pendingSuppressedImeEdits) {
            if (currentOwnerMatchesLocked(entry.owner)) {
                matched.add(entry.edit)
            }
        }
        if (rejected.isNotEmpty()) {
            val sample = rejected.first().owner
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.RECONCILER,
                    eventType = "pending_ime_edit_owner_mismatch",
                    sessionId = currentLifecycleId,
                    timestamp = System.currentTimeMillis(),
                    monotonicTimestampMs = sample.monotonicTimestampMs,
                    eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                    saveOperationId = sample.operationId,
                    decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                    detail = "dropped=${rejected.size} ownerPkg=${sample.packageName} activePkg=$currentPackage ownerGen=${sample.transitionGeneration} activeGen=${currentTransitionGeneration} stale=true"
                )
            )
            pendingSuppressedImeEdits.removeAll { !currentOwnerMatchesLocked(it.owner) }
        }
        return matched
    }

    fun recordSuppressedImeEdit(
        context: Context,
        edit: PendingImeEdit,
        fallbackFieldText: String? = null
    ) {
        synchronized(engineLock) {
            if (!isRecordingActive || isCurrentSessionPassword) return
            val owner = PendingEditOwner(
                operationId = operationSequenceCounter.incrementAndGet(),
                lifecycleId = currentLifecycleId,
                sessionToken = activeSessionToken,
                fieldKey = sessionFieldKey,
                packageName = currentPackage,
                monotonicTimestampMs = monotonicEventClockMs(),
                transitionGeneration = currentTransitionGeneration
            )
            pendingSuppressedImeEdits.add(OwnedPendingImeEdit(edit = edit, owner = owner))
            pendingImeWatchdogJob?.cancel()
            val delayMs = imeWatchdogDelayMs
            if (delayMs <= 0L) {
                promoteSuppressedImeEditsLocked(context, fallbackFieldText)
                return
            }
            val token = owner.sessionToken
            val gen = owner.transitionGeneration
            val appContext = context.applicationContext ?: context
            pendingImeWatchdogJob = scope.launch(ioDispatcher) {
                delay(delayMs)
                withContext(mainDispatcher) {
                    synchronized(engineLock) {
                        if (isRecordingActive &&
                            activeSessionToken == token &&
                            currentTransitionGeneration == gen &&
                            pendingSuppressedImeEdits.isNotEmpty()
                        ) {
                            promoteSuppressedImeEditsLocked(appContext, fallbackFieldText)
                        }
                    }
                }
            }
        }
    }

    fun flushPendingImeRecovery(
        context: Context,
        actualFieldText: String? = null,
        expectedPackage: String? = null
    ) {
        synchronized(engineLock) {
            if (!isRecordingActive) return
            val expPkg = expectedPackage?.trim().orEmpty()
            if (expPkg.isNotEmpty() && currentPackage.isNotEmpty() && currentPackage != "unknown" && expPkg != currentPackage) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.RECONCILER,
                        eventType = "ignored_stale_ime_flush",
                        sessionId = currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                        detail = "expectedPkg=$expPkg activePkg=$currentPackage gen=${currentTransitionGeneration} stale=true"
                    )
                )
                return
            }
            if (pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context, actualFieldText)
            }
        }
    }

    /**
     * Simulates queued suppressed IME edits on a throwaway copy without mutating engine state.
     * Used to determine whether an incoming Accessibility snapshot is stale, an intermediate
     * step during rapid typing, or already matches the full queued IME batch.
     */
    private fun simulatePendingEditsTextLocked(
        startText: String = getLiveShadowTextLocked(),
        edits: List<PendingImeEdit> = filterOwnedPendingEditsLocked()
    ): String {
        val sb = StringBuilder(startText)
        val liveStartLen = sb.length
        var simCursor = liveStartLen
        // Translate current buffer cursor to live index for accurate simulation
        val liveCursor = currentLiveCursorLocked().coerceIn(0, liveStartLen)
        simCursor = liveCursor

        for (edit in edits) {
            when (edit) {
                is PendingImeEdit.Insert -> {
                    val pos = simCursor.coerceIn(0, sb.length)
                    sb.insert(pos, edit.text)
                    simCursor = pos + edit.text.length
                }
                is PendingImeEdit.ExternalInsert -> {
                    val pos = simCursor.coerceIn(0, sb.length)
                    sb.insert(pos, edit.text)
                    simCursor = pos + edit.text.length
                }
                is PendingImeEdit.Backspace -> {
                    if (simCursor > 0 && sb.isNotEmpty()) {
                        val end = simCursor.coerceAtMost(sb.length)
                        val start = if (end >= 2 && Character.isLowSurrogate(sb[end - 1]) && Character.isHighSurrogate(sb[end - 2])) {
                            end - 2
                        } else {
                            end - 1
                        }
                        sb.delete(start, end)
                        simCursor = start
                    }
                }
                is PendingImeEdit.WordDelete -> {
                    val delCount = edit.count.coerceAtMost(simCursor).coerceAtLeast(0)
                    if (delCount > 0) {
                        val end = simCursor.coerceAtMost(sb.length)
                        var start = (end - delCount).coerceAtLeast(0)
                        if (start > 0 && start < sb.length && Character.isLowSurrogate(sb[start]) && Character.isHighSurrogate(sb[start - 1])) {
                            start--
                        }
                        sb.delete(start, end)
                        simCursor = start
                    }
                }
                is PendingImeEdit.ReplaceBefore -> {
                    val delCount = edit.deleteCount.coerceAtMost(simCursor).coerceAtLeast(0)
                    val end = simCursor.coerceAtMost(sb.length)
                    val start = (end - delCount).coerceAtLeast(0)
                    sb.delete(start, end)
                    sb.insert(start, edit.newText)
                    simCursor = start + edit.newText.length
                }
                is PendingImeEdit.SelectionReplace -> {
                    val delCount = edit.deletedLength.coerceAtMost(sb.length).coerceAtLeast(0)
                    val start = (simCursor - delCount).coerceAtLeast(0)
                    val end = (start + delCount).coerceAtMost(sb.length)
                    sb.delete(start, end)
                    sb.insert(start, edit.newText)
                    simCursor = start + edit.newText.length
                }
            }
        }
        return sb.toString()
    }

    /**
     * Reconciles queued IME edits when an Accessibility text/focus snapshot arrives.
     * Returns true if the caller should skip applying a separate Accessibility diff (either
     * because the incoming snapshot was stale, or because promoting the exact IME edits
     * already brought the engine to the exact incoming text with full deletion fidelity).
     */
    private fun reconcilePendingSuppressedEditsWithAccessibilityLocked(
        context: Context,
        observedText: String
    ): Boolean {
        val ownedEdits = filterOwnedPendingEditsLocked()
        if (ownedEdits.isEmpty()) return false
        val prevLive = getLiveShadowTextLocked()
        val simulatedFinal = simulatePendingEditsTextLocked(prevLive, ownedEdits)

        // Case 1: Accessibility snapshot is stale (still shows pre-edit text). Keep queued IME edits intact!
        if (observedText == prevLive) {
            return true
        }

        // Case 2: Accessibility caught up to the exact result of the queued IME batch.
        // Replay the IME edits directly to preserve exact cursor & deletion spans without redundant diffing.
        if (observedText == simulatedFinal) {
            promoteSuppressedImeEditsLocked(context, actualFieldText = observedText, keepAccessibilityConfirmed = true)
            accessibilityTextConfirmedInSession = true
            return true
        }

        // Case 3: Check if observedText matches an intermediate step in a fast-typing burst.
        // If so, replay only the confirmed prefix edits and retain the unconfirmed tail edits (including backspaces).
        var runningText = prevLive
        var matchedPrefixCount = 0
        for (i in ownedEdits.indices) {
            val stepText = simulatePendingEditsTextLocked(prevLive, ownedEdits.subList(0, i + 1))
            if (stepText == observedText) {
                matchedPrefixCount = i + 1
                runningText = stepText
                break
            }
        }
        if (matchedPrefixCount in 1 until pendingSuppressedImeEdits.size) {
            val confirmedBatch = ArrayList(pendingSuppressedImeEdits.subList(0, matchedPrefixCount))
            val remainingBatch = ArrayList(pendingSuppressedImeEdits.subList(matchedPrefixCount, pendingSuppressedImeEdits.size))
            pendingSuppressedImeEdits.clear()
            pendingSuppressedImeEdits.addAll(confirmedBatch)
            promoteSuppressedImeEditsLocked(context, actualFieldText = runningText, keepAccessibilityConfirmed = true)
            pendingSuppressedImeEdits.clear()
            pendingSuppressedImeEdits.addAll(remainingBatch)
            accessibilityTextConfirmedInSession = true
            return true
        }

        // Case 4: External/unexpected change arrived while edits were queued — promote queued edits first
        // so confirmed IME edits/deletions are never silently erased, then let the diff reconcile any delta.
        promoteSuppressedImeEditsLocked(context, actualFieldText = null, keepAccessibilityConfirmed = true)
        accessibilityTextConfirmedInSession = true
        return false
    }

    private fun promoteSuppressedImeEditsLocked(
        context: Context?,
        actualFieldText: String? = null,
        keepAccessibilityConfirmed: Boolean = false
    ): Boolean {
        val edits = filterOwnedPendingEditsLocked()
        if (edits.isEmpty()) {
            pendingSuppressedImeEdits.clear()
            return false
        }
        pendingImeWatchdogJob?.cancel()
        pendingImeWatchdogJob = null
        pendingSuppressedImeEdits.clear()

        if (!keepAccessibilityConfirmed) {
            isAccessibilityFieldUnexposed = true
            accessibilityConfirmedForSession = false
        }

        var closedMidReplay = false
        for (edit in edits) {
            if (!isRecordingActive) break
            when (edit) {
                is PendingImeEdit.Insert -> onKeystroke(edit.text, context)
                is PendingImeEdit.Backspace -> {
                    if (context != null) onBackspace(context)
                }
                is PendingImeEdit.WordDelete -> {
                    if (context != null) onWordDeleted(context, edit.count)
                }
                is PendingImeEdit.ReplaceBefore -> {
                    if (context != null) onReplaceBeforeCursor(context, edit.deleteCount, edit.newText)
                }
                is PendingImeEdit.SelectionReplace -> {
                    if (context != null) onSelectionReplaced(context, edit.deletedLength, edit.newText)
                }
                is PendingImeEdit.ExternalInsert -> {
                    if (context != null) onExternalInsert(context, edit.text)
                }
            }
            if (charCounter == 0 && edits.lastOrNull() !== edit) {
                closedMidReplay = true
            }
        }

        if (!closedMidReplay && actualFieldText != null && actualFieldText != getLiveShadowTextLocked() && context != null && isRecordingActive) {
            onShadowDrift(actualFieldText, getLiveShadowTextLocked(), context)
        }

        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.RECONCILER,
                eventType = "ime_watchdog_recovered_missed_accessibility",
                sessionId = currentLifecycleId,
                timestamp = System.currentTimeMillis(),
                reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.FALLBACK_TO_IME,
                failureCategory = if (keepAccessibilityConfirmed) CaptureDiagnostics.FailureCategory.NONE else CaptureDiagnostics.FailureCategory.MISSING_EVENT,
                captureConfidence = if (keepAccessibilityConfirmed) currentCaptureConfidence else minOf(currentCaptureConfidence, 0.8f),
                decisionReason = CaptureDiagnostics.ReasonCode.IME_FALLBACK_USED,
                detail = "pkg=$currentPackage editsRecovered=${edits.size}"
            )
        )
        return true
    }

    fun onAccessibilityWindowChangedWithoutEditableFocus(
        context: Context,
        packageName: String,
        eventTimeMs: Long = 0L,
        rootWindowId: Int = -1,
        expectedTransitionGeneration: Long? = null
    ) {
        synchronized(engineLock) {
            if (shouldRejectStaleAccessibilityEventLocked(
                    eventType = "window_left_without_focus_rejected_stale",
                    packageName = packageName,
                    windowId = -1,
                    rootWindowId = rootWindowId,
                    eventTimeMs = eventTimeMs,
                    expectedTransitionGeneration = expectedTransitionGeneration
                )
            ) {
                return
            }
            if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }
            if (!isRecordingActive || !isAccessibilitySessionActive || charCounter == 0) {
                currentRecipientContext = RecipientContext.UNKNOWN
                currentWindowId = -1
                return
            }
            if (currentPackage == packageName || packageName.isEmpty()) return

            cancelPendingEmpty()
            pendingSnapshotJob?.cancel()
            pendingSnapshotJob = null
            val status = if (lastActionWasSubmit || (lastActionTimestamp > 0 && lastActionTimestamp >= lastKeystrokeTimestamp)) {
                STATUS_SENT
            } else {
                STATUS_LEFT_FIELD
            }
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                    eventType = "window_left_without_focus",
                    sessionId = currentLifecycleId,
                    timestamp = System.currentTimeMillis(),
                    contextTransition = "$currentPackage->$packageName",
                    failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                    captureConfidence = currentCaptureConfidence
                )
            )
            closeSession(context, status)
            currentRecipientContext = RecipientContext.UNKNOWN
            currentWindowId = -1
        }
    }

    fun onAccessibilitySelectionChanged(
        packageName: String,
        fieldKey: String,
        selStart: Int,
        selEnd: Int
    ) {
        synchronized(engineLock) {
            if (!isRecordingActive || !isAccessibilitySessionActive) return
            val matchesField = currentPackage == packageName &&
                (currentFieldFingerprint == fieldKey || currentAccessibilityFieldKey == fieldKey)
            if (!matchesField) return

            val liveLen = liveCharIndices.size
            if (selStart >= 0 && selEnd > selStart) {
                val minSel = minOf(selStart, selEnd)
                val maxSel = maxOf(selStart, selEnd)
                hadFullSelectionBeforeClear = (minSel == 0 && maxSel >= liveLen && liveLen > 0)
            } else {
                hadFullSelectionBeforeClear = false
                if (selStart >= 0) {
                    cursorPosition = mapLiveIndexToBufferIndexLocked(selStart)
                }
            }
        }
    }

    fun onAccessibilityFocusOrWindowChanged(
        context: Context,
        packageName: String,
        fieldKey: String,
        currentText: String,
        selStart: Int,
        selEnd: Int,
        isPassword: Boolean,
        isSensitive: Boolean,
        fieldHint: String? = null,
        fieldLabel: String? = null,
        fieldClassification: CaptureDiagnostics.FieldClassification = CaptureDiagnostics.FieldClassification.UNKNOWN,
        fieldConfidence: Float = 0.8f,
        viewIdName: String? = null,
        inputType: Int = 0,
        fieldIdentityStatus: CaptureDiagnostics.FieldIdentityStatus? = null,
        detectionSource: CaptureDiagnostics.ContextDetectionSource? = null,
        recipientContext: RecipientContext = RecipientContext.UNKNOWN,
        windowId: Int = -1,
        eventTimeMs: Long = 0L,
        rootWindowId: Int = -1,
        expectedTransitionGeneration: Long? = null
    ) {
        if (isPassword || isSensitive || isIncognitoImeActive) {
            onAccessibilityBlockedOrSensitive(context, packageName, "focus_sensitive")
            return
        }
        if (!isRecordingEnabledForPackage(context, packageName)) {
            onAccessibilityBlockedOrSensitive(context, packageName, "excluded_package")
            return
        }

        val now = System.currentTimeMillis()
        val effectiveEventTime = if (eventTimeMs > 0L) eventTimeMs else monotonicEventClockMs()
        recentPackageRing.recordPackage(packageName, now)
        val compositeKey = "(null,$packageName,$fieldKey)"

        synchronized(engineLock) {
            if (shouldRejectStaleAccessibilityEventLocked(
                    eventType = "focus_rejected_stale",
                    packageName = packageName,
                    windowId = windowId,
                    rootWindowId = rootWindowId,
                    eventTimeMs = eventTimeMs,
                    expectedTransitionGeneration = expectedTransitionGeneration
                )
            ) {
                return
            }

            if (isRecordingActive && isCurrentSessionPassword && currentPackage == packageName) {
                return
            }

            val isConversationSwitch = isRecordingActive &&
                !isCurrentSessionPassword &&
                currentPackage == packageName &&
                isConversationRecipientSwitchLocked(
                    existingRecipient = currentRecipientContext,
                    incomingRecipient = recipientContext,
                    existingFieldType = currentFieldContext?.fieldType,
                    incomingFieldType = fieldClassification
                )

            val matchesExistingAccessibilityField = !isConversationSwitch &&
                isRecordingActive &&
                !isCurrentSessionPassword &&
                currentPackage == packageName &&
                (sessionFieldKey == compositeKey || currentAccessibilityFieldKey == fieldKey || currentAccessibilityFieldKey == null)

            if (matchesExistingAccessibilityField) {
                val wasAccessibilityActiveBefore = isAccessibilitySessionActive
                isAccessibilitySessionActive = true
                accessibilityConfirmedForSession = true
                isAccessibilityFieldUnexposed = false
                currentAccessibilityFieldKey = fieldKey
                lastAccessibilityStartAtMs = now
                lastObservedAccessibilityText = currentText
                if (effectiveEventTime > 0L) {
                    lastAcceptedAccessibilityEventTimeMs = maxOf(lastAcceptedAccessibilityEventTimeMs, effectiveEventTime)
                }
                if (windowId != -1) {
                    currentWindowId = windowId
                    activeTransition = activeTransition?.copy(windowId = windowId)
                }
                isSessionPaused = false
                liveState = LiveState.ACTIVE
                updateAccessibilityContextLocked(
                    packageName = packageName,
                    context = context,
                    fieldHint = fieldHint,
                    fieldLabel = fieldLabel,
                    fieldClassification = fieldClassification,
                    fieldConfidence = fieldConfidence,
                    viewIdName = viewIdName,
                    inputType = inputType,
                    fieldIdentityStatus = fieldIdentityStatus,
                    detectionSource = detectionSource,
                    fieldKey = fieldKey,
                    now = now
                )
                updateRecipientContextOnAttachLocked(recipientContext, windowId, now)

                val liveShadow = getLiveShadowTextLocked()
                val isStaleEmptyAttachDuringFastTyping = !wasAccessibilityActiveBefore &&
                    currentText.isEmpty() &&
                    liveShadow.isNotEmpty() &&
                    (now - lastKeystrokeTimestamp <= 600L)
                if (currentText != liveShadow && !isStaleEmptyAttachDuringFastTyping) {
                    if (pendingSuppressedImeEdits.isNotEmpty() &&
                        reconcilePendingSuppressedEditsWithAccessibilityLocked(context, currentText)
                    ) {
                        return
                    }
                    if (currentText.isNotEmpty()) {
                        accessibilityTextConfirmedInSession = true
                    }
                    applyAccessibilityDiffLocked(
                        context = context,
                        newText = currentText,
                        beforeTextHint = null,
                        fromIndexHint = -1,
                        removedCountHint = -1,
                        addedCountHint = -1,
                        selStart = selStart,
                        selEnd = selEnd
                    )
                }
                return
            }

            if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }

            if (isRecordingActive && charCounter > 0 && (sessionFieldKey != compositeKey || isConversationSwitch)) {
                cancelPendingEmpty()
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
                val status = if (lastActionWasSubmit || (lastActionTimestamp > 0 && lastActionTimestamp >= lastKeystrokeTimestamp)) {
                    STATUS_SENT
                } else {
                    STATUS_LEFT_FIELD
                }
                closeSession(context, status)
            }

            startAccessibilitySessionLocked(
                context = context,
                packageName = packageName,
                fieldKey = fieldKey,
                initialFieldText = currentText,
                selStart = selStart,
                now = now,
                fieldHint = fieldHint,
                fieldLabel = fieldLabel,
                fieldClassification = fieldClassification,
                fieldConfidence = fieldConfidence,
                viewIdName = viewIdName,
                inputType = inputType,
                fieldIdentityStatus = fieldIdentityStatus,
                detectionSource = detectionSource,
                recipientContext = recipientContext,
                windowId = windowId,
                eventTimeMs = effectiveEventTime
            )
        }
    }

    fun onAccessibilityTextChanged(
        context: Context,
        packageName: String,
        fieldKey: String,
        newText: String,
        beforeTextHint: String?,
        fromIndexHint: Int,
        removedCountHint: Int,
        addedCountHint: Int,
        selStart: Int,
        selEnd: Int,
        isPassword: Boolean,
        isSensitive: Boolean,
        fieldHint: String? = null,
        fieldLabel: String? = null,
        fieldClassification: CaptureDiagnostics.FieldClassification = CaptureDiagnostics.FieldClassification.UNKNOWN,
        fieldConfidence: Float = 0.8f,
        viewIdName: String? = null,
        inputType: Int = 0,
        fieldIdentityStatus: CaptureDiagnostics.FieldIdentityStatus? = null,
        detectionSource: CaptureDiagnostics.ContextDetectionSource? = null,
        recipientContext: RecipientContext = RecipientContext.UNKNOWN,
        windowId: Int = -1,
        eventTimeMs: Long = 0L,
        rootWindowId: Int = -1,
        expectedTransitionGeneration: Long? = null
    ) {
        if (isPassword || isSensitive || isIncognitoImeActive) {
            onAccessibilityBlockedOrSensitive(context, packageName, "text_sensitive")
            return
        }
        if (!isRecordingEnabledForPackage(context, packageName)) {
            onAccessibilityBlockedOrSensitive(context, packageName, "excluded_package")
            return
        }

        val now = System.currentTimeMillis()
        val effectiveEventTime = if (eventTimeMs > 0L) eventTimeMs else monotonicEventClockMs()
        recentPackageRing.recordPackage(packageName, now)
        val compositeKey = "(null,$packageName,$fieldKey)"

        synchronized(engineLock) {
            if (shouldRejectStaleAccessibilityEventLocked(
                    eventType = "text_changed_rejected_stale",
                    packageName = packageName,
                    windowId = windowId,
                    rootWindowId = rootWindowId,
                    eventTimeMs = eventTimeMs,
                    expectedTransitionGeneration = expectedTransitionGeneration
                )
            ) {
                return
            }

            if (isRecordingActive && isCurrentSessionPassword && currentPackage == packageName) {
                return
            }

            val isConversationSwitch = isRecordingActive &&
                !isCurrentSessionPassword &&
                currentPackage == packageName &&
                isConversationRecipientSwitchLocked(
                    existingRecipient = currentRecipientContext,
                    incomingRecipient = recipientContext,
                    existingFieldType = currentFieldContext?.fieldType,
                    incomingFieldType = fieldClassification
                )

            val canAttachToActiveSession = !isConversationSwitch &&
                isRecordingActive &&
                !isCurrentSessionPassword &&
                currentPackage == packageName &&
                (sessionFieldKey == compositeKey || currentAccessibilityFieldKey == fieldKey || currentAccessibilityFieldKey == null)

            if (!canAttachToActiveSession) {
                if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                    promoteSuppressedImeEditsLocked(context)
                }
                if (isRecordingActive && charCounter > 0 && (sessionFieldKey != compositeKey || isConversationSwitch)) {
                    cancelPendingEmpty()
                    pendingSnapshotJob?.cancel()
                    pendingSnapshotJob = null
                    val status = if (lastActionWasSubmit || (lastActionTimestamp > 0 && lastActionTimestamp >= lastKeystrokeTimestamp)) {
                        STATUS_SENT
                    } else {
                        STATUS_LEFT_FIELD
                    }
                    closeSession(context, status)
                }

                // If beforeTextHint is present and non-empty while starting fresh, seed initial buffer from it so diff is exact
                val seedText = if (!beforeTextHint.isNullOrEmpty() && beforeTextHint != newText) beforeTextHint else ""
                if (seedText.isEmpty() && newText.isEmpty()) {
                    return
                }
                startAccessibilitySessionLocked(
                    context = context,
                    packageName = packageName,
                    fieldKey = fieldKey,
                    initialFieldText = seedText,
                    selStart = selStart,
                    now = now,
                    fieldHint = fieldHint,
                    fieldLabel = fieldLabel,
                    fieldClassification = fieldClassification,
                    fieldConfidence = fieldConfidence,
                    viewIdName = viewIdName,
                    inputType = inputType,
                    fieldIdentityStatus = fieldIdentityStatus,
                    detectionSource = detectionSource,
                    recipientContext = recipientContext,
                    windowId = windowId,
                    eventTimeMs = effectiveEventTime
                )
            } else {
                currentAccessibilityFieldKey = fieldKey
                updateAccessibilityContextLocked(
                    packageName = packageName,
                    context = context,
                    fieldHint = fieldHint,
                    fieldLabel = fieldLabel,
                    fieldClassification = fieldClassification,
                    fieldConfidence = fieldConfidence,
                    viewIdName = viewIdName,
                    inputType = inputType,
                    fieldIdentityStatus = fieldIdentityStatus,
                    detectionSource = detectionSource,
                    fieldKey = fieldKey,
                    now = now
                )
                updateRecipientContextOnAttachLocked(recipientContext, windowId, now)
            }

            isAccessibilitySessionActive = true
            accessibilityConfirmedForSession = true
            isAccessibilityFieldUnexposed = false
            lastAccessibilityStartAtMs = maxOf(lastAccessibilityStartAtMs, now)
            if (effectiveEventTime > 0L) {
                lastAcceptedAccessibilityEventTimeMs = maxOf(lastAcceptedAccessibilityEventTimeMs, effectiveEventTime)
            }
            lastObservedAccessibilityText = newText
            isSessionPaused = false
            liveState = LiveState.ACTIVE

            if (pendingSuppressedImeEdits.isNotEmpty()) {
                if (reconcilePendingSuppressedEditsWithAccessibilityLocked(context, newText)) {
                    return
                }
            } else {
                accessibilityTextConfirmedInSession = true
            }

            applyAccessibilityDiffLocked(
                context = context,
                newText = newText,
                beforeTextHint = beforeTextHint,
                fromIndexHint = fromIndexHint,
                removedCountHint = removedCountHint,
                addedCountHint = addedCountHint,
                selStart = selStart,
                selEnd = selEnd
            )
        }
    }

    /**
     * Updates active field/recipient context when window content changes (e.g., switching chat header
     * or editing recipient chips inside compose) without splitting benign enrichment.
     */
    fun onAccessibilityContextUpdated(
        context: Context,
        packageName: String,
        fieldKey: String,
        windowId: Int,
        fieldHint: String? = null,
        fieldLabel: String? = null,
        fieldClassification: CaptureDiagnostics.FieldClassification = CaptureDiagnostics.FieldClassification.UNKNOWN,
        fieldConfidence: Float = 0.8f,
        viewIdName: String? = null,
        inputType: Int = 0,
        fieldIdentityStatus: CaptureDiagnostics.FieldIdentityStatus? = null,
        detectionSource: CaptureDiagnostics.ContextDetectionSource? = null,
        recipientContext: RecipientContext = RecipientContext.UNKNOWN
    ) {
        if (isIncognitoImeActive || !isRecordingEnabledForPackage(context, packageName)) return
        val now = System.currentTimeMillis()
        synchronized(engineLock) {
            if (!isRecordingActive || !isAccessibilitySessionActive || isCurrentSessionPassword) return
            if (currentPackage != packageName) return

            val isRecipientSwitch = isConversationRecipientSwitchLocked(
                existingRecipient = currentRecipientContext,
                incomingRecipient = recipientContext,
                existingFieldType = currentFieldContext?.fieldType,
                incomingFieldType = fieldClassification
            )
            if (isRecipientSwitch && charCounter > 0) {
                cancelPendingEmpty()
                pendingSnapshotJob?.cancel()
                pendingSnapshotJob = null
                val status = if (lastActionWasSubmit || (lastActionTimestamp > 0 && lastActionTimestamp >= lastKeystrokeTimestamp)) {
                    STATUS_SENT
                } else {
                    STATUS_LEFT_FIELD
                }
                closeSession(context, status)
                startAccessibilitySessionLocked(
                    context = context,
                    packageName = packageName,
                    fieldKey = fieldKey,
                    initialFieldText = "",
                    selStart = 0,
                    now = now,
                    fieldHint = fieldHint,
                    fieldLabel = fieldLabel,
                    fieldClassification = fieldClassification,
                    fieldConfidence = fieldConfidence,
                    viewIdName = viewIdName,
                    inputType = inputType,
                    fieldIdentityStatus = fieldIdentityStatus,
                    detectionSource = detectionSource,
                    recipientContext = recipientContext,
                    windowId = windowId
                )
                return
            }

            updateAccessibilityContextLocked(
                packageName = packageName,
                context = context,
                fieldHint = fieldHint,
                fieldLabel = fieldLabel,
                fieldClassification = fieldClassification,
                fieldConfidence = fieldConfidence,
                viewIdName = viewIdName,
                inputType = inputType,
                fieldIdentityStatus = fieldIdentityStatus,
                detectionSource = detectionSource,
                fieldKey = fieldKey,
                now = now
            )
            updateRecipientContextOnAttachLocked(recipientContext, windowId, now)
        }
    }

    private fun isConversationRecipientSwitchLocked(
        existingRecipient: RecipientContext,
        incomingRecipient: RecipientContext,
        existingFieldType: CaptureDiagnostics.FieldClassification?,
        incomingFieldType: CaptureDiagnostics.FieldClassification
    ): Boolean {
        if (!existingRecipient.isKnown || !incomingRecipient.isKnown) return false
        val emailComposeRoles = setOf(
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_TO,
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_CC,
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_BCC,
            CaptureDiagnostics.FieldClassification.EMAIL_SUBJECT,
            CaptureDiagnostics.FieldClassification.EMAIL_BODY
        )
        // Inside an email compose window, adding/editing recipients updates the same compose draft
        if (existingFieldType in emailComposeRoles || incomingFieldType in emailComposeRoles) {
            return false
        }
        return existingRecipient.identitySignature() != incomingRecipient.identitySignature()
    }

    private fun updateRecipientContextOnAttachLocked(
        incomingRecipient: RecipientContext,
        windowId: Int,
        now: Long
    ) {
        if (incomingRecipient.isKnown) {
            currentRecipientContext = if (incomingRecipient.lastVerifiedAt > 0L) {
                incomingRecipient
            } else {
                incomingRecipient.copy(lastVerifiedAt = now)
            }
            if (windowId != -1) {
                currentWindowId = windowId
            }
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                    eventType = "recipient_context_updated",
                    sessionId = currentLifecycleId,
                    timestamp = now,
                    captureConfidence = currentCaptureConfidence,
                    detail = "hasRecipient=true type=${currentRecipientContext.recipientType.name} conf=${currentRecipientContext.confidence.name} src=${currentRecipientContext.source.name}"
                )
            )
        } else if (currentRecipientContext.isKnown && windowId != -1 && currentWindowId != -1 && windowId != currentWindowId) {
            // Window changed and no recipient is exposed in the new window -> invalidate stale recipient
            currentRecipientContext = RecipientContext.UNKNOWN
            currentWindowId = windowId
        } else if (currentRecipientContext.isKnown && currentRecipientContext.source != RecipientSource.CACHED_VERIFIED) {
            // Preserve valid session context across typing events in the same window/field
            currentRecipientContext = currentRecipientContext.copy(source = RecipientSource.CACHED_VERIFIED)
        }
    }

    private fun resolveCombinedFieldTypeLocked(
        accType: CaptureDiagnostics.FieldClassification,
        imeType: CaptureDiagnostics.FieldClassification,
        pkg: String
    ): CaptureDiagnostics.FieldClassification {
        val specificAccTypes = setOf(
            CaptureDiagnostics.FieldClassification.URL,
            CaptureDiagnostics.FieldClassification.WEBSITE_SEARCH,
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_TO,
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_CC,
            CaptureDiagnostics.FieldClassification.EMAIL_RECIPIENT_BCC,
            CaptureDiagnostics.FieldClassification.EMAIL_SUBJECT,
            CaptureDiagnostics.FieldClassification.EMAIL_BODY,
            CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            CaptureDiagnostics.FieldClassification.MESSAGE_COMPOSER,
            CaptureDiagnostics.FieldClassification.COMMENT_INPUT,
            CaptureDiagnostics.FieldClassification.SEARCH,
            CaptureDiagnostics.FieldClassification.NUMBER
        )
        return when {
            accType in specificAccTypes -> accType
            imeType in specificAccTypes -> imeType
            accType != CaptureDiagnostics.FieldClassification.UNKNOWN -> accType
            imeType != CaptureDiagnostics.FieldClassification.UNKNOWN -> imeType
            else -> CaptureDiagnostics.FieldClassification.UNKNOWN
        }
    }

    private fun updateAccessibilityContextLocked(
        packageName: String,
        context: Context,
        fieldHint: String?,
        fieldLabel: String?,
        fieldClassification: CaptureDiagnostics.FieldClassification,
        fieldConfidence: Float,
        viewIdName: String? = null,
        inputType: Int = 0,
        fieldIdentityStatus: CaptureDiagnostics.FieldIdentityStatus? = null,
        detectionSource: CaptureDiagnostics.ContextDetectionSource? = null,
        fieldKey: String? = null,
        now: Long = System.currentTimeMillis()
    ) {
        val existing = currentFieldContext
        val label = currentAppLabel.ifEmpty { resolveAppLabel(context, packageName) }
        val imeMeta = currentImeMetadata
        val imeClass = if (imeMeta != null) {
            InputContextExtractor.classifyFromMetadata(
                packageName = imeMeta.packageName.ifBlank { packageName },
                inputType = imeMeta.inputType,
                imeOptions = imeMeta.imeOptions,
                isMultiLine = imeMeta.isMultiLine,
                className = null,
                viewIdName = imeMeta.fieldName,
                hintText = imeMeta.hintText,
                labelText = imeMeta.label
            ).first
        } else {
            existing?.fieldType ?: CaptureDiagnostics.FieldClassification.UNKNOWN
        }

        val resolvedType = resolveCombinedFieldTypeLocked(fieldClassification, imeClass, packageName)
        val resolvedConf = maxOf(existing?.contextConfidence ?: 0f, fieldConfidence)
        val resolvedSource = detectionSource ?: when {
            imeMeta != null && existing?.detectionSource != CaptureDiagnostics.ContextDetectionSource.UNKNOWN ->
                CaptureDiagnostics.ContextDetectionSource.COMBINED
            imeMeta != null -> CaptureDiagnostics.ContextDetectionSource.COMBINED
            else -> CaptureDiagnostics.ContextDetectionSource.ACCESSIBILITY
        }
        val resolvedStatus = fieldIdentityStatus ?: when {
            resolvedType == CaptureDiagnostics.FieldClassification.UNKNOWN || resolvedConf < 0.30f ->
                CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE
            resolvedConf >= 0.80f -> CaptureDiagnostics.FieldIdentityStatus.VERIFIED
            resolvedConf >= 0.55f -> CaptureDiagnostics.FieldIdentityStatus.PARTIAL
            else -> CaptureDiagnostics.FieldIdentityStatus.UNCERTAIN
        }

        currentFieldContext = CaptureDiagnostics.FieldContext(
            packageName = packageName,
            appLabel = label,
            fieldLabel = fieldLabel ?: existing?.fieldLabel ?: imeMeta?.label,
            fieldHint = fieldHint ?: existing?.fieldHint ?: imeMeta?.hintText,
            fieldType = resolvedType,
            viewIdName = viewIdName ?: existing?.viewIdName ?: imeMeta?.fieldName,
            sessionId = currentLifecycleId,
            contextConfidence = resolvedConf,
            inputType = if (inputType != 0) inputType else (existing?.inputType ?: imeMeta?.inputType ?: 0),
            detectionSource = resolvedSource,
            lastConfirmedTimestamp = now,
            identityStatus = resolvedStatus,
            fieldKey = fieldKey ?: existing?.fieldKey
        )
        currentCaptureConfidence = maxOf(currentCaptureConfidence, fieldConfidence)
    }

    private fun startAccessibilitySessionLocked(
        context: Context,
        packageName: String,
        fieldKey: String,
        initialFieldText: String,
        selStart: Int,
        now: Long,
        fieldHint: String? = null,
        fieldLabel: String? = null,
        fieldClassification: CaptureDiagnostics.FieldClassification = CaptureDiagnostics.FieldClassification.UNKNOWN,
        fieldConfidence: Float = 0.85f,
        viewIdName: String? = null,
        inputType: Int = 0,
        fieldIdentityStatus: CaptureDiagnostics.FieldIdentityStatus? = null,
        detectionSource: CaptureDiagnostics.ContextDetectionSource? = null,
        recipientContext: RecipientContext = RecipientContext.UNKNOWN,
        windowId: Int = -1,
        eventTimeMs: Long = 0L
    ) {
        val compositeKey = "(null,$packageName,$fieldKey)"
        val cachedLifecycle = fieldLifecycleCache[compositeKey]
        val shouldReuseCachedLifecycle = cachedLifecycle != null &&
            !cachedLifecycle.isPasswordEntry &&
            isDraftOrEditableLifecycleMatch(cachedLifecycle.status, cachedLifecycle.lastText, initialFieldText)

        isRecordingActive = true
        isAccessibilitySessionActive = true
        accessibilityConfirmedForSession = true
        accessibilityTextConfirmedInSession = false
        pendingSuppressedImeEdits.clear()
        pendingImeWatchdogJob?.cancel()
        pendingImeWatchdogJob = null
        lastAccessibilityStartAtMs = now
        currentAccessibilityFieldKey = fieldKey
        isAccessibilityFieldUnexposed = false
        isCurrentTextUncertain = false
        currentCaptureConfidence = maxOf(0.9f, fieldConfidence)
        lastObservedAccessibilityText = initialFieldText
        activeImeFieldKey = null
        currentPackage = packageName
        currentAppLabel = resolveAppLabel(context, packageName)
        currentUserId = null
        currentAttributionConfidence = 0.98f
        currentAttributionEvidence = encodeEvidence(listOf("accessibility_service"))
        currentFieldFingerprint = fieldKey
        isCurrentSessionPassword = false
        currentVaultEntryId = null
        currentWindowId = windowId
        currentRecipientContext = if (recipientContext.isKnown) {
            if (recipientContext.lastVerifiedAt > 0L) recipientContext else recipientContext.copy(lastVerifiedAt = now)
        } else {
            RecipientContext.UNKNOWN
        }

        val isRetryWindow = lastTerminalNormalizedText != null && (now - lastTerminalTimestamp <= 30_000L)
        mergedFromSessionId = 0L
        mergedPrefixText = ""

        var startTsToUse = now
        var rowIdToUse = 0L

        if (shouldReuseCachedLifecycle) {
            currentLifecycleId = cachedLifecycle!!.lifecycleId
            rowIdToUse = cachedLifecycle.rowId
            startTsToUse = cachedLifecycle.startTimestamp
            lastTerminalNormalizedText = null
            lastTerminalRowId = null
            lastTerminalTimestamp = 0L
        } else if (isRetryWindow && compositeKey == lastClosedSessionKey) {
            // Keep existing retry chaining lifecycle strictly for exact same-field retry
        } else {
            currentLifecycleId = java.util.UUID.randomUUID().toString()
            lastTerminalNormalizedText = null
            lastTerminalRowId = null
            lastTerminalTimestamp = 0L
        }

        val imeMeta = currentImeMetadata?.takeIf { it.packageName.isBlank() || it.packageName == packageName }
        val resolvedSource = detectionSource ?: if (imeMeta != null) {
            CaptureDiagnostics.ContextDetectionSource.COMBINED
        } else {
            CaptureDiagnostics.ContextDetectionSource.ACCESSIBILITY
        }
        val resolvedStatus = fieldIdentityStatus ?: when {
            fieldClassification == CaptureDiagnostics.FieldClassification.UNKNOWN || fieldConfidence < 0.30f ->
                CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE
            fieldConfidence >= 0.80f -> CaptureDiagnostics.FieldIdentityStatus.VERIFIED
            fieldConfidence >= 0.55f -> CaptureDiagnostics.FieldIdentityStatus.PARTIAL
            else -> CaptureDiagnostics.FieldIdentityStatus.UNCERTAIN
        }

        currentFieldContext = CaptureDiagnostics.FieldContext(
            packageName = packageName,
            appLabel = currentAppLabel,
            fieldLabel = fieldLabel ?: imeMeta?.label,
            fieldHint = fieldHint ?: imeMeta?.hintText,
            fieldType = fieldClassification,
            viewIdName = viewIdName ?: imeMeta?.fieldName,
            sessionId = currentLifecycleId,
            contextConfidence = fieldConfidence,
            inputType = if (inputType != 0) inputType else (imeMeta?.inputType ?: 0),
            detectionSource = resolvedSource,
            lastConfirmedTimestamp = now,
            identityStatus = resolvedStatus,
            fieldKey = fieldKey
        )

        activeSessionToken++
        val newGen = transitionGenerationCounter.incrementAndGet()
        val transitionTs = if (eventTimeMs > 0L) eventTimeMs else monotonicEventClockMs()
        activeTransition = ActiveTransition(
            generation = newGen,
            packageName = packageName,
            windowId = windowId,
            fieldKey = compositeKey,
            lifecycleId = currentLifecycleId,
            eventTimeMs = transitionTs
        )
        if (transitionTs > 0L) {
            lastAcceptedAccessibilityEventTimeMs = maxOf(lastAcceptedAccessibilityEventTimeMs, transitionTs)
        }
        lastVersionAt = now
        lastVersionText = initialFieldText
        currentCheckpointRowId = rowIdToUse
        currentSessionRowId = rowIdToUse
        sessionStartTimestamp = startTsToUse
        sessionFieldKey = compositeKey
        isSessionPaused = false
        liveState = LiveState.ACTIVE
        lastActionWasSubmit = false
        lastActionTimestamp = 0L
        lastKeystrokeTimestamp = 0L
        lastCheckpointKeystrokeCount = 0
        lastCheckpointTimestamp = 0L
        persistedDeletionsCount = 0
        needsDeletionResync = false
        isSequentialDeletion = false
        sawSelectionDelete = false
        hadFullSelectionBeforeClear = false
        composingText = ""

        initialText = initialFieldText
        liveCharIndices.clear()
        pendingDeletions.clear()

        workingBuffer = StringBuilder(initialFieldText)
        charCounter = initialFieldText.length
        for (i in 0 until initialFieldText.length) {
            liveCharIndices.add(i)
        }
        cursorPosition = if (selStart >= 0) selStart.coerceIn(0, initialFieldText.length) else initialFieldText.length

        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                eventType = "accessibility_session_started",
                sessionId = currentLifecycleId,
                timestamp = now,
                contextTransition = "pkg=$packageName fieldType=${fieldClassification.name} hasRecipient=${currentRecipientContext.isKnown}",
                captureConfidence = currentCaptureConfidence
            )
        )
    }

    data class TextEditDelta(
        val editStartLive: Int,
        val removedText: String,
        val addedText: String
    )

    internal fun computeMinimalEdit(
        prev: String,
        next: String,
        beforeHint: String? = null,
        fromIndexHint: Int = -1,
        removedCountHint: Int = -1,
        addedCountHint: Int = -1
    ): TextEditDelta {
        if (fromIndexHint >= 0 && removedCountHint >= 0 && addedCountHint >= 0 &&
            fromIndexHint + removedCountHint <= prev.length &&
            fromIndexHint + addedCountHint <= next.length
        ) {
            val candidateAdded = next.substring(fromIndexHint, fromIndexHint + addedCountHint)
            val reconstructed = buildString(prev.length - removedCountHint + addedCountHint) {
                append(prev, 0, fromIndexHint)
                append(candidateAdded)
                append(prev, fromIndexHint + removedCountHint, prev.length)
            }
            if (reconstructed == next && (beforeHint == null || beforeHint == prev)) {
                return TextEditDelta(
                    editStartLive = fromIndexHint,
                    removedText = prev.substring(fromIndexHint, fromIndexHint + removedCountHint),
                    addedText = candidateAdded
                )
            }
        }

        val minLen = minOf(prev.length, next.length)
        var prefix = 0
        while (prefix < minLen && prev[prefix] == next[prefix]) {
            prefix++
        }

        var prevEnd = prev.length
        var nextEnd = next.length
        while (prevEnd > prefix && nextEnd > prefix && prev[prevEnd - 1] == next[nextEnd - 1]) {
            prevEnd--
            nextEnd--
        }

        // If BOTH removal and insertion occurred inside the same single word token without hints,
        // expand cleanly to the containing word boundaries so replacements (e.g., "teh" -> "the ",
        // "apple" -> "orange") are not fractured into unrelated inner-letter substrings.
        val rawRemovedLen = prevEnd - prefix
        val rawAddedLen = nextEnd - prefix
        if (rawRemovedLen > 0 && rawAddedLen > 0) {
            val splitMidWordLeft = prefix > 0 && Character.isLetterOrDigit(prev[prefix - 1])
            val splitMidWordRight = prevEnd < prev.length && Character.isLetterOrDigit(prev[prevEnd])
            if ((splitMidWordLeft && (rawRemovedLen >= 2 || splitMidWordRight)) || splitMidWordRight) {
                var expandedStart = prefix
                while (expandedStart > 0 && Character.isLetterOrDigit(prev[expandedStart - 1])) {
                    expandedStart--
                }
                var expandedPrevEnd = prevEnd
                while (expandedPrevEnd < prev.length && Character.isLetterOrDigit(prev[expandedPrevEnd])) {
                    expandedPrevEnd++
                }
                var expandedNextEnd = nextEnd
                while (expandedNextEnd < next.length && Character.isLetterOrDigit(next[expandedNextEnd])) {
                    expandedNextEnd++
                }
                val expandedRem = prev.substring(expandedStart, expandedPrevEnd)
                val expandedAdd = next.substring(expandedStart, expandedNextEnd)
                if (!expandedRem.any { it.isWhitespace() } && !expandedAdd.any { it.isWhitespace() }) {
                    return TextEditDelta(
                        editStartLive = expandedStart,
                        removedText = expandedRem,
                        addedText = expandedAdd
                    )
                }
            }
        }

        return TextEditDelta(
            editStartLive = prefix,
            removedText = prev.substring(prefix, prevEnd),
            addedText = next.substring(prefix, nextEnd)
        )
    }

    private fun applyAccessibilityDiffLocked(
        context: Context,
        newText: String,
        beforeTextHint: String?,
        fromIndexHint: Int,
        removedCountHint: Int,
        addedCountHint: Int,
        selStart: Int,
        selEnd: Int
    ) {
        val prevLive = getLiveShadowTextLocked()
        if (prevLive == newText) return

        val now = System.currentTimeMillis()
        val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }

        // Handle full field clear (e.g., user sent message vs selected all & deleted vs unknown external clear)
        if (newText.isEmpty() && prevLive.isNotEmpty()) {
            val recentSubmit = lastActionWasSubmit || (lastActionTimestamp > 0 && now - lastActionTimestamp <= 1500L)
            val likelyUserClear = hadFullSelectionBeforeClear || sawSelectionDelete || (prevLive.length <= 2 && isSequentialDeletion)
            hadFullSelectionBeforeClear = false

            if (recentSubmit) {
                closeSession(context, STATUS_SENT, finalizationReason = "submit_cleared_field")
                return
            } else if (likelyUserClear) {
                // Record remaining characters as deleted, then close as DISCARDED
                if (liveCharIndices.isNotEmpty()) {
                    val removedBufIndices = ArrayList(liveCharIndices)
                    liveCharIndices.clear()
                    recordContiguousDeletionsLocked(buf, removedBufIndices, now)
                }
                charCounter = 0
                cursorPosition = 0
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                        eventType = "field_clear_user_discard",
                        sessionId = currentLifecycleId,
                        timestamp = now,
                        decisionReason = CaptureDiagnostics.ReasonCode.DELETION_CONFIRMED,
                        detail = "deletedLen=${prevLive.length}"
                    )
                )
                closeSession(context, STATUS_DISCARDED, finalizationReason = "user_cleared_field")
                return
            } else {
                // Never classify an unexplained field clear as STATUS_SENT without submit evidence.
                closeSession(context, STATUS_CLEARED_UNKNOWN, finalizationReason = "field_cleared_without_submit_evidence")
                return
            }
        }

        val delta = computeMinimalEdit(
            prev = prevLive,
            next = newText,
            beforeHint = beforeTextHint,
            fromIndexHint = fromIndexHint,
            removedCountHint = removedCountHint,
            addedCountHint = addedCountHint
        )

        cancelPendingEmpty()
        lastKeystrokeTimestamp = now
        lastActionWasSubmit = false
        hadFullSelectionBeforeClear = false

        // Guard against massive unrelated full-field jumps with no verified hint:
        // finalize the prior session first so ALL confirmed deletions and text stay intact in DB,
        // then start a fresh uncertain draft segment for newText without wiping confirmed history.
        val hasExactHint = fromIndexHint >= 0 && removedCountHint >= 0 && addedCountHint >= 0
        val isLargeAmbiguousJump = !hasExactHint &&
            prevLive.length >= 8 &&
            newText.length >= 8 &&
            delta.removedText.length > (prevLive.length * 0.75) &&
            delta.addedText.length > (newText.length * 0.75)

        if (isLargeAmbiguousJump) {
            val prevLifecycle = currentLifecycleId
            val savedPackage = currentPackage
            val savedLabel = currentAppLabel
            val savedFieldKey = sessionFieldKey
            val savedFieldFingerprint = currentFieldFingerprint
            val savedUserId = currentUserId
            val savedAttrConf = currentAttributionConfidence
            val savedAttrEvidence = currentAttributionEvidence
            val savedFieldCtx = currentFieldContext
            val savedRecipient = currentRecipientContext
            val savedWindowId = currentWindowId
            val savedAccSession = isAccessibilitySessionActive
            val savedAccConfirmed = accessibilityConfirmedForSession
            val savedAccFieldKey = currentAccessibilityFieldKey

            closeSession(context, STATUS_LEFT_FIELD, finalizationReason = "ambiguous_jump_preserved_prior_deletions")

            // Start fresh uncertain segment for newText on the same field without destroying prior row's deletions
            val newBuf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
            newBuf.clear()
            newBuf.append(newText)
            liveCharIndices.clear()
            for (i in 0 until newText.length) {
                liveCharIndices.add(i)
            }
            charCounter = newText.length
            cursorPosition = newBuf.length
            currentPackage = savedPackage
            currentAppLabel = savedLabel
            sessionFieldKey = savedFieldKey
            currentFieldFingerprint = savedFieldFingerprint
            currentUserId = savedUserId
            currentAttributionConfidence = savedAttrConf
            currentAttributionEvidence = savedAttrEvidence
            currentFieldContext = savedFieldCtx?.copy(sessionId = currentLifecycleId)
            currentRecipientContext = savedRecipient
            currentWindowId = savedWindowId
            isAccessibilitySessionActive = savedAccSession
            accessibilityConfirmedForSession = savedAccConfirmed
            currentAccessibilityFieldKey = savedAccFieldKey
            isRecordingActive = true
            isSessionPaused = false
            liveState = LiveState.ACTIVE
            isCurrentTextUncertain = true
            currentCaptureConfidence = minOf(currentCaptureConfidence, 0.6f)
            sessionStartTimestamp = now
            lastVersionText = newText
            lastVersionAt = now
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.RECONCILER,
                    eventType = "accessibility_ambiguous_jump",
                    sessionId = prevLifecycle,
                    timestamp = now,
                    reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RESET_AMBIGUOUS_DRIFT,
                    failureCategory = CaptureDiagnostics.FailureCategory.RECONCILIATION_FAILURE,
                    captureConfidence = currentCaptureConfidence,
                    decisionReason = CaptureDiagnostics.ReasonCode.DELETION_UNCERTAIN,
                    detail = "prevLen=${prevLive.length} nextLen=${newText.length}"
                )
            )
            checkAndCommitVersion(context, true)
            return
        }

        // 1. Apply removal non-destructively (keep chars in workingBuffer, remove from liveCharIndices)
        val removedLen = delta.removedText.length
        if (removedLen > 0 && delta.editStartLive in 0 until liveCharIndices.size) {
            val safeRemoveCount = removedLen.coerceAtMost(liveCharIndices.size - delta.editStartLive)
            val removedBufIndices = ArrayList<Int>(safeRemoveCount)
            for (i in 0 until safeRemoveCount) {
                removedBufIndices.add(liveCharIndices.removeAt(delta.editStartLive))
            }
            recordContiguousDeletionsLocked(buf, removedBufIndices, now)
            charCounter = liveCharIndices.size
            isSequentialDeletion = (delta.addedText.isEmpty() && safeRemoveCount <= 2)
            sawSelectionDelete = (delta.addedText.isEmpty() && safeRemoveCount > 2)
        } else if (delta.addedText.isNotEmpty()) {
            isSequentialDeletion = false
            sawSelectionDelete = false
        }

        // 2. Apply insertion at exact buffer position corresponding to editStartLive
        if (delta.addedText.isNotEmpty()) {
            val insertBufPos = if (delta.editStartLive < liveCharIndices.size) {
                liveCharIndices[delta.editStartLive]
            } else {
                buf.length
            }
            val addedLen = delta.addedText.length
            if (insertBufPos >= buf.length) {
                buf.append(delta.addedText)
            } else {
                buf.insert(insertBufPos, delta.addedText)
                for (i in 0 until liveCharIndices.size) {
                    if (liveCharIndices[i] >= insertBufPos) {
                        liveCharIndices[i] += addedLen
                    }
                }
                shiftDeletionsForInsertLocked(insertBufPos, addedLen)
            }
            for (i in 0 until addedLen) {
                liveCharIndices.add(delta.editStartLive + i, insertBufPos + i)
            }
            charCounter = liveCharIndices.size
            isSequentialDeletion = false
            sawSelectionDelete = false
        } else {
            charCounter = liveCharIndices.size
        }

        val liveCursorTarget = if (selStart >= 0 && selStart == selEnd) {
            selStart
        } else {
            delta.editStartLive + delta.addedText.length
        }
        cursorPosition = mapLiveIndexToBufferIndexLocked(liveCursorTarget)

        CaptureDiagnostics.record(
            CaptureDiagnostics.CaptureDiagnosticEvent(
                source = CaptureDiagnostics.CaptureSource.ACCESSIBILITY,
                eventType = "accessibility_diff_applied",
                sessionId = currentLifecycleId,
                timestamp = now,
                reconciliationOutcome = CaptureDiagnostics.ReconciliationOutcome.RECONCILED_EDIT,
                captureConfidence = currentCaptureConfidence,
                detail = "removed=$removedLen added=${delta.addedText.length}"
            )
        )

        if ((charCounter - lastCheckpointKeystrokeCount >= CHECKPOINT_KEYSTROKE_INTERVAL) ||
            (lastCheckpointTimestamp > 0 && now - lastCheckpointTimestamp >= CHECKPOINT_INTERVAL_MS)
        ) {
            saveCheckpoint(context, STATUS_DRAFT)
        }

        val isWordBoundary = delta.addedText.any { it == ' ' || it in ".,!?;:\n\t\r" } ||
            delta.addedText.any { Character.isSurrogate(it) } ||
            delta.removedText.length > 1
        checkAndCommitVersion(context, isWordBoundary)
    }

    private fun recordContiguousDeletionsLocked(
        buf: StringBuilder,
        removedBufIndices: List<Int>,
        deletedAt: Long
    ) {
        if (removedBufIndices.isEmpty()) return
        var runStart = removedBufIndices[0]
        var prev = removedBufIndices[0]
        val runChars = StringBuilder()
        buf.getOrNull(runStart)?.let { runChars.append(it) }

        for (i in 1 until removedBufIndices.size) {
            val idx = removedBufIndices[i]
            if (idx == prev + 1) {
                buf.getOrNull(idx)?.let { runChars.append(it) }
                prev = idx
            } else {
                if (runChars.isNotEmpty()) {
                    pendingDeletions.add(PendingDeletion(runChars.toString(), runStart, deletedAt))
                }
                runStart = idx
                prev = idx
                runChars.clear()
                buf.getOrNull(idx)?.let { runChars.append(it) }
            }
        }
        if (runChars.isNotEmpty()) {
            pendingDeletions.add(PendingDeletion(runChars.toString(), runStart, deletedAt))
        }
    }

    private fun shiftDeletionsForInsertLocked(insertPos: Int, insertLen: Int) {
        if (insertLen <= 0 || pendingDeletions.isEmpty()) return
        for (i in 0 until pendingDeletions.size) {
            val d = pendingDeletions[i]
            if (d.position >= insertPos) {
                pendingDeletions[i] = d.copy(position = d.position + insertLen)
                if (i < persistedDeletionsCount) {
                    needsDeletionResync = true
                }
            }
        }
    }

    private fun pruneMismatchedDeletionsLocked(buf: StringBuilder) {
        if (pendingDeletions.isEmpty()) return
        var removedAny = false
        val iter = pendingDeletions.iterator()
        while (iter.hasNext()) {
            val del = iter.next()
            val start = del.position
            val end = start + del.char_or_word.length
            if (del.char_or_word.isEmpty() || start < 0 || end > buf.length ||
                !buf.regionMatches(start, del.char_or_word, 0, del.char_or_word.length, ignoreCase = false)
            ) {
                iter.remove()
                removedAny = true
            }
        }
        if (removedAny && persistedDeletionsCount > 0) {
            persistedDeletionsCount = persistedDeletionsCount.coerceAtMost(pendingDeletions.size)
            needsDeletionResync = true
        }
    }

    private fun currentLiveCursorLocked(): Int {
        val bufLen = workingBuffer?.length ?: 0
        if (liveCharIndices.isEmpty()) return 0
        if (cursorPosition >= bufLen) return liveCharIndices.size
        return liveCharIndices.count { it < cursorPosition }
    }

    private fun mapLiveIndexToBufferIndexLocked(liveIndex: Int): Int {
        val bufLen = workingBuffer?.length ?: 0
        if (liveCharIndices.isEmpty()) return bufLen
        return when {
            liveIndex <= 0 -> liveCharIndices.first()
            liveIndex >= liveCharIndices.size -> bufLen
            else -> liveCharIndices[liveIndex]
        }
    }

    fun onCursorMoved(newPosition: Int) {
        synchronized(engineLock) {
            val localPos = (newPosition - surroundingTextWindowOffset).coerceAtLeast(0)
            cursorPosition = mapLiveIndexToBufferIndexLocked(localPos)
            recordAuditEvent("onCursorMoved", "<pos=$cursorPosition>")
        }
    }

    /**
     * Unified cursor-aware insertion into workingBuffer.
     * Inserts at cursorPosition (or appends when at end), shifts existing live and deletion indices,
     * and keeps liveCharIndices sorted in O(N) without resorting the whole list.
     */
    private fun insertTextAtCursorLocked(buf: StringBuilder, text: String) {
        val len = text.length
        if (len == 0) return
        if (cursorPosition >= buf.length) {
            val start = buf.length
            buf.append(text)
            for (i in 0 until len) {
                liveCharIndices.add(start + i)
            }
            charCounter += len
            cursorPosition = buf.length
        } else {
            val insertAt = cursorPosition.coerceIn(0, buf.length)
            buf.insert(insertAt, text)
            var insertLiveIdx = liveCharIndices.size
            for (i in 0 until liveCharIndices.size) {
                if (liveCharIndices[i] >= insertAt) {
                    if (insertLiveIdx == liveCharIndices.size) {
                        insertLiveIdx = i
                    }
                    liveCharIndices[i] += len
                }
            }
            shiftDeletionsForInsertLocked(insertAt, len)
            val newIndices = ArrayList<Int>(len)
            for (i in 0 until len) {
                newIndices.add(insertAt + i)
            }
            liveCharIndices.addAll(insertLiveIdx, newIndices)
            charCounter += len
            cursorPosition = insertAt + len
        }
    }

    fun cancelPendingEmpty() {
        pendingEmptyJob?.cancel()
        pendingEmptyJob = null
        if (liveState == LiveState.PENDING_EMPTY) {
            liveState = LiveState.ACTIVE
        }
    }

    /**
     * Non-destructive keystroke handling:
     * Inserts text at cursorPosition (supporting middle-of-text edits)
     * and triggers periodic draft checkpoints (Sub-phase 3.5).
     */
    fun onKeystroke(text: String, context: Context? = null) {
        synchronized(engineLock) {
            if (!isRecordingActive || text.isEmpty()) return
            // If the field had already cleared (PENDING_EMPTY) and the user immediately starts
            // typing the next message within the 300ms empty-check window, finalize the cleared
            // message first so the two messages are never merged or lost.
            if (liveState == LiveState.PENDING_EMPTY && charCounter > 0 && context != null) {
                triggerPendingEmptyCheck(context)
            } else {
                cancelPendingEmpty()
            }

            lastKeystrokeTimestamp = System.currentTimeMillis()
            lastActionWasSubmit = false

            val buf = workingBuffer ?: return
            insertTextAtCursorLocked(buf, text)
            isSequentialDeletion = false
            sawSelectionDelete = false

            // Checkpoint periodic trigger (Sub-phase 3.5: every 30 chars or 5s)
            if (context != null) {
                val now = System.currentTimeMillis()
                if ((charCounter - lastCheckpointKeystrokeCount >= CHECKPOINT_KEYSTROKE_INTERVAL) ||
                    (lastCheckpointTimestamp > 0 && now - lastCheckpointTimestamp >= CHECKPOINT_INTERVAL_MS)
                ) {
                    saveCheckpoint(context, STATUS_DRAFT)
                }
            }

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onKeystroke",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = buf.length,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "appendLen=${text.length} cursorPos=$cursorPosition"
                )
                recordAuditEvent("onKeystroke", text)
            }
            val isWordBoundary = text.any { it == ' ' || it in ".,!?;:\n\t\r" } || text.any { Character.isSurrogate(it) }
            checkAndCommitVersion(context, isWordBoundary)
        }
    }

    fun onKeystroke(char: Char, context: Context? = null) {
        onKeystroke(char.toString(), context)
    }

    /**
     * Non-destructive deletion:
     * Does NOT remove characters from workingBuffer.
     * Appends {char_or_word, position, deleted_at} to deletion ledger.
     * Respects cursor position for middle-of-text deletions.
     */
    fun onBackspace(context: Context) {
        synchronized(engineLock) {
            if (!isRecordingActive) return
            cancelPendingEmpty()

            lastKeystrokeTimestamp = System.currentTimeMillis()
            lastActionWasSubmit = false

            val buf = workingBuffer ?: return
            if (liveCharIndices.isEmpty() || cursorPosition <= 0) return

            val effectiveCursor = cursorPosition.coerceAtMost(buf.length)
            val idxInList = liveCharIndices.indexOfLast { it < effectiveCursor }
            if (idxInList == -1) return

            val bufferPos = liveCharIndices.removeAt(idxInList)
            var deletedStartPos = bufferPos
            var deletedCount = 1
            val deletedChar = StringBuilder()
            val primaryChar = buf.getOrNull(bufferPos)
            if (primaryChar != null) {
                deletedChar.append(primaryChar)
                // Keep UTF-16 surrogate pairs atomic (e.g., emoji) when adjacent live high surrogate precedes low surrogate
                if (Character.isLowSurrogate(primaryChar) && idxInList > 0) {
                    val prevBufPos = liveCharIndices[idxInList - 1]
                    val prevChar = buf.getOrNull(prevBufPos)
                    if (prevBufPos == bufferPos - 1 && prevChar != null && Character.isHighSurrogate(prevChar)) {
                        liveCharIndices.removeAt(idxInList - 1)
                        deletedChar.insert(0, prevChar)
                        deletedStartPos = prevBufPos
                        deletedCount = 2
                    }
                }
            }

            charCounter = (charCounter - deletedCount).coerceAtLeast(0)
            cursorPosition = deletedStartPos.coerceAtLeast(0)
            isSequentialDeletion = true

            if (!isCurrentSessionPassword) {
                pendingDeletions.add(
                    PendingDeletion(
                        char_or_word = deletedChar.toString(),
                        position = deletedStartPos,
                        deleted_at = System.currentTimeMillis()
                    )
                )

                IhDebug.log(
                    event = "onBackspace",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = buf.length,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "delPos=$deletedStartPos deletedCount=$deletedCount cursorPos=$cursorPosition"
                )
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "deletion_recorded",
                        sessionId = currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        decisionReason = CaptureDiagnostics.ReasonCode.DELETION_CONFIRMED,
                        detail = "op=backspace len=$deletedCount pos=$deletedStartPos"
                    )
                )
            }

            if (charCounter == 0) {
                closeSession(context, STATUS_DISCARDED)
            }
            if (!isCurrentSessionPassword) {
                recordAuditEvent("onBackspace", "<backspace>")
            }
            checkAndCommitVersion(context, false)
        }
    }

    /**
     * Non-destructive multi-character / word deletion.
     * Respects cursor position for middle-of-text deletions and never removes characters after cursor.
     */
    fun onWordDeleted(context: Context, count: Int) {
        synchronized(engineLock) {
            if (!isRecordingActive || count <= 0 || liveCharIndices.isEmpty()) return
            cancelPendingEmpty()

            lastKeystrokeTimestamp = System.currentTimeMillis()
            lastActionWasSubmit = false

            val buf = workingBuffer ?: return
            if (cursorPosition <= 0) return

            val effectiveCursor = cursorPosition.coerceAtMost(buf.length)
            val liveIndicesBeforeCursor = liveCharIndices.indices.filter { liveCharIndices[it] < effectiveCursor }
            if (liveIndicesBeforeCursor.isEmpty()) return

            val countToDelete = count.coerceAtMost(liveIndicesBeforeCursor.size)
            val toRemoveFromList = liveIndicesBeforeCursor.takeLast(countToDelete).toMutableList()

            // Avoid splitting a UTF-16 surrogate pair at the leading edge of a word deletion
            val earliestListIdx = toRemoveFromList.first()
            val earliestBufPos = liveCharIndices[earliestListIdx]
            val earliestChar = buf.getOrNull(earliestBufPos)
            if (earliestChar != null && Character.isLowSurrogate(earliestChar) && earliestListIdx > 0) {
                val prevBufPos = liveCharIndices[earliestListIdx - 1]
                val prevChar = buf.getOrNull(prevBufPos)
                if (prevBufPos == earliestBufPos - 1 && prevChar != null && Character.isHighSurrogate(prevChar)) {
                    toRemoveFromList.add(0, earliestListIdx - 1)
                }
            }

            val deletedChars = StringBuilder()
            var startPos = -1
            var actualDeletedCount = 0

            for (listIdx in toRemoveFromList.reversed()) {
                val bufferPos = liveCharIndices.removeAt(listIdx)
                val ch = buf.getOrNull(bufferPos)
                if (ch != null) {
                    deletedChars.insert(0, ch)
                }
                startPos = bufferPos
                actualDeletedCount++
            }

            if (actualDeletedCount > 0 && deletedChars.isNotEmpty()) {
                charCounter = (charCounter - actualDeletedCount).coerceAtLeast(0)
                cursorPosition = if (startPos >= 0) startPos else (cursorPosition - actualDeletedCount).coerceAtLeast(0)
                isSequentialDeletion = true
                if (!isCurrentSessionPassword) {
                    pendingDeletions.add(
                        PendingDeletion(
                            char_or_word = deletedChars.toString(),
                            position = startPos,
                            deleted_at = System.currentTimeMillis()
                        )
                    )

                    IhDebug.log(
                        event = "onWordDeleted",
                        sessionId = sessionStartTimestamp,
                        charCounter = charCounter,
                        bufferLen = buf.length,
                        liveIndicesSize = liveCharIndices.size,
                        deletionsSize = pendingDeletions.size,
                        pkg = currentPackage,
                        extra = "count=$count deletedLen=$actualDeletedCount startPos=$startPos"
                    )
                    CaptureDiagnostics.record(
                        CaptureDiagnostics.CaptureDiagnosticEvent(
                            source = CaptureDiagnostics.CaptureSource.IME,
                            eventType = "deletion_recorded",
                            sessionId = currentLifecycleId,
                            timestamp = System.currentTimeMillis(),
                            decisionReason = CaptureDiagnostics.ReasonCode.DELETION_CONFIRMED,
                            detail = "op=word_delete len=$actualDeletedCount pos=$startPos"
                        )
                    )
                }

                if (charCounter == 0) {
                    closeSession(context, STATUS_DISCARDED)
                }
                if (!isCurrentSessionPassword) {
                    recordAuditEvent("onWordDeleted", "<delete_word_count=$count>")
                }
                checkAndCommitVersion(context, true)
            }
        }
    }

    /**
     * Inspects field state on selection/cursor updates or editor actions.
     * Delayed empty check (Step 0.d / 3.4.a): schedules pending empty check when field drops to zero.
     */
    fun onFieldOrSelectionUpdated(context: Context, inputConnection: InputConnection?) {
        synchronized(engineLock) {
            if (!isRecordingActive || charCounter == 0) return

            val textBefore = inputConnection?.getTextBeforeCursor(200, 0)
            val textAfter = inputConnection?.getTextAfterCursor(200, 0)
            if (inputConnection != null && textBefore == null && textAfter == null) {
                // Editor returned null (unavailable text state), NOT confirmed empty — never close session as cleared.
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "selection_update_text_unavailable",
                        sessionId = currentLifecycleId,
                        fieldFingerprint = currentFieldFingerprint,
                        failureCategory = CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                        decisionReason = CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE
                    )
                )
                return
            }
            val currentLength = (textBefore?.length ?: 0) + (textAfter?.length ?: 0)

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onFieldOrSelectionUpdated",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = workingBuffer?.length ?: 0,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "currentFieldLen=$currentLength isSequentialDel=$isSequentialDeletion"
                )
            }

            if (currentLength > charCounter && charCounter > 0) {
                cancelPendingEmpty()
                val diff = currentLength - charCounter
                val inserted = textBefore?.takeLast(diff)?.toString() ?: ""
                if (inserted.length == diff && inserted.isNotEmpty()) {
                    onExternalInsert(context, inserted)
                }
            } else if (currentLength > 0) {
                cancelPendingEmpty()
                sawSelectionDelete = false
            } else if (currentLength == 0 && charCounter > 0) {
                if (lastActionWasSubmit) {
                    cancelPendingEmpty()
                    closeSession(context, STATUS_SENT)
                } else if (emptyCheckDelayMs <= 0L) {
                    liveState = LiveState.PENDING_EMPTY
                    triggerPendingEmptyCheck(context)
                } else {
                    // Step 0.d / Round 2 item 1: production path for delayed empty check guarded by session token
                    val token = activeSessionToken
                    liveState = LiveState.PENDING_EMPTY
                    saveCheckpoint(context, STATUS_DRAFT)
                    pendingEmptyJob?.cancel()
                    pendingEmptyJob = scope.launch(ioDispatcher) {
                        delay(emptyCheckDelayMs)
                        withContext(mainDispatcher) {
                            synchronized(engineLock) {
                                if (!isRecordingActive ||
                                    activeSessionToken != token ||
                                    liveState != LiveState.PENDING_EMPTY ||
                                    charCounter == 0
                                ) {
                                    return@withContext
                                }
                                triggerPendingEmptyCheck(context)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Replaces `deleteCount` code units before the cursor with `newText`.
     * Used for suggestion taps, space autocorrect, autocorrect reversal, double-space period, and Telex.
     */
    fun onReplaceBeforeCursor(context: Context, deleteCount: Int, newText: String) {
        synchronized(engineLock) {
            if (!isRecordingActive) return
            cancelPendingEmpty()

            val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
            val now = System.currentTimeMillis()
            lastKeystrokeTimestamp = now
            lastActionWasSubmit = false

            val isAtBufferEnd = cursorPosition >= buf.length
            if (isAtBufferEnd) {
                if (deleteCount > 0 && liveCharIndices.isNotEmpty()) {
                    val numToDelete = deleteCount.coerceAtMost(liveCharIndices.size)
                    val removedIndices = ArrayList<Int>()
                    repeat(numToDelete) {
                        removedIndices.add(liveCharIndices.removeAt(liveCharIndices.size - 1))
                    }
                    removedIndices.reverse()

                    if (!isCurrentSessionPassword) {
                        recordContiguousDeletionsLocked(buf, removedIndices, now)
                    }
                    charCounter = (charCounter - numToDelete).coerceAtLeast(0)
                    cursorPosition = (cursorPosition - numToDelete).coerceAtLeast(0)
                }

                if (newText.isNotEmpty()) {
                    val insertStart = buf.length
                    buf.append(newText)
                    for (i in 0 until newText.length) {
                        liveCharIndices.add(insertStart + i)
                    }
                    charCounter += newText.length
                    cursorPosition = buf.length
                }
            } else {
                var livePosBeforeCursor = liveCharIndices.count { it < cursorPosition }
                if (deleteCount > 0 && livePosBeforeCursor > 0) {
                    val numToDelete = deleteCount.coerceAtMost(livePosBeforeCursor)
                    val startLiveIdx = livePosBeforeCursor - numToDelete
                    val removedIndices = ArrayList<Int>(numToDelete)
                    repeat(numToDelete) {
                        removedIndices.add(liveCharIndices.removeAt(startLiveIdx))
                    }
                    if (!isCurrentSessionPassword) {
                        recordContiguousDeletionsLocked(buf, removedIndices, now)
                    }
                    livePosBeforeCursor = startLiveIdx
                    charCounter = (charCounter - numToDelete).coerceAtLeast(0)
                }

                if (newText.isNotEmpty()) {
                    val insertPos = mapLiveIndexToBufferIndexLocked(livePosBeforeCursor)
                    if (insertPos >= buf.length) {
                        buf.append(newText)
                        for (i in 0 until newText.length) {
                            liveCharIndices.add(livePosBeforeCursor + i, insertPos + i)
                        }
                    } else {
                        buf.insert(insertPos, newText)
                        for (i in 0 until liveCharIndices.size) {
                            if (liveCharIndices[i] >= insertPos) {
                                liveCharIndices[i] += newText.length
                            }
                        }
                        shiftDeletionsForInsertLocked(insertPos, newText.length)
                        for (i in 0 until newText.length) {
                            liveCharIndices.add(livePosBeforeCursor + i, insertPos + i)
                        }
                    }
                    charCounter += newText.length
                    cursorPosition = insertPos + newText.length
                } else {
                    cursorPosition = mapLiveIndexToBufferIndexLocked(livePosBeforeCursor)
                }
            }
            sawSelectionDelete = false

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onReplaceBeforeCursor",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = buf.length,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "deleteCount=$deleteCount newTextLen=${newText.length}"
                )
                recordAuditEvent("onReplaceBeforeCursor", "<delete=$deleteCount,insert='$newText'>")
            }
            checkAndCommitVersion(context, true)
        }
    }

    /**
     * Reports that a highlighted selection of `deletedLength` was replaced with `newText` (or deleted if newText is empty).
     */
    fun onSelectionReplaced(context: Context, deletedLength: Int, newText: String) {
        synchronized(engineLock) {
            if (!isRecordingActive) return
            cancelPendingEmpty()

            val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
            val now = System.currentTimeMillis()
            sawSelectionDelete = true
            lastKeystrokeTimestamp = now
            lastActionWasSubmit = false

            val isAtEnd = cursorPosition >= buf.length
            if (isAtEnd) {
                if (deletedLength > 0 && liveCharIndices.isNotEmpty()) {
                    val numToDelete = deletedLength.coerceAtMost(liveCharIndices.size)
                    val removedIndices = ArrayList<Int>()
                    repeat(numToDelete) {
                        removedIndices.add(liveCharIndices.removeAt(liveCharIndices.size - 1))
                    }
                    removedIndices.reverse()

                    if (!isCurrentSessionPassword) {
                        recordContiguousDeletionsLocked(buf, removedIndices, now)
                    }
                    charCounter = (charCounter - numToDelete).coerceAtLeast(0)
                    cursorPosition = (cursorPosition - numToDelete).coerceAtLeast(0)
                }

                if (newText.isNotEmpty()) {
                    val insertStart = buf.length
                    buf.append(newText)
                    for (i in 0 until newText.length) {
                        liveCharIndices.add(insertStart + i)
                    }
                    charCounter += newText.length
                    cursorPosition = buf.length
                    sawSelectionDelete = false
                } else if (charCounter > 0) {
                    sawSelectionDelete = false
                } else if (charCounter == 0) {
                    closeSession(context, STATUS_DISCARDED)
                }
            } else {
                var livePosAtCursor = liveCharIndices.count { it < cursorPosition }
                if (deletedLength > 0 && liveCharIndices.isNotEmpty()) {
                    val numToDelete = deletedLength.coerceAtMost(liveCharIndices.size)
                    val startLiveIdx = if (livePosAtCursor >= numToDelete) {
                        livePosAtCursor - numToDelete
                    } else {
                        livePosAtCursor.coerceAtMost(liveCharIndices.size - numToDelete)
                    }
                    val removedIndices = ArrayList<Int>(numToDelete)
                    repeat(numToDelete) {
                        removedIndices.add(liveCharIndices.removeAt(startLiveIdx))
                    }
                    if (!isCurrentSessionPassword) {
                        recordContiguousDeletionsLocked(buf, removedIndices, now)
                    }
                    livePosAtCursor = startLiveIdx
                    charCounter = (charCounter - numToDelete).coerceAtLeast(0)
                }

                if (newText.isNotEmpty()) {
                    val insertPos = mapLiveIndexToBufferIndexLocked(livePosAtCursor)
                    if (insertPos >= buf.length) {
                        buf.append(newText)
                    } else {
                        buf.insert(insertPos, newText)
                        for (i in 0 until liveCharIndices.size) {
                            if (liveCharIndices[i] >= insertPos) {
                                liveCharIndices[i] += newText.length
                            }
                        }
                        shiftDeletionsForInsertLocked(insertPos, newText.length)
                    }
                    for (i in 0 until newText.length) {
                        liveCharIndices.add(livePosAtCursor + i, insertPos + i)
                    }
                    charCounter += newText.length
                    cursorPosition = insertPos + newText.length
                    sawSelectionDelete = false
                } else {
                    cursorPosition = mapLiveIndexToBufferIndexLocked(livePosAtCursor)
                    if (charCounter > 0) {
                        sawSelectionDelete = false
                    } else {
                        closeSession(context, STATUS_DISCARDED)
                    }
                }
            }

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onSelectionReplaced",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = buf.length,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "deletedLen=$deletedLength newTextLen=${newText.length}"
                )
                recordAuditEvent("onSelectionReplaced", "<replace_selected_len=$deletedLength,new='$newText'>")
            }
            checkAndCommitVersion(context, true)
        }
    }

    fun onSelectionDeleted(context: Context, deletedLength: Int) {
        onSelectionReplaced(context, deletedLength, "")
    }

    /**
     * Records an external insert (such as system paste or autofill) where IME keystroke was bypassed.
     */
    fun onExternalInsert(context: Context, text: String) {
        synchronized(engineLock) {
            if (!isRecordingActive || text.isEmpty()) return
            cancelPendingEmpty()

            val buf = workingBuffer ?: StringBuilder().also { workingBuffer = it }
            insertTextAtCursorLocked(buf, text)
            lastKeystrokeTimestamp = System.currentTimeMillis()
            sawSelectionDelete = false

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onExternalInsert",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = buf.length,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "len=${text.length}"
                )
                recordAuditEvent("onExternalInsert", text)
            }
            checkAndCommitVersion(context, true)
        }
    }

    /**
     * Determines whether an EditorInfo configuration represents a true submit action (Send/Go/Search/Done).
     * Excludes multiline input fields where Enter inserts a newline, unless IME_FLAG_NO_ENTER_ACTION is set.
     */
    fun isSubmitAction(editorInfo: EditorInfo?): Boolean {
        if (editorInfo == null) return true

        val inputType = editorInfo.inputType
        val isMultiLine = ((inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) ||
                          ((inputType and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0)
        val noEnterAction = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0

        if (isMultiLine && !noEnterAction) {
            return false
        }

        val rawAction = editorInfo.actionId
        val imeAction = editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION
        val actionId = if (rawAction != 0) rawAction else imeAction

        // Navigation actions move focus between fields and must never be treated as message submissions
        if (actionId == EditorInfo.IME_ACTION_NEXT || actionId == EditorInfo.IME_ACTION_PREVIOUS) {
            return false
        }

        val submitActions = setOf(
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_UNSPECIFIED,
            EditorInfo.IME_ACTION_NONE
        )

        return actionId in submitActions || !isMultiLine
    }

    /**
     * Triggers when user presses Enter or executes an IME editor action.
     * Distinguishes navigation actions (Next/Previous), multiline newlines, submit actions,
     * and transient null InputConnection states with session-token safety.
     */
    fun onActionOrEnter(context: Context, inputConnection: InputConnection?, attribute: EditorInfo? = null) {
        synchronized(engineLock) {
            if (isRecordingActive && pendingSuppressedImeEdits.isNotEmpty()) {
                val tb = inputConnection?.getTextBeforeCursor(200, 0)?.toString()
                val ta = inputConnection?.getTextAfterCursor(200, 0)?.toString()
                val icText = if (tb != null || ta != null) "${tb ?: ""}${ta ?: ""}" else null
                promoteSuppressedImeEditsLocked(context, icText)
            }
            if (!isRecordingActive || charCounter == 0) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "action_ignored_inactive_or_empty",
                        sessionId = currentLifecycleId,
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.ACTION,
                        decisionReason = if (!isRecordingActive) "inactive" else "empty_buffer"
                    )
                )
                return
            }

            val rawAction = attribute?.actionId ?: 0
            val imeAction = (attribute?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
            val effectiveAction = if (rawAction != 0) rawAction else imeAction

            if (effectiveAction == EditorInfo.IME_ACTION_NEXT || effectiveAction == EditorInfo.IME_ACTION_PREVIOUS) {
                lastActionWasSubmit = false
                flushPendingVersion(context)
                closeSession(
                    context = context,
                    status = STATUS_LEFT_FIELD,
                    finalizationReason = if (effectiveAction == EditorInfo.IME_ACTION_NEXT) "ime_action_next" else "ime_action_previous"
                )
                recordAuditEvent("onActionOrEnter", "<navigation_action>")
                return
            }

            if (!isSubmitAction(attribute)) {
                // Multiline Enter without opt-out: append newline and remain in DRAFT/ACTIVE.
                if (!isImeFallbackSuppressedForAccessibility(context)) {
                    onKeystroke("\n", context)
                    recordAuditEvent("onActionOrEnter", "\n")
                }
                return
            }

            lastActionTimestamp = System.currentTimeMillis()
            lastActionWasSubmit = true

            fun determineStatus(isEmpty: Boolean): String {
                return if (isEmpty) {
                    STATUS_SENT
                } else if (effectiveAction == EditorInfo.IME_ACTION_SEARCH) {
                    STATUS_SUBMITTED_QUERY
                } else {
                    STATUS_SEND_FAILED_SUSPECTED
                }
            }

            val textBefore = inputConnection?.getTextBeforeCursor(200, 0)
            val textAfter = inputConnection?.getTextAfterCursor(200, 0)
            val textUnavailable = inputConnection != null && textBefore == null && textAfter == null
            val currentLength = (textBefore?.length ?: 0) + (textAfter?.length ?: 0)

            if (textUnavailable) {
                if (isCurrentSessionPassword) {
                    flushPendingVersion(context)
                }
                saveCheckpoint(context, STATUS_DRAFT)
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "submit_empty_check_unavailable",
                        sessionId = currentLifecycleId,
                        fieldFingerprint = currentFieldFingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.ACTION,
                        failureCategory = CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                        pendingChangesRemained = true,
                        decisionReason = CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE
                    )
                )
            } else if (inputConnection != null && currentLength == 0) {
                cancelPendingEmpty()
                closeSession(context, STATUS_SENT, finalizationReason = "submit_action_cleared_field")
            } else if (emptyCheckDelayMs <= 0L) {
                if (isCurrentSessionPassword) {
                    flushPendingVersion(context)
                }
                saveCheckpoint(context, STATUS_DRAFT)
                if (inputConnection != null) {
                    cancelPendingEmpty()
                    closeSession(context, determineStatus(currentLength == 0), finalizationReason = "submit_action_immediate_check")
                }
            } else {
                val token = activeSessionToken
                if (isCurrentSessionPassword) {
                    flushPendingVersion(context)
                }
                saveCheckpoint(context, STATUS_DRAFT)
                pendingEmptyJob?.cancel()
                pendingEmptyJob = scope.launch(ioDispatcher) {
                    delay(emptyCheckDelayMs)
                    withContext(mainDispatcher) {
                        synchronized(engineLock) {
                            if (!isRecordingActive || activeSessionToken != token || charCounter == 0) {
                                return@withContext
                            }
                            if (inputConnection == null) {
                                saveCheckpoint(context, STATUS_DRAFT)
                                CaptureDiagnostics.record(
                                    CaptureDiagnostics.CaptureDiagnosticEvent(
                                        source = CaptureDiagnostics.CaptureSource.IME,
                                        eventType = "submit_empty_check_deferred",
                                        sessionId = currentLifecycleId,
                                        fieldFingerprint = currentFieldFingerprint,
                                        eventCategory = CaptureDiagnostics.EventCategory.ACTION,
                                        failureCategory = CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                                        pendingChangesRemained = true,
                                        decisionReason = "null_input_connection_deferred"
                                    )
                                )
                                return@withContext
                            }
                            val tb = inputConnection.getTextBeforeCursor(200, 0)
                            val ta = inputConnection.getTextAfterCursor(200, 0)
                            if (tb == null && ta == null) {
                                saveCheckpoint(context, STATUS_DRAFT)
                                CaptureDiagnostics.record(
                                    CaptureDiagnostics.CaptureDiagnosticEvent(
                                        source = CaptureDiagnostics.CaptureSource.IME,
                                        eventType = "submit_empty_check_deferred",
                                        sessionId = currentLifecycleId,
                                        fieldFingerprint = currentFieldFingerprint,
                                        eventCategory = CaptureDiagnostics.EventCategory.ACTION,
                                        failureCategory = CaptureDiagnostics.FailureCategory.UNAVAILABLE_TEXT_STATE,
                                        pendingChangesRemained = true,
                                        decisionReason = "ic_returned_null_text_deferred"
                                    )
                                )
                                return@withContext
                            }
                            val len = (tb?.length ?: 0) + (ta?.length ?: 0)
                            closeSession(context, determineStatus(len == 0), finalizationReason = "submit_action_delayed_check")
                        }
                    }
                }
            }
            recordAuditEvent("onActionOrEnter", "<enter_or_action>")
        }
    }

    /**
     * Executes delayed empty check (Step 0.d / 3.4.a).
     */
    fun triggerPendingEmptyCheck(context: Context) {
        synchronized(engineLock) {
            if (!isRecordingActive || liveState != LiveState.PENDING_EMPTY) return
            val status = if (sawSelectionDelete || isSequentialDeletion) {
                STATUS_DISCARDED
            } else {
                STATUS_CLEARED_UNKNOWN
            }
            closeSession(context, status, finalizationReason = "pending_empty_check")
        }
    }

    fun checkAndCommitVersion(context: Context?, isWordBoundary: Boolean) {
        synchronized(engineLock) {
            val currentText = getLiveShadowTextLocked()
            if (currentText.isEmpty() || currentText == lastVersionText) return

            val now = System.currentTimeMillis()
            if (!isWordBoundary && (now - lastVersionAt < 500L)) {
                val token = activeSessionToken
                pendingVersionDebounceJob?.cancel()
                pendingVersionDebounceJob = scope.launch(ioDispatcher) {
                    delay(500L)
                    withContext(mainDispatcher) {
                        synchronized(engineLock) {
                            if (activeSessionToken == token && isRecordingActive) {
                                checkAndCommitVersion(context, false)
                            }
                        }
                    }
                }
                return
            }

            pendingVersionDebounceJob?.cancel()
            pendingVersionDebounceJob = null
            commitVersionRow(context, currentText, now)
        }
    }

    fun flushPendingVersion(context: Context?) {
        synchronized(engineLock) {
            val currentText = getLiveShadowTextLocked()
            pendingVersionDebounceJob?.cancel()
            pendingVersionDebounceJob = null
            if (!isRecordingActive || currentText.isEmpty() || currentText == lastVersionText) return
            commitVersionRow(context, currentText, System.currentTimeMillis())
        }
    }

    private fun upsertTestCommittedSessionLocked(session: InputHistorySession): InputHistorySession {
        val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(session.lifecycle_id)
        val normalizedSession = if (resolvedLifecycle != session.lifecycle_id) {
            session.copy(lifecycle_id = resolvedLifecycle)
        } else {
            session
        }
        if (normalizedSession.lifecycle_id != "legacy") {
            val matching = testCommittedSessions.filter { it.lifecycle_id == normalizedSession.lifecycle_id }
            if (matching.isNotEmpty()) {
                val primary = matching.firstOrNull { it.id == normalizedSession.id } ?: matching.last()
                val earliestStart = minOf(matching.minOf { it.start_timestamp }, normalizedSession.start_timestamp)
                val latestEnd = maxOf(matching.maxOf { it.end_timestamp }, normalizedSession.end_timestamp)
                val mergedRecordKind = if (normalizedSession.record_kind == RECORD_KIND_CHECKPOINT &&
                    primary.record_kind in setOf(RECORD_KIND_VERSION, RECORD_KIND_SNAPSHOT, RECORD_KIND_TERMINAL)
                ) {
                    primary.record_kind
                } else {
                    normalizedSession.record_kind
                }
                val updated = primary.copy(
                    start_timestamp = earliestStart,
                    end_timestamp = latestEnd,
                    status = normalizedSession.status,
                    final_text = normalizedSession.final_text,
                    record_kind = mergedRecordKind,
                    checkpoint_updated_at = normalizedSession.checkpoint_updated_at,
                    retry_of = normalizedSession.retry_of ?: primary.retry_of,
                    duplicate_group_id = normalizedSession.duplicate_group_id ?: primary.duplicate_group_id,
                    is_password_entry = primary.is_password_entry || normalizedSession.is_password_entry,
                    vault_entry_id = normalizedSession.vault_entry_id ?: primary.vault_entry_id,
                    field_type = if (normalizedSession.field_type != "UNKNOWN") normalizedSession.field_type else primary.field_type,
                    field_label = normalizedSession.field_label ?: primary.field_label,
                    field_hint = normalizedSession.field_hint ?: primary.field_hint,
                    field_resource_id = normalizedSession.field_resource_id ?: primary.field_resource_id,
                    field_confidence = maxOf(primary.field_confidence, normalizedSession.field_confidence),
                    field_identity_status = if (normalizedSession.field_identity_status != "UNAVAILABLE") normalizedSession.field_identity_status else primary.field_identity_status,
                    field_detection_source = if (normalizedSession.field_detection_source != "UNKNOWN") normalizedSession.field_detection_source else primary.field_detection_source,
                    recipient_type = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_type else primary.recipient_type,
                    recipient_display_name = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_display_name else primary.recipient_display_name,
                    recipient_username = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_username else primary.recipient_username,
                    recipient_email = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_email else primary.recipient_email,
                    recipient_confidence = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_confidence else primary.recipient_confidence,
                    recipient_source = if (normalizedSession.recipient_type != "UNKNOWN") normalizedSession.recipient_source else primary.recipient_source,
                    context_last_verified_at = normalizedSession.context_last_verified_at ?: primary.context_last_verified_at
                )
                testCommittedSessions.removeAll { it.lifecycle_id == normalizedSession.lifecycle_id }
                testCommittedSessions.add(updated)
                return updated
            }
        }
        val assignedId = if (normalizedSession.id == 0L) {
            (testCommittedSessions.maxOfOrNull { it.id } ?: 0L) + 1L
        } else {
            normalizedSession.id
        }
        val inserted = normalizedSession.copy(id = assignedId)
        testCommittedSessions.add(inserted)
        return inserted
    }

    private fun persistCanonicalSessionToDb(
        db: InputHistoryDatabase,
        rawSession: InputHistorySession,
        newDeletions: List<PendingDeletion>,
        sessionToken: Long,
        sessionKey: String,
        resyncAllDeletions: List<PendingDeletion>? = null,
        opContext: SessionOperationContext? = null
    ): Long {
        val resolvedLifecycle = synchronized(engineLock) {
            resolveCanonicalLifecycleIdLocked(rawSession.lifecycle_id)
        }
        val sessionWithResolvedLifecycle = if (resolvedLifecycle != rawSession.lifecycle_id) {
            rawSession.copy(lifecycle_id = resolvedLifecycle)
        } else {
            rawSession
        }
        var dupChecked = sessionWithResolvedLifecycle
        var persistedRowId = sessionWithResolvedLifecycle.id
        var persistedStartTs = sessionWithResolvedLifecycle.start_timestamp
        var persistedLifecycleId = sessionWithResolvedLifecycle.lifecycle_id

        db.runInTransaction {
            dupChecked = checkAndAssignDuplicateGroup(db, sessionWithResolvedLifecycle)
            val dao = db.inputHistoryDao()
            val delDao = db.deletionEventDao()
            val corrDao = db.attributionCorrectionDao()

            if (dupChecked.lifecycle_id != "legacy") {
                val existing = dao.getSessionsByLifecycleId(dupChecked.lifecycle_id)
                val hasConflictingTerminal = dupChecked.id == 0L &&
                    dupChecked.record_kind != RECORD_KIND_CHECKPOINT &&
                    existing.any {
                        it.record_kind == RECORD_KIND_TERMINAL &&
                            it.status in setOf(
                                STATUS_CLEARED_UNKNOWN,
                                STATUS_SEND_FAILED_SUSPECTED,
                                STATUS_SENT,
                                STATUS_SUBMITTED_QUERY
                            ) &&
                            it.final_text != dupChecked.final_text
                    }
                if (hasConflictingTerminal) {
                    // Never overwrite an already-finalized message with a different message
                    // just because a retry-window lifecycle_id was reused.
                    val freshLifecycle = java.util.UUID.randomUUID().toString()
                    persistedLifecycleId = freshLifecycle
                    persistedRowId = dao.insertSession(
                        dupChecked.copy(id = 0L, lifecycle_id = freshLifecycle)
                    )
                } else if (existing.isNotEmpty()) {
                    val canonical = existing.firstOrNull { it.id == dupChecked.id } ?: existing.first()
                    val redundants = existing.filter { it.id != canonical.id }
                    if (redundants.isNotEmpty()) {
                        val redundantIds = redundants.map { it.id }
                        delDao.reparentDeletions(redundantIds, canonical.id)
                        corrDao.reparentCorrections(redundantIds, canonical.id)
                        dao.deleteByIds(redundantIds)
                    }
                    val earliestStart = minOf(existing.minOf { it.start_timestamp }, dupChecked.start_timestamp)
                    val latestEnd = maxOf(canonical.end_timestamp, dupChecked.end_timestamp)
                    val mergedRecordKind = if (dupChecked.record_kind == RECORD_KIND_CHECKPOINT &&
                        canonical.record_kind in setOf(RECORD_KIND_VERSION, RECORD_KIND_SNAPSHOT, RECORD_KIND_TERMINAL)
                    ) {
                        canonical.record_kind
                    } else {
                        dupChecked.record_kind
                    }
                    val correctedRow = existing.firstOrNull { it.corrected_at != null }
                    val updated = canonical.copy(
                        app_package = dupChecked.app_package,
                        app_label = dupChecked.app_label,
                        start_timestamp = earliestStart,
                        end_timestamp = latestEnd,
                        status = dupChecked.status,
                        final_text = dupChecked.final_text,
                        initial_text = canonical.initial_text.ifEmpty { dupChecked.initial_text },
                        user_id = dupChecked.user_id,
                        attribution_confidence = dupChecked.attribution_confidence,
                        attribution_evidence = dupChecked.attribution_evidence,
                        field_fingerprint = dupChecked.field_fingerprint,
                        record_kind = mergedRecordKind,
                        checkpoint_updated_at = dupChecked.checkpoint_updated_at,
                        retry_of = dupChecked.retry_of ?: canonical.retry_of,
                        duplicate_group_id = dupChecked.duplicate_group_id ?: canonical.duplicate_group_id,
                        effective_user_id = canonical.effective_user_id ?: correctedRow?.effective_user_id,
                        effective_package_name = canonical.effective_package_name ?: correctedRow?.effective_package_name,
                        corrected_at = canonical.corrected_at ?: correctedRow?.corrected_at,
                        is_password_entry = canonical.is_password_entry || dupChecked.is_password_entry,
                        vault_entry_id = dupChecked.vault_entry_id ?: canonical.vault_entry_id,
                        field_type = if (dupChecked.field_type != "UNKNOWN") dupChecked.field_type else canonical.field_type,
                        field_label = dupChecked.field_label ?: canonical.field_label,
                        field_hint = dupChecked.field_hint ?: canonical.field_hint,
                        field_resource_id = dupChecked.field_resource_id ?: canonical.field_resource_id,
                        field_confidence = maxOf(canonical.field_confidence, dupChecked.field_confidence),
                        field_identity_status = if (dupChecked.field_identity_status != "UNAVAILABLE") dupChecked.field_identity_status else canonical.field_identity_status,
                        field_detection_source = if (dupChecked.field_detection_source != "UNKNOWN") dupChecked.field_detection_source else canonical.field_detection_source,
                        recipient_type = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_type else canonical.recipient_type,
                        recipient_display_name = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_display_name else canonical.recipient_display_name,
                        recipient_username = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_username else canonical.recipient_username,
                        recipient_email = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_email else canonical.recipient_email,
                        recipient_confidence = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_confidence else canonical.recipient_confidence,
                        recipient_source = if (dupChecked.recipient_type != "UNKNOWN") dupChecked.recipient_source else canonical.recipient_source,
                        context_last_verified_at = dupChecked.context_last_verified_at ?: canonical.context_last_verified_at
                    )
                    dao.updateSession(updated)
                    persistedRowId = canonical.id
                    persistedStartTs = earliestStart
                } else {
                    persistedRowId = dao.insertSession(dupChecked.copy(id = 0L))
                }
            } else {
                persistedRowId = if (dupChecked.id == 0L) {
                    dao.insertSession(dupChecked)
                } else {
                    dao.updateSession(dupChecked)
                    dupChecked.id
                }
            }

            if (!dupChecked.is_password_entry) {
                if (resyncAllDeletions != null) {
                    delDao.deleteDeletionsForSession(persistedRowId)
                    if (resyncAllDeletions.isNotEmpty()) {
                        val events = resyncAllDeletions.map {
                            DeletionEvent(
                                session_id = persistedRowId,
                                char_or_word = it.char_or_word,
                                position = it.position,
                                deleted_at = it.deleted_at
                            )
                        }
                        delDao.insertAll(events)
                    }
                } else if (newDeletions.isNotEmpty()) {
                    val events = newDeletions.map {
                        DeletionEvent(
                            session_id = persistedRowId,
                            char_or_word = it.char_or_word,
                            position = it.position,
                            deleted_at = it.deleted_at
                        )
                    }
                    delDao.insertAll(events)
                }
            }
        }

        val capturedToken = opContext?.capturedSessionToken ?: sessionToken
        val capturedSeq = opContext?.monotonicSequence ?: 0L
        synchronized(engineLock) {
            val isStillCurrentToken = activeSessionToken == capturedToken
            if (isStillCurrentToken) {
                currentSessionRowId = persistedRowId
                if (dupChecked.record_kind == RECORD_KIND_CHECKPOINT) {
                    currentCheckpointRowId = persistedRowId
                }
                sessionStartTimestamp = persistedStartTs
            } else {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                        eventType = "stale_db_callback_isolated",
                        sessionId = dupChecked.lifecycle_id,
                        fieldFingerprint = dupChecked.field_fingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.RECONCILIATION,
                        saveOperationId = opContext?.operationId,
                        decisionReason = CaptureDiagnostics.ReasonCode.SESSION_ID_MISMATCH,
                        detail = "capturedToken=$capturedToken activeToken=$activeSessionToken seq=$capturedSeq"
                    )
                )
            }
            val existingCached = fieldLifecycleCache[sessionKey]
            val allowCacheUpdate = isStillCurrentToken ||
                existingCached == null ||
                existingCached.lifecycleId == persistedLifecycleId ||
                (capturedSeq > 0L && capturedSeq > existingCached.monotonicSequence) ||
                (capturedSeq == 0L && existingCached.monotonicSequence == 0L && dupChecked.end_timestamp > existingCached.updatedAt)
            if (allowCacheUpdate) {
                recordFieldLifecycleCacheLocked(
                    key = sessionKey,
                    lifecycleId = persistedLifecycleId,
                    rowId = persistedRowId,
                    startTimestamp = persistedStartTs,
                    lastText = dupChecked.final_text,
                    status = dupChecked.status,
                    updatedAt = dupChecked.end_timestamp,
                    isPasswordEntry = dupChecked.is_password_entry,
                    vaultEntryId = dupChecked.vault_entry_id,
                    monotonicSequence = capturedSeq
                )
            }
        }
        return persistedRowId
    }

    private fun commitVersionRow(context: Context?, currentText: String, now: Long) {
        val (session, sessionToken, sessionKey, extraData) = synchronized(engineLock) {
            val isPassword = isCurrentSessionPassword
            val vaultId = if (isPassword) {
                currentVaultEntryId ?: java.util.UUID.randomUUID().toString().also { currentVaultEntryId = it }
            } else null

            val fullBufferText = if (isPassword) currentText else (workingBuffer?.toString() ?: currentText)

            val termText = lastTerminalNormalizedText
            val termId = lastTerminalRowId
            val isWithin30s = !isPassword && termText != null && termId != null && (now - lastTerminalTimestamp <= 30_000L)
            val normCurrent = normalizeForCompare(fullBufferText)

            val (recordKind, status, retryOfId) = if (isWithin30s && normCurrent == termText) {
                Triple(RECORD_KIND_VERSION, STATUS_RETRY_SUSPECTED, termId)
            } else {
                Triple(RECORD_KIND_VERSION, STATUS_DRAFT, null)
            }

            val storedFinalText = if (isPassword && currentText.isNotEmpty()) {
                HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
            } else {
                fullBufferText
            }

            val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(currentLifecycleId)
            val s = attachContextFieldsLocked(
                InputHistorySession(
                    id = currentSessionRowId,
                    app_package = currentPackage,
                    app_label = currentAppLabel,
                    start_timestamp = sessionStartTimestamp,
                    end_timestamp = now,
                    status = status,
                    final_text = storedFinalText,
                    initial_text = if (isPassword) "" else initialText,
                    user_id = currentUserId,
                    attribution_confidence = currentAttributionConfidence,
                    attribution_evidence = currentAttributionEvidence,
                    field_fingerprint = currentFieldFingerprint,
                    record_kind = recordKind,
                    checkpoint_updated_at = null,
                    lifecycle_id = resolvedLifecycle,
                    retry_of = retryOfId,
                    duplicate_group_id = null,
                    is_password_entry = isPassword,
                    vault_entry_id = vaultId
                ),
                isPassword = isPassword
            )
            val hadResync = !isPassword && needsDeletionResync
            val resyncList = if (hadResync) {
                ArrayList(pendingDeletions)
            } else null
            val prevLastVersionText = lastVersionText
            val prevLastVersionAt = lastVersionAt

            lastVersionAt = now
            lastVersionText = currentText
            if (isTestMode && hadResync) {
                needsDeletionResync = false
                persistedDeletionsCount = pendingDeletions.size
            }
            recordFieldLifecycleCacheLocked(
                key = sessionFieldKey,
                lifecycleId = resolvedLifecycle,
                rowId = currentSessionRowId,
                startTimestamp = sessionStartTimestamp,
                lastText = storedFinalText,
                status = status,
                updatedAt = now,
                isPasswordEntry = isPassword,
                vaultEntryId = vaultId
            )
            DataQuad(
                s,
                activeSessionToken,
                sessionFieldKey,
                VersionDispatchExtra(
                    rawSecret = if (isPassword) currentText else null,
                    resyncList = resyncList,
                    prevVersionText = prevLastVersionText,
                    prevVersionAt = prevLastVersionAt
                )
            )
        }

        val rawSecretToVault = extraData.rawSecret
        val resyncList = extraData.resyncList

        if (isTestMode) {
            if (context != null && session.is_password_entry && session.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
                PasswordCaptureService.storeCapturedPassword(context, session.vault_entry_id, rawSecretToVault)
            }
            val dupCheckedSession = checkAndAssignDuplicateGroup(null, session)
            val persisted = synchronized(engineLock) {
                upsertTestCommittedSessionLocked(dupCheckedSession).also {
                    if (activeSessionToken == sessionToken) {
                        currentSessionRowId = it.id
                    }
                    recordFieldLifecycleCacheLocked(
                        key = sessionKey,
                        lifecycleId = it.lifecycle_id,
                        rowId = it.id,
                        startTimestamp = it.start_timestamp,
                        lastText = it.final_text,
                        status = it.status,
                        updatedAt = it.end_timestamp,
                        isPasswordEntry = it.is_password_entry,
                        vaultEntryId = it.vault_entry_id
                    )
                }
            }
            onVersionCommittedForTest?.invoke(persisted)
        } else if (context != null) {
            val appContext = context.applicationContext
            val verOpSeq = operationSequenceCounter.incrementAndGet()
            val verOpCtx = SessionOperationContext(
                operationId = verOpSeq,
                capturedLifecycleId = session.lifecycle_id,
                capturedSessionToken = sessionToken,
                capturedRowId = session.id,
                monotonicSequence = verOpSeq
            )
            enqueueDbTask(
                opLabel = "commit_version",
                sessionId = session.lifecycle_id,
                fieldFingerprint = session.field_fingerprint,
                onSuccess = {
                    if (resyncList != null) {
                        synchronized(engineLock) {
                            if (activeSessionToken == sessionToken) {
                                needsDeletionResync = false
                                persistedDeletionsCount = maxOf(persistedDeletionsCount, resyncList.size)
                            }
                        }
                    }
                },
                onFailure = {
                    synchronized(engineLock) {
                        if (activeSessionToken == sessionToken) {
                            if (resyncList != null) {
                                needsDeletionResync = true
                            }
                            if (lastVersionText == extraData.rawSecret || lastVersionText == session.final_text) {
                                lastVersionText = extraData.prevVersionText
                                lastVersionAt = extraData.prevVersionAt
                            }
                        }
                    }
                }
            ) {
                if (session.is_password_entry && session.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
                    PasswordCaptureService.storeCapturedPassword(appContext, session.vault_entry_id, rawSecretToVault)
                }
                val db = InputHistoryDatabase.getInstance(appContext)
                persistCanonicalSessionToDb(db, session, emptyList(), sessionToken, sessionKey, resyncList, verOpCtx)
            }
        }
    }

    private data class VersionDispatchExtra(
        val rawSecret: String?,
        val resyncList: List<PendingDeletion>?,
        val prevVersionText: String,
        val prevVersionAt: Long
    )

    private data class DataQuad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private data class SnapshotDispatch(
        val session: InputHistorySession,
        val newDeletions: List<PendingDeletion>,
        val sessionInfo: Pair<Long, String>,
        val rawSecret: String?,
        val resyncAllDeletions: List<PendingDeletion>?
    )

    fun commitSnapshotRow(context: Context?) {
        val dispatch = synchronized(engineLock) {
            if (!isRecordingActive || charCounter == 0 || workingBuffer.isNullOrEmpty()) return
            val isPassword = isCurrentSessionPassword
            val fullText = if (isPassword) {
                getLiveShadowText()
            } else {
                workingBuffer?.toString() ?: ""
            }
            val vaultId = if (isPassword) {
                currentVaultEntryId ?: java.util.UUID.randomUUID().toString().also { currentVaultEntryId = it }
            } else null
            val storedFinalText = if (isPassword && fullText.isNotEmpty()) {
                HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
            } else {
                fullText
            }
            val now = System.currentTimeMillis()
            val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(currentLifecycleId)
            val session = attachContextFieldsLocked(
                InputHistorySession(
                    id = currentSessionRowId,
                    app_package = currentPackage,
                    app_label = currentAppLabel,
                    start_timestamp = sessionStartTimestamp,
                    end_timestamp = now,
                    status = STATUS_DRAFT,
                    final_text = storedFinalText,
                    initial_text = if (isPassword) "" else initialText,
                    user_id = currentUserId,
                    attribution_confidence = currentAttributionConfidence,
                    attribution_evidence = currentAttributionEvidence,
                    field_fingerprint = currentFieldFingerprint,
                    record_kind = RECORD_KIND_SNAPSHOT,
                    checkpoint_updated_at = null,
                    lifecycle_id = resolvedLifecycle,
                    retry_of = null,
                    duplicate_group_id = null,
                    is_password_entry = isPassword,
                    vault_entry_id = vaultId
                ),
                isPassword = isPassword
            )
            val resyncList = if (!isPassword && needsDeletionResync) {
                ArrayList(pendingDeletions)
            } else null
            val newDels = if (resyncList == null && !isPassword && pendingDeletions.size > persistedDeletionsCount) {
                ArrayList(pendingDeletions.subList(persistedDeletionsCount, pendingDeletions.size))
            } else {
                emptyList()
            }
            if (isTestMode) {
                if (resyncList != null) {
                    needsDeletionResync = false
                    persistedDeletionsCount = pendingDeletions.size
                } else if (newDels.isNotEmpty()) {
                    persistedDeletionsCount += newDels.size
                }
            }
            recordFieldLifecycleCacheLocked(
                key = sessionFieldKey,
                lifecycleId = resolvedLifecycle,
                rowId = currentSessionRowId,
                startTimestamp = sessionStartTimestamp,
                lastText = storedFinalText,
                status = STATUS_DRAFT,
                updatedAt = now,
                isPasswordEntry = isPassword,
                vaultEntryId = vaultId
            )
            SnapshotDispatch(session, newDels, Pair(activeSessionToken, sessionFieldKey), if (isPassword) fullText else null, resyncList)
        }

        val sessionSnapshot = dispatch.session
        val allDels = dispatch.newDeletions
        val sessionInfo = dispatch.sessionInfo
        val rawSecretToVault = dispatch.rawSecret
        val resyncList = dispatch.resyncAllDeletions

        if (isTestMode) {
            if (context != null && sessionSnapshot.is_password_entry && sessionSnapshot.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
                PasswordCaptureService.storeCapturedPassword(context, sessionSnapshot.vault_entry_id, rawSecretToVault)
            }
            val dupChecked = checkAndAssignDuplicateGroup(null, sessionSnapshot)
            val persisted = synchronized(engineLock) {
                upsertTestCommittedSessionLocked(dupChecked).also {
                    if (activeSessionToken == sessionInfo.first) {
                        currentSessionRowId = it.id
                    }
                    recordFieldLifecycleCacheLocked(
                        key = sessionInfo.second,
                        lifecycleId = it.lifecycle_id,
                        rowId = it.id,
                        startTimestamp = it.start_timestamp,
                        lastText = it.final_text,
                        status = it.status,
                        updatedAt = it.end_timestamp,
                        isPasswordEntry = it.is_password_entry,
                        vaultEntryId = it.vault_entry_id
                    )
                }
            }
            onSnapshotCommittedForTest?.invoke(persisted)
        } else if (context != null) {
            val appContext = context.applicationContext
            val snapOpSeq = operationSequenceCounter.incrementAndGet()
            val snapOpCtx = SessionOperationContext(
                operationId = snapOpSeq,
                capturedLifecycleId = sessionSnapshot.lifecycle_id,
                capturedSessionToken = sessionInfo.first,
                capturedRowId = sessionSnapshot.id,
                monotonicSequence = snapOpSeq
            )
            enqueueDbTask(
                opLabel = "commit_snapshot",
                sessionId = sessionSnapshot.lifecycle_id,
                fieldFingerprint = sessionSnapshot.field_fingerprint,
                onSuccess = {
                    synchronized(engineLock) {
                        if (activeSessionToken == sessionInfo.first) {
                            if (resyncList != null) {
                                needsDeletionResync = false
                                persistedDeletionsCount = maxOf(persistedDeletionsCount, resyncList.size)
                            } else if (allDels.isNotEmpty()) {
                                persistedDeletionsCount = (persistedDeletionsCount + allDels.size).coerceAtMost(pendingDeletions.size)
                            }
                        }
                    }
                },
                onFailure = {
                    synchronized(engineLock) {
                        if (activeSessionToken == sessionInfo.first && (resyncList != null || allDels.isNotEmpty())) {
                            needsDeletionResync = true
                        }
                    }
                }
            ) {
                if (sessionSnapshot.is_password_entry && sessionSnapshot.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
                    PasswordCaptureService.storeCapturedPassword(appContext, sessionSnapshot.vault_entry_id, rawSecretToVault)
                }
                val db = InputHistoryDatabase.getInstance(appContext)
                persistCanonicalSessionToDb(db, sessionSnapshot, allDels, sessionInfo.first, sessionInfo.second, resyncList, snapOpCtx)
            }
        }
    }

    fun onUserDismissedKeyboard(context: Context?) {
        synchronized(engineLock) {
            pendingSnapshotJob?.cancel()
            pendingSnapshotJob = null
            commitSnapshotRow(context)
        }
    }

    fun onServiceDestroy(context: Context?) {
        synchronized(engineLock) {
            if (!isRecordingActive) return
            if (pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }
            flushPendingVersion(context)
            if (charCounter > 0) {
                isSessionPaused = true
                commitSnapshotRow(context)
            }
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "service_destroy_flush",
                    sessionId = currentLifecycleId,
                    fieldFingerprint = currentFieldFingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                    previousLifecycleState = "ACTIVE",
                    newLifecycleState = if (charCounter > 0) "PAUSED_FLUSHED" else "IDLE",
                    finalizationReason = "service_on_destroy",
                    pendingChangesRemained = charCounter > 0
                )
            )
        }
    }

    const val SAME_APP_DUPLICATE_WINDOW_MS = 5 * 60 * 1000L
    const val RAPID_ANYWHERE_DUPLICATE_WINDOW_MS = 5_000L

    private fun isWithinRapidAnywhereWindow(candidate: InputHistorySession, target: InputHistorySession): Boolean {
        val targetStart = target.start_timestamp
        val targetEnd = target.end_timestamp
        val candStart = candidate.start_timestamp
        val candEnd = candidate.end_timestamp
        return kotlin.math.abs(targetStart - candStart) <= RAPID_ANYWHERE_DUPLICATE_WINDOW_MS ||
            kotlin.math.abs(targetStart - candEnd) <= RAPID_ANYWHERE_DUPLICATE_WINDOW_MS ||
            kotlin.math.abs(targetEnd - candStart) <= RAPID_ANYWHERE_DUPLICATE_WINDOW_MS ||
            kotlin.math.abs(targetEnd - candEnd) <= RAPID_ANYWHERE_DUPLICATE_WINDOW_MS
    }

    fun checkAndAssignDuplicateGroup(
        db: InputHistoryDatabase?,
        session: InputHistorySession
    ): InputHistorySession {
        if (session.is_password_entry) {
            return session
        }
        if (session.record_kind !in setOf(RECORD_KIND_VERSION, RECORD_KIND_SNAPSHOT, RECORD_KIND_TERMINAL)) {
            return session
        }
        val normNew = normalizeForCompare(session.final_text)
        if (normNew.isEmpty()) return session

        val minTimestamp = session.start_timestamp - SAME_APP_DUPLICATE_WINDOW_MS
        val rapidMinTimestamp = minOf(session.start_timestamp, session.end_timestamp) - RAPID_ANYWHERE_DUPLICATE_WINDOW_MS
        val rapidMaxTimestamp = maxOf(session.start_timestamp, session.end_timestamp) + RAPID_ANYWHERE_DUPLICATE_WINDOW_MS
        val matches = ArrayList<InputHistorySession>()
        val seenIds = HashSet<Long>()

        fun addMatchIfUnique(candidate: InputHistorySession) {
            if (candidate.id != 0L) {
                if (seenIds.add(candidate.id)) {
                    matches.add(candidate)
                }
            } else if (matches.none { it === candidate }) {
                matches.add(candidate)
            }
        }

        if (db != null) {
            val candidates = db.inputHistoryDao().findPotentialDuplicates(
                appPackage = session.app_package,
                userId = session.user_id,
                lifecycleId = session.lifecycle_id,
                minTimestamp = minTimestamp
            )
            for (c in candidates) {
                if (!c.is_password_entry && normalizeForCompare(c.final_text) == normNew) {
                    addMatchIfUnique(c)
                }
            }

            val rapidCandidates = db.inputHistoryDao().findRapidDuplicatesAnywhere(
                lifecycleId = session.lifecycle_id,
                minTimestamp = rapidMinTimestamp,
                maxTimestamp = rapidMaxTimestamp
            )
            for (c in rapidCandidates) {
                if (!c.is_password_entry &&
                    normalizeForCompare(c.final_text) == normNew &&
                    isWithinRapidAnywhereWindow(c, session)
                ) {
                    addMatchIfUnique(c)
                }
            }
        } else if (isTestMode) {
            for (c in testCommittedSessions) {
                if (c.is_password_entry || c.lifecycle_id == session.lifecycle_id) continue
                if (c.record_kind !in setOf(RECORD_KIND_VERSION, RECORD_KIND_SNAPSHOT, RECORD_KIND_TERMINAL)) continue
                if (normalizeForCompare(c.final_text) != normNew) continue

                val isSameAppMatch = c.app_package == session.app_package &&
                    c.user_id == session.user_id &&
                    c.start_timestamp >= minTimestamp
                val isRapidAnywhereMatch = isWithinRapidAnywhereWindow(c, session)

                if (isSameAppMatch || isRapidAnywhereMatch) {
                    addMatchIfUnique(c)
                }
            }
        }

        if (matches.isNotEmpty()) {
            val existingGroupId = matches.firstOrNull { !it.duplicate_group_id.isNullOrEmpty() }?.duplicate_group_id
            val groupId = existingGroupId ?: java.util.UUID.randomUUID().toString()

            if (db != null) {
                val ids = matches.map { it.id }.filter { it != 0L }
                if (ids.isNotEmpty()) {
                    db.inputHistoryDao().updateDuplicateGroupId(ids, groupId)
                }
            }
            if (isTestMode) {
                for (i in 0 until testCommittedSessions.size) {
                    val old = testCommittedSessions[i]
                    if (matches.any { it.id == old.id && it.id != 0L } || matches.contains(old)) {
                        testCommittedSessions[i] = old.copy(duplicate_group_id = groupId)
                    }
                }
            }
            return session.copy(duplicate_group_id = groupId)
        }

        return session
    }

    /**
     * Handles keyboard dismissal / finish input.
     * Step 0.b: Saves draft row to database when pausing so text is never lost on process death.
     */
    fun onFinishInput(context: Context? = null, userDismissed: Boolean = false, expectedPackage: String? = null) {
        synchronized(engineLock) {
            if (!isRecordingActive) return

            val expPkg = expectedPackage?.trim().orEmpty()
            if (expPkg.isNotEmpty() && currentPackage.isNotEmpty() && currentPackage != "unknown" && expPkg != currentPackage) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "ignored_stale_finish_input",
                        sessionId = currentLifecycleId,
                        timestamp = System.currentTimeMillis(),
                        failureCategory = CaptureDiagnostics.FailureCategory.APP_TRANSITION,
                        captureConfidence = currentCaptureConfidence,
                        detail = "expected=$expPkg active=$currentPackage"
                    )
                )
                return
            }

            if (pendingSuppressedImeEdits.isNotEmpty()) {
                promoteSuppressedImeEditsLocked(context)
            }

            if (!isCurrentSessionPassword) {
                IhDebug.log(
                    event = "onFinishInput",
                    sessionId = sessionStartTimestamp,
                    charCounter = charCounter,
                    bufferLen = workingBuffer?.length ?: 0,
                    liveIndicesSize = liveCharIndices.size,
                    deletionsSize = pendingDeletions.size,
                    pkg = currentPackage,
                    extra = "hasContext=${context != null} charCounter=$charCounter testMode=$isTestMode userDismissed=$userDismissed"
                )
            }

            val buf = workingBuffer
            if (context != null && buf != null && buf.isNotEmpty()) {
                flushPendingVersion(context)
                if (charCounter > 0 && (!isTestMode || testPauseSessionsOnFinish || userDismissed)) {
                    // Mark session paused and persist canonically without redundant double-write
                    isSessionPaused = true

                    if (userDismissed) {
                        commitSnapshotRow(context)
                        CaptureDiagnostics.record(
                            CaptureDiagnostics.CaptureDiagnosticEvent(
                                source = CaptureDiagnostics.CaptureSource.IME,
                                eventType = "finish_input_paused_snapshot",
                                sessionId = currentLifecycleId,
                                fieldFingerprint = currentFieldFingerprint,
                                eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                                previousLifecycleState = "ACTIVE",
                                newLifecycleState = "PAUSED",
                                finalizationReason = "user_dismissed",
                                pendingChangesRemained = !isTestMode
                            )
                        )
                    } else if (snapshotGracePeriodMs <= 0L) {
                        saveCheckpoint(context, STATUS_DRAFT)
                        CaptureDiagnostics.record(
                            CaptureDiagnostics.CaptureDiagnosticEvent(
                                source = CaptureDiagnostics.CaptureSource.IME,
                                eventType = "finish_input_paused_checkpoint",
                                sessionId = currentLifecycleId,
                                fieldFingerprint = currentFieldFingerprint,
                                eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                                previousLifecycleState = "ACTIVE",
                                newLifecycleState = "PAUSED",
                                finalizationReason = "immediate_checkpoint",
                                pendingChangesRemained = !isTestMode
                            )
                        )
                    } else {
                        saveCheckpoint(context, STATUS_DRAFT)
                        val token = activeSessionToken
                        pendingSnapshotJob?.cancel()
                        pendingSnapshotJob = scope.launch(ioDispatcher) {
                            delay(snapshotGracePeriodMs)
                            withContext(mainDispatcher) {
                                synchronized(engineLock) {
                                    if (isRecordingActive && activeSessionToken == token && charCounter > 0) {
                                        commitSnapshotRow(context)
                                    }
                                }
                            }
                        }
                    }
                    return
                } else {
                    val status = if (lastActionWasSubmit) {
                        STATUS_SENT
                    } else {
                        STATUS_LEFT_FIELD
                    }
                    closeSession(context, status, finalizationReason = if (userDismissed) "finish_input_dismissed" else "finish_input")
                }
            } else if (!userDismissed && isAccessibilitySessionActive && (System.currentTimeMillis() - lastAccessibilityStartAtMs) < 600L) {
                // Transient IME onFinishInput during rapid Activity/Fragment switch while Accessibility holds focus
                return
            }

            resetSessionState()
            isRecordingActive = false
            workingBuffer = null
        }
    }

    /**
     * Sub-phase 3.5 / Phase 5: Saves a lightweight checkpoint draft row to Room with record_kind='CHECKPOINT',
     * maintaining exactly ONE canonical row per lifecycle.
     */
    fun saveCheckpoint(context: Context, status: String = STATUS_DRAFT) {
        val dispatch = synchronized(engineLock) {
            if (!isRecordingActive || charCounter == 0 || workingBuffer.isNullOrEmpty()) return
            val isPassword = isCurrentSessionPassword
            val fullText = if (isPassword) {
                getLiveShadowText()
            } else {
                workingBuffer?.toString() ?: ""
            }
            val vaultId = if (isPassword) {
                currentVaultEntryId ?: java.util.UUID.randomUUID().toString().also { currentVaultEntryId = it }
            } else null
            val storedFinalText = if (isPassword && fullText.isNotEmpty()) {
                HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
            } else {
                fullText
            }
            val now = System.currentTimeMillis()
            val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(currentLifecycleId)
            val rowHintId = if (currentCheckpointRowId != 0L) currentCheckpointRowId else currentSessionRowId
            val session = attachContextFieldsLocked(
                InputHistorySession(
                    id = rowHintId,
                    app_package = currentPackage,
                    app_label = currentAppLabel,
                    start_timestamp = sessionStartTimestamp,
                    end_timestamp = now,
                    status = status,
                    final_text = storedFinalText,
                    initial_text = if (isPassword) "" else initialText,
                    user_id = currentUserId,
                    attribution_confidence = currentAttributionConfidence,
                    attribution_evidence = currentAttributionEvidence,
                    field_fingerprint = currentFieldFingerprint,
                    record_kind = RECORD_KIND_CHECKPOINT,
                    checkpoint_updated_at = now,
                    lifecycle_id = resolvedLifecycle,
                    retry_of = null,
                    duplicate_group_id = null,
                    is_password_entry = isPassword,
                    vault_entry_id = vaultId
                ),
                isPassword = isPassword
            )

            val resyncList = if (!isTestMode && !isPassword && needsDeletionResync) {
                ArrayList(pendingDeletions)
            } else null

            val dels = if (resyncList == null && !isPassword && pendingDeletions.size > persistedDeletionsCount) {
                ArrayList(pendingDeletions.subList(persistedDeletionsCount, pendingDeletions.size))
            } else {
                emptyList()
            }

            val prevCheckpointTs = lastCheckpointTimestamp
            val prevCheckpointCount = lastCheckpointKeystrokeCount
            lastCheckpointTimestamp = now
            lastCheckpointKeystrokeCount = charCounter
            recordFieldLifecycleCacheLocked(
                key = sessionFieldKey,
                lifecycleId = resolvedLifecycle,
                rowId = rowHintId,
                startTimestamp = sessionStartTimestamp,
                lastText = storedFinalText,
                status = status,
                updatedAt = now,
                isPasswordEntry = isPassword,
                vaultEntryId = vaultId
            )
            CheckpointDispatch(session, dels, Pair(activeSessionToken, sessionFieldKey), if (isPassword) fullText else null, resyncList, prevCheckpointTs, prevCheckpointCount)
        }

        val sessionSnapshot = dispatch.session
        val newDeletions = dispatch.newDeletions
        val sessionInfo = dispatch.sessionInfo
        val rawSecretToVault = dispatch.rawSecret
        val resyncList = dispatch.resyncAllDeletions

        if (isTestMode && sessionSnapshot.is_password_entry && sessionSnapshot.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
            PasswordCaptureService.storeCapturedPassword(context, sessionSnapshot.vault_entry_id, rawSecretToVault)
        }

        onCheckpointSavedForTest?.invoke(sessionSnapshot, newDeletions)

        if (!isTestMode) {
            val appContext = context.applicationContext
            val ckptOpSeq = operationSequenceCounter.incrementAndGet()
            val ckptOpCtx = SessionOperationContext(
                operationId = ckptOpSeq,
                capturedLifecycleId = sessionSnapshot.lifecycle_id,
                capturedSessionToken = sessionInfo.first,
                capturedRowId = sessionSnapshot.id,
                monotonicSequence = ckptOpSeq
            )
            val ckptOpId = enqueueDbTask(
                opLabel = "save_checkpoint",
                sessionId = sessionSnapshot.lifecycle_id,
                fieldFingerprint = sessionSnapshot.field_fingerprint,
                onSuccess = {
                    synchronized(engineLock) {
                        if (activeSessionToken == sessionInfo.first) {
                            if (resyncList != null) {
                                needsDeletionResync = false
                                persistedDeletionsCount = maxOf(persistedDeletionsCount, resyncList.size)
                            } else if (newDeletions.isNotEmpty()) {
                                persistedDeletionsCount = (persistedDeletionsCount + newDeletions.size).coerceAtMost(pendingDeletions.size)
                            }
                        }
                    }
                },
                onFailure = {
                    synchronized(engineLock) {
                        if (activeSessionToken == sessionInfo.first) {
                            if (resyncList != null || newDeletions.isNotEmpty()) {
                                needsDeletionResync = true
                            }
                            lastCheckpointTimestamp = dispatch.prevCheckpointTs
                            lastCheckpointKeystrokeCount = dispatch.prevCheckpointCount
                        }
                    }
                }
            ) {
                if (sessionSnapshot.is_password_entry && sessionSnapshot.vault_entry_id != null && !rawSecretToVault.isNullOrEmpty()) {
                    PasswordCaptureService.storeCapturedPassword(appContext, sessionSnapshot.vault_entry_id, rawSecretToVault)
                }
                val db = InputHistoryDatabase.getInstance(appContext)
                persistCanonicalSessionToDb(db, sessionSnapshot, newDeletions, sessionInfo.first, sessionInfo.second, resyncList, ckptOpCtx)
            }
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                    eventType = "checkpoint_pending",
                    sessionId = sessionSnapshot.lifecycle_id,
                    fieldFingerprint = sessionSnapshot.field_fingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.PERSISTENCE,
                    saveOperationId = ckptOpId,
                    persistenceResult = CaptureDiagnostics.PersistenceResult.PENDING,
                    pendingChangesRemained = true,
                    decisionReason = CaptureDiagnostics.ReasonCode.CHECKPOINT_PENDING,
                    detail = "seq=$ckptOpSeq"
                )
            )
        }
    }

    private data class CheckpointDispatch(
        val session: InputHistorySession,
        val newDeletions: List<PendingDeletion>,
        val sessionInfo: Pair<Long, String>,
        val rawSecret: String?,
        val resyncAllDeletions: List<PendingDeletion>?,
        val prevCheckpointTs: Long,
        val prevCheckpointCount: Int
    )

    private data class CloseSessionData(
        val session: InputHistorySession,
        val remainingDeletions: List<PendingDeletion>,
        val allDeletions: List<PendingDeletion>,
        val hasMerge: Boolean,
        val targetMergeId: Long,
        val effectiveFullText: String,
        val sessionKey: String,
        val sessionToken: Long,
        val closeSequence: Long,
        val rawSecretToVault: String? = null,
        val resyncAllDeletions: List<PendingDeletion>? = null
    )

    private fun recordLastClosedSessionLocked(
        closeSequence: Long,
        sessionKey: String,
        rowId: Long,
        endTimestamp: Long,
        effectiveFullText: String,
        resolvedLifecycle: String,
        isPasswordEntry: Boolean,
        status: String
    ) {
        if (closeSequence >= lastClosedSessionSequence) {
            lastClosedSessionSequence = closeSequence
            lastClosedSessionKey = sessionKey
            lastClosedSessionRowId = rowId
            lastClosedSessionTimestamp = endTimestamp
            lastClosedSessionFinalText = effectiveFullText
            lastClosedSessionLifecycleId = resolvedLifecycle
        }
        val isRetryEligible = !isPasswordEntry && status in setOf(
            STATUS_CLEARED_UNKNOWN,
            STATUS_SEND_FAILED_SUSPECTED,
            STATUS_DISCARDED,
            STATUS_SUBMITTED_QUERY
        )
        if (isRetryEligible && closeSequence >= lastTerminalRowSequence) {
            lastTerminalRowSequence = closeSequence
            lastTerminalRowId = rowId
        }
    }

    internal fun recordLastClosedSessionForTest(
        closeSequence: Long,
        sessionKey: String,
        rowId: Long,
        endTimestamp: Long,
        effectiveFullText: String,
        lifecycleId: String,
        isPasswordEntry: Boolean = false,
        status: String = STATUS_SENT
    ) {
        synchronized(engineLock) {
            recordLastClosedSessionLocked(
                closeSequence = closeSequence,
                sessionKey = sessionKey,
                rowId = rowId,
                endTimestamp = endTimestamp,
                effectiveFullText = effectiveFullText,
                resolvedLifecycle = lifecycleId,
                isPasswordEntry = isPasswordEntry,
                status = status
            )
        }
    }

    internal fun nextCloseSequenceForTest(): Long = closeSequenceCounter.incrementAndGet()

    private fun closeSession(context: Context, status: String, finalizationReason: String = "unspecified") {
        pendingVersionDebounceJob?.cancel()
        pendingSnapshotJob?.cancel()

        val closeData = synchronized(engineLock) {
            cancelPendingEmpty()
            val endTimestamp = System.currentTimeMillis()
            val isPassword = isCurrentSessionPassword
            val fullText = if (isPassword) {
                getLiveShadowText()
            } else {
                workingBuffer?.toString() ?: ""
            }
            val vaultId = if (isPassword && fullText.isNotEmpty()) {
                currentVaultEntryId ?: java.util.UUID.randomUUID().toString().also { currentVaultEntryId = it }
            } else if (isPassword) {
                currentVaultEntryId
            } else null
            val storedFinalText = if (isPassword && fullText.isNotEmpty()) {
                HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER
            } else {
                fullText
            }
            val currentKey = sessionFieldKey
            val closingToken = activeSessionToken
            val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(currentLifecycleId)

            val termText = lastTerminalNormalizedText
            val termId = lastTerminalRowId
            val retryOfId = if (!isPassword && termText != null && termId != null && (endTimestamp - lastTerminalTimestamp <= 30_000L)) {
                if (normalizeForCompare(fullText) == termText) termId else null
            } else null

            val finalStatus = if (retryOfId != null) STATUS_RETRY_SUSPECTED else status

            val session = attachContextFieldsLocked(
                InputHistorySession(
                    id = currentSessionRowId,
                    app_package = currentPackage,
                    app_label = currentAppLabel,
                    start_timestamp = sessionStartTimestamp,
                    end_timestamp = endTimestamp,
                    status = finalStatus,
                    final_text = storedFinalText,
                    initial_text = if (isPassword) "" else initialText,
                    user_id = currentUserId,
                    attribution_confidence = currentAttributionConfidence,
                    attribution_evidence = currentAttributionEvidence,
                    field_fingerprint = currentFieldFingerprint,
                    record_kind = RECORD_KIND_TERMINAL,
                    checkpoint_updated_at = null,
                    lifecycle_id = resolvedLifecycle,
                    retry_of = retryOfId,
                    duplicate_group_id = null,
                    is_password_entry = isPassword,
                    vault_entry_id = vaultId
                ),
                isPassword = isPassword
            )

            val closeSequence = closeSequenceCounter.incrementAndGet()
            val retryEligibleTerminalStatuses = setOf(
                STATUS_CLEARED_UNKNOWN,
                STATUS_SEND_FAILED_SUSPECTED,
                STATUS_DISCARDED,
                STATUS_SUBMITTED_QUERY
            )
            if (!isPassword && finalStatus in retryEligibleTerminalStatuses) {
                lastTerminalNormalizedText = normalizeForCompare(fullText)
                lastTerminalTimestamp = endTimestamp
                lastTerminalRowId = if (currentSessionRowId != 0L) currentSessionRowId else sessionStartTimestamp
                lastTerminalRowSequence = closeSequence
            } else {
                lastTerminalNormalizedText = null
                lastTerminalRowId = null
                lastTerminalTimestamp = 0L
                lastTerminalRowSequence = closeSequence
            }

            recordFieldLifecycleCacheLocked(
                key = currentKey,
                lifecycleId = resolvedLifecycle,
                rowId = currentSessionRowId,
                startTimestamp = sessionStartTimestamp,
                lastText = storedFinalText,
                status = finalStatus,
                updatedAt = endTimestamp,
                isPasswordEntry = isPassword,
                vaultEntryId = vaultId
            )

            val allDeletions = if (isPassword) emptyList() else ArrayList(pendingDeletions)
            val resyncList = if (!isPassword && needsDeletionResync) allDeletions else null
            val remainingDeletions = if (resyncList == null && !isPassword && pendingDeletions.size > persistedDeletionsCount) {
                ArrayList(pendingDeletions.subList(persistedDeletionsCount, pendingDeletions.size))
            } else {
                emptyList()
            }

            // Reset session state for subsequent input in the same field.
            // Always bump activeSessionToken so pending async DB callbacks for the closed session cannot mutate the next lifecycle.
            activeSessionToken++
            // Always rotate lifecycle_id when a field clears in place (e.g., in-app Send button
            // on chat apps without an IME Send action) so consecutive messages each get their own
            // Room row instead of overwriting the previous message. Keep retry-window lifecycle
            // chaining only when explicitly closing via non-in-place paths.
            val isInPlaceFieldClear = finalizationReason == "field_cleared_without_submit_evidence" ||
                finalizationReason == "pending_empty_check"
            if (isInPlaceFieldClear ||
                (finalStatus != STATUS_CLEARED_UNKNOWN && finalStatus != STATUS_SEND_FAILED_SUSPECTED)
            ) {
                currentLifecycleId = java.util.UUID.randomUUID().toString()
            }
            charCounter = 0
            workingBuffer?.clear()
            liveCharIndices.clear()
            pendingDeletions.clear()
            currentSessionRowId = 0L
            currentCheckpointRowId = 0L
            persistedDeletionsCount = 0
            needsDeletionResync = false
            isSequentialDeletion = false
            sawSelectionDelete = false
            hadFullSelectionBeforeClear = false
            liveState = LiveState.ACTIVE
            lastActionWasSubmit = false
            lastActionTimestamp = 0L
            lastKeystrokeTimestamp = 0L
            lastCheckpointKeystrokeCount = 0
            lastCheckpointTimestamp = 0L
            lastVersionAt = 0L
            lastVersionText = ""
            cursorPosition = 0
            surroundingTextWindowOffset = 0
            isSurroundingTextTruncated = false
            sessionStartTimestamp = System.currentTimeMillis()
            mergedFromSessionId = 0L
            mergedPrefixText = ""
            isCurrentSessionPassword = false
            currentVaultEntryId = null
            currentRecipientContext = RecipientContext.UNKNOWN
            currentWindowId = -1

            CloseSessionData(
                session = session,
                remainingDeletions = remainingDeletions,
                allDeletions = allDeletions,
                hasMerge = false,
                targetMergeId = 0L,
                effectiveFullText = storedFinalText,
                sessionKey = currentKey,
                sessionToken = closingToken,
                closeSequence = closeSequence,
                rawSecretToVault = if (isPassword) fullText else null,
                resyncAllDeletions = resyncList
            )
        }

        if (isTestMode) {
            if (closeData.session.is_password_entry && closeData.session.vault_entry_id != null && !closeData.rawSecretToVault.isNullOrEmpty()) {
                PasswordCaptureService.storeCapturedPassword(context, closeData.session.vault_entry_id, closeData.rawSecretToVault)
            }
            val dupCheckedSession = checkAndAssignDuplicateGroup(null, closeData.session)
            val persistedSession = synchronized(engineLock) {
                upsertTestCommittedSessionLocked(dupCheckedSession).also { added ->
                    recordLastClosedSessionLocked(
                        closeSequence = closeData.closeSequence,
                        sessionKey = closeData.sessionKey,
                        rowId = added.id,
                        endTimestamp = closeData.session.end_timestamp,
                        effectiveFullText = closeData.effectiveFullText,
                        resolvedLifecycle = added.lifecycle_id,
                        isPasswordEntry = added.is_password_entry,
                        status = closeData.session.status
                    )
                    recordFieldLifecycleCacheLocked(
                        key = closeData.sessionKey,
                        lifecycleId = added.lifecycle_id,
                        rowId = added.id,
                        startTimestamp = added.start_timestamp,
                        lastText = added.final_text,
                        status = added.status,
                        updatedAt = added.end_timestamp,
                        isPasswordEntry = added.is_password_entry,
                        vaultEntryId = added.vault_entry_id
                    )
                }
            }
            onSessionClosedForTest?.invoke(persistedSession, closeData.allDeletions)
        }

        if (!closeData.session.is_password_entry) {
            IhDebug.log(
                event = "closeSession",
                sessionId = closeData.session.start_timestamp,
                charCounter = 0,
                bufferLen = closeData.session.final_text.length,
                liveIndicesSize = 0,
                deletionsSize = closeData.allDeletions.size,
                pkg = closeData.session.app_package,
                extra = "status=${closeData.session.status} rowId=${closeData.session.id} lifecycle=${closeData.session.lifecycle_id}"
            )
        }

        if (!isTestMode) {
            val appContext = context.applicationContext
            val closeOpSeq = operationSequenceCounter.incrementAndGet()
            val closeOpCtx = SessionOperationContext(
                operationId = closeOpSeq,
                capturedLifecycleId = closeData.session.lifecycle_id,
                capturedSessionToken = closeData.sessionToken,
                capturedRowId = closeData.session.id,
                monotonicSequence = closeOpSeq
            )
            val opId = enqueueDbTask(
                opLabel = "close_session",
                sessionId = closeData.session.lifecycle_id,
                fieldFingerprint = closeData.session.field_fingerprint
            ) {
                if (closeData.session.is_password_entry && closeData.session.vault_entry_id != null && !closeData.rawSecretToVault.isNullOrEmpty()) {
                    PasswordCaptureService.storeCapturedPassword(appContext, closeData.session.vault_entry_id, closeData.rawSecretToVault)
                }
                val db = InputHistoryDatabase.getInstance(appContext)
                val finalRowId = persistCanonicalSessionToDb(
                    db = db,
                    rawSession = closeData.session,
                    newDeletions = closeData.remainingDeletions,
                    sessionToken = closeData.sessionToken,
                    sessionKey = closeData.sessionKey,
                    resyncAllDeletions = closeData.resyncAllDeletions,
                    opContext = closeOpCtx
                )
                synchronized(engineLock) {
                    val resolvedLifecycle = resolveCanonicalLifecycleIdLocked(closeData.session.lifecycle_id)
                    recordLastClosedSessionLocked(
                        closeSequence = closeData.closeSequence,
                        sessionKey = closeData.sessionKey,
                        rowId = finalRowId,
                        endTimestamp = closeData.session.end_timestamp,
                        effectiveFullText = closeData.effectiveFullText,
                        resolvedLifecycle = resolvedLifecycle,
                        isPasswordEntry = closeData.session.is_password_entry,
                        status = closeData.session.status
                    )
                }
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.PERSISTENCE,
                        eventType = "old_session_save_completed",
                        sessionId = closeData.session.lifecycle_id,
                        timestamp = System.currentTimeMillis(),
                        fieldFingerprint = closeData.session.field_fingerprint,
                        eventCategory = CaptureDiagnostics.EventCategory.PERSISTENCE,
                        saveOperationId = closeOpSeq,
                        persistenceResult = CaptureDiagnostics.PersistenceResult.SUCCEEDED,
                        finalizationReason = finalizationReason,
                        pendingChangesRemained = false,
                        decisionReason = CaptureDiagnostics.ReasonCode.OLD_SESSION_SAVE_COMPLETED,
                        detail = "status=${closeData.session.status} rowId=$finalRowId seq=$closeOpSeq"
                    )
                )
            }
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "session_closed",
                    sessionId = closeData.session.lifecycle_id,
                    timestamp = closeData.session.end_timestamp,
                    fieldFingerprint = closeData.session.field_fingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                    previousLifecycleState = "ACTIVE",
                    newLifecycleState = closeData.session.status,
                    saveOperationId = opId,
                    persistenceResult = CaptureDiagnostics.PersistenceResult.PENDING,
                    finalizationReason = finalizationReason,
                    pendingChangesRemained = true,
                    decisionReason = CaptureDiagnostics.ReasonCode.OLD_SESSION_SAVE_QUEUED,
                    detail = "status=${closeData.session.status} seq=$closeOpSeq"
                )
            )
        } else {
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "session_closed",
                    sessionId = closeData.session.lifecycle_id,
                    timestamp = closeData.session.end_timestamp,
                    fieldFingerprint = closeData.session.field_fingerprint,
                    eventCategory = CaptureDiagnostics.EventCategory.LIFECYCLE,
                    previousLifecycleState = "ACTIVE",
                    newLifecycleState = closeData.session.status,
                    persistenceResult = CaptureDiagnostics.PersistenceResult.SUCCEEDED,
                    finalizationReason = finalizationReason,
                    pendingChangesRemained = false,
                    decisionReason = CaptureDiagnostics.ReasonCode.SESSION_FINALIZED,
                    detail = "status=${closeData.session.status}"
                )
            )
        }
    }

    fun stopRecording() {
        resetSessionState()
        isRecordingActive = false
        workingBuffer = null
    }

    private fun resetSessionState() {
        synchronized(engineLock) {
            activeSessionToken++
            cancelPendingEmpty()
            pendingSnapshotJob?.cancel()
            pendingSnapshotJob = null
            pendingVersionDebounceJob?.cancel()
            pendingVersionDebounceJob = null
            charCounter = 0
            workingBuffer?.clear()
            liveCharIndices.clear()
            pendingDeletions.clear()
            currentSessionRowId = 0L
            currentCheckpointRowId = 0L
            persistedDeletionsCount = 0
            needsDeletionResync = false
            isSequentialDeletion = false
            sawSelectionDelete = false
            hadFullSelectionBeforeClear = false
            isAccessibilitySessionActive = false
            liveState = LiveState.ACTIVE
            lastActionWasSubmit = false
            lastActionTimestamp = 0L
            lastKeystrokeTimestamp = 0L
            lastCheckpointKeystrokeCount = 0
            lastCheckpointTimestamp = 0L
            lastVersionAt = 0L
            lastVersionText = ""
            lastTerminalNormalizedText = null
            lastTerminalRowId = null
            lastTerminalTimestamp = 0L
            initialText = ""
            composingText = ""
            cursorPosition = 0
            surroundingTextWindowOffset = 0
            isSurroundingTextTruncated = false
            isSessionPaused = false
            sessionFieldKey = ""
            currentUserId = null
            currentAttributionConfidence = 1.0f
            currentAttributionEvidence = null
            currentFieldFingerprint = "legacy"
            currentLifecycleId = "legacy"
            mergedFromSessionId = 0L
            mergedPrefixText = ""
            isCurrentSessionPassword = false
            currentVaultEntryId = null
            currentFieldContext = null
            currentRecipientContext = RecipientContext.UNKNOWN
            currentImeMetadata = null
            currentWindowId = -1
            activeImeFieldKey = null
            activeImeInputPackage = null
            pendingSuppressedImeEdits.clear()
            pendingImeWatchdogJob?.cancel()
            pendingImeWatchdogJob = null
            accessibilityTextConfirmedInSession = false
        }
    }

    private fun attachContextFieldsLocked(session: InputHistorySession, isPassword: Boolean): InputHistorySession {
        if (isPassword) {
            return session.copy(
                field_type = CaptureDiagnostics.FieldClassification.UNKNOWN.name,
                field_label = null,
                field_hint = null,
                field_resource_id = null,
                field_confidence = 0f,
                field_identity_status = CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE.name,
                field_detection_source = CaptureDiagnostics.ContextDetectionSource.UNKNOWN.name,
                recipient_type = RecipientType.UNKNOWN.name,
                recipient_display_name = null,
                recipient_username = null,
                recipient_email = null,
                recipient_confidence = RecipientConfidence.UNKNOWN.name,
                recipient_source = RecipientSource.NONE.name,
                context_last_verified_at = null
            )
        }
        val fc = currentFieldContext
        val rc = currentRecipientContext
        val verifiedTs = maxOf(
            fc?.lastConfirmedTimestamp ?: 0L,
            rc.lastVerifiedAt
        ).takeIf { it > 0L }

        return session.copy(
            field_type = (fc?.fieldType ?: CaptureDiagnostics.FieldClassification.UNKNOWN).name,
            field_label = fc?.fieldLabel,
            field_hint = fc?.fieldHint,
            field_resource_id = fc?.viewIdName,
            field_confidence = fc?.contextConfidence ?: 0f,
            field_identity_status = (fc?.identityStatus ?: CaptureDiagnostics.FieldIdentityStatus.UNAVAILABLE).name,
            field_detection_source = (fc?.detectionSource ?: CaptureDiagnostics.ContextDetectionSource.UNKNOWN).name,
            recipient_type = rc.recipientType.name,
            recipient_display_name = rc.displayName ?: rc.rawRecipientSummary,
            recipient_username = rc.username,
            recipient_email = rc.email,
            recipient_confidence = rc.confidence.name,
            recipient_source = rc.source.name,
            context_last_verified_at = verifiedTs
        )
    }

    private fun resolveAppLabel(context: Context, packageName: String): String {
        if (packageName == "unknown" || packageName.isEmpty()) {
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "app_label_unavailable",
                    sessionId = currentLifecycleId,
                    captureConfidence = 0f,
                    decisionReason = CaptureDiagnostics.ReasonCode.ATTRIBUTION_UNAVAILABLE,
                    detail = "reason=empty_or_unknown_package"
                )
            )
            return "Unknown"
        }
        return try {
            val pm = context.packageManager
            if (pm == null) {
                CaptureDiagnostics.record(
                    CaptureDiagnostics.CaptureDiagnosticEvent(
                        source = CaptureDiagnostics.CaptureSource.IME,
                        eventType = "app_label_unavailable",
                        sessionId = currentLifecycleId,
                        captureConfidence = 0.5f,
                        decisionReason = CaptureDiagnostics.ReasonCode.ATTRIBUTION_UNAVAILABLE,
                        detail = "pkg=$packageName reason=pm_null"
                    )
                )
                return packageName
            }
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            val label = pm.getApplicationLabel(info)?.toString()?.trim().orEmpty()
            if (label.isNotEmpty()) {
                label
            } else {
                packageName
            }
        } catch (e: Exception) {
            CaptureDiagnostics.record(
                CaptureDiagnostics.CaptureDiagnosticEvent(
                    source = CaptureDiagnostics.CaptureSource.IME,
                    eventType = "app_label_unavailable",
                    sessionId = currentLifecycleId,
                    captureConfidence = 0.5f,
                    decisionReason = CaptureDiagnostics.ReasonCode.ATTRIBUTION_UNAVAILABLE,
                    detail = "pkg=$packageName reason=${e.javaClass.simpleName}"
                )
            )
            packageName
        }
    }

    // Visible for test suite execution (T1-T18 matrix)
    var isTestMode: Boolean = false
    var testBlockedPackages: Set<String> = emptySet()
    var testRecordInputHistory: Boolean = true
    var testPauseSessionsOnFinish: Boolean = false
    var onSessionClosedForTest: ((session: InputHistorySession, deletions: List<PendingDeletion>) -> Unit)? = null
    var onCheckpointSavedForTest: ((session: InputHistorySession, deletions: List<PendingDeletion>) -> Unit)? = null

    fun getWorkingBufferForTest(): String? = workingBuffer?.toString()
    fun getLiveIndicesCountForTest(): Int = liveCharIndices.size
    fun getPendingDeletionsCountForTest(): Int = pendingDeletions.size
    fun getPendingDeletionsForTest(): List<PendingDeletion> = synchronized(engineLock) { ArrayList(pendingDeletions) }
    fun isSequentialDeletionForTest(): Boolean = isSequentialDeletion
    fun closeSessionForTest(context: Context, status: String) = closeSession(context, status)

    fun resetForTests() {
        resetSessionState()
        isRecordingActive = false
        isAccessibilityServiceConnected = false
        isAccessibilitySessionActive = false
        isIncognitoImeActive = false
        hadFullSelectionBeforeClear = false
        needsDeletionResync = false
        workingBuffer = null
        onSessionClosedForTest = null
        onCheckpointSavedForTest = null
        onVersionCommittedForTest = null
        onSnapshotCommittedForTest = null
        testCommittedSessions.clear()
        currentSessionRowId = 0L
        currentCheckpointRowId = 0L
        persistedDeletionsCount = 0
        emptyCheckDelayMs = 0L
        snapshotGracePeriodMs = 0L
        isTestMode = true
        testRecordInputHistory = true
        testBlockedPackages = emptySet()
        testPauseSessionsOnFinish = false
        recentPackageRing.clear()
        currentInputBinding = null
        testSpy = null
        lastAuditPath = ""
        lastAuditTextDelta = ""
        lastAuditShadowText = ""
        lastAuditSessionKey = ""
        driftHistory.clear()
        synchronized(engineLock) {
            val resetSeq = closeSequenceCounter.incrementAndGet()
            lastClosedSessionSequence = resetSeq
            lastTerminalRowSequence = resetSeq
            lastTerminalNormalizedText = null
            lastTerminalRowId = null
            lastTerminalTimestamp = 0L
            currentLifecycleId = "legacy"
            lastClosedSessionKey = ""
            lastClosedSessionRowId = 0L
            lastClosedSessionTimestamp = 0L
            lastClosedSessionFinalText = ""
            lastClosedSessionLifecycleId = ""
        }
        mergedFromSessionId = 0L
        mergedPrefixText = ""
        currentFieldContext = null
        currentRecipientContext = RecipientContext.UNKNOWN
        currentImeMetadata = null
        currentWindowId = -1
        activeImeFieldKey = null
        activeImeInputPackage = null
        lastImeStartInputAtMs = 0L
        lastAccessibilityStartAtMs = 0L
        accessibilityTextConfirmedInSession = false
        imeWatchdogDelayMs = 350L
        synchronized(engineLock) {
            fieldLifecycleCache.clear()
            lifecycleAliasMap.clear()
            pendingSuppressedImeEdits.clear()
            pendingImeWatchdogJob?.cancel()
            pendingImeWatchdogJob = null
            activeSessionToken++
            activeTransition = null
            lastAcceptedAccessibilityEventTimeMs = 0L
            monotonicEventClockMs = {
                try {
                    val uptime = android.os.SystemClock.uptimeMillis()
                    if (uptime > 0L) uptime else System.nanoTime() / 1_000_000L
                } catch (_: Throwable) {
                    System.nanoTime() / 1_000_000L
                }
            }
            hasCompletedStartupCompaction = false
            hasCompletedOldDraftRecovery = false
            isStartupRecoveryInFlight = false
        }
        dbWriteInterceptor = null
        dbWriteFailureCount.set(0L)
        mainDispatcher = Dispatchers.Main
        ioDispatcher = Dispatchers.IO
    }
}

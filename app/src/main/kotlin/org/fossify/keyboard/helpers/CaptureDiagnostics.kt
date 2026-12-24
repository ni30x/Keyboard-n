package org.fossify.keyboard.helpers

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.EditorInfo
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Privacy-safe, structured, bounded-persistence diagnostics for Input History.
 *
 * Strictly NEVER stores or logs raw typed text, passwords, message content, or PII.
 * Safe and active in both debug and release builds.
 */
object CaptureDiagnostics {

    private const val TAG = "CaptureDiagnostics"
    private const val DIAGNOSTICS_FILE_NAME = "capture_diagnostics.jsonl"
    private const val MAX_EVENTS = 250
    private const val MAX_FILE_SIZE_BYTES = 192_000L // ~192 KB bounded ring file
    private const val MAX_DETAIL_LENGTH = 240

    enum class CaptureSource {
        IME,
        ACCESSIBILITY,
        RECONCILER,
        PERSISTENCE
    }

    enum class EventCategory {
        GENERAL,
        LIFECYCLE,
        ACTION,
        PERSISTENCE,
        RECONCILIATION,
        PRIVACY,
        ERROR
    }

    enum class PersistenceResult {
        NOT_APPLICABLE,
        PENDING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        SKIPPED
    }

    enum class ReconciliationOutcome {
        EXACT_MATCH,
        RECONCILED_APPEND,
        RECONCILED_EDIT,
        DEFERRED_UNCERTAIN,
        FALLBACK_TO_IME,
        PRESERVED_PREVIOUS_STATE,
        RESET_AMBIGUOUS_DRIFT
    }

    enum class FailureCategory {
        NONE,
        MISSING_EVENT,
        UNAVAILABLE_TEXT_STATE,
        FIELD_NOT_EXPOSED,
        APP_TRANSITION,
        SESSION_TRANSITION,
        SENSITIVE_FIELD_EXCLUSION,
        RECONCILIATION_FAILURE,
        PERSISTENCE_FAILURE,
        COROUTINE_CANCELLED
    }

    /**
     * Standardized, privacy-safe reason codes recorded in CaptureDiagnosticEvent.decisionReason.
     * Never contains typed text, passwords, OTPs, clipboard contents, or suggestions.
     */
    object ReasonCode {
        const val SESSION_STARTED = "SESSION_STARTED"
        const val SESSION_START_REQUESTED = "SESSION_START_REQUESTED"
        const val SESSION_INITIALIZED = "SESSION_INITIALIZED"
        const val SESSION_SWITCHED = "SESSION_SWITCHED"
        const val SESSION_SWITCH_STARTED = "SESSION_SWITCH_STARTED"
        const val SESSION_SWITCH_COMPLETED = "SESSION_SWITCH_COMPLETED"
        const val OLD_SESSION_SAVE_QUEUED = "OLD_SESSION_SAVE_QUEUED"
        const val OLD_SESSION_SAVE_COMPLETED = "OLD_SESSION_SAVE_COMPLETED"
        const val SESSION_ID_MISMATCH = "SESSION_ID_MISMATCH"
        const val CHECKPOINT_PENDING = "CHECKPOINT_PENDING"
        const val INPUT_CONNECTION_UNAVAILABLE = "INPUT_CONNECTION_UNAVAILABLE"
        const val EDITOR_OPERATION_REJECTED = "EDITOR_OPERATION_REJECTED"
        const val EDITOR_OPERATION_SUCCEEDED = "EDITOR_OPERATION_SUCCEEDED"
        const val PENDING_SAVE = "PENDING_SAVE"
        const val SAVE_SUCCEEDED = "SAVE_SUCCEEDED"
        const val SAVE_FAILED = "SAVE_FAILED"
        const val ACCESSIBILITY_CONNECTED = "ACCESSIBILITY_CONNECTED"
        const val ACCESSIBILITY_DISCONNECTED = "ACCESSIBILITY_DISCONNECTED"
        const val IME_FALLBACK_USED = "IME_FALLBACK_USED"
        const val DELETION_CONFIRMED = "DELETION_CONFIRMED"
        const val DELETION_UNCERTAIN = "DELETION_UNCERTAIN"
        const val SESSION_FINALIZED = "SESSION_FINALIZED"
        const val ATTRIBUTION_UNAVAILABLE = "ATTRIBUTION_UNAVAILABLE"
        const val SENSITIVE_EDITOR_SKIPPED = "SENSITIVE_EDITOR_SKIPPED"
        const val USER_OPT_OUT = "USER_OPT_OUT"
    }

    enum class FieldClassification {
        UNKNOWN,
        MESSAGE_COMPOSER,
        DM_COMPOSER,
        EMAIL_BODY,
        EMAIL_SUBJECT,
        EMAIL_RECIPIENT_TO,
        EMAIL_RECIPIENT_CC,
        EMAIL_RECIPIENT_BCC,
        WEBSITE_SEARCH,
        SEARCH,
        URL,
        EMAIL,
        COMMENT_INPUT,
        MULTILINE_TEXT,
        SINGLE_LINE_TEXT,
        NUMBER
    }

    enum class FieldIdentityStatus {
        VERIFIED,
        PARTIAL,
        UNCERTAIN,
        UNAVAILABLE
    }

    enum class ContextDetectionSource {
        ACCESSIBILITY,
        IME,
        COMBINED,
        UNKNOWN
    }

    data class FieldContext(
        val packageName: String,
        val appLabel: String,
        val fieldLabel: String?,
        val fieldHint: String?,
        val fieldType: FieldClassification,
        val viewIdName: String?,
        val sessionId: String,
        val contextConfidence: Float,
        val inputType: Int = 0,
        val detectionSource: ContextDetectionSource = ContextDetectionSource.UNKNOWN,
        val lastConfirmedTimestamp: Long = System.currentTimeMillis(),
        val identityStatus: FieldIdentityStatus = FieldIdentityStatus.UNAVAILABLE,
        val fieldKey: String? = null
    )

    data class CaptureDiagnosticEvent(
        val source: CaptureSource,
        val eventType: String,
        val sessionId: String,
        val timestamp: Long = System.currentTimeMillis(),
        val contextTransition: String? = null,
        val reconciliationOutcome: ReconciliationOutcome? = null,
        val failureCategory: FailureCategory = FailureCategory.NONE,
        val captureConfidence: Float = 1.0f,
        val detail: String = "",
        val sequenceNumber: Long = 0L,
        val monotonicTimestampMs: Long = 0L,
        val fieldFingerprint: String? = null,
        val eventCategory: EventCategory = EventCategory.GENERAL,
        val previousLifecycleState: String? = null,
        val newLifecycleState: String? = null,
        val saveOperationId: Long? = null,
        val persistenceResult: PersistenceResult? = null,
        val exceptionCategory: String? = null,
        val finalizationReason: String? = null,
        val pendingChangesRemained: Boolean? = null,
        val decisionReason: String? = null
    )

    private val sequenceCounter = AtomicLong(0L)
    val persistenceWriteFailureCount = AtomicLong(0L)

    private val eventsLock = Any()
    private val recentEvents = ArrayDeque<CaptureDiagnosticEvent>(MAX_EVENTS)

    private val fileIoLock = Any()
    private val persistExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CaptureDiagnostics-Writer").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var initializedFromDisk: Boolean = false

    fun monotonicNowMs(): Long {
        return try {
            val elapsed = SystemClock.elapsedRealtime()
            if (elapsed > 0L) elapsed else System.nanoTime() / 1_000_000L
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }

    fun init(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        if (initializedFromDisk) return
        synchronized(fileIoLock) {
            if (initializedFromDisk) return
            initializedFromDisk = true
            loadFromDiskLocked(ctx)
        }
    }

    private fun loadFromDiskLocked(ctx: Context) {
        try {
            val dir = ctx.filesDir ?: return
            val file = File(dir, DIAGNOSTICS_FILE_NAME)
            if (!file.exists() || file.length() == 0L) return
            val lines = file.readLines()
            val tail = if (lines.size > MAX_EVENTS) lines.takeLast(MAX_EVENTS) else lines
            var maxSeq = sequenceCounter.get()
            val loaded = ArrayList<CaptureDiagnosticEvent>(tail.size)
            for (line in tail) {
                val parsed = parseJsonLine(line) ?: continue
                loaded.add(parsed)
                if (parsed.sequenceNumber > maxSeq) {
                    maxSeq = parsed.sequenceNumber
                }
            }
            sequenceCounter.accumulateAndGet(maxSeq) { cur, candidate -> maxOf(cur, candidate) }
            synchronized(eventsLock) {
                val merged = ArrayList<CaptureDiagnosticEvent>(loaded.size + recentEvents.size)
                merged.addAll(loaded)
                merged.addAll(recentEvents)
                recentEvents.clear()
                val startIdx = (merged.size - MAX_EVENTS).coerceAtLeast(0)
                for (i in startIdx until merged.size) {
                    recentEvents.addLast(merged[i])
                }
            }
        } catch (e: Exception) {
            persistenceWriteFailureCount.incrementAndGet()
            Log.e(TAG, "Failed loading persisted diagnostics: ${e.javaClass.simpleName}")
        }
    }

    fun record(event: CaptureDiagnosticEvent) {
        val assignedSeq = if (event.sequenceNumber > 0L) {
            sequenceCounter.accumulateAndGet(event.sequenceNumber) { cur, candidate -> maxOf(cur, candidate) }
            event.sequenceNumber
        } else {
            sequenceCounter.incrementAndGet()
        }
        val monoTs = if (event.monotonicTimestampMs > 0L) event.monotonicTimestampMs else monotonicNowMs()
        val sanitizedDetail = sanitizeDetail(event.detail)
        val enriched = event.copy(
            sequenceNumber = assignedSeq,
            monotonicTimestampMs = monoTs,
            detail = sanitizedDetail
        )

        synchronized(eventsLock) {
            if (recentEvents.size >= MAX_EVENTS) {
                recentEvents.removeFirst()
            }
            recentEvents.addLast(enriched)
        }

        val ctx = appContext
        if (ctx != null) {
            persistExecutor.execute {
                appendToDisk(ctx, enriched)
            }
        }
    }

    fun flushPersistence(timeoutMs: Long = 2000L): Boolean {
        val latch = CountDownLatch(1)
        persistExecutor.execute { latch.countDown() }
        return try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun snapshot(): List<CaptureDiagnosticEvent> = synchronized(eventsLock) {
        ArrayList(recentEvents)
    }

    fun loadPersistedEvents(): List<CaptureDiagnosticEvent> {
        val ctx = appContext ?: return emptyList()
        flushPersistence(2000L)
        return try {
            synchronized(fileIoLock) {
                val file = File(ctx.filesDir, DIAGNOSTICS_FILE_NAME)
                if (!file.exists()) return emptyList()
                file.readLines().mapNotNull { parseJsonLine(it) }
            }
        } catch (e: Exception) {
            persistenceWriteFailureCount.incrementAndGet()
            Log.e(TAG, "Failed reading persisted diagnostics: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    fun formatReport(): String {
        val events = snapshot()
        val sb = StringBuilder()
        sb.appendLine("CaptureDiagnostics events=${events.size} writeFailures=${persistenceWriteFailureCount.get()}")
        for (e in events) {
            sb.appendLine(
                "seq=${e.sequenceNumber} mono=${e.monotonicTimestampMs} ts=${e.timestamp} " +
                    "cat=${e.eventCategory.name} src=${e.source.name} ev=${e.eventType} " +
                    "sid=${e.sessionId} fp=${e.fieldFingerprint ?: "-"} " +
                    "state=${e.previousLifecycleState ?: "-"}->${e.newLifecycleState ?: "-"} " +
                    "op=${e.saveOperationId ?: "-"} persist=${e.persistenceResult?.name ?: "-"} " +
                    "fail=${e.failureCategory.name} exc=${e.exceptionCategory ?: "-"} " +
                    "fin=${e.finalizationReason ?: "-"} pending=${e.pendingChangesRemained ?: "-"} " +
                    "reason=${e.decisionReason ?: "-"} conf=${e.captureConfidence}" +
                    if (e.detail.isNotEmpty()) " detail=${e.detail}" else ""
            )
        }
        return sb.toString()
    }

    fun clear(clearDisk: Boolean = true) {
        synchronized(eventsLock) {
            recentEvents.clear()
        }
        if (clearDisk) {
            val ctx = appContext
            if (ctx != null) {
                flushPersistence(2000L)
                synchronized(fileIoLock) {
                    try {
                        val file = File(ctx.filesDir, DIAGNOSTICS_FILE_NAME)
                        if (file.exists()) {
                            file.delete()
                        }
                    } catch (e: Exception) {
                        persistenceWriteFailureCount.incrementAndGet()
                        Log.e(TAG, "Failed clearing diagnostics file: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    /**
     * Resets in-memory state only (simulates process restart while preserving disk file).
     */
    internal fun resetMemoryForRestartTest() {
        synchronized(eventsLock) {
            recentEvents.clear()
        }
        synchronized(fileIoLock) {
            initializedFromDisk = false
            appContext = null
        }
    }

    /**
     * Strips newlines/control characters and caps detail length to keep structured logs safe and bounded.
     * Callers must never pass raw user text; this provides defense-in-depth formatting hygiene.
     */
    private fun sanitizeDetail(detail: String): String {
        if (detail.isEmpty()) return ""
        val singleLine = detail
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .trim()
        return if (singleLine.length > MAX_DETAIL_LENGTH) {
            singleLine.substring(0, MAX_DETAIL_LENGTH)
        } else {
            singleLine
        }
    }

    private fun appendToDisk(ctx: Context, event: CaptureDiagnosticEvent) {
        try {
            val json = toJsonLine(event)
            synchronized(fileIoLock) {
                val dir = ctx.filesDir ?: return
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, DIAGNOSTICS_FILE_NAME)
                if (file.exists() && file.length() > MAX_FILE_SIZE_BYTES) {
                    val kept = file.readLines().takeLast(MAX_EVENTS / 2)
                    file.writeText(kept.joinToString("\n", postfix = if (kept.isNotEmpty()) "\n" else ""))
                }
                file.appendText("$json\n")
            }
        } catch (e: Exception) {
            persistenceWriteFailureCount.incrementAndGet()
            Log.e(TAG, "Failed persisting diagnostic event: ${e.javaClass.simpleName}")
        }
    }

    private fun toJsonLine(e: CaptureDiagnosticEvent): String {
        val obj = JSONObject()
        obj.put("seq", e.sequenceNumber)
        obj.put("mono", e.monotonicTimestampMs)
        obj.put("ts", e.timestamp)
        obj.put("src", e.source.name)
        obj.put("cat", e.eventCategory.name)
        obj.put("ev", e.eventType)
        obj.put("sid", e.sessionId)
        obj.put("conf", e.captureConfidence.toDouble())
        obj.put("fail", e.failureCategory.name)
        if (!e.contextTransition.isNullOrEmpty()) obj.put("ctx", e.contextTransition)
        if (e.reconciliationOutcome != null) obj.put("rec", e.reconciliationOutcome.name)
        if (e.detail.isNotEmpty()) obj.put("detail", e.detail)
        if (!e.fieldFingerprint.isNullOrEmpty()) obj.put("fp", e.fieldFingerprint)
        if (!e.previousLifecycleState.isNullOrEmpty()) obj.put("prevState", e.previousLifecycleState)
        if (!e.newLifecycleState.isNullOrEmpty()) obj.put("newState", e.newLifecycleState)
        if (e.saveOperationId != null) obj.put("opId", e.saveOperationId)
        if (e.persistenceResult != null) obj.put("persist", e.persistenceResult.name)
        if (!e.exceptionCategory.isNullOrEmpty()) obj.put("exc", e.exceptionCategory)
        if (!e.finalizationReason.isNullOrEmpty()) obj.put("finReason", e.finalizationReason)
        if (e.pendingChangesRemained != null) obj.put("pending", e.pendingChangesRemained)
        if (!e.decisionReason.isNullOrEmpty()) obj.put("reason", e.decisionReason)
        return obj.toString()
    }

    private fun parseJsonLine(line: String): CaptureDiagnosticEvent? {
        if (line.isBlank()) return null
        return try {
            val obj = JSONObject(line)
            val srcName = obj.optString("src", CaptureSource.IME.name)
            val catName = obj.optString("cat", EventCategory.GENERAL.name)
            val failName = obj.optString("fail", FailureCategory.NONE.name)
            val recName = obj.optString("rec", "").ifEmpty { null }
            val persistName = obj.optString("persist", "").ifEmpty { null }

            CaptureDiagnosticEvent(
                source = runCatching { CaptureSource.valueOf(srcName) }.getOrDefault(CaptureSource.IME),
                eventType = obj.optString("ev", "unknown"),
                sessionId = obj.optString("sid", "unknown"),
                timestamp = obj.optLong("ts", 0L),
                contextTransition = obj.optString("ctx", "").ifEmpty { null },
                reconciliationOutcome = recName?.let { runCatching { ReconciliationOutcome.valueOf(it) }.getOrNull() },
                failureCategory = runCatching { FailureCategory.valueOf(failName) }.getOrDefault(FailureCategory.NONE),
                captureConfidence = obj.optDouble("conf", 1.0).toFloat(),
                detail = obj.optString("detail", ""),
                sequenceNumber = obj.optLong("seq", 0L),
                monotonicTimestampMs = obj.optLong("mono", 0L),
                fieldFingerprint = obj.optString("fp", "").ifEmpty { null },
                eventCategory = runCatching { EventCategory.valueOf(catName) }.getOrDefault(EventCategory.GENERAL),
                previousLifecycleState = obj.optString("prevState", "").ifEmpty { null },
                newLifecycleState = obj.optString("newState", "").ifEmpty { null },
                saveOperationId = if (obj.has("opId")) obj.optLong("opId") else null,
                persistenceResult = persistName?.let { runCatching { PersistenceResult.valueOf(it) }.getOrNull() },
                exceptionCategory = obj.optString("exc", "").ifEmpty { null },
                finalizationReason = obj.optString("finReason", "").ifEmpty { null },
                pendingChangesRemained = if (obj.has("pending")) obj.optBoolean("pending") else null,
                decisionReason = obj.optString("reason", "").ifEmpty { null }
            )
        } catch (_: Exception) {
            null
        }
    }

    fun classifyFromEditorInfo(attribute: EditorInfo?): Pair<FieldClassification, Float> {
        if (attribute == null) return FieldClassification.UNKNOWN to 0.2f
        return InputContextExtractor.classifyFromEditorInfo(attribute)
    }

    fun classifyFromAccessibilityMetadata(
        inputType: Int,
        isMultiLine: Boolean,
        hintText: String?,
        viewIdName: String?,
        packageName: String = "",
        className: String? = null,
        labelText: String? = null
    ): Pair<FieldClassification, Float> {
        return InputContextExtractor.classifyFromMetadata(
            packageName = packageName,
            inputType = inputType,
            imeOptions = 0,
            isMultiLine = isMultiLine,
            className = className,
            viewIdName = viewIdName,
            hintText = hintText,
            labelText = labelText
        )
    }
}

package org.fossify.keyboard

import android.content.Context
import android.database.sqlite.SQLiteException
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.AppLogManager
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class RecordingReliabilityAuditTest {

    private companion object {
        const val TEST_APP_A = "org.fossify.keyboard.testapp.alpha"
        const val TEST_APP_B = "org.fossify.keyboard.testapp.beta"
        const val SYNTHETIC_SECRET_CANARY = "SYNTH_PRIVATE_CANARY_9821"
        const val SYNTHETIC_PASSWORD_CANARY = "SYNTH_PASS_CANARY_7741"
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InputHistoryDatabase.destroyInstance()
        context.deleteDatabase("input_history.db")
        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)
        AppLogManager.init(context)
        AppLogManager.clearLogs()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L
        Config.newInstance(context).apply {
            recordInputHistory = true
            blockedHistoryPackages = mutableSetOf<String>()
        }
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryDatabase.destroyInstance()
        context.deleteDatabase("input_history.db")
        CaptureDiagnostics.clear(clearDisk = true)
        AppLogManager.clearLogs()
    }

    private fun editor(
        pkg: String = TEST_APP_A,
        fieldId: Int = 1001,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        imeOptions: Int = EditorInfo.IME_ACTION_SEND,
        actionId: Int = 0
    ): EditorInfo = EditorInfo().apply {
        this.packageName = pkg
        this.fieldId = fieldId
        this.inputType = inputType
        this.imeOptions = imeOptions
        this.actionId = actionId
    }

    private fun mockInputConnection(
        textProvider: () -> String?
    ): InputConnection {
        return Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getTextBeforeCursor" -> textProvider()
                "getTextAfterCursor" -> ""
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> true
                    Int::class.javaPrimitiveType -> 0
                    else -> null
                }
            }
        } as InputConnection
    }

    private fun <T> onDbThread(block: () -> T): T {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            executor.submit<T> { block() }.get()
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun test01_rapidAppAToBToASwitching_isolatesSessions() {
        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val edA = editor(pkg = TEST_APP_A, fieldId = 10)
        val edB = editor(pkg = TEST_APP_B, fieldId = 20)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        InputHistoryRecordingEngine.onKeystroke("Synthetic alpha one", context)

        InputHistoryRecordingEngine.onStartInput(context, edB)
        InputHistoryRecordingEngine.onKeystroke("Synthetic beta one", context)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        InputHistoryRecordingEngine.onKeystroke("Synthetic alpha two", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        assertEquals(3, closed.size)
        assertEquals(TEST_APP_A, closed[0].app_package)
        assertEquals("Synthetic alpha one", closed[0].final_text)
        assertEquals(TEST_APP_B, closed[1].app_package)
        assertEquals("Synthetic beta one", closed[1].final_text)
        assertEquals(TEST_APP_A, closed[2].app_package)
        assertEquals("Synthetic alpha two", closed[2].final_text)
        assertNotEquals(closed[0].lifecycle_id, closed[2].lifecycle_id)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test02_multipleSwitchesWithin300ms_staleDelayedJobsDoNotCorruptActiveSession() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        InputHistoryRecordingEngine.mainDispatcher = testDispatcher
        InputHistoryRecordingEngine.ioDispatcher = testDispatcher
        InputHistoryRecordingEngine.emptyCheckDelayMs = 300L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 250L

        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val edA = editor(pkg = TEST_APP_A, fieldId = 1, imeOptions = EditorInfo.IME_ACTION_SEND)
        val edB = editor(pkg = TEST_APP_B, fieldId = 2, imeOptions = EditorInfo.IME_ACTION_SEND)

        // Start session A and schedule a 300ms submit delayed check
        InputHistoryRecordingEngine.onStartInput(context, edA)
        InputHistoryRecordingEngine.onKeystroke("Alpha draft", context)
        val icA = mockInputConnection { "Alpha draft" }
        InputHistoryRecordingEngine.onActionOrEnter(context, icA, edA)

        // Switch quickly within 100ms to B, then back to A2 within another 100ms
        advanceTimeBy(100L)
        runCurrent()
        InputHistoryRecordingEngine.onStartInput(context, edB)
        InputHistoryRecordingEngine.onKeystroke("Beta live text", context)
        val betaLifecycle = InputHistoryRecordingEngine.currentLifecycleId

        // Advance past original 300ms timer from session A
        advanceTimeBy(350L)
        runCurrent()

        // Session B must still be active and untouched by session A's stale job
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertEquals(betaLifecycle, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("Beta live text", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test03_keyboardDismissalDuringPendingSave_flushesSingleCanonicalSnapshot() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        InputHistoryRecordingEngine.mainDispatcher = testDispatcher
        InputHistoryRecordingEngine.ioDispatcher = testDispatcher
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 1500L

        var checkpointCalls = 0
        var snapshotCalls = 0
        InputHistoryRecordingEngine.onCheckpointSavedForTest = { _, _ -> checkpointCalls++ }
        InputHistoryRecordingEngine.onSnapshotCommittedForTest = { snapshotCalls++ }

        val ed = editor(pkg = TEST_APP_A, fieldId = 30)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Dismiss during save", context)

        val beforeDismissCheckpoints = checkpointCalls
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)

        assertEquals("Dismiss must persist snapshot once", 1, snapshotCalls)
        assertEquals("Dismiss must not emit redundant checkpoint right before immediate snapshot", beforeDismissCheckpoints, checkpointCalls)
        assertTrue(InputHistoryRecordingEngine.isSessionPaused)

        // Advancing past grace period should not trigger duplicate snapshot
        advanceTimeBy(2000L)
        runCurrent()
        assertEquals(1, snapshotCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test04_temporaryInputConnectionLoss_defersInsteadOfFakeSendFailure() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        InputHistoryRecordingEngine.mainDispatcher = testDispatcher
        InputHistoryRecordingEngine.ioDispatcher = testDispatcher
        InputHistoryRecordingEngine.emptyCheckDelayMs = 300L

        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val ed = editor(pkg = TEST_APP_A, fieldId = 40, imeOptions = EditorInfo.IME_ACTION_SEND)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Pending without IC", context)

        InputHistoryRecordingEngine.onActionOrEnter(context, null, ed)
        advanceTimeBy(400L)
        runCurrent()

        assertTrue("Transient null InputConnection must not falsely close session as SEND_FAILED_SUSPECTED", closed.isEmpty())
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        val deferred = CaptureDiagnostics.snapshot().any { it.decisionReason == "null_input_connection_deferred" }
        assertTrue("Expected diagnostic event explaining deferred null IC check", deferred)
    }

    @Test
    fun test05_reopeningKeyboardOnSameField_resumesSameLifecycleAndReconcilesExternalEdit() {
        InputHistoryRecordingEngine.testPauseSessionsOnFinish = true
        val ed = editor(pkg = TEST_APP_A, fieldId = 50)

        InputHistoryRecordingEngine.onStartInput(context, ed, initialFieldText = "")
        val initialLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Hello", context)

        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)
        assertTrue(InputHistoryRecordingEngine.isSessionPaused)

        // Reopen with same text -> resumes same lifecycle
        InputHistoryRecordingEngine.onStartInput(context, ed, initialFieldText = "Hello")
        assertEquals(initialLifecycle, InputHistoryRecordingEngine.currentLifecycleId)
        assertFalse(InputHistoryRecordingEngine.isSessionPaused)
        assertEquals("Hello", InputHistoryRecordingEngine.getLiveShadowText())

        // Reopen after external edit while dismissed -> reconciles buffer while keeping lifecycle
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)
        InputHistoryRecordingEngine.onStartInput(context, ed, initialFieldText = "Hello world")
        assertEquals(initialLifecycle, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals("Hello world", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun test06_databaseWriteFailure_recordsDiagnosticAndRetriesDirtyStateOnNextWrite() {
        InputHistoryRecordingEngine.isTestMode = false
        val attempts = AtomicInteger(0)
        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "commit_version" && attempts.incrementAndGet() == 1) {
                throw SQLiteException("Simulated disk full failure")
            }
            block()
        }

        val ed = editor(pkg = TEST_APP_A, fieldId = 60)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Synthetic retry payload ", context)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        assertTrue("Expected failure count >= 1 after simulated SQLiteException", InputHistoryRecordingEngine.dbWriteFailureCount.get() >= 1L)
        val failEvent = CaptureDiagnostics.snapshot().firstOrNull {
            it.persistenceResult == CaptureDiagnostics.PersistenceResult.FAILED &&
                it.exceptionCategory == "SQLiteException"
        }
        assertNotNull("Release-safe diagnostics must record SQLiteException category", failEvent)
        assertEquals(true, failEvent?.pendingChangesRemained)

        // Retry via flushPendingVersion (possible because dirty lastVersionText was rolled back on failure!)
        InputHistoryRecordingEngine.flushPendingVersion(context)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = onDbThread { InputHistoryDatabase.getInstance(context).inputHistoryDao().getAllSessionsList() }
        assertTrue("Record must persist on retry after transient DB failure", rows.any { it.final_text == "Synthetic retry payload " })
    }

    @Test
    fun test07_coroutineCancellationDuringPendingSave_isLoggedAndRetainsDirtyState() {
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "commit_version") {
                throw CancellationException("Simulated job cancellation")
            }
            block()
        }

        val ed = editor(pkg = TEST_APP_A, fieldId = 70)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Cancelled write ", context)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val cancelEvent = CaptureDiagnostics.snapshot().firstOrNull {
            it.persistenceResult == CaptureDiagnostics.PersistenceResult.CANCELLED &&
                it.failureCategory == CaptureDiagnostics.FailureCategory.COROUTINE_CANCELLED
        }
        assertNotNull("Diagnostics must capture coroutine cancellation explicitly", cancelEvent)
        assertEquals(true, cancelEvent?.pendingChangesRemained)
    }

    @Test
    fun test08_processTerminationAfterCommittedCheckpoint_recoversCommittedOnly() {
        InputHistoryRecordingEngine.isTestMode = false
        val ed = editor(pkg = TEST_APP_A, fieldId = 80)

        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Committed checkpoint text", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        // Add uncommitted in-memory typing without flushing/checkpointing
        InputHistoryRecordingEngine.onKeystroke("UNCOMMITTED", context = null)

        // Simulate hard process death & restart (close & reopen DB, reset engine memory)
        InputHistoryDatabase.destroyInstance()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false

        val (recoveredCount, rows) = onDbThread {
            val db = InputHistoryDatabase.getInstance(context)
            val count = db.inputHistoryDao().markOldDraftsAsRecovered(0L, System.currentTimeMillis() + 60_000L)
            count to db.inputHistoryDao().getAllSessionsList()
        }
        assertTrue(recoveredCount >= 1)
        assertEquals(1, rows.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_RECOVERED, rows[0].status)
        assertEquals("Committed checkpoint text", rows[0].final_text)
        assertFalse("Uncommitted in-memory suffix must not falsely claim survival", rows[0].final_text.contains("UNCOMMITTED"))
    }

    @Test
    fun test09_imeActions_nextPreviousDoneSearchGoAndRepeatedEnter() {
        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        // NEXT -> LEFT_FIELD (not SENT, no newline appended)
        val nextEd = editor(pkg = TEST_APP_A, fieldId = 91, imeOptions = EditorInfo.IME_ACTION_NEXT)
        assertFalse(InputHistoryRecordingEngine.isSubmitAction(nextEd))
        InputHistoryRecordingEngine.onStartInput(context, nextEd)
        InputHistoryRecordingEngine.onKeystroke("Field one", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "Field one" }, nextEd)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, closed.last().status)
        assertEquals("Field one", closed.last().final_text)

        // Repeated action on inactive session is safely ignored
        val countBeforeRepeat = closed.size
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "" }, nextEd)
        assertEquals(countBeforeRepeat, closed.size)

        // PREVIOUS -> LEFT_FIELD
        val prevEd = editor(pkg = TEST_APP_A, fieldId = 92, imeOptions = EditorInfo.IME_ACTION_PREVIOUS)
        assertFalse(InputHistoryRecordingEngine.isSubmitAction(prevEd))
        InputHistoryRecordingEngine.onStartInput(context, prevEd)
        InputHistoryRecordingEngine.onKeystroke("Field two", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "Field two" }, prevEd)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, closed.last().status)

        // DONE clearing field -> SENT
        val doneEd = editor(pkg = TEST_APP_A, fieldId = 93, imeOptions = EditorInfo.IME_ACTION_DONE)
        assertTrue(InputHistoryRecordingEngine.isSubmitAction(doneEd))
        InputHistoryRecordingEngine.onStartInput(context, doneEd)
        InputHistoryRecordingEngine.onKeystroke("Done text", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "" }, doneEd)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closed.last().status)

        // GO clearing field -> SENT
        val goEd = editor(pkg = TEST_APP_A, fieldId = 94, imeOptions = EditorInfo.IME_ACTION_GO)
        assertTrue(InputHistoryRecordingEngine.isSubmitAction(goEd))
        InputHistoryRecordingEngine.onStartInput(context, goEd)
        InputHistoryRecordingEngine.onKeystroke("https://example.test", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "" }, goEd)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closed.last().status)

        // SEARCH keeping text -> SUBMITTED_QUERY
        val searchEd = editor(pkg = TEST_APP_A, fieldId = 95, imeOptions = EditorInfo.IME_ACTION_SEARCH)
        assertTrue(InputHistoryRecordingEngine.isSubmitAction(searchEd))
        InputHistoryRecordingEngine.onStartInput(context, searchEd)
        InputHistoryRecordingEngine.onKeystroke("synthetic query", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "synthetic query" }, searchEd)
        assertEquals(InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY, closed.last().status)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun test10_emptyFieldTransitions_cancelledWhenTextReturns() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        InputHistoryRecordingEngine.mainDispatcher = testDispatcher
        InputHistoryRecordingEngine.ioDispatcher = testDispatcher
        InputHistoryRecordingEngine.emptyCheckDelayMs = 300L

        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val ed = editor(pkg = TEST_APP_A, fieldId = 100)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Brief clear", context)

        // Transiently report empty field
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, mockInputConnection { "" })
        assertEquals(InputHistoryRecordingEngine.LiveState.PENDING_EMPTY, InputHistoryRecordingEngine.liveState)

        // Text returns within 100ms before timer fires
        advanceTimeBy(100L)
        runCurrent()
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, mockInputConnection { "Brief clear" })
        assertEquals(InputHistoryRecordingEngine.LiveState.ACTIVE, InputHistoryRecordingEngine.liveState)

        advanceTimeBy(400L)
        runCurrent()
        assertTrue("Returned text must cancel pending empty close", closed.isEmpty())
    }

    @Test
    fun test11_duplicateSessionPrevention_collapsesSingleCanonicalRowInRoom() {
        InputHistoryRecordingEngine.isTestMode = false
        val ed = editor(pkg = TEST_APP_A, fieldId = 110)

        InputHistoryRecordingEngine.onStartInput(context, ed)
        val lifecycleId = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("First word ", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        InputHistoryRecordingEngine.onKeystroke("second word ", context)
        InputHistoryRecordingEngine.commitSnapshotRow(context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = onDbThread { InputHistoryDatabase.getInstance(context).inputHistoryDao().getSessionsByLifecycleId(lifecycleId) }
        assertEquals("Single lifecycle must produce exactly one canonical Room row", 1, rows.size)
        assertEquals("First word second word ", rows[0].final_text)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, rows[0].status)
    }

    @Test
    fun test12_databaseAndDiagnosticsRecoveryAfterRestart() {
        InputHistoryRecordingEngine.isTestMode = false
        CaptureDiagnostics.init(context)
        val ed = editor(pkg = TEST_APP_A, fieldId = 120)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Persisted across restart", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))
        assertTrue(CaptureDiagnostics.flushPersistence(3000L))

        // Simulate restart for both DB and Diagnostics
        InputHistoryDatabase.destroyInstance()
        CaptureDiagnostics.resetMemoryForRestartTest()
        CaptureDiagnostics.init(context)

        val rows = onDbThread { InputHistoryDatabase.getInstance(context).inputHistoryDao().getAllSessionsList() }
        assertEquals(1, rows.size)
        assertEquals("Persisted across restart", rows[0].final_text)

        val diagEvents = CaptureDiagnostics.snapshot()
        assertTrue("Diagnostics must reload from bounded local file after restart", diagEvents.any { it.eventType == "session_started" })
        assertTrue("Diagnostics must reload session_closed event", diagEvents.any { it.eventType == "session_closed" })
    }

    @Test
    fun test13_longSyntheticTypingSession_triggersCheckpointsAndMatchesShadow() {
        val checkpoints = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onCheckpointSavedForTest = { s, _ -> checkpoints.add(s) }

        val ed = editor(pkg = TEST_APP_A, fieldId = 130)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        val longText = "abcdefghij".repeat(9) + "12345" // 95 chars -> >= 3 checkpoints (every 30 chars)
        longText.forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }

        assertEquals(longText, InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue("Expected at least 3 periodic checkpoints during 95-char typing", checkpoints.size >= 3)
    }

    @Test
    fun test14_repeatedPasteAutocorrectCursorAndSelectionReplacement() {
        val ed = editor(pkg = TEST_APP_A, fieldId = 140)
        InputHistoryRecordingEngine.onStartInput(context, ed)

        InputHistoryRecordingEngine.onExternalInsert(context, "PasteOne ")
        InputHistoryRecordingEngine.onKeystroke("teh", context)
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 3, "the")
        InputHistoryRecordingEngine.onExternalInsert(context, " PasteTwo")
        assertEquals("PasteOne the PasteTwo", InputHistoryRecordingEngine.getLiveShadowText())

        // Move cursor to index 9 (before "the") and insert "NEW "
        InputHistoryRecordingEngine.onCursorMoved(9)
        InputHistoryRecordingEngine.onKeystroke("NEW ", context)
        assertEquals("PasteOne NEW the PasteTwo", InputHistoryRecordingEngine.getLiveShadowText())

        // Select/replace "NEW" (3 chars before cursor minus trailing space)
        InputHistoryRecordingEngine.onCursorMoved(12)
        InputHistoryRecordingEngine.onSelectionReplaced(context, 3, "OLD")
        assertEquals("PasteOne OLD the PasteTwo", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun test15_diagnosticsPrivacyAndRequiredMetadata() {
        val ed = editor(pkg = TEST_APP_A, fieldId = 150, imeOptions = EditorInfo.IME_ACTION_SEND)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke(SYNTHETIC_SECRET_CANARY, context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        // Password field must also be excluded from diagnostics text
        val passEd = editor(
            pkg = TEST_APP_A,
            fieldId = 151,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        InputHistoryRecordingEngine.onStartInput(context, passEd)
        InputHistoryRecordingEngine.onKeystroke(SYNTHETIC_PASSWORD_CANARY, context)

        assertTrue(CaptureDiagnostics.flushPersistence(3000L))
        assertTrue(AppLogManager.flushPendingWrites(3000L))

        val events = CaptureDiagnostics.snapshot()
        assertTrue(events.isNotEmpty())
        val seqs = events.map { it.sequenceNumber }
        assertTrue("Sequence numbers must be strictly increasing", seqs.zipWithNext().all { (a, b) -> b > a })
        assertTrue("Monotonic timestamps must be positive", events.all { it.monotonicTimestampMs > 0L })

        val report = CaptureDiagnostics.formatReport()
        assertFalse("CaptureDiagnostics must NEVER leak typed message text", report.contains(SYNTHETIC_SECRET_CANARY))
        assertFalse("CaptureDiagnostics must NEVER leak password text", report.contains(SYNTHETIC_PASSWORD_CANARY))

        val appLogs = AppLogManager.getFormattedLogs()
        assertFalse("AppLogManager must NEVER leak typed message text", appLogs.contains(SYNTHETIC_SECRET_CANARY))
        assertFalse("AppLogManager must NEVER leak password text", appLogs.contains(SYNTHETIC_PASSWORD_CANARY))
    }

    @Test
    fun test16_externalFieldClearRotatesLifecycleId_doesNotOverwritePriorDraft() {
        InputHistoryRecordingEngine.isTestMode = false
        val ed = editor(pkg = TEST_APP_A, fieldId = 160)

        InputHistoryRecordingEngine.onStartInput(context, ed)
        val firstLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("First saved draft", context)

        InputHistoryRecordingEngine.onShadowDrift("", "First saved draft", context)
        val secondLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals("External clear must rotate lifecycle ID", firstLifecycle, secondLifecycle)

        InputHistoryRecordingEngine.onKeystroke("Second distinct draft", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = onDbThread { InputHistoryDatabase.getInstance(context).inputHistoryDao().getAllSessionsList() }
        assertEquals("Both drafts must survive as separate rows", 2, rows.size)
        val texts = rows.map { it.final_text }.toSet()
        assertTrue(texts.contains("First saved draft"))
        assertTrue(texts.contains("Second distinct draft"))
    }
}

package org.fossify.keyboard

import android.content.Context
import android.database.sqlite.SQLiteException
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.ReasonCode
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic Room-backed regression tests for rapid session switching (A -> B -> A, etc.)
 * using controlled synthetic test packages and synchronization barriers (zero arbitrary sleeps).
 */
@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class RapidSessionSwitchingTest {

    private companion object {
        const val APP_A = "org.fossify.keyboard.testapp.alpha"
        const val APP_B = "org.fossify.keyboard.testapp.beta"
        const val APP_C = "org.fossify.keyboard.testapp.gamma"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        setDatabaseInstance(db)

        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)

        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L

        Config.newInstance(context).apply {
            recordInputHistory = true
            blockedHistoryPackages = mutableSetOf()
        }
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.flushPendingDbWrites(5000L)
        InputHistoryRecordingEngine.resetForTests()
        setDatabaseInstance(prevDb)
        db.close()
        CaptureDiagnostics.clear(clearDisk = true)
    }

    private fun setDatabaseInstance(instance: Any?) {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        if (prevDb == null && instance === db) {
            prevDb = dbField.get(null)
        }
        dbField.set(null, instance)
    }

    private fun editor(
        pkg: String,
        fieldId: Int,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        imeOptions: Int = EditorInfo.IME_ACTION_SEND
    ): EditorInfo = EditorInfo().apply {
        this.packageName = pkg
        this.fieldId = fieldId
        this.inputType = inputType
        this.imeOptions = imeOptions
    }

    private fun nullTextInputConnection(): InputConnection = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader,
        arrayOf(InputConnection::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getTextBeforeCursor", "getTextAfterCursor", "getSelectedText" -> null
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        }
    } as InputConnection

    private fun assertNoRawTextInDiagnostics(vararg forbidden: String) {
        val report = CaptureDiagnostics.formatReport()
        for (token in forbidden) {
            assertFalse("Diagnostics must never contain typed text '$token'", report.contains(token))
        }
    }

    // 1. A -> B: N1..N5 then N6..N10
    @Test
    fun rapidSwitch_A_to_B_N1toN5_then_N6toN10_preservesBothCompleteSessionsInRoom() {
        val edA = editor(APP_A, 1001)
        val edB = editor(APP_B, 2001)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)

        // Immediate switch to B without onFinishInput
        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        val rowA = rows.firstOrNull { it.lifecycle_id == lifeA }
        val rowB = rows.firstOrNull { it.lifecycle_id == lifeB }
        assertNotNull(rowA)
        assertNotNull(rowB)
        assertNotEquals(lifeA, lifeB)
        assertEquals(APP_A, rowA!!.app_package)
        assertEquals("N1 N2 N3 N4 N5", rowA.final_text)
        assertEquals(APP_B, rowB!!.app_package)
        assertEquals("N6 N7 N8 N9 N10", rowB.final_text)

        val reasons = CaptureDiagnostics.snapshot().mapNotNull { it.decisionReason }.toSet()
        assertTrue(reasons.contains(ReasonCode.SESSION_START_REQUESTED))
        assertTrue(reasons.contains(ReasonCode.SESSION_INITIALIZED))
        assertTrue(reasons.contains(ReasonCode.SESSION_SWITCH_STARTED))
        assertTrue(reasons.contains(ReasonCode.SESSION_SWITCH_COMPLETED))
        assertTrue(reasons.contains(ReasonCode.OLD_SESSION_SAVE_QUEUED))
        assertTrue(reasons.contains(ReasonCode.OLD_SESSION_SAVE_COMPLETED))
        assertNoRawTextInDiagnostics("N1", "N5", "N6", "N10")
    }

    // 2. A -> B -> A (fresh empty A on return)
    @Test
    fun rapidSwitch_A_to_B_to_A_freshReturn_createsThreeIndependentRows() {
        val edA = editor(APP_A, 1002)
        val edB = editor(APP_B, 2002)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA1 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)

        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)

        InputHistoryRecordingEngine.onStartInput(context, edA, initialFieldText = "")
        val lifeA2 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N11 N12", context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(3, rows.size)
        assertEquals(setOf(lifeA1, lifeB, lifeA2), rows.map { it.lifecycle_id }.toSet())
        assertEquals("N1 N2 N3 N4 N5", rows.first { it.lifecycle_id == lifeA1 }.final_text)
        assertEquals("N6 N7 N8 N9 N10", rows.first { it.lifecycle_id == lifeB }.final_text)
        assertEquals("N11 N12", rows.first { it.lifecycle_id == lifeA2 }.final_text)
    }

    // 3. A -> B -> C -> A
    @Test
    fun rapidSwitch_A_to_B_to_C_to_A_preservesDistinctAttributionAndRows() {
        val edA = editor(APP_A, 1003)
        val edB = editor(APP_B, 2003)
        val edC = editor(APP_C, 3003)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA1 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Alpha1", context)

        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Beta1", context)

        InputHistoryRecordingEngine.onStartInput(context, edC)
        val lifeC = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Gamma1", context)

        InputHistoryRecordingEngine.onStartInput(context, edA, initialFieldText = "")
        val lifeA2 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Alpha2", context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(4, rows.size)
        assertEquals(APP_A, rows.first { it.lifecycle_id == lifeA1 }.app_package)
        assertEquals(APP_B, rows.first { it.lifecycle_id == lifeB }.app_package)
        assertEquals(APP_C, rows.first { it.lifecycle_id == lifeC }.app_package)
        assertEquals(APP_A, rows.first { it.lifecycle_id == lifeA2 }.app_package)
    }

    // 4. Repeated rapid switching (20 cycles = 40 sessions)
    @Test
    fun repeatedRapidSwitching_20Cycles_zeroDuplicatesZeroLostText() {
        val expected = mutableListOf<Triple<String, String, String>>()
        for (cycle in 0 until 20) {
            val edA = editor(APP_A, 1100 + cycle)
            InputHistoryRecordingEngine.onStartInput(context, edA)
            val lifeA = InputHistoryRecordingEngine.currentLifecycleId
            val textA = "A_C${cycle}_N1..N5"
            InputHistoryRecordingEngine.onKeystroke(textA, context)
            expected.add(Triple(lifeA, APP_A, textA))

            val edB = editor(APP_B, 2100 + cycle)
            InputHistoryRecordingEngine.onStartInput(context, edB)
            val lifeB = InputHistoryRecordingEngine.currentLifecycleId
            val textB = "B_C${cycle}_N6..N10"
            InputHistoryRecordingEngine.onKeystroke(textB, context)
            expected.add(Triple(lifeB, APP_B, textB))
        }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals("Every switch must produce exactly one Room row", 40, rows.size)
        val byLife = rows.associateBy { it.lifecycle_id }
        for ((life, pkg, text) in expected) {
            val row = byLife[life]
            assertNotNull("Missing session for $life", row)
            assertEquals(pkg, row!!.app_package)
            assertEquals(text, row.final_text)
        }
    }

    // 5. Switching while a DB write (checkpoint) is pending
    @Test
    fun switchingWhileDbWritePending_oldWritePersistsWithoutMutatingNewSession() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockedOnce = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "save_checkpoint" && blockedOnce.compareAndSet(false, true)) {
                entered.countDown()
                assertTrue("Timed out waiting to release checkpoint barrier", release.await(5, TimeUnit.SECONDS))
            }
            block()
        }

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1201))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        assertTrue(CaptureDiagnostics.snapshot().any { it.decisionReason == ReasonCode.CHECKPOINT_PENDING })
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        // Switch immediately to B while A's checkpoint is paused mid-flight
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2201))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        release.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("N1 N2 N3 N4 N5", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("N6 N7 N8 N9 N10", rows.first { it.lifecycle_id == lifeB }.final_text)
    }

    // 6. Switching while a snapshot is pending
    @Test
    fun switchingWhileSnapshotPending_preservesBothSessionsCleanly() {
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 60_000L
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1202))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("DraftA", context)
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = false, expectedPackage = APP_A)

        // Immediately switch to B before delayed snapshot fires
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2202))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("DraftB", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("DraftA", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("DraftB", rows.first { it.lifecycle_id == lifeB }.final_text)
    }

    // 7. Switching while deletion history is pending (NO duplicate DeletionEvent rows!)
    @Test
    fun switchingWhileDeletionsPending_attachesDeletionsOnceWithoutDuplicates() {
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1203))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("helloX", context)
        InputHistoryRecordingEngine.onBackspace(context) // deletes 'X'
        InputHistoryRecordingEngine.onExternalInsert(context, "!")
        InputHistoryRecordingEngine.onCursorMoved(2)
        InputHistoryRecordingEngine.onBackspace(context) // deletes 'e'

        // Immediately switch to B and delete a different char
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2203))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("worldZ", context)
        InputHistoryRecordingEngine.onBackspace(context) // deletes 'Z'
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val rowA = rows.first { it.lifecycle_id == lifeA }
        val rowB = rows.first { it.lifecycle_id == lifeB }

        val delsA = db.deletionEventDao().getDeletionsForSession(rowA.id)
        val delsB = db.deletionEventDao().getDeletionsForSession(rowB.id)

        assertEquals("Session A must contain exactly 2 deletion events without duplication", 2, delsA.size)
        assertEquals(listOf("e", "X"), delsA.map { it.char_or_word })
        assertEquals("Session B must contain exactly 1 deletion event without duplication", 1, delsB.size)
        assertEquals(listOf("Z"), delsB.map { it.char_or_word })
    }

    // 8. Switching after an InputConnection failure
    @Test
    fun switchingAfterInputConnectionFailure_doesNotCorruptNextSession() {
        val edA = editor(APP_A, 1204)
        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2", context)
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, nullTextInputConnection())
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2204))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("N1 N2", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("N6 N7", rows.first { it.lifecycle_id == lifeB }.final_text)
        assertTrue(CaptureDiagnostics.snapshot().any { it.decisionReason == ReasonCode.INPUT_CONNECTION_UNAVAILABLE })
    }

    // 9. Returning to a previous field with its existing draft text
    @Test
    fun returningToPreviousFieldWithDraft_resumesOriginalLifecycleWithoutTouchingB() {
        val edA = editor(APP_A, 1205)
        val edB = editor(APP_B, 2205)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)

        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)

        // Return to field A where draft "N1 N2 N3 N4 N5" is still present
        InputHistoryRecordingEngine.onStartInput(context, edA, initialFieldText = "N1 N2 N3 N4 N5")
        assertEquals(lifeA, InputHistoryRecordingEngine.currentLifecycleId)
        InputHistoryRecordingEngine.onKeystroke(" extra", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals("N1 N2 N3 N4 N5 extra", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("N6 N7 N8 N9 N10", rows.first { it.lifecycle_id == lifeB }.final_text)
    }

    // 10. Old DB callback completing after new session begins emits SESSION_ID_MISMATCH
    @Test
    fun oldDbCallbackCompletingAfterNewSession_emitsMismatchAndIsolatesState() {
        val aStarted = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val intercepted = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "close_session" && intercepted.compareAndSet(false, true)) {
                aStarted.countDown()
                assertTrue(releaseA.await(5, TimeUnit.SECONDS))
            }
            block()
        }

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1206))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("OldAlpha", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(aStarted.await(5, TimeUnit.SECONDS))

        // Start active session B and write checkpoint while A's close_session is still paused
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2206))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("NewBeta", context)
        val rowIdBeforeRelease = InputHistoryRecordingEngine.currentSessionRowId

        releaseA.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        assertEquals(lifeB, InputHistoryRecordingEngine.currentLifecycleId)
        assertEquals(rowIdBeforeRelease, InputHistoryRecordingEngine.currentSessionRowId)
        assertEquals("NewBeta", InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue(
            "Stale completion must emit SESSION_ID_MISMATCH",
            CaptureDiagnostics.snapshot().any { it.decisionReason == ReasonCode.SESSION_ID_MISMATCH }
        )

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))
        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals("OldAlpha", rows.first { it.lifecycle_id == lifeA }.final_text)
        assertEquals("NewBeta", rows.first { it.lifecycle_id == lifeB }.final_text)
    }

    // 11. Repeated session close callbacks do not duplicate rows or overwrite newer metadata
    @Test
    fun repeatedSessionCloseCallbacks_doNotDuplicateRowsOrOverwriteNewerMetadata() {
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1207))
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("SingleA", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = false, expectedPackage = APP_A)
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true, expectedPackage = APP_A)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rowsA = db.inputHistoryDao().getAllSessionsList().filter { it.lifecycle_id == lifeA }
        assertEquals(1, rowsA.size)
        assertEquals("SingleA", rowsA.first().final_text)
    }

    // 12. Database failure during switching logs SAVE_FAILED while next session persists cleanly
    @Test
    fun databaseFailureDuringSwitch_nextSessionPersistsCleanlyAndLogsSaveFailed() {
        val failOnce = AtomicBoolean(false)
        val closeCount = AtomicInteger(0)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "close_session" && closeCount.incrementAndGet() == 1 && failOnce.compareAndSet(false, true)) {
                throw SQLiteException("Simulated switch write failure")
            }
            block()
        }

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1208))
        InputHistoryRecordingEngine.onKeystroke("WillFailA", context)

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2208))
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("HealthyB", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val rowB = rows.firstOrNull { it.lifecycle_id == lifeB }
        assertNotNull("Session B must persist cleanly despite A write failure", rowB)
        assertEquals("HealthyB", rowB!!.final_text)
        assertTrue(CaptureDiagnostics.snapshot().any { it.decisionReason == ReasonCode.SAVE_FAILED })
    }

    // 13. Clear-and-retype after switching: different field in same app never steals old lifecycle
    @Test
    fun clearAndRetypeAfterSwitch_differentFieldInSameAppDoesNotMergeLifecycle() {
        val edA1 = editor(APP_A, 1209)
        val edA2 = editor(APP_A, 1210)

        InputHistoryRecordingEngine.onStartInput(context, edA1)
        val lifeA1 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("ClearedText", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)

        // Switching to a DIFFERENT field in the same app must allocate a fresh lifecycle
        InputHistoryRecordingEngine.onStartInput(context, edA2, initialFieldText = "")
        val lifeA2 = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals("Different field in same app must not inherit cleared lifecycle", lifeA1, lifeA2)
        InputHistoryRecordingEngine.onKeystroke("ClearedText", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertEquals(setOf(lifeA1, lifeA2), rows.map { it.lifecycle_id }.toSet())
    }

    // 14. Repeated identical text in independent sessions create distinct lifecycle rows
    @Test
    fun repeatedIdenticalTextInIndependentSessions_createDistinctLifecycleRows() {
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1211))
        val life1 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Same message", context)

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2211))
        val life2 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Same message", context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(2, rows.size)
        assertNotEquals(life1, life2)
        assertEquals("Same message", rows.first { it.lifecycle_id == life1 }.final_text)
        assertEquals("Same message", rows.first { it.lifecycle_id == life2 }.final_text)
    }

    // 15. Accessibility disabled vs enabled: IME records its own accepted input independently
    @Test
    fun accessibilityDisabledVsEnabled_imeRecordsAcceptedInputIndependently() {
        // Phase 1: Accessibility disabled
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1212))
        val lifeNoAccA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2212))
        val lifeNoAccB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        // Phase 2: Accessibility connected, IME still handles uncoordinated/accepted input independently
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_A, 1213), isCoordinatedAccessibility = false)
        val lifeAccA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N1 N2 N3 N4 N5", context)

        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2213), isCoordinatedAccessibility = false)
        val lifeAccB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("N6 N7 N8 N9 N10", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(4, rows.size)
        assertEquals("N1 N2 N3 N4 N5", rows.first { it.lifecycle_id == lifeNoAccA }.final_text)
        assertEquals("N6 N7 N8 N9 N10", rows.first { it.lifecycle_id == lifeNoAccB }.final_text)
        assertEquals("N1 N2 N3 N4 N5", rows.first { it.lifecycle_id == lifeAccA }.final_text)
        assertEquals("N6 N7 N8 N9 N10", rows.first { it.lifecycle_id == lifeAccB }.final_text)
    }
}

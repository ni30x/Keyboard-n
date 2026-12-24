package org.fossify.keyboard

import android.content.Context
import android.database.sqlite.SQLiteException
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.AppLogManager
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.DeletionSpanVerifier
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine.PendingImeEdit
import org.fossify.keyboard.helpers.RecentPackageRing
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.services.SimpleKeyboardIME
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
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class RecordingEngineRepairTest {

    private companion object {
        const val TEST_APP_A = "org.fossify.keyboard.testapp.alpha"
        const val TEST_APP_B = "org.fossify.keyboard.testapp.beta"
        const val PRIVACY_CANARY = "CANARY_98f3a1_SYNTH"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ShadowLog.clear()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        setDatabaseInstance(db)

        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)
        AppLogManager.init(context)
        AppLogManager.clearLogs()

        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.testBlockedPackages = emptySet()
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
        InputHistoryRecordingEngine.flushPendingDbWrites(3000L)
        InputHistoryRecordingEngine.testBlockedPackages = emptySet()
        InputHistoryRecordingEngine.resetForTests()
        setDatabaseInstance(prevDb)
        db.close()
        CaptureDiagnostics.clear(clearDisk = true)
        AppLogManager.clearLogs()
        ShadowLog.clear()
    }

    private fun setDatabaseInstance(instance: Any?) {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        if (prevDb == null && instance === db) {
            prevDb = dbField.get(null)
        }
        dbField.set(null, instance)
    }

    private fun getPrivateLongField(name: String): Long {
        val f = InputHistoryRecordingEngine::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.getLong(InputHistoryRecordingEngine)
    }

    private fun getPrivateBooleanField(name: String): Boolean {
        val f = InputHistoryRecordingEngine::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.getBoolean(InputHistoryRecordingEngine)
    }

    private fun getCachedLifecycleIds(): Set<String> {
        val cacheField = InputHistoryRecordingEngine::class.java.getDeclaredField("fieldLifecycleCache")
        cacheField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = cacheField.get(InputHistoryRecordingEngine) as Map<String, Any>
        return synchronized(map) {
            map.values.mapNotNull { entry ->
                val lf = entry.javaClass.getDeclaredField("lifecycleId")
                lf.isAccessible = true
                lf.get(entry) as? String
            }.toSet()
        }
    }

    private fun editor(
        pkg: String = TEST_APP_A,
        fieldId: Int = 2001,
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

    private fun mockInputConnection(textProvider: () -> CharSequence): InputConnection {
        return Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getTextBeforeCursor" -> {
                    val n = (args?.getOrNull(0) as? Int) ?: 2000
                    val full = textProvider()
                    if (full.length <= n) full else full.subSequence(full.length - n, full.length)
                }
                "getTextAfterCursor" -> ""
                "getSelectedText" -> null
                "performEditorAction", "sendKeyEvent", "commitText", "deleteSurroundingText" -> true
                "beginBatchEdit", "endBatchEdit", "finishComposingText" -> true
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as InputConnection
    }

    @Test
    fun backspaceAtCursorZero_doesNotDeleteTrailingCharacter() {
        val ed = editor(fieldId = 101)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("ABCDE", context)
        InputHistoryRecordingEngine.onCursorMoved(0)

        InputHistoryRecordingEngine.onBackspace(context)

        assertEquals("ABCDE", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(5, InputHistoryRecordingEngine.charCounter)
        assertEquals(5, InputHistoryRecordingEngine.getLiveIndicesCountForTest())
        assertEquals(0, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
    }

    @Test
    fun backspaceAtPositionOneAndMiddle_deletesExactCharacter() {
        val ed = editor(fieldId = 102)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("ABCDE", context)

        InputHistoryRecordingEngine.onCursorMoved(2) // AB|CDE
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("ACDE", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(4, InputHistoryRecordingEngine.getLiveIndicesCountForTest())

        InputHistoryRecordingEngine.onCursorMoved(1) // A|CDE
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("CDE", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(3, InputHistoryRecordingEngine.getLiveIndicesCountForTest())
        assertEquals(2, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
    }

    @Test
    fun backspaceWithCursorPositiveButNoLiveCharsBeforeCursor_doesNotDeleteEnd() {
        val ed = editor(fieldId = 103)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("ABCDE", context)

        // Delete 'A' at index 0 -> buffer becomes "[A]BCDE" and cursor stays at buffer pos 1 / live pos 0
        InputHistoryRecordingEngine.onCursorMoved(1)
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("BCDE", InputHistoryRecordingEngine.getLiveShadowText())

        // Second backspace with no live chars before cursor must NOT delete 'E'
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("BCDE", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(4, InputHistoryRecordingEngine.getLiveIndicesCountForTest())
        assertEquals(1, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
    }

    @Test
    fun wordDeletion_guardsCursorZeroNonPositiveCountAndClampsActualCount() {
        val ed = editor(fieldId = 104)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("hello world", context)

        // Non-positive count -> no-op
        InputHistoryRecordingEngine.onWordDeleted(context, 0)
        InputHistoryRecordingEngine.onWordDeleted(context, -3)
        assertEquals("hello world", InputHistoryRecordingEngine.getLiveShadowText())

        // Cursor at 0 -> no-op (must NOT delete end)
        InputHistoryRecordingEngine.onCursorMoved(0)
        InputHistoryRecordingEngine.onWordDeleted(context, 5)
        assertEquals("hello world", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(0, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())

        // Cursor at 2 ("he|llo world"), request deleting 5 chars -> deletes only "he" (actual count 2)
        InputHistoryRecordingEngine.onCursorMoved(2)
        InputHistoryRecordingEngine.onWordDeleted(context, 5)
        assertEquals("llo world", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(9, InputHistoryRecordingEngine.getLiveIndicesCountForTest())
        assertEquals(9, InputHistoryRecordingEngine.charCounter)
        assertEquals(1, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())

        // Repeat word delete with 0 live chars before cursor -> must NOT delete trailing 'd'
        InputHistoryRecordingEngine.onWordDeleted(context, 3)
        assertEquals("llo world", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(9, InputHistoryRecordingEngine.charCounter)
        assertEquals(1, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
    }

    @Test
    fun emojiSurrogatePair_deletedAtomicallyByBackspaceAndWordDelete() {
        val emoji = "\uD83D\uDE00" // 😀
        val ed1 = editor(fieldId = 105)
        InputHistoryRecordingEngine.onStartInput(context, ed1)
        InputHistoryRecordingEngine.onKeystroke("hi$emoji!", context)
        // Live positions: h(0) i(1) hiSurr(2) loSurr(3) !(4)
        InputHistoryRecordingEngine.onCursorMoved(4) // hi😀|!
        InputHistoryRecordingEngine.onBackspace(context)
        val afterBackspace = InputHistoryRecordingEngine.getLiveShadowText()
        assertEquals("hi!", afterBackspace)
        assertFalse(afterBackspace.any { Character.isSurrogate(it) })

        val ed2 = editor(fieldId = 106)
        InputHistoryRecordingEngine.onStartInput(context, ed2)
        InputHistoryRecordingEngine.onKeystroke("hi$emoji!", context)
        // Delete 1 UTF-16 unit ending at low surrogate -> must expand to include high surrogate
        InputHistoryRecordingEngine.onCursorMoved(4)
        InputHistoryRecordingEngine.onWordDeleted(context, 1)
        val afterWordDelete = InputHistoryRecordingEngine.getLiveShadowText()
        assertEquals("hi!", afterWordDelete)
        assertFalse(afterWordDelete.any { Character.isSurrogate(it) })
    }

    @Test
    fun discardedSession_isNeverReusedWhenRetypingSameField() {
        InputHistoryRecordingEngine.isTestMode = false
        val ed = editor(fieldId = 107)

        InputHistoryRecordingEngine.onStartInput(context, ed)
        val firstLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("ABCDE", context)
        repeat(5) { InputHistoryRecordingEngine.onBackspace(context) }
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val afterDiscard = db.inputHistoryDao().getAllSessionsList()
        assertTrue(
            "Cleared session should be finalized as STATUS_DISCARDED",
            afterDiscard.any { it.lifecycle_id == firstLifecycle && it.status == InputHistoryRecordingEngine.STATUS_DISCARDED }
        )

        // Retyping in the exact same field must start a brand-new lifecycle_id
        InputHistoryRecordingEngine.onKeystroke("XYZ", context)
        val secondLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals("Discarded session lifecycle must not be reused", firstLifecycle, secondLifecycle)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val discardedRow = rows.firstOrNull { it.lifecycle_id == firstLifecycle }
        val newRow = rows.firstOrNull { it.lifecycle_id == secondLifecycle }
        assertNotNull(discardedRow)
        assertNotNull(newRow)
        assertEquals(InputHistoryRecordingEngine.STATUS_DISCARDED, discardedRow?.status)
        assertEquals("XYZ", newRow?.final_text)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, newRow?.status)

        assertFalse(
            "isDraftOrEditableLifecycleMatch must return false for STATUS_DISCARDED",
            InputHistoryRecordingEngine.isDraftOrEditableLifecycleMatch(
                InputHistoryRecordingEngine.STATUS_DISCARDED,
                "ABCDE",
                "ABCDE"
            )
        )
    }

    @Test
    fun staleDbCallbackAfterShadowDriftRotation_successPath_doesNotCorruptNewLifecycle() {
        InputHistoryRecordingEngine.isTestMode = false
        val aStarted = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val checkpointCount = AtomicInteger(0)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "save_checkpoint" && checkpointCount.incrementAndGet() == 1) {
                aStarted.countDown()
                assertTrue("Timed out waiting to release stale checkpoint A", releaseA.await(3, TimeUnit.SECONDS))
            }
            block()
        }

        val ed = editor(fieldId = 108)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        val lifecycleA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Session A draft", context)
        val tokenBeforeDrift = getPrivateLongField("activeSessionToken")

        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        assertTrue("Expected checkpoint A to begin on DB thread", aStarted.await(3, TimeUnit.SECONDS))

        // Rotate lifecycle while A's checkpoint is paused mid-flight
        InputHistoryRecordingEngine.onShadowDrift("", "Session A draft", context)
        val lifecycleB = InputHistoryRecordingEngine.currentLifecycleId
        val tokenAfterDrift = getPrivateLongField("activeSessionToken")
        assertNotEquals(lifecycleA, lifecycleB)
        assertTrue("activeSessionToken must increment on shadow drift rotation", tokenAfterDrift > tokenBeforeDrift)

        InputHistoryRecordingEngine.onKeystroke("Session B draft", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)

        // Now allow stale checkpoint A to finish, followed by B
        releaseA.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val rowA = rows.firstOrNull { it.lifecycle_id == lifecycleA }
        val rowB = rows.firstOrNull { it.lifecycle_id == lifecycleB }
        assertNotNull("Session A checkpoint should still be persisted", rowA)
        assertNotNull("Session B checkpoint should be persisted independently", rowB)
        assertNotEquals(rowA!!.id, rowB!!.id)
        assertEquals("Session A draft", rowA.final_text)
        assertEquals("Session B draft", rowB.final_text)
        assertEquals(rowB.id, InputHistoryRecordingEngine.currentSessionRowId)
        assertTrue(getCachedLifecycleIds().contains(lifecycleB))
    }

    @Test
    fun staleDbCallbackAfterShadowDriftRotation_failurePath_doesNotCorruptNewLifecycle() {
        InputHistoryRecordingEngine.isTestMode = false
        val aStarted = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val failedOnce = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "save_checkpoint" && failedOnce.compareAndSet(false, true)) {
                aStarted.countDown()
                assertTrue(releaseA.await(3, TimeUnit.SECONDS))
                throw SQLiteException("Simulated stale write failure for lifecycle A")
            }
            block()
        }

        val ed = editor(fieldId = 109)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        val lifecycleA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Stale A payload", context)
        InputHistoryRecordingEngine.onCursorMoved(4)
        InputHistoryRecordingEngine.onBackspace(context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        assertTrue(aStarted.await(3, TimeUnit.SECONDS))

        // Rotate lifecycle to B while A is paused
        InputHistoryRecordingEngine.onShadowDrift("", InputHistoryRecordingEngine.getLiveShadowText(), context)
        val lifecycleB = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals(lifecycleA, lifecycleB)

        InputHistoryRecordingEngine.onKeystroke("Healthy B payload", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)
        val bTimestampBeforeFlush = getPrivateLongField("lastCheckpointTimestamp")

        // Release A so it throws SQLiteException after B is already active
        releaseA.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val rowB = rows.firstOrNull { it.lifecycle_id == lifecycleB }
        assertNotNull("Session B must persist cleanly despite A failing", rowB)
        assertEquals("Healthy B payload", rowB?.final_text)
        assertEquals(rowB?.id, InputHistoryRecordingEngine.currentSessionRowId)
        assertFalse(
            "Stale failure from A must not flip needsDeletionResync on clean session B",
            getPrivateBooleanField("needsDeletionResync")
        )
        assertEquals(
            "Stale failure from A must not roll back B's lastCheckpointTimestamp",
            bTimestampBeforeFlush,
            getPrivateLongField("lastCheckpointTimestamp")
        )
    }

    @Test
    fun closeSession_bumpsActiveSessionToken_andPreventsStaleCallbackMutation() {
        InputHistoryRecordingEngine.isTestMode = false
        val aCloseEntered = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val interceptClose = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "close_session" && interceptClose.compareAndSet(false, true)) {
                aCloseEntered.countDown()
                assertTrue(releaseClose.await(3, TimeUnit.SECONDS))
            }
            block()
        }

        val edA = editor(pkg = TEST_APP_A, fieldId = 110)
        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifecycleA = InputHistoryRecordingEngine.currentLifecycleId
        val tokenA = getPrivateLongField("activeSessionToken")
        InputHistoryRecordingEngine.onKeystroke("Closed alpha", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        val tokenAfterClose = getPrivateLongField("activeSessionToken")
        assertTrue("closeSession must increment activeSessionToken", tokenAfterClose > tokenA)
        assertTrue(aCloseEntered.await(3, TimeUnit.SECONDS))

        // Start session B while A's close_session DB task is still in-flight
        val edB = editor(pkg = TEST_APP_B, fieldId = 111)
        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifecycleB = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals(lifecycleA, lifecycleB)
        InputHistoryRecordingEngine.onKeystroke("Active beta", context)
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)

        releaseClose.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val rowA = rows.firstOrNull { it.lifecycle_id == lifecycleA }
        val rowB = rows.firstOrNull { it.lifecycle_id == lifecycleB }
        assertNotNull(rowA)
        assertNotNull(rowB)
        assertEquals(rowB!!.id, InputHistoryRecordingEngine.currentSessionRowId)
        assertEquals("Active beta", rowB.final_text)
    }

    @Test
    fun longExistingTextWindow_translatesAbsoluteCursorOffsetCorrectly() {
        val windowText = "a".repeat(2000)
        val ed = editor(fieldId = 112)

        InputHistoryRecordingEngine.onStartInput(
            context = context,
            attribute = ed,
            initialFieldText = windowText,
            initialCursorPos = 5000,
            windowStartOffset = 3000,
            isTruncatedWindow = true
        )

        assertEquals(3000, InputHistoryRecordingEngine.surroundingTextWindowOffset)
        assertTrue(InputHistoryRecordingEngine.isSurroundingTextTruncated)
        assertEquals(2000, InputHistoryRecordingEngine.cursorPosition)

        InputHistoryRecordingEngine.onCursorMoved(3500)
        assertEquals(500, InputHistoryRecordingEngine.cursorPosition)

        InputHistoryRecordingEngine.onKeystroke("Z", context)
        val live = InputHistoryRecordingEngine.getLiveShadowText()
        assertEquals(2001, live.length)
        assertEquals('Z', live[500])

        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals(windowText, InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun diagnosticPrivacyCanary_neverAppearsInLogcatOrDiagnosticsOrAppLogs() {
        val ed = editor(fieldId = 113)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke(PRIVACY_CANARY, context)
        InputHistoryRecordingEngine.recordAuditEvent("onKeystroke", PRIVACY_CANARY)
        InputHistoryRecordingEngine.onShadowDrift("", PRIVACY_CANARY, context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        CaptureDiagnostics.flushPersistence(2000L)

        val logcatEntries = ShadowLog.getLogs().filter { it.tag == "AuditEngine" || it.tag == "ShadowDrift" }
        assertTrue(
            "AuditEngine/ShadowDrift Logcat output must not contain raw typed text",
            logcatEntries.none { (it.msg ?: "").contains(PRIVACY_CANARY) }
        )

        val diagReport = CaptureDiagnostics.formatReport()
        assertFalse("CaptureDiagnostics report must not leak raw typed text", diagReport.contains(PRIVACY_CANARY))

        val diagFile = File(context.filesDir, "capture_diagnostics.jsonl")
        if (diagFile.exists()) {
            assertFalse("capture_diagnostics.jsonl must not leak raw typed text", diagFile.readText().contains(PRIVACY_CANARY))
        }

        val appLogs = AppLogManager.getFormattedLogs()
        assertFalse("AppLogManager logs must not leak raw typed text", appLogs.contains(PRIVACY_CANARY))
    }

    @Test
    fun rapidAppSwitchingAndNonSubmitImeActions_preserveDistinctSessions() {
        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val edA = editor(pkg = TEST_APP_A, fieldId = 120, imeOptions = EditorInfo.IME_ACTION_NEXT)
        val edB = editor(pkg = TEST_APP_B, fieldId = 121, imeOptions = EditorInfo.IME_ACTION_PREVIOUS)
        val edA2 = editor(pkg = TEST_APP_A, fieldId = 122, imeOptions = EditorInfo.IME_ACTION_SEND)

        InputHistoryRecordingEngine.onStartInput(context, edA)
        val lifeA1 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Alpha one", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "Alpha one" }, edA)

        InputHistoryRecordingEngine.onStartInput(context, edB)
        val lifeB = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Beta two", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "Beta two" }, edB)

        InputHistoryRecordingEngine.onStartInput(context, edA2)
        val lifeA2 = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Alpha final", context)
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "" }, edA2)

        assertNotEquals(lifeA1, lifeB)
        assertNotEquals(lifeB, lifeA2)
        assertNotEquals(lifeA1, lifeA2)
        assertEquals(3, closed.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, closed[0].status)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, closed[1].status)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closed[2].status)
    }

    @Test
    fun closeSession_outOfOrderCompletion_neverOverwritesNewerLastClosedMetadata() {
        val seqA = InputHistoryRecordingEngine.nextCloseSequenceForTest()
        val seqB = InputHistoryRecordingEngine.nextCloseSequenceForTest()
        assertTrue(seqB > seqA)

        val bCommitted = CountDownLatch(1)
        val aFinished = CountDownLatch(1)

        // Newer session B finishes first (STATUS_DISCARDED -> retry-eligible, sets lastTerminalRowId = 200)
        val threadB = Thread {
            InputHistoryRecordingEngine.recordLastClosedSessionForTest(
                closeSequence = seqB,
                sessionKey = "key_beta",
                rowId = 200L,
                endTimestamp = 2000L,
                effectiveFullText = "Beta newer",
                lifecycleId = "life_beta",
                status = InputHistoryRecordingEngine.STATUS_DISCARDED
            )
            bCommitted.countDown()
        }

        // Older session A finishes second (must NOT overwrite B's lastClosedSession* or lastTerminalRowId)
        val threadA = Thread {
            assertTrue(bCommitted.await(3, TimeUnit.SECONDS))
            InputHistoryRecordingEngine.recordLastClosedSessionForTest(
                closeSequence = seqA,
                sessionKey = "key_alpha",
                rowId = 100L,
                endTimestamp = 1000L,
                effectiveFullText = "Alpha older",
                lifecycleId = "life_alpha",
                status = InputHistoryRecordingEngine.STATUS_DISCARDED
            )
            aFinished.countDown()
        }

        threadA.start()
        threadB.start()
        assertTrue(aFinished.await(3, TimeUnit.SECONDS))
        threadA.join(2000L)
        threadB.join(2000L)

        assertEquals("key_beta", InputHistoryRecordingEngine.lastClosedSessionKey)
        assertEquals(200L, InputHistoryRecordingEngine.lastClosedSessionRowId)
        assertEquals(2000L, InputHistoryRecordingEngine.lastClosedSessionTimestamp)
        assertEquals("Beta newer", InputHistoryRecordingEngine.lastClosedSessionFinalText)
        assertEquals("life_beta", InputHistoryRecordingEngine.lastClosedSessionLifecycleId)
        assertEquals(200L, InputHistoryRecordingEngine.lastTerminalRowId)
    }

    @Test
    fun closeSession_delayedDbWriteAfterReset_persistsRowWithoutOverwritingResetMetadata() {
        InputHistoryRecordingEngine.isTestMode = false
        val closeEntered = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val intercepted = AtomicBoolean(false)

        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "close_session" && intercepted.compareAndSet(false, true)) {
                closeEntered.countDown()
                assertTrue(releaseClose.await(3, TimeUnit.SECONDS))
            }
            block()
        }

        val ed = editor(pkg = TEST_APP_A, fieldId = 130)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        val lifeA = InputHistoryRecordingEngine.currentLifecycleId
        InputHistoryRecordingEngine.onKeystroke("Delayed close payload", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_DISCARDED)

        assertTrue("Expected close_session DB task to start", closeEntered.await(3, TimeUnit.SECONDS))

        // Reset advances close sequence counters and clears in-memory metadata
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false

        // Release A's DB write: row must STILL persist, but reset metadata must NOT be overwritten
        releaseClose.countDown()
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        val persisted = rows.firstOrNull { it.lifecycle_id == lifeA }
        assertNotNull("Legitimate old-session DB write must still persist", persisted)
        assertEquals("Delayed close payload", persisted?.final_text)
        assertEquals(InputHistoryRecordingEngine.STATUS_DISCARDED, persisted?.status)

        assertEquals("", InputHistoryRecordingEngine.lastClosedSessionKey)
        assertEquals(0L, InputHistoryRecordingEngine.lastClosedSessionRowId)
        assertEquals("", InputHistoryRecordingEngine.lastClosedSessionLifecycleId)
        assertEquals(null, InputHistoryRecordingEngine.lastTerminalRowId)
    }

    @Test
    fun simpleKeyboardIme_debugLogs_neverLeakCanaryAndPreserveLengths() {
        ShadowLog.clear()
        val ime = SimpleKeyboardIME()

        // Inject synthetic canary into composingWord and invoke private logging methods
        val composingField = SimpleKeyboardIME::class.java.getDeclaredField("composingWord")
        composingField.isAccessible = true
        (composingField.get(ime) as StringBuilder).append(PRIVACY_CANARY)

        val showSuggestionsMethod = SimpleKeyboardIME::class.java.getDeclaredMethod("showSuggestions", List::class.java)
        showSuggestionsMethod.isAccessible = true
        try {
            showSuggestionsMethod.invoke(ime, listOf(PRIVACY_CANARY, "${PRIVACY_CANARY}_2"))
        } catch (_: Throwable) {
            // Expected UninitializedPropertyAccessException on unattached binding after Log.d
        }

        val handleAutoCorrectMethod = SimpleKeyboardIME::class.java.getDeclaredMethod(
            "handleSpaceAutoCorrection",
            InputConnection::class.java
        )
        handleAutoCorrectMethod.isAccessible = true
        try {
            handleAutoCorrectMethod.invoke(ime, mockInputConnection { PRIVACY_CANARY })
        } catch (_: Throwable) {
            // Expected when SuggestionEngine / binding are not initialized in unit test
        }

        val imeDebugLogs = ShadowLog.getLogs().filter { it.tag == "IME_DEBUG" }
        assertTrue("Expected IME_DEBUG diagnostic logs to be emitted", imeDebugLogs.isNotEmpty())
        assertTrue(
            "IME_DEBUG Logcat output must never contain raw composing/suggestion canary text",
            imeDebugLogs.none { (it.msg ?: "").contains(PRIVACY_CANARY) }
        )
        assertTrue(
            "IME_DEBUG should preserve suggestion count metadata",
            imeDebugLogs.any { (it.msg ?: "").contains("count=2") }
        )
        assertTrue(
            "IME_DEBUG should preserve word length metadata",
            imeDebugLogs.any { (it.msg ?: "").contains("wordLen=${PRIVACY_CANARY.length}") }
        )

        // Verify source-level removal so both DEBUG and RELEASE builds are safe
        val imeSourceFile = File("src/main/kotlin/org/fossify/keyboard/services/SimpleKeyboardIME.kt")
            .takeIf { it.exists() }
            ?: File("app/src/main/kotlin/org/fossify/keyboard/services/SimpleKeyboardIME.kt")
        assertTrue("SimpleKeyboardIME.kt must be readable for source check", imeSourceFile.exists())
        val imeDebugSourceLines = imeSourceFile.readLines().filter { it.contains("Log.d(\"IME_DEBUG\"") }
        val forbiddenInterpolations = listOf(
            "composingWord='",
            "\$codeChar",
            "'\$query'",
            "\$suggestions",
            "word='\$word'",
            "\$correction",
            "for '\$committed'",
            "\$nextWords"
        )
        for (line in imeDebugSourceLines) {
            for (forbidden in forbiddenInterpolations) {
                assertFalse("Forbidden raw text interpolation ($forbidden) found in: $line", line.contains(forbidden))
            }
        }
    }

    @Test
    fun externalInsertAtCursor_insertsAtCursorAndShiftsDeletionsAccurately() {
        val closedDeletions = mutableListOf<InputHistoryRecordingEngine.PendingDeletion>()
        var closedText = ""
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, dels ->
            closedText = s.final_text
            closedDeletions.addAll(dels)
        }

        val ed = editor(fieldId = 140)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Hello world", context)

        // Move cursor to "Hello |world" (index 6) and paste "beautiful "
        InputHistoryRecordingEngine.onCursorMoved(6)
        InputHistoryRecordingEngine.onExternalInsert(context, "beautiful ")

        assertEquals("Hello beautiful world", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(16, InputHistoryRecordingEngine.cursorPosition)

        // Delete 'd' at the end, then insert "very " before "beautiful" to verify deletion index shifting
        InputHistoryRecordingEngine.onCursorMoved(21)
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("Hello beautiful worl", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.onCursorMoved(6)
        InputHistoryRecordingEngine.onExternalInsert(context, "very ")
        assertEquals("Hello very beautiful worl", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        val events = closedDeletions.mapIndexed { idx, d ->
            DeletionEvent(
                id = (idx + 1).toLong(),
                session_id = 1L,
                char_or_word = d.char_or_word,
                position = d.position,
                deleted_at = d.deleted_at
            )
        }
        val verified = DeletionSpanVerifier.verify(closedText, events)
        assertEquals(1, verified.verifiedCount)
        assertEquals(0, verified.skippedCount)
        assertEquals("d", verified.verifiedSpans[0].event.char_or_word)
    }

    @Test
    fun inputConnectionFailures_preventPhantomRecordingAndHandleSelectionReplace() {
        val ime = SimpleKeyboardIME()
        val attachMethod = android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        attachMethod.invoke(ime, context)

        fun setFakeIc(ic: InputConnection?) {
            val imsClass = android.inputmethodservice.InputMethodService::class.java
            for (fieldName in listOf("mInputConnection", "mStartedInputConnection")) {
                try {
                    val f = imsClass.getDeclaredField(fieldName)
                    f.isAccessible = true
                    f.set(ime, ic)
                } catch (_: NoSuchFieldException) {
                }
            }
        }

        val ed = editor(pkg = TEST_APP_A, fieldId = 141)
        try {
            val f = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            f.isAccessible = true
            f.set(ime, ed)
        } catch (_: NoSuchFieldException) {
        }

        fun setTestSelection(start: Int, end: Int) {
            val ss = SimpleKeyboardIME::class.java.getDeclaredField("selectionStart").apply { isAccessible = true }
            val se = SimpleKeyboardIME::class.java.getDeclaredField("selectionEnd").apply { isAccessible = true }
            ss.setInt(ime, start)
            se.setInt(ime, end)
        }

        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Hello world", context)

        // 1. Null InputConnection -> no phantom recording
        setFakeIc(null)
        ime.onText("PHANTOM_TEXT")
        ime.onExternalInsert("PHANTOM_PASTE")
        assertEquals("Hello world", InputHistoryRecordingEngine.getLiveShadowText())

        // 2. InputConnection returning false -> no phantom recording
        setFakeIc(Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "commitText", "deleteSurroundingText" -> false
                "getTextBeforeCursor" -> "Hello world"
                "getTextAfterCursor" -> ""
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as InputConnection)
        ime.onText("REJECTED_TEXT")
        ime.onExternalInsert("REJECTED_PASTE")
        assertEquals("Hello world", InputHistoryRecordingEngine.getLiveShadowText())

        // 3. InputConnection returning true with active selection ("world" selected, 5 chars) -> replaces selection
        setTestSelection(6, 11)
        InputHistoryRecordingEngine.onCursorMoved(11)
        setFakeIc(Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getSelectedText" -> "world"
                "commitText", "deleteSurroundingText" -> true
                "getTextBeforeCursor" -> "Hello friend"
                "getTextAfterCursor" -> ""
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as InputConnection)
        ime.onExternalInsert("friend")
        assertEquals("Hello friend", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun onFieldOrSelectionUpdated_partialTruncatedBeforeSlice_doesNotInsertGarbage() {
        val ed = editor(fieldId = 142)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("0123456789", context) // 10 chars

        // Simulate cursor near start: textBefore="01" (len 2), textAfter="23456789..." (len 20) -> diff = 12 > textBefore.len (2)
        val ic = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getTextBeforeCursor" -> "01"
                "getTextAfterCursor" -> "23456789EXTRA_CHARS!"
                else -> null
            }
        } as InputConnection

        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, ic)
        assertEquals("0123456789", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun syntheticPerformance_appendMiddleInsertAndDelete_measured() {
        val ed = editor(fieldId = 143)
        InputHistoryRecordingEngine.onStartInput(context, ed)

        val t0 = System.nanoTime()
        repeat(1000) { InputHistoryRecordingEngine.onKeystroke('a', context = null) }
        val appendMs = (System.nanoTime() - t0) / 1_000_000.0

        val t1 = System.nanoTime()
        repeat(500) { idx ->
            InputHistoryRecordingEngine.onCursorMoved(500 + (idx % 2))
            InputHistoryRecordingEngine.onKeystroke("b", context = null)
        }
        val middleInsertMs = (System.nanoTime() - t1) / 1_000_000.0

        val t2 = System.nanoTime()
        repeat(200) { InputHistoryRecordingEngine.onBackspace(context) }
        val deleteMs = (System.nanoTime() - t2) / 1_000_000.0

        println("PERF_MEASURE append1000=${"%.2f".format(appendMs)}ms middleInsert500=${"%.2f".format(middleInsertMs)}ms delete200=${"%.2f".format(deleteMs)}ms")
        assertEquals(1300, InputHistoryRecordingEngine.charCounter)
    }

    @Test
    fun accessibilityReconciliation_staleSnapshot_preservesQueuedImeEdits() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_stale",
            currentText = "hi",
            selStart = 2,
            selEnd = 2,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            windowId = 50
        )
        assertEquals("hi", InputHistoryRecordingEngine.getLiveShadowText())

        val now = System.currentTimeMillis()
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 60_000L
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert(" there", now))
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Backspace(now + 10L))

        // Stale pre-edit snapshot arrives with "hi" — queued IME edits must remain intact
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_stale",
            newText = "hi",
            beforeTextHint = "hi",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 0,
            selStart = 2,
            selEnd = 2,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            windowId = 50
        )

        // Now Accessibility catches up with the exact final text "hi ther"
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_stale",
            newText = "hi ther",
            beforeTextHint = "hi",
            fromIndexHint = 2,
            removedCountHint = 0,
            addedCountHint = 5,
            selStart = 7,
            selEnd = 7,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            windowId = 50
        )

        assertEquals("hi ther", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(1, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
    }

    @Test
    fun accessibilityReconciliation_intermediatePrefix_replaysPrefixAndRetainsSuffix() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_prefix",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            windowId = 51
        )

        val now = System.currentTimeMillis()
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 60_000L
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("hi", now))
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("!", now + 10L))
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Backspace(now + 20L))

        // Accessibility reports only intermediate prefix "hi"
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_prefix",
            newText = "hi",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 2,
            selStart = 2,
            selEnd = 2,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER,
            windowId = 51
        )
        assertEquals("hi", InputHistoryRecordingEngine.getLiveShadowText())

        // Promote remaining suffix (["!", Backspace]) on disconnect — net text "hi" with confirmed deletion "!"
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        assertEquals("hi", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(1, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())
        assertTrue(
            "Expected IME_FALLBACK_USED diagnostic event on disconnect promotion",
            CaptureDiagnostics.snapshot().any { it.decisionReason == CaptureDiagnostics.ReasonCode.IME_FALLBACK_USED }
        )
    }

    @Test
    fun accessibilityDisconnectAndSameFieldRebind_promoteQueuedImeEdits() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        val ed = editor(pkg = TEST_APP_A, fieldId = 301)
        InputHistoryRecordingEngine.onStartInput(context, ed, isCoordinatedAccessibility = true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = TEST_APP_A,
            fieldKey = "field_rebind",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = CaptureDiagnostics.FieldClassification.MESSAGE_COMPOSER,
            windowId = 52
        )

        val now = System.currentTimeMillis()
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 60_000L
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("draft", now))
        assertEquals(0, InputHistoryRecordingEngine.charCounter)

        // Same-field rebind while charCounter == 0 must promote instead of dropping
        InputHistoryRecordingEngine.onStartInput(context, ed, isCoordinatedAccessibility = true)
        assertEquals("draft", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(5, InputHistoryRecordingEngine.charCounter)
        assertTrue(
            CaptureDiagnostics.snapshot().any { it.decisionReason == CaptureDiagnostics.ReasonCode.IME_FALLBACK_USED }
        )

        // Verify disconnect diagnostic code emitted too
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("!", now + 5L))
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        assertEquals("draft!", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun fullFieldClear_distinguishesUnknownClearSelectionDeleteAndSubmit() {
        val closed = mutableListOf<Pair<InputHistorySession, List<InputHistoryRecordingEngine.PendingDeletion>>>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, d -> closed.add(s to d) }
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        // 1. Full clear WITHOUT submit evidence and WITHOUT selection -> STATUS_CLEARED_UNKNOWN (never STATUS_SENT)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context, TEST_APP_A, "clear_unknown", "hello world", 11, 11, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 60
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "clear_unknown", "", "hello world", 0, 11, 0, 0, 0, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 60
        )
        assertEquals(1, closed.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN, closed[0].first.status)

        // 2. Full clear WITH full selection before clear -> STATUS_DISCARDED and deleted chars captured
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context, TEST_APP_A, "clear_selected", "erase me", 8, 8, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 61
        )
        InputHistoryRecordingEngine.onAccessibilitySelectionChanged(TEST_APP_A, "clear_selected", 0, 8)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "clear_selected", "", "erase me", 0, 8, 0, 0, 0, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 61
        )
        assertEquals(2, closed.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_DISCARDED, closed[1].first.status)
        assertTrue(closed[1].second.any { it.char_or_word == "erase me" })

        // 3. Full clear WITH recent submit action -> STATUS_SENT
        InputHistoryRecordingEngine.emptyCheckDelayMs = 5000L
        val edSubmit = editor(pkg = TEST_APP_A, fieldId = 302, imeOptions = EditorInfo.IME_ACTION_SEND)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context, TEST_APP_A, "clear_sent", "ship it", 7, 7, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 62
        )
        InputHistoryRecordingEngine.onActionOrEnter(context, mockInputConnection { "ship it" }, edSubmit)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "clear_sent", "", "ship it", 0, 7, 0, 0, 0, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 62
        )
        assertEquals(3, closed.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closed[2].first.status)
    }

    @Test
    fun ambiguousJumpAfterConfirmedDeletions_preservesPriorDeletionsAndMarksNewDraftUncertain() {
        val closed = mutableListOf<Pair<InputHistorySession, List<InputHistoryRecordingEngine.PendingDeletion>>>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, d -> closed.add(s to d) }
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context, TEST_APP_A, "jump_field", "hello wxyz", 10, 10, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 70
        )
        // Confirm sequential deletion of "z", then "y" (remaining text length 8)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "jump_field", "hello wxy", "hello wxyz", 9, 1, 0, 9, 9, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 70
        )
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "jump_field", "hello wx", "hello wxy", 8, 1, 0, 8, 8, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 70
        )
        assertEquals(2, InputHistoryRecordingEngine.getPendingDeletionsCountForTest())

        // Completely unrelated unhinted large jump replaces the text
        val replacement = "Completely different paragraph content loaded from another draft source"
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context, TEST_APP_A, "jump_field", replacement, null, -1, -1, -1, replacement.length, replacement.length, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.DM_COMPOSER, windowId = 70
        )

        assertEquals("Prior segment must be closed rather than wiped", 1, closed.size)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, closed[0].first.status)
        assertTrue("Confirmed deletions from prior segment must survive intact", closed[0].second.isNotEmpty())
        assertEquals(replacement, InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue(InputHistoryRecordingEngine.isCurrentTextUncertain)
        assertTrue(
            CaptureDiagnostics.snapshot().any { it.decisionReason == CaptureDiagnostics.ReasonCode.DELETION_UNCERTAIN }
        )
    }

    @Test
    fun unavailableInputConnection_doesNotFalselyCloseOrSendActiveSession() {
        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val ed = editor(pkg = TEST_APP_A, fieldId = 310, imeOptions = EditorInfo.IME_ACTION_SEND)
        InputHistoryRecordingEngine.onStartInput(context, ed)
        InputHistoryRecordingEngine.onKeystroke("Still typing", context)

        // Live non-null InputConnection returning null for BOTH before/after text slices
        val nullTextIc = Proxy.newProxyInstance(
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

        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, nullTextIc)
        assertTrue("Active session must stay open when IC text is unavailable", InputHistoryRecordingEngine.isRecordingActive)
        assertEquals("Still typing", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(0, closed.size)

        InputHistoryRecordingEngine.onActionOrEnter(context, nullTextIc, ed)
        assertEquals("Must not close as STATUS_SENT when IC text is unavailable", 0, closed.size)
        assertTrue(
            CaptureDiagnostics.snapshot().any { it.decisionReason == CaptureDiagnostics.ReasonCode.INPUT_CONNECTION_UNAVAILABLE }
        )
    }

    @Test
    fun noPersonalizedLearningAndBlockedPackage_emitPrivacyReasonCodesWithoutBypass() {
        val noLearnEd = editor(
            pkg = TEST_APP_A,
            fieldId = 320,
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        )
        InputHistoryRecordingEngine.onStartInput(context, noLearnEd)
        assertFalse("IME_FLAG_NO_PERSONALIZED_LEARNING must never be bypassed", InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(
            CaptureDiagnostics.snapshot().any {
                it.decisionReason == CaptureDiagnostics.ReasonCode.SENSITIVE_EDITOR_SKIPPED &&
                    it.detail.contains("ime_no_personalized_learning")
            }
        )

        CaptureDiagnostics.clear(clearDisk = false)
        InputHistoryRecordingEngine.testBlockedPackages = mutableSetOf(TEST_APP_B)
        val blockedEd = editor(pkg = TEST_APP_B, fieldId = 321)
        InputHistoryRecordingEngine.onStartInput(context, blockedEd)
        assertFalse("Blocked package must remain skipped", InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(
            CaptureDiagnostics.snapshot().any { it.decisionReason == CaptureDiagnostics.ReasonCode.USER_OPT_OUT }
        )
    }

    @Test
    fun attributionResolver_exposesHonestEditorAndSuggestedPackageAndParsesEvidence() {
        val ring = RecentPackageRing()
        ring.recordPackage(TEST_APP_A, System.currentTimeMillis())
        val systemEditor = editor(pkg = AttributionResolver.SYSTEM_UI_PACKAGE, fieldId = 330)

        val result = AttributionResolver.resolveAttribution(
            attribute = systemEditor,
            binding = null,
            recentRing = ring,
            contextPackageName = "org.fossify.keyboard"
        )
        assertEquals(AttributionResolver.SYSTEM_UI_PACKAGE, result.editorPackage)
        assertEquals(AttributionResolver.SYSTEM_UI_PACKAGE, result.packageName)
        assertEquals(TEST_APP_A, result.suggestedPackage)
        assertEquals("recent_app_hint", result.attributionSource)
        assertEquals(0.7f, result.confidence, 0.001f)

        val jsonEvidence = "[\"single_instance_only\",\"system_host\",\"recent_pkg:$TEST_APP_A\"]"
        assertEquals(TEST_APP_A, AttributionResolver.extractSuggestedPackageFromEvidence(jsonEvidence))
        assertEquals(null, AttributionResolver.extractSuggestedPackageFromEvidence("[\"editor_package\"]"))
    }

    @Test
    fun saveCheckpointIfAccessible_promotesPendingEditsAndPersistsDraftWithoutClosing() {
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context, TEST_APP_A, "ckpt_field", "base ", 5, 5, false, false,
            fieldClassification = CaptureDiagnostics.FieldClassification.MESSAGE_COMPOSER, windowId = 80
        )
        val lifeId = InputHistoryRecordingEngine.currentLifecycleId
        val now = System.currentTimeMillis()
        InputHistoryRecordingEngine.imeWatchdogDelayMs = 60_000L
        InputHistoryRecordingEngine.recordSuppressedImeEdit(context, PendingImeEdit.Insert("more", now))

        InputHistoryRecordingEngine.saveCheckpointIfAccessible(context)
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertEquals("base more", InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(3000L))

        val saved = db.inputHistoryDao().getAllSessionsList().firstOrNull { it.lifecycle_id == lifeId }
        assertNotNull(saved)
        assertEquals("base more", saved?.final_text)
        assertEquals(InputHistoryRecordingEngine.STATUS_DRAFT, saved?.status)
    }

    @Test
    fun syntheticPerformance_rapidFieldSwitches100_noDroppedOrMergedSessions() {
        val closed = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { s, _ -> closed.add(s) }

        val t0 = System.nanoTime()
        for (i in 0 until 100) {
            val pkg = if (i % 2 == 0) TEST_APP_A else TEST_APP_B
            val ed = editor(pkg = pkg, fieldId = 1000 + i)
            InputHistoryRecordingEngine.onStartInput(context, ed)
            InputHistoryRecordingEngine.onKeystroke("msg$i", context)
        }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        println("PERF_RAPID_SWITCH_100=${"%.2f".format(elapsedMs)}ms")
        assertEquals("All 100 rapid sessions must close distinctly without drops or merges", 100, closed.size)
        val uniqueLifecycles = closed.map { it.lifecycle_id }.toSet()
        assertEquals(100, uniqueLifecycles.size)
        for (i in 0 until 100) {
            assertEquals("msg$i", closed[i].final_text)
        }
    }
}


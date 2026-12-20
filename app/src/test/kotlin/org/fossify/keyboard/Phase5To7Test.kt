package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.text.Normalizer

class Phase5To7Test {

    private class MockContext : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager? = null
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "org.fossify.keyboard"
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = MockContext()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.testPauseSessionsOnFinish = true
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 100L
    }

    // ==========================================
    // Phase 5: Draft Versioning & Context-End Snapshots
    // ==========================================

    @Test
    fun testWordBoundaryCommit_TriggersVersionRow() {
        val versionsCommitted = ArrayList<InputHistorySession>()
        InputHistoryRecordingEngine.onVersionCommittedForTest = { session ->
            versionsCommitted.add(session)
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.notes"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")

        // Typing characters without boundary
        InputHistoryRecordingEngine.onKeystroke("H", context)
        InputHistoryRecordingEngine.onKeystroke("e", context)
        InputHistoryRecordingEngine.onKeystroke("l", context)
        InputHistoryRecordingEngine.onKeystroke("l", context)
        InputHistoryRecordingEngine.onKeystroke("o", context)
        assertEquals(0, versionsCommitted.size)

        // Space triggers word-boundary commit
        InputHistoryRecordingEngine.onKeystroke(" ", context)
        assertEquals(1, versionsCommitted.size)
        assertEquals(InputHistoryRecordingEngine.RECORD_KIND_VERSION, versionsCommitted[0].record_kind)
        assertEquals("Hello ", versionsCommitted[0].final_text)

        // More typing and punctuation
        InputHistoryRecordingEngine.onKeystroke("world", context)
        InputHistoryRecordingEngine.onKeystroke("!", context)
        assertEquals(2, versionsCommitted.size)
        assertEquals("Hello world!", versionsCommitted[1].final_text)
    }

    @Test
    fun testUserDismissedKeyboard_TriggersImmediateSnapshot() {
        var snapshotCommitted: InputHistorySession? = null
        InputHistoryRecordingEngine.onSnapshotCommittedForTest = { session ->
            snapshotCommitted = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.notes"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Draft note text", context)

        // User dismissed keyboard (e.g. back button pressed)
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)

        assertNotNull(snapshotCommitted)
        assertEquals(InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT, snapshotCommitted?.record_kind)
        assertEquals("Draft note text", snapshotCommitted?.final_text)
    }

    @Test
    fun testTemporaryOverlay_DoesNotTriggerSnapshotWhenResumedQuickly() {
        var snapshotCommitted: InputHistorySession? = null
        InputHistoryRecordingEngine.onSnapshotCommittedForTest = { session ->
            snapshotCommitted = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.chat"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 42
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Replying to message", context)

        // Temporary interruption (e.g. incoming call / media picker / rotation)
        // userDismissed is false
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = false)

        // Immediately resumes within grace period with the same editor key
        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "Replying to message")

        // Wait beyond test grace period (100ms)
        Thread.sleep(150)

        // Snapshot should have been cancelled because user resumed the same session!
        assertNull(snapshotCommitted)
    }

    @Test
    fun testSwitchingField_TriggersSnapshotOfPreviousField() {
        var snapshotCommitted: InputHistorySession? = null
        InputHistoryRecordingEngine.onSnapshotCommittedForTest = { session ->
            snapshotCommitted = session
        }

        val editorInfo1 = EditorInfo().apply {
            packageName = "com.test.app"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 1
        }
        val editorInfo2 = EditorInfo().apply {
            packageName = "com.test.app"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 2
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo1, "")
        InputHistoryRecordingEngine.onKeystroke("First field draft", context)

        // Switched to field 2
        InputHistoryRecordingEngine.onStartInput(context, editorInfo2, "")

        assertNotNull(snapshotCommitted)
        assertEquals(InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT, snapshotCommitted?.record_kind)
        assertEquals("First field draft", snapshotCommitted?.final_text)
    }

    // ==========================================
    // Phase 6: Lifecycle Chains & Retry Detection
    // ==========================================

    @Test
    fun testLifecycleId_IsAssignedAndPersistedAcrossEdits() {
        var terminalSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            terminalSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.app"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Testing lifecycle", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        assertNotNull(terminalSession)
        val lifecycleId = terminalSession?.lifecycle_id
        assertNotNull(lifecycleId)
        assertFalse(lifecycleId.isNullOrEmpty())
        assertNotEquals("legacy", lifecycleId)
    }

    @Test
    fun testRetryDetection_WhenClearedUnknownAndSameTextReappears() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.messaging"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Important message", context)

        // Session gets cleared unexpectedly
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)
        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN, closedSession?.status)
        val originalLifecycleId = closedSession?.lifecycle_id

        // User starts typing again in same app within 30s
        var retrySession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            retrySession = session
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        // Types the exact same message
        InputHistoryRecordingEngine.onKeystroke("Important message", context)

        // User leaves field or actions
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        assertNotNull(retrySession)
        assertEquals(InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED, retrySession?.status)
        assertEquals(originalLifecycleId, retrySession?.lifecycle_id)
        assertNotNull(retrySession?.retry_of)
    }

    @Test
    fun testDifferentTextAfterClear_IsNotMarkedAsRetry() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.test.messaging"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Original message", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)

        var nextSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            nextSession = session
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        // Types completely different message
        InputHistoryRecordingEngine.onKeystroke("Completely different topic", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        assertNotNull(nextSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, nextSession?.status)
        assertNull(nextSession?.retry_of)
    }

    // ==========================================
    // Phase 7: Exact-Match Duplicate Detection
    // ==========================================

    @Test
    fun testNormalizeForCompare_NFCFormMatches() {
        // Decomposed 'e' + combining acute vs precomposed 'é'
        val decomposed = "caf" + "e\u0301"
        val precomposed = "caf\u00E9"

        assertNotEquals(decomposed, precomposed)
        assertEquals(
            InputHistoryRecordingEngine.normalizeForCompare(decomposed),
            InputHistoryRecordingEngine.normalizeForCompare(precomposed)
        )
    }

    @Test
    fun testDuplicateDetection_SamePackageAndUserWithin5MinDifferentLifecycle() {
        val now = System.currentTimeMillis()
        val s1 = InputHistorySession(
            id = 1,
            start_timestamp = now - 60_000,
            end_timestamp = now - 50_000,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "Good morning everyone!",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-alpha"
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = InputHistorySession(
            id = 2,
            start_timestamp = now,
            end_timestamp = now,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "Good morning everyone!",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-beta"
        )

        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)
        assertNotNull(result.duplicate_group_id)
        val s1Updated = InputHistoryRecordingEngine.testCommittedSessions.first { it.id == s1.id }
        assertEquals(result.duplicate_group_id, s1Updated.duplicate_group_id)
    }

    @Test
    fun testDuplicateDetection_SameLifecycleId_ExemptFromDuplicates() {
        val now = System.currentTimeMillis()
        val s1 = InputHistorySession(
            id = 1,
            start_timestamp = now - 60_000,
            end_timestamp = now - 50_000,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "Good morning everyone!",
            status = InputHistoryRecordingEngine.STATUS_DRAFT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_VERSION,
            lifecycle_id = "lifecycle-same"
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = InputHistorySession(
            id = 2,
            start_timestamp = now,
            end_timestamp = now,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "Good morning everyone!",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-same"
        )

        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)
        // Versions/retries in same lifecycle must NOT be flagged as duplicates
        assertNull(result.duplicate_group_id)
    }

    @Test
    fun testDuplicateDetection_DifferentPackageOrCase_NotFlagged() {
        val now = System.currentTimeMillis()
        val s1 = InputHistorySession(
            id = 1,
            start_timestamp = now - 60_000,
            end_timestamp = now - 50_000,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "Hello world",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-1"
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        // Different package
        val sDiffPkg = InputHistorySession(
            id = 2,
            start_timestamp = now,
            end_timestamp = now,
            app_package = "com.different.app",
            app_label = "Diff",
            user_id = 0,
            final_text = "Hello world",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-2"
        )
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, sDiffPkg).duplicate_group_id)

        // Different case (case sensitive)
        val sDiffCase = InputHistorySession(
            id = 3,
            start_timestamp = now,
            end_timestamp = now,
            app_package = "com.example.chat",
            app_label = "Chat",
            user_id = 0,
            final_text = "HELLO WORLD",
            status = InputHistoryRecordingEngine.STATUS_SENT,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lifecycle-3"
        )
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, sDiffCase).duplicate_group_id)
    }
}

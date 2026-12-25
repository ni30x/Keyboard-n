package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DuplicateAndRetryChainingTest {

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
    }

    private fun createBaseSession(
        id: Long = 1L,
        text: String = "Thanks",
        pkg: String = "com.whatsapp",
        userId: Int? = 0,
        lifecycleId: String = "lifecycle_1",
        startTimestamp: Long = System.currentTimeMillis() - 2000L,
        endTimestamp: Long = System.currentTimeMillis() - 1000L
    ): InputHistorySession {
        return InputHistorySession(
            id = id,
            app_package = pkg,
            app_label = "WhatsApp",
            start_timestamp = startTimestamp,
            end_timestamp = endTimestamp,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = text,
            initial_text = "",
            user_id = userId,
            attribution_confidence = 1.0f,
            attribution_evidence = "editor_package",
            field_fingerprint = "fp1",
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            checkpoint_updated_at = null,
            lifecycle_id = lifecycleId,
            retry_of = null,
            duplicate_group_id = null
        )
    }

    @Test
    fun testDuplicate_CaseSensitive_Thanks_vs_thanks() {
        val s1 = createBaseSession(id = 1L, text = "Thanks", lifecycleId = "lifecycle_1")
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(id = 2L, text = "thanks", lifecycleId = "lifecycle_2")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNull("Case-sensitive match should not flag as duplicate", result.duplicate_group_id)
        assertNull("Original session duplicate_group_id should remain null", InputHistoryRecordingEngine.testCommittedSessions[0].duplicate_group_id)
    }

    @Test
    fun testDuplicate_SpaceSensitive_Thanks_vs_ThanksTrailingSpace() {
        val s1 = createBaseSession(id = 1L, text = "Thanks", lifecycleId = "lifecycle_1")
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(id = 2L, text = "Thanks ", lifecycleId = "lifecycle_2")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNull("Space-sensitive match should not flag as duplicate", result.duplicate_group_id)
        assertNull(InputHistoryRecordingEngine.testCommittedSessions[0].duplicate_group_id)
    }

    @Test
    fun testDuplicate_NfcNormalized_Composed_vs_Decomposed() {
        val composed = "caf\u00E9" // é (U+00E9)
        val decomposed = "cafe\u0301" // e + combining acute (U+0301)

        val s1 = createBaseSession(id = 1L, text = composed, lifecycleId = "lifecycle_1")
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(id = 2L, text = decomposed, lifecycleId = "lifecycle_2")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNotNull("NFC normalization should detect duplicate", result.duplicate_group_id)
        assertEquals(
            "Both records must share the duplicate_group_id",
            result.duplicate_group_id,
            InputHistoryRecordingEngine.testCommittedSessions[0].duplicate_group_id
        )
    }

    @Test
    fun testDuplicate_DifferentLifecycles_Within5Min() {
        val s1 = createBaseSession(id = 1L, text = "Meeting tomorrow", lifecycleId = "lifecycle_1")
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(id = 2L, text = "Meeting tomorrow", lifecycleId = "lifecycle_2")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNotNull("Should detect duplicate across different lifecycles within 5 min", result.duplicate_group_id)
        assertEquals(
            result.duplicate_group_id,
            InputHistoryRecordingEngine.testCommittedSessions[0].duplicate_group_id
        )
    }

    @Test
    fun testDuplicate_SameLifecycle_Exempt() {
        val s1 = createBaseSession(id = 1L, text = "Meeting tomorrow", lifecycleId = "lifecycle_1")
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(id = 2L, text = "Meeting tomorrow", lifecycleId = "lifecycle_1")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNull("Same lifecycle rows must be exempt from duplicate flagging", result.duplicate_group_id)
    }

    @Test
    fun testDuplicate_CrossInstance_DifferentUserId() {
        val now = System.currentTimeMillis()
        val s1 = createBaseSession(
            id = 1L,
            text = "Meeting tomorrow",
            userId = 0,
            lifecycleId = "lifecycle_1",
            startTimestamp = now - 30_000L,
            endTimestamp = now - 29_000L
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(
            id = 2L,
            text = "Meeting tomorrow",
            userId = 10,
            lifecycleId = "lifecycle_2",
            startTimestamp = now,
            endTimestamp = now + 500L
        )
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNull("Different userId outside rapid window should not be flagged as duplicate", result.duplicate_group_id)
    }

    @Test
    fun testDuplicate_CrossApp_DifferentPackage() {
        val now = System.currentTimeMillis()
        val s1 = createBaseSession(
            id = 1L,
            text = "Meeting tomorrow",
            pkg = "com.whatsapp",
            lifecycleId = "lifecycle_1",
            startTimestamp = now - 30_000L,
            endTimestamp = now - 29_000L
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = createBaseSession(
            id = 2L,
            text = "Meeting tomorrow",
            pkg = "com.slack",
            lifecycleId = "lifecycle_2",
            startTimestamp = now,
            endTimestamp = now + 500L
        )
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNull("Different package outside rapid window should not be flagged as duplicate", result.duplicate_group_id)
    }

    @Test
    fun testRetry_ClearedUnknown_RetypeSameText_ProducesRetrySuspectedWithSameLifecycleId() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 201
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        val initialLifecycle = InputHistoryRecordingEngine.currentLifecycleId

        // Type "hello"
        "hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        // Clear field triggers terminal closeSession
        InputHistoryRecordingEngine.closeSessionForTest(
            context = context,
            status = InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN
        )

        val termId = InputHistoryRecordingEngine.lastTerminalRowId
        assertNotNull("Terminal row id should be recorded", termId)

        // User starts input in same field within 30s
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        assertEquals(
            "Lifecycle ID must be preserved during retry window",
            initialLifecycle,
            InputHistoryRecordingEngine.currentLifecycleId
        )

        // Retype "hello"
        "hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        val retryRow = InputHistoryRecordingEngine.testCommittedSessions.last()
        assertEquals("Status must be RETRY_SUSPECTED", InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED, retryRow.status)
        assertEquals("retry_of must point to terminal row", termId, retryRow.retry_of)
        assertEquals("lifecycle_id must match original", initialLifecycle, retryRow.lifecycle_id)
    }

    @Test
    fun testEdit_ClearedUnknown_RetypePrefixText_ProducesVersionWithSameLifecycleIdAndNullRetryOf() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 202
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        val initialLifecycle = InputHistoryRecordingEngine.currentLifecycleId

        // Type "hello"
        "hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        // Clear field triggers terminal closeSession
        InputHistoryRecordingEngine.closeSessionForTest(
            context = context,
            status = InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN
        )

        // User starts typing "hello world" within 30s (shares prefix "hell" >= 4 chars)
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        assertEquals(
            "Lifecycle ID must be preserved during edit window",
            initialLifecycle,
            InputHistoryRecordingEngine.currentLifecycleId
        )

        "hello world".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        val editRow = InputHistoryRecordingEngine.testCommittedSessions.last()
        assertEquals("Status must be DRAFT", InputHistoryRecordingEngine.STATUS_DRAFT, editRow.status)
        assertNull("retry_of must be null for non-exact retry", editRow.retry_of)
        assertEquals("lifecycle_id must match original", initialLifecycle, editRow.lifecycle_id)
    }
}

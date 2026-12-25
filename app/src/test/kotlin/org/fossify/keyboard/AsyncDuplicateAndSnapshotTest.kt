package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors

class AsyncDuplicateAndSnapshotTest {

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
        val directDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        InputHistoryRecordingEngine.ioDispatcher = directDispatcher
        InputHistoryRecordingEngine.mainDispatcher = directDispatcher
    }

    @Test
    fun testOnStartInput_TriggersSnapshotCommit_WithoutMainThreadException() {
        val editorInfo1 = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 501
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo1)

        "Draft text for snapshot".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        // Start new input session (this triggers commitSnapshotRow for the previous session)
        val editorInfo2 = EditorInfo().apply {
            packageName = "com.slack"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 502
        }

        // Must run smoothly without throwing Room IllegalStateException on main thread
        InputHistoryRecordingEngine.onStartInput(context, editorInfo2)

        assertEquals("com.slack", InputHistoryRecordingEngine.currentPackage)
        assertTrue("New session recording active", InputHistoryRecordingEngine.isRecordingActive)
    }

    @Test
    fun testDuplicateDetection_InTestMode_And_AsyncOffMainThread() {
        val s1 = InputHistorySession(
            id = 100L,
            app_package = "com.whatsapp",
            app_label = "WhatsApp",
            start_timestamp = System.currentTimeMillis() - 3000L,
            end_timestamp = System.currentTimeMillis() - 2000L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Async duplicate test",
            initial_text = "",
            user_id = 0,
            attribution_confidence = 1.0f,
            attribution_evidence = "editor_package",
            field_fingerprint = "fp1",
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            checkpoint_updated_at = null,
            lifecycle_id = "lifecycle_A",
            retry_of = null,
            duplicate_group_id = null
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = s1.copy(id = 0L, lifecycle_id = "lifecycle_B")
        val dupChecked = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNotNull("Duplicate group ID assigned without exception", dupChecked.duplicate_group_id)
        assertEquals(
            dupChecked.duplicate_group_id,
            InputHistoryRecordingEngine.testCommittedSessions[0].duplicate_group_id
        )
    }

    @Test
    fun testSessionEnding_BeforeAsyncCheckCompletes_DoesNotCorruptState() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 503
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Quick send".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        // Rapid close session
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        // Session reset state verified
        assertEquals("", InputHistoryRecordingEngine.getLiveShadowText())
        assertEquals(0, InputHistoryRecordingEngine.getWorkingBufferLength())
    }

    @Test
    fun testNoDuplicateAssigned_AcrossDifferentApps_Users_OrLifecycleIds() {
        val base = InputHistorySession(
            id = 200L,
            app_package = "com.whatsapp",
            app_label = "WhatsApp",
            start_timestamp = System.currentTimeMillis() - 2000L,
            end_timestamp = System.currentTimeMillis() - 1000L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Distinct text",
            initial_text = "",
            user_id = 0,
            attribution_confidence = 1.0f,
            attribution_evidence = "editor_package",
            field_fingerprint = "fp1",
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            checkpoint_updated_at = null,
            lifecycle_id = "lifecycle_1",
            retry_of = null,
            duplicate_group_id = null
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(base)

        val laterStart = base.end_timestamp + 30_000L
        val laterEnd = laterStart + 1_000L

        // Different app outside rapid window
        val diffApp = base.copy(
            id = 0L,
            app_package = "com.slack",
            lifecycle_id = "lifecycle_2",
            start_timestamp = laterStart,
            end_timestamp = laterEnd
        )
        val resApp = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, diffApp)
        assertNull("Different app package outside rapid window must not assign duplicate group", resApp.duplicate_group_id)

        // Different user outside rapid window
        val diffUser = base.copy(
            id = 0L,
            user_id = 10,
            lifecycle_id = "lifecycle_3",
            start_timestamp = laterStart,
            end_timestamp = laterEnd
        )
        val resUser = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, diffUser)
        assertNull("Different userId outside rapid window must not assign duplicate group", resUser.duplicate_group_id)

        // Same lifecycle ID
        val sameLifecycle = base.copy(id = 0L, lifecycle_id = "lifecycle_1")
        val resLifecycle = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, sameLifecycle)
        assertNull("Same lifecycle_id must not assign duplicate group", resLifecycle.duplicate_group_id)
    }
}

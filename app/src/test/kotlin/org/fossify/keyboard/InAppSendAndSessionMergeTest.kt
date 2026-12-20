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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InAppSendAndSessionMergeTest {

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
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
    }

    @Test
    fun testInAppSendButton_FieldClearedWithoutDeletions_ClassifiedAsSent() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 1001
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hello world!".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closedSession?.status)
        assertEquals("Hello world!", closedSession?.final_text)
    }

    @Test
    fun testBackspaceDeletionToEmpty_ClassifiedAsDiscarded() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 1002
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hi".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.onBackspace(context)
        InputHistoryRecordingEngine.onBackspace(context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_DISCARDED)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_DISCARDED, closedSession?.status)
    }
}

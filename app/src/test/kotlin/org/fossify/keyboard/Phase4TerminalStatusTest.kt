package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

class Phase4TerminalStatusTest {

    private class MockContext : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager? = null
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "org.fossify.keyboard"
    }

    private fun createMockInputConnection(persistingText: String): InputConnection {
        return Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getTextBeforeCursor" -> persistingText
                "getTextAfterCursor" -> ""
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> true
                    Int::class.javaPrimitiveType -> 0
                    else -> null
                }
            }
        } as InputConnection
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = MockContext()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
    }

    @Test
    fun testWhatsAppEnterSend_MarksSent() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            actionId = EditorInfo.IME_ACTION_SEND
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Hello WhatsApp", context)

        // Enter / Send pressed in single line field
        InputHistoryRecordingEngine.onActionOrEnter(context, null, editorInfo)
        // Host app clears text field after send
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, null)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_SENT, closedSession?.status)
    }

    @Test
    fun testWhatsAppEnterNewline_StaysDraft() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            actionId = EditorInfo.IME_ACTION_SEND // WhatsApp default when "Enter key sends" is disabled
            imeOptions = 0 // No IME_FLAG_NO_ENTER_ACTION
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Hello line 1", context)

        // Enter pressed: should insert newline and stay in session
        InputHistoryRecordingEngine.onActionOrEnter(context, null, editorInfo)

        // Session should NOT be closed as SENT
        assertEquals(null, closedSession)
        assertEquals("Hello line 1\n", InputHistoryRecordingEngine.getWorkingBufferForTest())
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
    }

    @Test
    fun testSearchActionWithTextPersisting_MarksSubmittedQuery() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.google.android.googlequicksearchbox"
            inputType = InputType.TYPE_CLASS_TEXT
            actionId = EditorInfo.IME_ACTION_SEARCH
        }

        val ic = createMockInputConnection("Android 15 features")

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Android 15 features", context)

        // Search action executed but text remains in search bar
        InputHistoryRecordingEngine.onActionOrEnter(context, ic, editorInfo)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY, closedSession?.status)
    }

    @Test
    fun testNonSearchSubmitWithTextPersisting_MarksSendFailedSuspected() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.example.app"
            inputType = InputType.TYPE_CLASS_TEXT
            actionId = EditorInfo.IME_ACTION_SEND
        }

        val ic = createMockInputConnection("Draft message")

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Draft message", context)

        // Submit action executed but text remains in field
        InputHistoryRecordingEngine.onActionOrEnter(context, ic, editorInfo)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED, closedSession?.status)
    }

    @Test
    fun testClearedUnknownNeverUpgradedToSent() {
        var closedSession: InputHistorySession? = null
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSession = session
        }

        val editorInfo = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT
        }

        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        InputHistoryRecordingEngine.onKeystroke("Typed message in Instagram DM", context)

        // Instagram's in-app Send button was tapped (not keyboard Enter key).
        // Field becomes empty without onActionOrEnter.
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, null)

        assertNotNull(closedSession)
        assertEquals(InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN, closedSession?.status)
    }

    @Test
    fun testMultilineWithNoEnterAction_IsSubmitAction() {
        val multilineWithNoEnterAction = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            actionId = EditorInfo.IME_ACTION_SEND
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }

        val multilineWithoutNoEnterAction = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            actionId = EditorInfo.IME_ACTION_SEND
            imeOptions = 0
        }

        assertTrue(InputHistoryRecordingEngine.isSubmitAction(multilineWithNoEnterAction))
        assertFalse(InputHistoryRecordingEngine.isSubmitAction(multilineWithoutNoEnterAction))
    }
}

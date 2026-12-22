package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.RecordingEngineTestSpy
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.services.SimpleKeyboardIME
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class AllInputPathsTest {

    private class MockContext : ContextWrapper(null) {
        override fun getPackageManager(): PackageManager? = null
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "org.fossify.keyboard"
        override fun createDeviceProtectedStorageContext(): Context = this
        override fun getSystemService(name: String): Any? {
            if (name == Context.USER_SERVICE) {
                return Proxy.newProxyInstance(
                    Class.forName("android.os.UserManager").classLoader,
                    arrayOf(Class.forName("android.os.UserManager"))
                ) { _, method, _ ->
                    when (method.name) {
                        "isUserUnlocked" -> true
                        else -> when (method.returnType) {
                            Boolean::class.javaPrimitiveType -> true
                            else -> null
                        }
                    }
                }
            }
            return super.getSystemService(name)
        }
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            var mockEditor: SharedPreferences.Editor? = null
            mockEditor = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, _ ->
                if (method.returnType.isAssignableFrom(SharedPreferences.Editor::class.java)) proxy else null
            } as SharedPreferences.Editor

            return Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader,
                arrayOf(SharedPreferences::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "edit" -> mockEditor
                    "getInt" -> args?.getOrNull(1) ?: 0
                    "getBoolean" -> args?.getOrNull(1) ?: true
                    "getString" -> args?.getOrNull(1) ?: ""
                    "getStringSet" -> emptySet<String>()
                    else -> when (method.returnType) {
                        Boolean::class.javaPrimitiveType -> true
                        Int::class.javaPrimitiveType -> 0
                        Long::class.javaPrimitiveType -> 0L
                        Float::class.javaPrimitiveType -> 0f
                        else -> null
                    }
                }
            } as SharedPreferences
        }
    }

    private class TestSpy : RecordingEngineTestSpy {
        val events = mutableListOf<RecordedEvent>()
        data class RecordedEvent(
            val path: String,
            val textDelta: String,
            val shadowText: String,
            val sessionKey: String
        )

        override fun onEvent(path: String, delta: String, resultingShadow: String, sessionKey: String) {
            events.add(RecordedEvent(path, delta, resultingShadow, sessionKey))
        }

        override fun snapshot(): List<org.fossify.keyboard.helpers.EventRecord> {
            return events.map { org.fossify.keyboard.helpers.EventRecord(it.path, it.textDelta, it.shadowText, it.sessionKey) }
        }

        override fun clear() {
            events.clear()
        }

        override fun onEventRecorded(path: String, textDelta: String, shadowText: String, sessionKey: String) {
            onEvent(path, textDelta, shadowText, sessionKey)
        }
    }

    private lateinit var context: MockContext
    private lateinit var spy: TestSpy
    private lateinit var ime: SimpleKeyboardIME

    @Before
    fun setUp() {
        context = MockContext()
        spy = TestSpy()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.testSpy = spy

        ime = SimpleKeyboardIME()
        try {
            val attach = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attach.isAccessible = true
            attach.invoke(ime, context)
        } catch (_: Throwable) {
        }

        val icBuffer = StringBuilder()
        val acceptingIc = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, args ->
            when (method.name) {
                "commitText" -> {
                    val committed = args?.getOrNull(0)?.toString().orEmpty()
                    icBuffer.append(committed)
                    true
                }
                "deleteSurroundingText", "finishComposingText", "beginBatchEdit", "endBatchEdit" -> true
                "getTextBeforeCursor" -> icBuffer.toString()
                "getTextAfterCursor" -> ""
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as InputConnection

        val attribute = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 1234
        }

        val imsClass = android.inputmethodservice.InputMethodService::class.java
        for (fieldName in listOf("mInputConnection", "mStartedInputConnection")) {
            try {
                val f = imsClass.getDeclaredField(fieldName)
                f.isAccessible = true
                f.set(ime, acceptingIc)
            } catch (_: NoSuchFieldException) {
            }
        }
        try {
            val f = imsClass.getDeclaredField("mInputEditorInfo")
            f.isAccessible = true
            f.set(ime, attribute)
        } catch (_: NoSuchFieldException) {
        }

        InputHistoryRecordingEngine.onStartInput(context, attribute, "")
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.resetForTests()
    }

    // 1. Standard Keystroke
    @Test
    fun testPath1_StandardKeystroke() {
        InputHistoryRecordingEngine.onKeystroke("a", context)

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onKeystroke", event.path)
        assertEquals("a", event.textDelta)
        assertEquals("a", event.shadowText)
        assertTrue(event.sessionKey.contains("com.whatsapp"))
    }

    // 2. Backspace
    @Test
    fun testPath2_Backspace() {
        InputHistoryRecordingEngine.onKeystroke("ab", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onBackspace(context)

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onBackspace", event.path)
        assertEquals("a", event.shadowText)
    }

    // 3. Word Deleted Gesture
    @Test
    fun testPath3_WordDeletedGesture() {
        InputHistoryRecordingEngine.onKeystroke("hello world", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onWordDeleted(context, 5)

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onWordDeleted", event.path)
        assertEquals("<delete_word_count=5>", event.textDelta)
        assertEquals("hello ", event.shadowText)
    }

    // 4. Suggestion Bar Tap
    @Test
    fun testPath4_SuggestionBarTap() {
        InputHistoryRecordingEngine.onKeystroke("hel", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 3, "hello ")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onReplaceBeforeCursor", event.path)
        assertEquals("hello ", event.shadowText)
    }

    // 5. Space Autocorrect
    @Test
    fun testPath5_SpaceAutocorrect() {
        InputHistoryRecordingEngine.onKeystroke("teh", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 3, "the ")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onReplaceBeforeCursor", event.path)
        assertEquals("the ", event.shadowText)
    }

    // 6. Autocorrect Reversal
    @Test
    fun testPath6_AutocorrectReversal() {
        InputHistoryRecordingEngine.onKeystroke("teh ", context)
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 4, "the ")
        spy.events.clear()

        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 4, "teh")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onReplaceBeforeCursor", event.path)
        assertEquals("teh", event.shadowText)
    }

    // 7. Double-space Period
    @Test
    fun testPath7_DoubleSpacePeriod() {
        InputHistoryRecordingEngine.onKeystroke("word ", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 1, ". ")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onReplaceBeforeCursor", event.path)
        assertEquals("word. ", event.shadowText)
    }

    // 8. Vietnamese Telex
    @Test
    fun testPath8_VietnameseTelex() {
        InputHistoryRecordingEngine.onKeystroke("a", context)
        spy.events.clear()

        // "aa" -> "â": single replaceBeforeCursor, NOT two keystroke events
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 1, "â")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onReplaceBeforeCursor", event.path)
        assertEquals("â", event.shadowText)
    }

    // 9. Swipe Typing
    @Test
    fun testPath9_SwipeTyping() {
        ime.onSwipeText("swipedword")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onExternalInsert", event.path)
        assertEquals("swipedword", event.textDelta)
        assertEquals("swipedword", event.shadowText)
    }

    // 10. Emoji Input
    @Test
    fun testPath10_EmojiInput() {
        ime.onText("😊")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onKeystroke", event.path)
        assertEquals("😊", event.textDelta)
        assertEquals("😊", event.shadowText)
    }

    // 11. Clipboard Chip Tap
    @Test
    fun testPath11_ClipboardChipTap() {
        ime.onClipboardChipInserted("pastedFromChip")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onExternalInsert", event.path)
        assertEquals("pastedFromChip", event.textDelta)
        assertEquals("pastedFromChip", event.shadowText)
    }

    // 12. System Paste
    @Test
    fun testPath12_SystemPaste() {
        ime.onSystemPaste("copiedContent")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onExternalInsert", event.path)
        assertEquals("copiedContent", event.textDelta)
        assertEquals("copiedContent", event.shadowText)
    }

    // 13. Voice Typing
    @Test
    fun testPath13_VoiceTyping() {
        ime.onVoiceInput("spoken message")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onExternalInsert", event.path)
        assertEquals("spoken message", event.textDelta)
        assertEquals("spoken message", event.shadowText)
    }

    // 14. Action or Enter
    @Test
    fun testPath14_ActionOrEnter() {
        InputHistoryRecordingEngine.onKeystroke("line1", context)
        spy.events.clear()

        val attribute = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
        }
        InputHistoryRecordingEngine.onActionOrEnter(context, null, attribute)

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onActionOrEnter", event.path)
    }

    // 15. Cut / Select-all Delete
    @Test
    fun testPath15_SelectionReplacedOrDeleted() {
        InputHistoryRecordingEngine.onKeystroke("highlightedText", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onSelectionReplaced(context, 15, "")

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onSelectionReplaced", event.path)
    }

    // 16. Cursor Move
    @Test
    fun testPath16_CursorMove() {
        InputHistoryRecordingEngine.onKeystroke("abcd", context)
        spy.events.clear()

        InputHistoryRecordingEngine.onCursorMoved(2)

        assertEquals(1, spy.events.size)
        val event = spy.events[0]
        assertEquals("onCursorMoved", event.path)
        assertEquals("<pos=2>", event.textDelta)
    }

    // Acceptance Criteria Verification: Typing "a" in WhatsApp produces exactly 1 keystroke event, 1 shadow text update, and no duplicates.
    @Test
    fun testAcceptance_TypingInWhatsApp_SingleKeystrokeEvent() {
        val closedSessions = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }

        InputHistoryRecordingEngine.onKeystroke("a", context)

        assertEquals(1, spy.events.size)
        assertEquals("onKeystroke", spy.events[0].path)
        assertEquals("a", spy.events[0].shadowText)
        assertEquals("No session closed on single keystroke", 0, closedSessions.size)
    }
}

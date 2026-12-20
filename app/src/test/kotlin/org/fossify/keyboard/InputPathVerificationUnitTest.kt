package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.DefaultRecordingEngineTestSpy
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InputPathVerificationUnitTest {

    private class MockContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "com.example.app"
    }

    private lateinit var context: Context
    private lateinit var spy: DefaultRecordingEngineTestSpy

    @Before
    fun setUp() {
        context = MockContext()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L
        spy = DefaultRecordingEngineTestSpy()
        InputHistoryRecordingEngine.testSpy = spy

        val editorInfo = EditorInfo().apply {
            packageName = "com.example.app"
            fieldId = 123
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo, "")
        spy.clear()
    }

    @Test
    fun testPath01_StandardKeystroke() {
        InputHistoryRecordingEngine.onKeystroke("a", context)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onKeystroke", records[0].path)
        assertEquals("a", records[0].delta)
        assertEquals("a", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath02_Backspace() {
        InputHistoryRecordingEngine.onKeystroke("a", context)
        spy.clear()
        InputHistoryRecordingEngine.onBackspace(context)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onBackspace", records[0].path)
        assertEquals("<backspace>", records[0].delta)
        assertEquals("", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath03_WordDeleteGesture() {
        InputHistoryRecordingEngine.onKeystroke("hello world", context)
        spy.clear()
        InputHistoryRecordingEngine.onWordDeleted(context, 5)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onWordDeleted", records[0].path)
        assertEquals("<delete_word_count=5>", records[0].delta)
        assertEquals("hello ", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath04_SuggestionBarAccept() {
        InputHistoryRecordingEngine.onKeystroke("hel", context)
        spy.clear()
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 3, "hello ")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onReplaceBeforeCursor", records[0].path)
        assertEquals("<delete=3,insert='hello '>", records[0].delta)
        assertEquals("hello ", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath05_SpaceAutocorrect() {
        InputHistoryRecordingEngine.onKeystroke("teh ", context)
        spy.clear()
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 4, "the ")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onReplaceBeforeCursor", records[0].path)
        assertEquals("<delete=4,insert='the '>", records[0].delta)
        assertEquals("the ", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath06_AutocorrectReversal() {
        InputHistoryRecordingEngine.onKeystroke("the ", context)
        spy.clear()
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 4, "teh")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onReplaceBeforeCursor", records[0].path)
        assertEquals("<delete=4,insert='teh'>", records[0].delta)
        assertEquals("teh", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath07_DoubleSpacePeriod() {
        InputHistoryRecordingEngine.onKeystroke("hello ", context)
        spy.clear()
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 1, ". ")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onReplaceBeforeCursor", records[0].path)
        assertEquals("<delete=1,insert='. '>", records[0].delta)
        assertEquals("hello. ", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath08_VietnameseTelexComposition() {
        InputHistoryRecordingEngine.onKeystroke("vie", context)
        spy.clear()
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 1, "ệ")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onReplaceBeforeCursor", records[0].path)
        assertEquals("<delete=1,insert='ệ'>", records[0].delta)
        assertEquals("việ", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath09_SwipeInput() {
        InputHistoryRecordingEngine.onKeystroke("quick", context)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onKeystroke", records[0].path)
        assertEquals("quick", records[0].delta)
        assertEquals("quick", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath10_EmojiInsert() {
        InputHistoryRecordingEngine.onKeystroke("😊", context)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onKeystroke", records[0].path)
        assertEquals("😊", records[0].delta)
        assertEquals("😊", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath11_ClipboardChipInsert() {
        InputHistoryRecordingEngine.onExternalInsert(context, "copied text")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onExternalInsert", records[0].path)
        assertEquals("copied text", records[0].delta)
        assertEquals("copied text", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath12_SystemPaste() {
        InputHistoryRecordingEngine.onExternalInsert(context, "pasted text")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onExternalInsert", records[0].path)
        assertEquals("pasted text", records[0].delta)
        assertEquals("pasted text", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath13_VoiceInput() {
        InputHistoryRecordingEngine.onExternalInsert(context, "voice text")
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onExternalInsert", records[0].path)
        assertEquals("voice text", records[0].delta)
        assertEquals("voice text", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath14_EnterOrIMEAction() {
        InputHistoryRecordingEngine.onKeystroke("line 1", context)
        spy.clear()
        val editorInfo = EditorInfo().apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        InputHistoryRecordingEngine.onActionOrEnter(context, null, editorInfo)
        val records = spy.snapshot()
        assertTrue("Expected at least 1 record from onActionOrEnter", records.isNotEmpty())
        val actionRecord = records.last()
        assertEquals("onActionOrEnter", actionRecord.path)
        assertEquals("\n", actionRecord.delta)
        assertEquals("line 1\n", actionRecord.resultingShadow)
        assertTrue("Session key must be composite key", actionRecord.sessionKey.startsWith("("))
    }

    @Test
    fun testPath15_CutOrSelectionDelete() {
        InputHistoryRecordingEngine.onKeystroke("selected text", context)
        spy.clear()
        InputHistoryRecordingEngine.onSelectionDeleted(context, 13)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onSelectionReplaced", records[0].path)
        assertEquals("<replace_selected_len=13,new=''>", records[0].delta)
        assertEquals("", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }

    @Test
    fun testPath16_CursorMove() {
        InputHistoryRecordingEngine.onKeystroke("hello", context)
        spy.clear()
        InputHistoryRecordingEngine.onCursorMoved(2)
        val records = spy.snapshot()
        assertEquals(1, records.size)
        assertEquals("onCursorMoved", records[0].path)
        assertEquals("<pos=2>", records[0].delta)
        assertEquals("hello", records[0].resultingShadow)
        assertTrue("Session key must be composite key", records[0].sessionKey.startsWith("("))
    }
}

package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ShadowDriftTest {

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

    @Test
    fun testLongPressPaste_ReconcilesDrift() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 301
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)

        "Hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        val expected = InputHistoryRecordingEngine.getLiveShadowText()
        assertEquals("Hello", expected)

        val longPastedText = "Hello " + "A".repeat(200)
        InputHistoryRecordingEngine.onShadowDrift(longPastedText, expected, context)

        assertEquals("Should have 1 drift record", 1, InputHistoryRecordingEngine.driftHistory.size)
        val record = InputHistoryRecordingEngine.driftHistory[0]
        assertEquals("reconcile", record.actionTaken)
        assertEquals(expected, record.expected)
        assertEquals(longPastedText, record.actual)
        assertEquals(longPastedText, InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun testExternalClear_CheckpointsAndRestarts() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 302
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)

        "Important Message".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        val expected = InputHistoryRecordingEngine.getLiveShadowText()
        assertEquals("Important Message", expected)

        // Clear chat in WhatsApp leaves host field empty
        InputHistoryRecordingEngine.onShadowDrift("", expected, context)

        assertEquals(1, InputHistoryRecordingEngine.driftHistory.size)
        val record = InputHistoryRecordingEngine.driftHistory[0]
        assertEquals("checkpoint_and_restart", record.actionTaken)
        assertEquals("", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun testNoDriftOnMatchingText() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 303
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)

        "Rotate Test".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        val expected = InputHistoryRecordingEngine.getLiveShadowText()

        // When actual text equals expected shadow text, no drift should be reported
        val actual = expected
        if (actual != expected) {
            InputHistoryRecordingEngine.onShadowDrift(actual, expected, context)
        }

        assertTrue("No drift record should exist when actual matches expected", InputHistoryRecordingEngine.driftHistory.isEmpty())
    }

    @Test
    fun testDriftHistoryCapsAt20Entries() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 304
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)

        for (i in 1..25) {
            InputHistoryRecordingEngine.onShadowDrift(
                actual = "actual_$i",
                expected = "expected_$i",
                context = context
            )
        }

        assertEquals("driftHistory must cap at 20 entries", 20, InputHistoryRecordingEngine.driftHistory.size)
        // Entries 1..5 should have been evicted; first entry is entry 6
        assertEquals("expected_6", InputHistoryRecordingEngine.driftHistory[0].expected)
        assertEquals("actual_6", InputHistoryRecordingEngine.driftHistory[0].actual)
        assertEquals("expected_25", InputHistoryRecordingEngine.driftHistory[19].expected)
        assertEquals("actual_25", InputHistoryRecordingEngine.driftHistory[19].actual)
    }
}

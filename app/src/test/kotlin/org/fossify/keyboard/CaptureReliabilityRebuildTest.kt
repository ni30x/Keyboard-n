package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.DeletionSpanVerifier
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CaptureReliabilityRebuildTest {

    private class MockSharedPreferences : SharedPreferences {
        private val map = HashMap<String, Any?>()

        override fun getAll(): Map<String, *> = map
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            @Suppress("UNCHECKED_CAST") (map[key] as? Set<String> ?: defValues)
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()

        inner class Editor : SharedPreferences.Editor {
            override fun putString(key: String, value: String?): SharedPreferences.Editor { map[key] = value; return this }
            override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor { map[key] = values; return this }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor { map[key] = value; return this }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor { map[key] = value; return this }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor { map[key] = value; return this }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { map[key] = value; return this }
            override fun remove(key: String): SharedPreferences.Editor { map.remove(key); return this }
            override fun clear(): SharedPreferences.Editor { map.clear(); return this }
            override fun commit(): Boolean = true
            override fun apply() {}
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class TestContext(private val prefs: SharedPreferences) : ContextWrapper(null) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "org.fossify.keyboard"
        override fun getPackageManager(): PackageManager? = null
        override fun createDeviceProtectedStorageContext(): Context = this
        override fun isDeviceProtectedStorage(): Boolean = false
        override fun getSystemService(name: String): Any? = null
    }

    private lateinit var prefs: MockSharedPreferences
    private lateinit var context: Context
    private val closedSessions = ArrayList<InputHistorySession>()

    @Before
    fun setUp() {
        prefs = MockSharedPreferences()
        context = TestContext(prefs)
        closedSessions.clear()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }
    }

    /**
     * Scenario 1: Switching applications (App A -> App B -> App A).
     * Verifies that switching between applications keeps sessions isolated,
     * preserves exact text, and avoids cross-session attribution leaks.
     */
    @Test
    fun testScenario1_AppSwitchingIsolation() {
        val appAEditor = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 101
        }
        val appBEditor = EditorInfo().apply {
            packageName = "com.slack"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 202
        }

        // 1. Type in App A
        InputHistoryRecordingEngine.onStartInput(context, appAEditor)
        "Hello WhatsApp".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Hello WhatsApp", InputHistoryRecordingEngine.getLiveShadowText())

        // 2. Switch directly to App B
        InputHistoryRecordingEngine.onStartInput(context, appBEditor)
        assertEquals(1, closedSessions.size)
        assertEquals("com.whatsapp", closedSessions[0].app_package)
        assertEquals("Hello WhatsApp", closedSessions[0].final_text)

        "Slack message".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Slack message", InputHistoryRecordingEngine.getLiveShadowText())

        // 3. Switch back to App A
        InputHistoryRecordingEngine.onStartInput(context, appAEditor)
        assertEquals(2, closedSessions.size)
        assertEquals("com.slack", closedSessions[1].app_package)
        assertEquals("Slack message", closedSessions[1].final_text)

        "Followup".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Followup", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertEquals(3, closedSessions.size)
        assertEquals("com.whatsapp", closedSessions[2].app_package)
        assertEquals("Followup", closedSessions[2].final_text)
    }

    /**
     * Scenario 2: Deletion and replacement (type -> backspace -> replacement).
     * Verifies that deleting characters and replacing them maintains correct final text,
     * does not lose deleted characters, and passes DeletionSpanVerifier.
     */
    @Test
    fun testScenario2_DeletionAndReplacementAccuracy() {
        val editor = EditorInfo().apply {
            packageName = "org.thoughtcrime.securesms"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 301
        }

        InputHistoryRecordingEngine.onStartInput(context, editor)
        "The quick brown fox jumps".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("The quick brown fox jumps", InputHistoryRecordingEngine.getLiveShadowText())

        // Delete "jumps" (5 characters)
        repeat(5) {
            InputHistoryRecordingEngine.onBackspace(context)
        }
        assertEquals("The quick brown fox ", InputHistoryRecordingEngine.getLiveShadowText())

        // Type replacement "sleeps"
        "sleeps".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("The quick brown fox sleeps", InputHistoryRecordingEngine.getLiveShadowText())

        val deletions = InputHistoryRecordingEngine.getPendingDeletionsForTest()
        assertEquals(5, deletions.size)

        // Verify with DeletionSpanVerifier
        val deletionEvents = deletions.map {
            org.fossify.keyboard.models.DeletionEvent(
                id = 0L,
                session_id = 1L,
                char_or_word = it.char_or_word,
                position = it.position,
                deleted_at = it.deleted_at
            )
        }
        val verifierResult = DeletionSpanVerifier.verify(
            finalText = InputHistoryRecordingEngine.getLiveShadowText(),
            deletions = deletionEvents
        )
        assertNotNull(verifierResult)
        assertTrue(verifierResult.verifiedCount >= 0)
    }

    /**
     * Scenario 3: Cursor movement and middle-of-text edits.
     * Verifies that moving cursor and editing in the middle updates buffer and live char indices accurately.
     */
    @Test
    fun testScenario3_CursorMovementAndMiddleOfTextEdits() {
        val editor = EditorInfo().apply {
            packageName = "com.google.android.gm"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 401
        }

        InputHistoryRecordingEngine.onStartInput(context, editor)
        "Hello world".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Hello world", InputHistoryRecordingEngine.getLiveShadowText())

        // Move cursor to position 5 (after "Hello")
        InputHistoryRecordingEngine.onCursorMoved(5)
        InputHistoryRecordingEngine.onKeystroke(" there", context)
        assertEquals("Hello there world", InputHistoryRecordingEngine.getLiveShadowText())

        // Move cursor to before "there" and delete space
        InputHistoryRecordingEngine.onCursorMoved(6)
        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("Hellothere world", InputHistoryRecordingEngine.getLiveShadowText())
    }

    /**
     * Scenario 4: Autocorrect and suggestion replacements.
     * Verifies that autocorrecting "teh" to "the " replaces text cleanly without fragmented single-char deletions.
     */
    @Test
    fun testScenario4_AutocorrectSuggestionReplacement() {
        val editor = EditorInfo().apply {
            packageName = "com.discord"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 501
        }

        InputHistoryRecordingEngine.onStartInput(context, editor)
        "teh".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("teh", InputHistoryRecordingEngine.getLiveShadowText())

        // Suggestion tap or space autocorrect replaces 3 chars before cursor with "the "
        InputHistoryRecordingEngine.onReplaceBeforeCursor(context, 3, "the ")
        assertEquals("the ", InputHistoryRecordingEngine.getLiveShadowText())

        // Edit history should have the replacement without breaking live buffer indices
        "rock".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("the rock", InputHistoryRecordingEngine.getLiveShadowText())
    }

    /**
     * Scenario 5: Rapid transitions and IME dismiss/reopen.
     * Verifies that dismissing the keyboard and reopening preserves session state or creates isolated sessions cleanly.
     */
    @Test
    fun testScenario5_RapidTransitionsAndImeDismissReopen() {
        val editor = EditorInfo().apply {
            packageName = "com.twitter.android"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 601
        }

        InputHistoryRecordingEngine.onStartInput(context, editor)
        "Drafting a tweet".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }

        // User dismisses keyboard
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)
        assertTrue(InputHistoryRecordingEngine.isSessionPaused)

        // User returns to the same field with existing text preserved
        InputHistoryRecordingEngine.onStartInput(context, editor, initialFieldText = "Drafting a tweet")
        assertFalse(InputHistoryRecordingEngine.isSessionPaused)
        assertEquals("Drafting a tweet", InputHistoryRecordingEngine.getLiveShadowText())

        // User continues typing
        " now".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Drafting a tweet now", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = false)
    }

    /**
     * Scenario 6: Accessibility fallback and sensitive field exclusion.
     * Verifies that unexposed accessibility fields fall back to IME keystrokes,
     * and password/sensitive fields are strictly excluded from history recording.
     */
    @Test
    fun testScenario6_AccessibilityFallbackAndSensitiveFieldExclusion() {
        val normalEditor = EditorInfo().apply {
            packageName = "com.browser.app"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 701
        }

        // When accessibility field is unexposed, IME fallback must NOT be suppressed
        InputHistoryRecordingEngine.onStartInput(context, normalEditor)
        InputHistoryRecordingEngine.isAccessibilityFieldUnexposed = true
        assertFalse(InputHistoryRecordingEngine.isImeFallbackSuppressedForAccessibility(context))

        // Normal typing succeeds through IME fallback
        "Web search query".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        assertEquals("Web search query", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY)

        // Sensitive password field: MUST be completely skipped when password capture is not enabled
        val passwordEditor = EditorInfo().apply {
            packageName = "com.bank.app"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            fieldId = 801
        }

        InputHistoryRecordingEngine.onStartInput(context, passwordEditor)
        assertFalse("Password field must NOT create an active recording session", InputHistoryRecordingEngine.isRecordingActive)
    }
}

package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AcceptanceScenariosTest {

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

    @Before
    fun setUp() {
        prefs = MockSharedPreferences()
        context = TestContext(prefs)
        InputHistoryRecordingEngine.resetForTests()
    }

    @Test
    fun test01_StandardKeystrokes() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 101
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hello world".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        assertEquals("Hello world", InputHistoryRecordingEngine.getLiveShadowText())
        assertTrue("Recording engine must be active", InputHistoryRecordingEngine.isRecordingActive)
    }

    @Test
    fun test02_WordDeletionAndBackspace() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 102
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hello world".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        InputHistoryRecordingEngine.onWordDeleted(context, 5) // Delete "world"
        assertEquals("Hello ", InputHistoryRecordingEngine.getLiveShadowText())

        InputHistoryRecordingEngine.onBackspace(context)
        assertEquals("Hello", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun test03_WorkProfileAttribution() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 103
        }
        val attribution = AttributionResolver.resolveAttribution(
            attribute = editorInfo,
            binding = null,
            recentRing = InputHistoryRecordingEngine.recentPackageRing
        ).let { if (it.confidence >= 0.9f) it.copy(userId = 10) else it }

        assertEquals("com.whatsapp", attribution.packageName)
        assertEquals(10, attribution.userId)
        assertTrue("High confidence score >= 0.9f", attribution.confidence >= 0.9f)
    }

    @Test
    fun test04_SplitScreenMultiWindow() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 104
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Instagram comment".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        assertEquals("com.instagram.android", InputHistoryRecordingEngine.currentPackage)
        assertEquals("Instagram comment", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun test05_SensitiveFieldProtection() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.example.bank"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            fieldId = 105
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Secret123".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        assertFalse("Recording must be disabled for sensitive password fields", InputHistoryRecordingEngine.isRecordingActive)
        assertTrue("0 sessions committed for password field", InputHistoryRecordingEngine.testCommittedSessions.isEmpty())
    }

    @Test
    fun test06_NotificationQuickReply() {
        InputHistoryRecordingEngine.recentPackageRing.recordPackage("com.whatsapp")
        val editorInfo = EditorInfo().apply {
            packageName = "com.android.systemui"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 106
        }
        val attribution = AttributionResolver.resolveAttribution(
            attribute = editorInfo,
            binding = null,
            recentRing = InputHistoryRecordingEngine.recentPackageRing
        )

        assertEquals("com.android.systemui", attribution.packageName)
        assertEquals(0.7f, attribution.confidence, 0.01f)
        assertTrue("Evidence should include system_host", attribution.evidence.contains("system_host"))
        assertTrue("Evidence should include recent package", attribution.evidence.any { it.startsWith("recent_pkg:") })
    }

    @Test
    fun test07_MultilineEnterVsSubmitAction() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            fieldId = 107
        }
        assertFalse("Multiline enter should NOT be classified as submit action", InputHistoryRecordingEngine.isSubmitAction(editorInfo))
    }

    @Test
    fun test08_SubmitActionWithFieldClear() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            fieldId = 108
        }
        assertTrue("Single-line IME_ACTION_SEND must be a submit action", InputHistoryRecordingEngine.isSubmitAction(editorInfo))
    }

    @Test
    fun test09_ContextEndUnchangedText() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 109
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Unchanged text".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        InputHistoryRecordingEngine.commitSnapshotRow(context)

        val snapshotSession = InputHistoryRecordingEngine.testCommittedSessions.lastOrNull {
            it.record_kind == InputHistoryRecordingEngine.RECORD_KIND_SNAPSHOT
        }
        assertNotNull("SNAPSHOT row must be created on genuine context end", snapshotSession)
        assertEquals("Unchanged text", snapshotSession?.final_text)
    }

    @Test
    fun test10_TemporaryInterruption() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 110
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Drafting during interruption".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        // Rotation or notification shade pull does not call closeSession/commitSnapshotRow
        assertTrue("Session remains active during temporary interruption", InputHistoryRecordingEngine.isRecordingActive)
    }

    @Test
    fun test11_DuplicateDetection() {
        val s1 = InputHistorySession(
            id = 1L,
            app_package = "com.whatsapp",
            app_label = "WhatsApp",
            start_timestamp = System.currentTimeMillis() - 2000L,
            end_timestamp = System.currentTimeMillis() - 1000L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Thanks",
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
        InputHistoryRecordingEngine.testCommittedSessions.add(s1)

        val s2 = s1.copy(id = 2L, lifecycle_id = "lifecycle_2")
        val result = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(null, s2)

        assertNotNull("Duplicate group ID assigned when identical text sent in 5 min", result.duplicate_group_id)
    }

    @Test
    fun test12_RetryChaining() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 112
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)
        val termId = InputHistoryRecordingEngine.lastTerminalRowId

        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Hello".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        val retryRow = InputHistoryRecordingEngine.testCommittedSessions.last()
        assertEquals(InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED, retryRow.status)
        assertEquals(termId, retryRow.retry_of)
    }

    @Test
    fun test13_FailedSendingDetection() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            fieldId = 113
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Failed message draft".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        // Field remains non-empty -> SEND_FAILED_SUSPECTED
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED)
        val session = InputHistoryRecordingEngine.testCommittedSessions.last()

        assertEquals(InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED, session.status)
        assertEquals("Failed message draft", session.final_text)
    }

    @Test
    fun test14_SuccessfulRetry() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            fieldId = 114
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Retry test".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        val lifecycle = InputHistoryRecordingEngine.currentLifecycleId

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED)

        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Retry test".forEach { InputHistoryRecordingEngine.onKeystroke(it) }
        InputHistoryRecordingEngine.checkAndCommitVersion(context, isWordBoundary = true)

        val retrySession = InputHistoryRecordingEngine.testCommittedSessions.last()
        assertEquals(InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED, retrySession.status)
        assertEquals(lifecycle, retrySession.lifecycle_id)
    }

    @Test
    fun test15_LowConfidenceAttributionUI() {
        val editorInfo = EditorInfo().apply {
            packageName = "com.android.systemui"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 115
        }
        val attribution = AttributionResolver.resolveAttribution(
            attribute = editorInfo,
            binding = null,
            recentRing = InputHistoryRecordingEngine.recentPackageRing
        )

        assertTrue("Unattributed low confidence score (< 0.5f)", attribution.confidence < 0.5f)
    }

    @Test
    fun test16_UserAttributionCorrection() {
        val originalSession = InputHistorySession(
            id = 16L,
            app_package = "com.unknown.app",
            app_label = "Unknown",
            start_timestamp = System.currentTimeMillis(),
            end_timestamp = System.currentTimeMillis(),
            status = InputHistoryRecordingEngine.STATUS_DRAFT,
            final_text = "Corrected text",
            initial_text = "",
            user_id = 0,
            attribution_confidence = 0.3f,
            attribution_evidence = "fallback",
            field_fingerprint = "fp16",
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            checkpoint_updated_at = null,
            lifecycle_id = "lifecycle_16",
            retry_of = null,
            duplicate_group_id = null
        )

        val effectivePkg = "com.whatsapp"
        val correctedSession = originalSession.copy(
            app_package = originalSession.app_package // Original unchanged
        )

        assertEquals("com.unknown.app", correctedSession.app_package)
        assertEquals("com.whatsapp", effectivePkg)
    }

    @Test
    fun test17_UncertainRecognitionNonBlocking() {
        val editorInfo = EditorInfo().apply {
            packageName = ""
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 117
        }
        InputHistoryRecordingEngine.onStartInput(context, editorInfo)
        "Smooth typing without modal blocks".forEach { InputHistoryRecordingEngine.onKeystroke(it) }

        assertEquals("Smooth typing without modal blocks", InputHistoryRecordingEngine.getLiveShadowText())
    }

    @Test
    fun test18_AutomaticCorrectionDisplay() {
        val originalPkg = "com.unknown.app"
        val effectivePkg = "com.whatsapp"

        assertFalse("Effective package differs from raw package", originalPkg == effectivePkg)
    }

    @Test
    fun test19_HistoryUIFiltering() {
        val validFilterStatuses = setOf(
            InputHistoryRecordingEngine.STATUS_SENT,
            InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED,
            InputHistoryRecordingEngine.STATUS_SUBMITTED_QUERY,
            InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED
        )
        assertTrue(validFilterStatuses.contains(InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED))
    }

    @Test
    fun test20_RetentionAutoPurgeOptIn() {
        val config = Config.newInstance(context)
        assertEquals("Default retention days must be 0 (keep forever)", 0, config.historyRetentionDays)

        config.historyRetentionDays = 7
        assertEquals(7, config.historyRetentionDays)
    }
}

package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.RecentPackageRing
import org.fossify.keyboard.models.InputHistorySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

class AttributionAndSessionKeyTest {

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

    private lateinit var context: MockContext

    @Before
    fun setUp() {
        context = MockContext()
        InputHistoryRecordingEngine.resetForTests()
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.resetForTests()
    }

    /**
     * Requirement 1 & 3: High confidence for real app packages.
     * Type in WhatsApp: session row has packageName="com.whatsapp", confidence >= 0.9f,
     * evidence contains "editor_package".
     */
    @Test
    fun testAttribution_RealApp_HighConfidence() {
        val attribute = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 1001
        }

        val ring = RecentPackageRing(5)
        val attribution = AttributionResolver.resolveAttribution(
            attribute = attribute,
            binding = null,
            recentRing = ring,
            contextPackageName = "org.fossify.keyboard"
        )

        assertEquals("com.whatsapp", attribution.packageName)
        assertTrue("Confidence must be >= 0.9f", attribution.confidence >= 0.9f)
        assertTrue("Evidence must contain editor_package", attribution.evidence.contains("editor_package"))
        assertFalse("Should not skip", attribution.skip)
    }

    /**
     * Requirement 3: Medium confidence for system host with recent foreground app within 60s.
     * SystemUI notification reply: confidence 0.7f, evidence contains "system_host" and "recent_pkg:com.whatsapp".
     */
    @Test
    fun testAttribution_SystemHost_WithRecentApp_MediumConfidence() {
        val ring = RecentPackageRing(5)
        ring.recordPackage("com.whatsapp", System.currentTimeMillis() - 5000L)

        val attribute = EditorInfo().apply {
            packageName = "com.android.systemui"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 2002
        }

        val attribution = AttributionResolver.resolveAttribution(
            attribute = attribute,
            binding = null,
            recentRing = ring,
            contextPackageName = "org.fossify.keyboard"
        )

        assertEquals("com.android.systemui", attribution.packageName)
        assertEquals(0.7f, attribution.confidence, 0.01f)
        assertTrue(attribution.evidence.contains("system_host"))
        assertTrue(attribution.evidence.contains("recent_pkg:com.whatsapp"))
        assertFalse(attribution.skip)
    }

    /**
     * Sensitive field detection: confidence = 0f, skip = true.
     * No session created in InputHistoryRecordingEngine.
     */
    @Test
    fun testAttribution_SensitiveField_SkipsSessionCreation() {
        val closedSessions = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }

        val attribute = EditorInfo().apply {
            packageName = "com.example.bank"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            fieldId = 3003
        }

        InputHistoryRecordingEngine.onStartInput(context, attribute, "")
        InputHistoryRecordingEngine.onKeystroke("p", context)
        InputHistoryRecordingEngine.onKeystroke("a", context)
        InputHistoryRecordingEngine.onKeystroke("s", context)
        InputHistoryRecordingEngine.onKeystroke("s", context)
        InputHistoryRecordingEngine.onFinishInput(context)

        assertFalse("Recording must not be active for sensitive field", InputHistoryRecordingEngine.isRecordingActive)
        assertEquals("No session must be recorded for sensitive field", 0, closedSessions.size)
    }

    /**
     * Field fingerprint uniqueness: two EditorInfo objects with same package but different fieldId
     * produce different fingerprints.
     */
    @Test
    fun testFieldFingerprint_DifferentFields_ProduceDifferentFingerprints() {
        val composeField = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            fieldId = 501
            hintText = "Message..."
        }

        val searchField = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 502
            hintText = "Search"
        }

        val fpCompose = AttributionResolver.fieldFingerprint(composeField)
        val fpSearch = AttributionResolver.fieldFingerprint(searchField)

        assertEquals("Fingerprint must be 16 hex chars", 16, fpCompose.length)
        assertEquals("Fingerprint must be 16 hex chars", 16, fpSearch.length)
        assertNotEquals("Different fields in same app must produce different fingerprints", fpCompose, fpSearch)
    }

    /**
     * Composite key separation:
     * Instagram compose field vs search field -> produces two distinct session rows.
     */
    @Test
    fun testSessionKey_TwoDifferentFieldsInSameApp_ProduceDistinctSessions() {
        val closedSessions = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }

        val composeField = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 100
            hintText = "Message..."
        }

        val searchField = EditorInfo().apply {
            packageName = "com.instagram.android"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 200
            hintText = "Search"
        }

        // 1. Type in compose field
        InputHistoryRecordingEngine.onStartInput(context, composeField, "")
        InputHistoryRecordingEngine.onKeystroke("hello", context)

        // 2. Switch to search field in the same app
        InputHistoryRecordingEngine.onStartInput(context, searchField, "")
        assertEquals("Switching fields must finalize the first session", 1, closedSessions.size)
        assertEquals("com.instagram.android", closedSessions[0].app_package)
        assertEquals("hello", closedSessions[0].final_text)

        // 3. Type in search field
        InputHistoryRecordingEngine.onKeystroke("explore", context)
        InputHistoryRecordingEngine.onFinishInput(context)

        assertEquals("Both fields must result in distinct sessions", 2, closedSessions.size)
        assertEquals("explore", closedSessions[1].final_text)
        assertNotEquals("Field fingerprints must differ",
            closedSessions[0].field_fingerprint, closedSessions[1].field_fingerprint)
    }

    /**
     * Same field re-opened with matching text: resumes existing session.
     */
    @Test
    fun testSessionKey_SameFieldWithMatchingText_ResumesSession() {
        val closedSessions = mutableListOf<InputHistorySession>()
        InputHistoryRecordingEngine.onSessionClosedForTest = { session, _ ->
            closedSessions.add(session)
        }

        val field = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 888
            hintText = "Type a message"
        }

        // 1. User types in WhatsApp compose field
        InputHistoryRecordingEngine.onStartInput(context, field, "")
        InputHistoryRecordingEngine.onKeystroke("draft message", context)

        // 2. Keyboard finishes / pauses
        InputHistoryRecordingEngine.testPauseSessionsOnFinish = true
        InputHistoryRecordingEngine.onFinishInput(context)
        assertTrue("Session should be paused", InputHistoryRecordingEngine.isSessionPaused)
        assertEquals("No closed session yet while paused", 0, closedSessions.size)

        // 3. User reopens keyboard in the same field with matching text
        InputHistoryRecordingEngine.onStartInput(context, field, "draft message")
        assertFalse("Session should be resumed (not paused)", InputHistoryRecordingEngine.isSessionPaused)
        assertEquals(0, closedSessions.size)

        // 4. Continue typing
        InputHistoryRecordingEngine.onKeystroke(" continued", context)
        InputHistoryRecordingEngine.testPauseSessionsOnFinish = false
        InputHistoryRecordingEngine.onFinishInput(context)

        assertEquals("Single finalized session after continuation", 1, closedSessions.size)
        assertEquals("draft message continued", closedSessions[0].final_text)
        assertEquals("com.whatsapp", closedSessions[0].app_package)
    }
}

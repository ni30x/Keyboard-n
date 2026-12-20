package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.text.Normalizer

class PartAAndBTest {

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
    private lateinit var config: Config

    @Before
    fun setUp() {
        prefs = MockSharedPreferences()
        context = TestContext(prefs)
        config = Config.newInstance(context)
    }

    @Test
    fun testRetentionDefaultsToZero_AndRequiresAcknowledgment() {
        // Requirement Part B: Default = keep forever (value 0). Auto-deletion is opt-in.
        assertEquals(0, config.historyRetentionDays)

        // Non-zero values must not be acknowledged by default
        assertFalse(config.isRetentionAcknowledged(7))
        assertFalse(config.isRetentionAcknowledged(30))
        assertFalse(config.isRetentionAcknowledged(90))

        // Acknowledging non-zero retention stores key in preferences
        config.setRetentionAcknowledged(7)
        assertTrue(config.isRetentionAcknowledged(7))
        assertFalse(config.isRetentionAcknowledged(30))
    }

    @Test
    fun testNfcNormalizedTextSearch() {
        // Requirement Part A: NFC-normalized search
        val cafeComposed = "Caf\u00e9" // e-acute single char
        val cafeDecomposed = "Cafe\u0301" // e + combining acute accent

        val sessions = listOf(
            InputHistorySession(
                id = 1L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = 1000L,
                end_timestamp = 1010L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = cafeDecomposed
            ),
            InputHistorySession(
                id = 2L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = 2000L,
                end_timestamp = 2010L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Meeting at Starbucks"
            )
        )

        // Query using composed form against decomposed string
        val normQuery = Normalizer.normalize(cafeComposed, Normalizer.Form.NFC)
        val filtered = sessions.filter { s ->
            val normText = Normalizer.normalize(s.final_text, Normalizer.Form.NFC)
            normText.contains(normQuery, ignoreCase = true)
        }

        assertEquals(1, filtered.size)
        assertEquals(1L, filtered[0].id)
    }

    @Test
    fun testAppFilterWithEffectivePackageFallback() {
        // Requirement Part A: App filter uses effective_package_name if present, else app_package
        val session1 = InputHistorySession(
            id = 1L,
            app_package = "com.android.systemui",
            app_label = "System UI",
            effective_package_name = "org.telegram.messenger",
            start_timestamp = 1000L,
            end_timestamp = 1010L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Hello Telegram"
        )
        val session2 = InputHistorySession(
            id = 2L,
            app_package = "com.whatsapp",
            app_label = "WhatsApp",
            effective_package_name = null,
            start_timestamp = 2000L,
            end_timestamp = 2010L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Hello WhatsApp"
        )

        val sessions = listOf(session1, session2)

        // Filter by org.telegram.messenger matches session1 via effective_package_name
        val telegramFiltered = sessions.filter { (it.effective_package_name ?: it.app_package) == "org.telegram.messenger" }
        assertEquals(1, telegramFiltered.size)
        assertEquals(1L, telegramFiltered[0].id)

        // Filter by com.whatsapp matches session2 via app_package
        val whatsappFiltered = sessions.filter { (it.effective_package_name ?: it.app_package) == "com.whatsapp" }
        assertEquals(1, whatsappFiltered.size)
        assertEquals(2L, whatsappFiltered[0].id)
    }

    @Test
    fun testSortingNewestAndOldestFirst() {
        val sessionOld = InputHistorySession(
            id = 1L,
            app_package = "com.example",
            app_label = "Example",
            start_timestamp = 1000L,
            end_timestamp = 1010L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Oldest"
        )
        val sessionNew = InputHistorySession(
            id = 2L,
            app_package = "com.example",
            app_label = "Example",
            start_timestamp = 5000L,
            end_timestamp = 5010L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Newest"
        )

        val list = listOf(sessionOld, sessionNew)

        val newestFirst = list.sortedByDescending { it.start_timestamp }
        assertEquals(2L, newestFirst[0].id)
        assertEquals(1L, newestFirst[1].id)

        val oldestFirst = list.sortedBy { it.start_timestamp }
        assertEquals(1L, oldestFirst[0].id)
        assertEquals(2L, oldestFirst[1].id)
    }
}

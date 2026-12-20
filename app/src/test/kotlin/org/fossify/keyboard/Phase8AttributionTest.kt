package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.sqlite.db.SupportSQLiteDatabase
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.AttributionCorrection
import org.fossify.keyboard.models.InputHistorySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

class Phase8AttributionTest {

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
    fun testMigration5To6_AddsAttributionCorrectionsTableAndEffectiveColumns() {
        val executedSqlStatements = ArrayList<String>()

        val mockDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSqlStatements.add(args[0].toString())
            }
            null
        } as SupportSQLiteDatabase

        assertEquals(5, InputHistoryDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, InputHistoryDatabase.MIGRATION_5_6.endVersion)

        InputHistoryDatabase.MIGRATION_5_6.migrate(mockDb)

        val alterEffectivePkg = executedSqlStatements.find { it.contains("ALTER TABLE `input_history` ADD COLUMN `effective_package_name`") }
        assertTrue("Expected ALTER TABLE adding effective_package_name", alterEffectivePkg != null)

        val tableSql = executedSqlStatements.find { it.contains("CREATE TABLE IF NOT EXISTS `attribution_corrections`") }
        assertTrue("Expected CREATE TABLE for attribution_corrections", tableSql != null)
        assertTrue("Expected FK to input_history(id)", tableSql!!.contains("FOREIGN KEY(`record_id`) REFERENCES `input_history`(`id`)"))

        val indexSql = executedSqlStatements.find { it.contains("CREATE INDEX IF NOT EXISTS `index_attribution_corrections_record_id`") }
        assertTrue("Expected index on record_id", indexSql != null)

        for (sql in executedSqlStatements) {
            assertFalse("Migration must never drop input_history", sql.uppercase().contains("DROP TABLE `INPUT_HISTORY`"))
        }
    }

    @Test
    fun testAttributionCorrection_PreservesOriginalPackageName() {
        val originalSession = InputHistorySession(
            id = 101L,
            app_package = "com.android.systemui",
            app_label = "System UI",
            start_timestamp = System.currentTimeMillis(),
            end_timestamp = System.currentTimeMillis() + 1000,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Hello notification reply",
            attribution_confidence = 0.2f,
            attribution_evidence = "[\"system_host\"]",
            effective_package_name = null,
            corrected_at = null
        )

        // First correction: user re-attributes to Telegram
        val correction1 = AttributionCorrection(
            id = 1L,
            record_id = originalSession.id,
            old_user_id = originalSession.user_id,
            old_package_name = originalSession.app_package,
            new_user_id = 0,
            new_package_name = "org.telegram.messenger",
            evidence = "user_selected",
            created_at = System.currentTimeMillis()
        )

        val correctedSession1 = originalSession.copy(
            effective_user_id = correction1.new_user_id,
            effective_package_name = correction1.new_package_name,
            corrected_at = correction1.created_at
        )

        // Verify original package_name is preserved unchanged
        assertEquals("com.android.systemui", correctedSession1.app_package)
        assertEquals("org.telegram.messenger", correctedSession1.effective_package_name)
        assertNotNull(correctedSession1.corrected_at)

        // Second correction: user changes mind to WhatsApp
        val correction2 = AttributionCorrection(
            id = 2L,
            record_id = originalSession.id,
            old_user_id = originalSession.user_id,
            old_package_name = originalSession.app_package,
            new_user_id = 0,
            new_package_name = "com.whatsapp",
            evidence = "user_selected",
            created_at = System.currentTimeMillis() + 5000
        )

        val correctedSession2 = correctedSession1.copy(
            effective_user_id = correction2.new_user_id,
            effective_package_name = correction2.new_package_name,
            corrected_at = correction2.created_at
        )

        // Verify latest correction wins in UI while original package_name remains com.android.systemui
        assertEquals("com.android.systemui", correctedSession2.app_package)
        assertEquals("com.whatsapp", correctedSession2.effective_package_name)
        assertEquals(correction2.created_at, correctedSession2.corrected_at)
    }

    @Test
    fun testCoalesceEffectivePackage_FallbackToOriginalWhenNull() {
        val uncorrected = InputHistorySession(
            id = 1L,
            app_package = "com.example.notes",
            app_label = "Notes",
            start_timestamp = System.currentTimeMillis(),
            end_timestamp = System.currentTimeMillis(),
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Testing coalesce",
            effective_package_name = null
        )

        val effectivePkgUncorrected = uncorrected.effective_package_name ?: uncorrected.app_package
        assertEquals("com.example.notes", effectivePkgUncorrected)

        val corrected = uncorrected.copy(
            effective_package_name = "com.example.notes.pro",
            corrected_at = System.currentTimeMillis()
        )

        val effectivePkgCorrected = corrected.effective_package_name ?: corrected.app_package
        assertEquals("com.example.notes.pro", effectivePkgCorrected)
    }
}

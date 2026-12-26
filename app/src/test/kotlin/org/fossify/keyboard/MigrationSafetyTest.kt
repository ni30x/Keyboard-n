package org.fossify.keyboard

import androidx.sqlite.db.SupportSQLiteDatabase
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class MigrationSafetyTest {

    @Test
    fun testMigration1To2_PreservesInputHistoryAndCreatesDeletionEvents() {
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

        // Verify migration metadata
        assertEquals(1, InputHistoryDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, InputHistoryDatabase.MIGRATION_1_2.endVersion)

        // Execute migration
        InputHistoryDatabase.MIGRATION_1_2.migrate(mockDb)

        // 1. Verify deletion_events table was created
        val tableSql = executedSqlStatements.find { it.contains("CREATE TABLE IF NOT EXISTS `deletion_events`") }
        assertTrue("Expected CREATE TABLE for deletion_events", tableSql != null)
        assertTrue("Expected foreign key cascade to input_history", tableSql!!.contains("FOREIGN KEY(`session_id`) REFERENCES `input_history`(`id`)"))

        // 2. Verify index on session_id was created
        val indexSql = executedSqlStatements.find { it.contains("CREATE INDEX IF NOT EXISTS `index_deletion_events_session_id`") }
        assertTrue("Expected CREATE INDEX on deletion_events(session_id)", indexSql != null)

        // 3. Verify input_history was never dropped or altered destructively
        for (sql in executedSqlStatements) {
            assertFalse("Migration must never execute DROP TABLE on input_history", sql.uppercase().contains("DROP TABLE"))
        }
    }

    @Test
    fun testMigration2To3_PreservesAllRowsAndStatuses() {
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

        // Verify migration 2->3 metadata
        assertEquals(2, InputHistoryDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, InputHistoryDatabase.MIGRATION_2_3.endVersion)

        // Execute migration
        InputHistoryDatabase.MIGRATION_2_3.migrate(mockDb)

        // 1. Verify initial_text column addition
        val alterSql = executedSqlStatements.find { it.contains("ALTER TABLE `input_history` ADD COLUMN `initial_text`") }
        assertTrue("Expected ALTER TABLE adding initial_text column", alterSql != null)
        assertTrue("Expected default value for initial_text", alterSql!!.contains("DEFAULT ''"))

        // 2. Verify input_history was never dropped
        for (sql in executedSqlStatements) {
            assertFalse("Migration 2->3 must never drop input_history", sql.uppercase().contains("DROP TABLE"))
        }
    }

    @Test
    fun testMigration6To7_AddsPasswordColumnsNonDestructively() {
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

        assertEquals(6, InputHistoryDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, InputHistoryDatabase.MIGRATION_6_7.endVersion)

        InputHistoryDatabase.MIGRATION_6_7.migrate(mockDb)

        val isPasswordAlter = executedSqlStatements.find {
            it.contains("ALTER TABLE `input_history` ADD COLUMN `is_password_entry`")
        }
        val vaultIdAlter = executedSqlStatements.find {
            it.contains("ALTER TABLE `input_history` ADD COLUMN `vault_entry_id`")
        }

        assertTrue("Expected ALTER TABLE adding is_password_entry column", isPasswordAlter != null)
        assertTrue("Expected default 0 for is_password_entry", isPasswordAlter!!.contains("DEFAULT 0"))
        assertTrue("Expected ALTER TABLE adding vault_entry_id column", vaultIdAlter != null)
        assertTrue("Expected DEFAULT NULL for vault_entry_id", vaultIdAlter!!.contains("DEFAULT NULL"))

        for (sql in executedSqlStatements) {
            assertFalse("Migration 6->7 must never drop input_history", sql.uppercase().contains("DROP TABLE"))
        }
    }

    @Test
    fun testMigration7To8_CreatesChatMessageDraftsWithoutDroppingExistingTables() {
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

        assertEquals(7, InputHistoryDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, InputHistoryDatabase.MIGRATION_7_8.endVersion)

        InputHistoryDatabase.MIGRATION_7_8.migrate(mockDb)

        val createTable = executedSqlStatements.find {
            it.contains("CREATE TABLE IF NOT EXISTS `chat_message_drafts`")
        }
        assertTrue("Expected CREATE TABLE for chat_message_drafts", createTable != null)
        assertTrue("Expected masked_preview column default", createTable!!.contains("`masked_preview`"))
        assertTrue("Expected encrypted_content_ref column", createTable.contains("`encrypted_content_ref`"))
        assertTrue(
            "Expected index on session_id",
            executedSqlStatements.any { it.contains("index_chat_message_drafts_session_id") }
        )
        assertTrue(
            "Expected index on created_at_millis",
            executedSqlStatements.any { it.contains("index_chat_message_drafts_created_at") }
        )

        for (sql in executedSqlStatements) {
            val upper = sql.uppercase()
            assertFalse("Migration 7->8 must never drop existing tables", upper.contains("DROP TABLE"))
            assertFalse("Migration 7->8 must never delete from input_history", upper.contains("DELETE FROM"))
        }
    }

    @Test
    fun testMigration8To9_AddsFieldAndRecipientColumnsNonDestructively() {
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

        assertEquals(8, InputHistoryDatabase.MIGRATION_8_9.startVersion)
        assertEquals(9, InputHistoryDatabase.MIGRATION_8_9.endVersion)

        InputHistoryDatabase.MIGRATION_8_9.migrate(mockDb)

        val expectedColumns = listOf(
            "field_type",
            "field_label",
            "field_hint",
            "field_resource_id",
            "field_confidence",
            "field_identity_status",
            "field_detection_source",
            "recipient_type",
            "recipient_display_name",
            "recipient_username",
            "recipient_email",
            "recipient_confidence",
            "recipient_source",
            "context_last_verified_at"
        )
        for (col in expectedColumns) {
            assertTrue(
                "Expected ALTER TABLE adding `$col` column",
                executedSqlStatements.any { it.contains("ALTER TABLE `input_history` ADD COLUMN `$col`") }
            )
        }

        for (sql in executedSqlStatements) {
            val upper = sql.uppercase()
            assertFalse("Migration 8->9 must never drop existing tables", upper.contains("DROP TABLE"))
            assertFalse("Migration 8->9 must never delete from input_history", upper.contains("DELETE FROM"))
        }
    }

    @Test
    fun testMigration9To10_AddsMinimalIndexesNonDestructively() {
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

        assertEquals(9, InputHistoryDatabase.MIGRATION_9_10.startVersion)
        assertEquals(10, InputHistoryDatabase.MIGRATION_9_10.endVersion)

        InputHistoryDatabase.MIGRATION_9_10.migrate(mockDb)

        assertEquals(3, executedSqlStatements.size)
        assertTrue(
            "Expected composite lifecycle index",
            executedSqlStatements.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_input_history_lifecycle_id_end_timestamp_id`") &&
                    it.contains("(`lifecycle_id` ASC, `end_timestamp` DESC, `id` DESC)")
            }
        )
        assertTrue(
            "Expected start_timestamp index",
            executedSqlStatements.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_input_history_start_timestamp`")
            }
        )
        assertTrue(
            "Expected end_timestamp index",
            executedSqlStatements.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_input_history_end_timestamp`")
            }
        )

        for (sql in executedSqlStatements) {
            val upper = sql.uppercase()
            assertFalse("Migration 9->10 must never drop existing tables", upper.contains("DROP TABLE"))
            assertFalse("Migration 9->10 must never delete from input_history", upper.contains("DELETE FROM"))
            assertFalse("Migration 9->10 must never alter table rows", upper.contains("UPDATE "))
        }
    }
}

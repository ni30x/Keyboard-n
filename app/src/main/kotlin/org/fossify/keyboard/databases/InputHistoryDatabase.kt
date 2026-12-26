package org.fossify.keyboard.databases

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.fossify.keyboard.interfaces.AttributionCorrectionDao
import org.fossify.keyboard.interfaces.ChatMessageDraftDao
import org.fossify.keyboard.interfaces.DeletionEventDao
import org.fossify.keyboard.interfaces.InputHistoryDao
import org.fossify.keyboard.models.AttributionCorrection
import org.fossify.keyboard.models.ChatMessageDraftEntity
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession

@Database(
    entities = [
        InputHistorySession::class,
        DeletionEvent::class,
        AttributionCorrection::class,
        ChatMessageDraftEntity::class
    ],
    version = 10,
    exportSchema = true
)
abstract class InputHistoryDatabase : RoomDatabase() {

    abstract fun inputHistoryDao(): InputHistoryDao
    abstract fun deletionEventDao(): DeletionEventDao
    abstract fun attributionCorrectionDao(): AttributionCorrectionDao
    abstract fun chatMessageDraftDao(): ChatMessageDraftDao

    companion object {
        @Volatile
        private var db: InputHistoryDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `deletion_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `session_id` INTEGER NOT NULL,
                        `char_or_word` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `deleted_at` INTEGER NOT NULL,
                        FOREIGN KEY(`session_id`) REFERENCES `input_history`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_deletion_events_session_id` ON `deletion_events` (`session_id`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `initial_text` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `user_id` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `attribution_confidence` REAL NOT NULL DEFAULT 1.0")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `attribution_evidence` TEXT DEFAULT 'legacy'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_fingerprint` TEXT NOT NULL DEFAULT 'legacy'")
                db.execSQL("UPDATE `input_history` SET `attribution_evidence` = 'legacy' WHERE `attribution_evidence` IS NULL")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `record_kind` TEXT NOT NULL DEFAULT 'LEGACY'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `checkpoint_updated_at` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `lifecycle_id` TEXT NOT NULL DEFAULT 'legacy'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `retry_of` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `duplicate_group_id` TEXT DEFAULT NULL")
                db.execSQL("UPDATE `input_history` SET `record_kind` = 'LEGACY' WHERE `record_kind` IS NULL OR `record_kind` = ''")
                db.execSQL("UPDATE `input_history` SET `lifecycle_id` = 'legacy' WHERE `lifecycle_id` IS NULL OR `lifecycle_id` = ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `effective_user_id` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `effective_package_name` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `corrected_at` INTEGER DEFAULT NULL")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `attribution_corrections` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `record_id` INTEGER NOT NULL,
                        `old_user_id` INTEGER DEFAULT NULL,
                        `old_package_name` TEXT NOT NULL,
                        `new_user_id` INTEGER DEFAULT NULL,
                        `new_package_name` TEXT NOT NULL,
                        `evidence` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`record_id`) REFERENCES `input_history`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_attribution_corrections_record_id` ON `attribution_corrections` (`record_id`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `is_password_entry` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `vault_entry_id` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_message_drafts` (
                        `event_id` TEXT NOT NULL,
                        `session_id` TEXT NOT NULL,
                        `sequence_number` INTEGER NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL,
                        `target_package_name` TEXT NOT NULL,
                        `field_type` TEXT NOT NULL,
                        `is_password_entry` INTEGER NOT NULL DEFAULT 0,
                        `message_status` TEXT NOT NULL,
                        `recipient_token` TEXT DEFAULT NULL,
                        `recipient_source` TEXT NOT NULL,
                        `recipient_confidence` TEXT NOT NULL,
                        `masked_preview` TEXT NOT NULL DEFAULT '••••••••',
                        `encrypted_content_ref` TEXT NOT NULL,
                        `deleted_at_millis` INTEGER DEFAULT NULL,
                        PRIMARY KEY(`event_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_session_id` ON `chat_message_drafts` (`session_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_created_at` ON `chat_message_drafts` (`created_at_millis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_package` ON `chat_message_drafts` (`target_package_name`)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_type` TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_label` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_hint` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_resource_id` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_confidence` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_identity_status` TEXT NOT NULL DEFAULT 'UNAVAILABLE'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `field_detection_source` TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_type` TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_display_name` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_username` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_email` TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_confidence` TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `recipient_source` TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE `input_history` ADD COLUMN `context_last_verified_at` INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_input_history_lifecycle_id_end_timestamp_id` ON `input_history` (`lifecycle_id` ASC, `end_timestamp` DESC, `id` DESC)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_input_history_start_timestamp` ON `input_history` (`start_timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_input_history_end_timestamp` ON `input_history` (`end_timestamp`)")
            }
        }

        fun getInstance(context: Context): InputHistoryDatabase {
            if (db == null) {
                synchronized(InputHistoryDatabase::class) {
                    if (db == null) {
                        db = Room.databaseBuilder(
                            context.applicationContext,
                            InputHistoryDatabase::class.java,
                            "input_history.db"
                        )
                        .addMigrations(
                            MIGRATION_1_2,
                            MIGRATION_2_3,
                            MIGRATION_3_4,
                            MIGRATION_4_5,
                            MIGRATION_5_6,
                            MIGRATION_6_7,
                            MIGRATION_7_8,
                            MIGRATION_8_9,
                            MIGRATION_9_10
                        )
                        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                        .build()
                    }
                }
            }
            return db!!
        }

        fun destroyInstance() {
            synchronized(InputHistoryDatabase::class) {
                val existing = db
                db = null
                try {
                    existing?.close()
                } catch (_: Exception) {
                }
            }
        }
    }
}

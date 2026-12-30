package org.fossify.keyboard.databases

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.fossify.keyboard.interfaces.LearnedWordsDao
import org.fossify.keyboard.models.LearnedTransition
import org.fossify.keyboard.models.LearnedWord
import org.fossify.keyboard.models.RejectedSuggestion

@Database(
    entities = [
        LearnedWord::class,
        LearnedTransition::class,
        RejectedSuggestion::class
    ],
    version = 2,
    exportSchema = true
)
abstract class LearnedWordsDatabase : RoomDatabase() {

    abstract fun learnedWordsDao(): LearnedWordsDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `learned_words` ADD COLUMN `language` TEXT NOT NULL DEFAULT 'en'"
                )
                db.execSQL(
                    "ALTER TABLE `learned_words` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'history'"
                )
                db.execSQL(
                    "ALTER TABLE `learned_words` ADD COLUMN `is_blacklisted` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `learned_transitions` (
                        `prev_word` TEXT NOT NULL,
                        `prev_prev_word` TEXT NOT NULL,
                        `next_word` TEXT NOT NULL,
                        `language` TEXT NOT NULL DEFAULT 'en',
                        `count` INTEGER NOT NULL,
                        `last_used` INTEGER NOT NULL,
                        `source` TEXT NOT NULL DEFAULT 'history',
                        PRIMARY KEY(`prev_word`, `prev_prev_word`, `next_word`, `language`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `rejected_suggestions` (
                        `typed` TEXT NOT NULL,
                        `rejected` TEXT NOT NULL,
                        `language` TEXT NOT NULL DEFAULT 'en',
                        `count` INTEGER NOT NULL,
                        `last_used` INTEGER NOT NULL,
                        PRIMARY KEY(`typed`, `rejected`, `language`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var db: LearnedWordsDatabase? = null

        fun getInstance(context: Context): LearnedWordsDatabase {
            val current = db
            if (current != null) return current
            return synchronized(LearnedWordsDatabase::class) {
                db ?: Room.databaseBuilder(
                    context.applicationContext,
                    LearnedWordsDatabase::class.java,
                    "learned_words.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { created ->
                        created.openHelper.setWriteAheadLoggingEnabled(true)
                        db = created
                    }
            }
        }

        fun destroyInstance() {
            synchronized(LearnedWordsDatabase::class) {
                db?.close()
                db = null
            }
        }
    }
}

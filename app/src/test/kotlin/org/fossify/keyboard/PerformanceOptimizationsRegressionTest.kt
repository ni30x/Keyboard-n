package org.fossify.keyboard

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import org.fossify.commons.extensions.getSharedPrefs
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.extensions.safeStorageContext
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.Config as AppConfig
import org.fossify.keyboard.helpers.InputContextExtractor
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.services.InputHistoryAccessibilityService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PerformanceOptimizationsRegressionTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryDatabase.destroyInstance()
        context.deleteDatabase("input_history.db")
        context.safeStorageContext.getSharedPrefs().edit().clear().commit()
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryDatabase.destroyInstance()
        context.deleteDatabase("input_history.db")
    }

    @Test
    fun hoistedRegexes_preserveExactEmailCueMatchingAndWordBoundaries() {
        fun classify(
            label: String? = null,
            hint: String? = null,
            siblings: List<String> = emptyList()
        ): FieldClassification {
            return InputContextExtractor.classifyFromMetadata(
                packageName = "com.google.android.gm",
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorInfo.IME_ACTION_NEXT,
                isMultiLine = false,
                className = "android.widget.EditText",
                viewIdName = null,
                hintText = hint,
                labelText = label,
                siblingLabels = siblings,
                hasComposeRecipientsInWindow = true
            ).first
        }

        // Positive matches (label, hint, case-insensitive sibling with/without colon)
        assertEquals(FieldClassification.EMAIL_RECIPIENT_BCC, classify(label = "BCC recipients"))
        assertEquals(FieldClassification.EMAIL_RECIPIENT_BCC, classify(hint = "Add bcc"))
        assertEquals(FieldClassification.EMAIL_RECIPIENT_BCC, classify(siblings = listOf("  Bcc:  ")))

        assertEquals(FieldClassification.EMAIL_RECIPIENT_CC, classify(label = "CC list"))
        assertEquals(FieldClassification.EMAIL_RECIPIENT_CC, classify(hint = "Enter cc"))
        assertEquals(FieldClassification.EMAIL_RECIPIENT_CC, classify(siblings = listOf("CC:")))

        assertEquals(FieldClassification.EMAIL_RECIPIENT_TO, classify(label = "To:"))
        assertEquals(FieldClassification.EMAIL_RECIPIENT_TO, classify(siblings = listOf(" to ")))

        assertEquals(FieldClassification.EMAIL_SUBJECT, classify(label = "Email subject"))
        assertEquals(FieldClassification.EMAIL_SUBJECT, classify(hint = "Subject line"))
        assertEquals(FieldClassification.EMAIL_SUBJECT, classify(siblings = listOf("Subject:")))

        // Negative boundary cases must NOT falsely trigger BCC/CC/To/Subject
        val emailCueTypes = setOf(
            FieldClassification.EMAIL_RECIPIENT_BCC,
            FieldClassification.EMAIL_RECIPIENT_CC,
            FieldClassification.EMAIL_RECIPIENT_TO,
            FieldClassification.EMAIL_SUBJECT
        )
        assertFalse(classify(label = "account") in emailCueTypes)
        assertFalse(classify(label = "occur") in emailCueTypes)
        assertFalse(classify(label = "subjective") in emailCueTypes)
        assertFalse(classify(siblings = listOf("Topic:")) in emailCueTypes)
        assertFalse(classify(siblings = listOf("bccs:")) in emailCueTypes)
    }

    @Test
    fun migration9To10_upgradesRealV9DatabaseAndImprovesQueryPlansWithoutChangingResults() {
        val dbFile: File = context.getDatabasePath("migration_9_10_test.db")
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Build real v9 database matching pre-index schema
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `input_history` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `app_package` TEXT NOT NULL,
                `app_label` TEXT NOT NULL,
                `start_timestamp` INTEGER NOT NULL,
                `end_timestamp` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                `final_text` TEXT NOT NULL,
                `initial_text` TEXT NOT NULL DEFAULT '',
                `user_id` INTEGER,
                `attribution_confidence` REAL NOT NULL DEFAULT 1.0,
                `attribution_evidence` TEXT,
                `field_fingerprint` TEXT NOT NULL DEFAULT 'legacy',
                `record_kind` TEXT NOT NULL DEFAULT 'LEGACY',
                `checkpoint_updated_at` INTEGER,
                `lifecycle_id` TEXT NOT NULL DEFAULT 'legacy',
                `retry_of` INTEGER,
                `duplicate_group_id` TEXT,
                `effective_user_id` INTEGER,
                `effective_package_name` TEXT,
                `corrected_at` INTEGER,
                `is_password_entry` INTEGER NOT NULL DEFAULT 0,
                `vault_entry_id` TEXT,
                `field_type` TEXT NOT NULL DEFAULT 'UNKNOWN',
                `field_label` TEXT,
                `field_hint` TEXT,
                `field_resource_id` TEXT,
                `field_confidence` REAL NOT NULL DEFAULT 0.0,
                `field_identity_status` TEXT NOT NULL DEFAULT 'UNAVAILABLE',
                `field_detection_source` TEXT NOT NULL DEFAULT 'UNKNOWN',
                `recipient_type` TEXT NOT NULL DEFAULT 'UNKNOWN',
                `recipient_display_name` TEXT,
                `recipient_username` TEXT,
                `recipient_email` TEXT,
                `recipient_confidence` TEXT NOT NULL DEFAULT 'UNKNOWN',
                `recipient_source` TEXT NOT NULL DEFAULT 'NONE',
                `context_last_verified_at` INTEGER
            )
            """.trimIndent()
        )
        rawDb.execSQL(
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
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_deletion_events_session_id` ON `deletion_events` (`session_id`)")
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `attribution_corrections` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `record_id` INTEGER NOT NULL,
                `old_user_id` INTEGER,
                `old_package_name` TEXT NOT NULL,
                `new_user_id` INTEGER,
                `new_package_name` TEXT NOT NULL,
                `evidence` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                FOREIGN KEY(`record_id`) REFERENCES `input_history`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_attribution_corrections_record_id` ON `attribution_corrections` (`record_id`)")
        rawDb.execSQL(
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
                `recipient_token` TEXT,
                `recipient_source` TEXT NOT NULL,
                `recipient_confidence` TEXT NOT NULL,
                `masked_preview` TEXT NOT NULL DEFAULT '••••••••',
                `encrypted_content_ref` TEXT NOT NULL,
                `deleted_at_millis` INTEGER,
                PRIMARY KEY(`event_id`)
            )
            """.trimIndent()
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_session_id` ON `chat_message_drafts` (`session_id`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_created_at` ON `chat_message_drafts` (`created_at_millis`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_message_drafts_package` ON `chat_message_drafts` (`target_package_name`)")

        val base = 1_700_000_000_000L
        for (i in 0 until 200) {
            val st = base + i * 10_000L
            val et = st + 2_000L
            val lid = if (i == 50 || i == 51) "dup-lid" else "lid-$i"
            val pkg = if (i % 2 == 0) "com.whatsapp" else "org.telegram.messenger"
            rawDb.execSQL(
                "INSERT INTO input_history (app_package, app_label, start_timestamp, end_timestamp, status, final_text, field_fingerprint, record_kind, lifecycle_id) " +
                    "VALUES ('$pkg', 'App', $st, $et, 'SENT', 'msg $i', 'fp-${i % 10}', 'TERMINAL', '$lid')"
            )
        }
        rawDb.version = 9
        rawDb.close()

        val roomDb = Room.databaseBuilder(context, InputHistoryDatabase::class.java, "migration_9_10_test.db")
            .addMigrations(InputHistoryDatabase.MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = roomDb.inputHistoryDao()
            assertEquals(200, dao.getAllSessionsList().size)
            assertEquals(listOf("dup-lid"), dao.getLifecycleIdsWithDuplicates())
            assertEquals(2, dao.getSessionsByLifecycleId("dup-lid").size)
            assertTrue(dao.findRapidDuplicatesAnywhere("other-lid", base + 100_000L, base + 104_000L).isNotEmpty())
            assertNotNull(dao.findLatestSessionForField("com.whatsapp", null, "fp-0"))

            val supportDb = roomDb.openHelper.writableDatabase
            val indexNames = mutableSetOf<String>()
            supportDb.query("SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='input_history'").use { cursor ->
                while (cursor.moveToNext()) {
                    indexNames.add(cursor.getString(0))
                }
            }
            assertTrue(indexNames.contains("index_input_history_lifecycle_id_end_timestamp_id"))
            assertTrue(indexNames.contains("index_input_history_start_timestamp"))
            assertTrue(indexNames.contains("index_input_history_end_timestamp"))

            fun queryPlan(sql: String): String {
                val sb = StringBuilder()
                supportDb.query("EXPLAIN QUERY PLAN $sql").use { c ->
                    while (c.moveToNext()) {
                        sb.append(c.getString(3)).append('\n')
                    }
                }
                return sb.toString()
            }

            val lifecyclePlan = queryPlan(
                "SELECT * FROM input_history WHERE lifecycle_id = 'dup-lid' ORDER BY end_timestamp DESC, id DESC"
            )
            assertTrue("Expected lifecycle index in plan: $lifecyclePlan", lifecyclePlan.contains("index_input_history_lifecycle_id_end_timestamp_id"))
            assertFalse("Expected no temp B-tree for ORDER BY: $lifecyclePlan", lifecyclePlan.contains("USE TEMP B-TREE FOR ORDER BY"))

            val startTsPlan = queryPlan(
                "SELECT * FROM input_history WHERE COALESCE(effective_package_name, app_package) = 'com.whatsapp' AND lifecycle_id != 'x' AND start_timestamp >= ${base + 1_900_000L} AND record_kind IN ('VERSION', 'SNAPSHOT', 'TERMINAL')"
            )
            assertTrue("Expected start_timestamp index in plan: $startTsPlan", startTsPlan.contains("index_input_history_start_timestamp"))

            val endTsCoverPlan = queryPlan("SELECT end_timestamp FROM input_history")
            assertTrue("Expected covering end_timestamp index in plan: $endTsCoverPlan", endTsCoverPlan.contains("COVERING INDEX index_input_history_end_timestamp"))
        } finally {
            roomDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun startupRecovery_runsOncePerProcess_retriesOnFailure_andKeepsRetentionResponsive() {
        val db = InputHistoryDatabase.getInstance(context)
        val dao = db.inputHistoryDao()
        val oldTs = InputHistoryRecordingEngine.processStartTime - 60_000L

        fun <T> onDbThread(block: () -> T): T {
            var result: T? = null
            var error: Throwable? = null
            val t = Thread {
                try {
                    result = block()
                } catch (e: Throwable) {
                    error = e
                }
            }
            t.start()
            t.join(5000L)
            error?.let { throw it }
            @Suppress("UNCHECKED_CAST")
            return result as T
        }

        val oldDraftId = onDbThread {
            val id = dao.insertSession(
                InputHistorySession(
                    app_package = "com.example.chat",
                    app_label = "Chat",
                    start_timestamp = oldTs,
                    end_timestamp = oldTs + 1000L,
                    status = InputHistoryRecordingEngine.STATUS_DRAFT,
                    final_text = "unfinished",
                    record_kind = InputHistoryRecordingEngine.RECORD_KIND_VERSION,
                    lifecycle_id = "old-draft-1"
                )
            )
            dao.insertSession(
                InputHistorySession(
                    app_package = "com.example.chat",
                    app_label = "Chat",
                    start_timestamp = oldTs,
                    end_timestamp = oldTs + 500L,
                    status = InputHistoryRecordingEngine.STATUS_SENT,
                    final_text = "dup-a",
                    record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                    lifecycle_id = "dup-compact-1"
                )
            )
            dao.insertSession(
                InputHistorySession(
                    app_package = "com.example.chat",
                    app_label = "Chat",
                    start_timestamp = oldTs,
                    end_timestamp = oldTs + 1500L,
                    status = InputHistoryRecordingEngine.STATUS_SENT,
                    final_text = "dup-b",
                    record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                    lifecycle_id = "dup-compact-1"
                )
            )
            id
        }

        InputHistoryRecordingEngine.ioDispatcher = Dispatchers.IO

        // 1. Fail first recovery attempt -> must NOT mark complete and must allow retry
        var shouldFail = true
        InputHistoryRecordingEngine.dbWriteInterceptor = { _, label, block ->
            if (label == "startup_recovery" && shouldFail) {
                throw IllegalStateException("simulated transient sqlite failure")
            }
            block()
        }

        val failedOp = InputHistoryRecordingEngine.scheduleStartupMaintenanceIfNeeded(
            appContext = context,
            now = InputHistoryRecordingEngine.processStartTime + 1000L,
            resolvedFingerprint = "fp1"
        )
        assertNotNull(failedOp)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites())
        assertFalse(InputHistoryRecordingEngine.isStartupRecoveryCompletedForTest())
        assertFalse(InputHistoryRecordingEngine.isStartupRecoveryInFlightForTest())
        assertEquals(InputHistoryRecordingEngine.STATUS_DRAFT, onDbThread { dao.getSessionById(oldDraftId)?.status })

        // 2. Retry succeeds -> marks complete, recovers old draft, compacts duplicate lifecycle
        shouldFail = false
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        val retryOp = InputHistoryRecordingEngine.scheduleStartupMaintenanceIfNeeded(
            appContext = context,
            now = InputHistoryRecordingEngine.processStartTime + 2000L,
            resolvedFingerprint = "fp1"
        )
        assertNotNull(retryOp)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites())
        assertTrue(InputHistoryRecordingEngine.isStartupRecoveryCompletedForTest())
        assertFalse(InputHistoryRecordingEngine.isStartupRecoveryInFlightForTest())
        assertEquals(InputHistoryRecordingEngine.STATUS_RECOVERED, onDbThread { dao.getSessionById(oldDraftId)?.status })
        assertEquals(1, onDbThread { dao.getSessionsByLifecycleId("dup-compact-1").size })

        // 3. Subsequent call with retention disabled -> skips enqueueing recovery task entirely
        val secondOldDraftId = onDbThread {
            dao.insertSession(
                InputHistorySession(
                    app_package = "com.example.chat",
                    app_label = "Chat",
                    start_timestamp = oldTs,
                    end_timestamp = oldTs + 1000L,
                    status = InputHistoryRecordingEngine.STATUS_DRAFT,
                    final_text = "should not recover again",
                    record_kind = InputHistoryRecordingEngine.RECORD_KIND_VERSION,
                    lifecycle_id = "old-draft-2"
                )
            )
        }
        val skippedOp = InputHistoryRecordingEngine.scheduleStartupMaintenanceIfNeeded(
            appContext = context,
            now = InputHistoryRecordingEngine.processStartTime + 3000L,
            resolvedFingerprint = "fp1"
        )
        assertNull(skippedOp)
        assertEquals(InputHistoryRecordingEngine.STATUS_DRAFT, onDbThread { dao.getSessionById(secondOldDraftId)?.status })

        // 4. Enabling and acknowledging retention takes effect immediately on next start
        val expiredTs = InputHistoryRecordingEngine.processStartTime - (5L * 86_400_000L)
        val expiredId = onDbThread {
            dao.insertSession(
                InputHistorySession(
                    app_package = "com.example.chat",
                    app_label = "Chat",
                    start_timestamp = expiredTs,
                    end_timestamp = expiredTs + 1000L,
                    status = InputHistoryRecordingEngine.STATUS_SENT,
                    final_text = "expired",
                    record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                    lifecycle_id = "expired-1"
                )
            )
        }
        val appConfig = AppConfig.newInstance(context)
        appConfig.historyRetentionDays = 1
        appConfig.setRetentionAcknowledged(1)

        val retentionOp = InputHistoryRecordingEngine.scheduleStartupMaintenanceIfNeeded(
            appContext = context,
            now = InputHistoryRecordingEngine.processStartTime + 4000L,
            resolvedFingerprint = "fp1"
        )
        assertNotNull(retentionOp)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites())
        assertNull(onDbThread { dao.getSessionById(expiredId) })
        assertEquals(InputHistoryRecordingEngine.STATUS_DRAFT, onDbThread { dao.getSessionById(secondOldDraftId)?.status })
    }

    @Test
    fun accessibilityConfigSnapshot_isImmutableAndUpdatesImmediatelyOnPreferenceChange() {
        val controller = Robolectric.buildService(InputHistoryAccessibilityService::class.java)
        val service = controller.create().get()
        val appConfig = AppConfig.newInstance(context)
        appConfig.recordInputHistory = true
        appConfig.blockedHistoryPackages = hashSetOf()

        val initial = service.ensureConfigObserverAndGetSnapshot(context)
        assertNotNull(initial)
        assertTrue(initial!!.recordInputHistory)
        assertTrue(initial.blockedHistoryPackages.isEmpty())

        // Snapshot set must be immutable
        var threwUnsupported = false
        try {
            @Suppress("UNCHECKED_CAST")
            (initial.blockedHistoryPackages as MutableSet<String>).add("com.mutated")
        } catch (_: UnsupportedOperationException) {
            threwUnsupported = true
        }
        assertTrue("Snapshot blockedHistoryPackages must be unmodifiable", threwUnsupported)

        // Immediate opt-out update
        appConfig.recordInputHistory = false
        val afterOptOut = service.ensureConfigObserverAndGetSnapshot(context)
        assertNotNull(afterOptOut)
        assertFalse(afterOptOut!!.recordInputHistory)

        // Immediate blocked package addition
        appConfig.blockedHistoryPackages = hashSetOf("com.example.bank")
        val afterBlock = service.ensureConfigObserverAndGetSnapshot(context)
        assertNotNull(afterBlock)
        assertTrue(afterBlock!!.blockedHistoryPackages.contains("com.example.bank"))

        // Clear prefs (listener key == null) restores defaults immediately
        context.safeStorageContext.getSharedPrefs().edit().clear().commit()
        val afterClear = service.ensureConfigObserverAndGetSnapshot(context)
        assertNotNull(afterClear)
        assertTrue(afterClear!!.recordInputHistory)
        assertTrue(afterClear.blockedHistoryPackages.isEmpty())

        // Destroy clears snapshot and unregisters listener cleanly
        controller.destroy()
        assertNull(service.getConfigSnapshotForTest())
    }
}

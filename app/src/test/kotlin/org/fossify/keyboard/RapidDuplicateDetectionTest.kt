package org.fossify.keyboard

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class RapidDuplicateDetectionTest {

    private companion object {
        const val APP_CHAT = "org.fossify.keyboard.testapp.chat"
        const val APP_NOTES = "org.fossify.keyboard.testapp.notes"
        const val APP_MAIL = "org.fossify.keyboard.testapp.mail"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.resetForTests()
        db.close()
    }

    @Test
    fun rapidDuplicateAnywhere_within5Seconds_marksBothRowsAcrossAppsAndUsers() {
        val baseTs = 1_700_000_000_000L
        val dao = db.inputHistoryDao()

        val firstId = dao.insertSession(
            InputHistorySession(
                app_package = APP_CHAT,
                app_label = "Chat",
                start_timestamp = baseTs,
                end_timestamp = baseTs + 800L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Exact unchanged text",
                user_id = 0,
                record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                lifecycle_id = "lc_chat_1"
            )
        )
        assertTrue(firstId > 0L)

        // Different app AND different userId, 2.5 seconds later -> MUST share duplicate_group_id
        val second = InputHistorySession(
            app_package = APP_NOTES,
            app_label = "Notes",
            start_timestamp = baseTs + 2_500L,
            end_timestamp = baseTs + 3_000L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Exact unchanged text",
            user_id = 10,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lc_notes_1"
        )
        val checkedSecond = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, second)
        val secondId = dao.insertSession(checkedSecond)

        val storedFirst = dao.getSessionById(firstId)!!
        val storedSecond = dao.getSessionById(secondId)!!
        assertNotNull(storedFirst.duplicate_group_id)
        assertEquals(storedFirst.duplicate_group_id, storedSecond.duplicate_group_id)
    }

    @Test
    fun rapidDuplicateAnywhere_thirdOccurrenceReusesSameGroupId() {
        val baseTs = 1_700_000_050_000L
        val dao = db.inputHistoryDao()

        val id1 = dao.insertSession(
            InputHistorySession(
                app_package = APP_CHAT,
                app_label = "Chat",
                start_timestamp = baseTs,
                end_timestamp = baseTs + 400L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Repeat me",
                user_id = 0,
                record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                lifecycle_id = "lc_1"
            )
        )

        val checked2 = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(
            db,
            InputHistorySession(
                app_package = APP_NOTES,
                app_label = "Notes",
                start_timestamp = baseTs + 1_200L,
                end_timestamp = baseTs + 1_500L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Repeat me",
                user_id = 0,
                record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                lifecycle_id = "lc_2"
            )
        )
        val id2 = dao.insertSession(checked2)

        val checked3 = InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(
            db,
            InputHistorySession(
                app_package = APP_MAIL,
                app_label = "Mail",
                start_timestamp = baseTs + 3_000L,
                end_timestamp = baseTs + 3_400L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Repeat me",
                user_id = 10,
                record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                lifecycle_id = "lc_3"
            )
        )
        val id3 = dao.insertSession(checked3)

        val g1 = dao.getSessionById(id1)!!.duplicate_group_id
        val g2 = dao.getSessionById(id2)!!.duplicate_group_id
        val g3 = dao.getSessionById(id3)!!.duplicate_group_id
        assertNotNull(g1)
        assertEquals(g1, g2)
        assertEquals(g1, g3)
    }

    @Test
    fun rapidDuplicateAnywhere_respectsWindowAndExemptions() {
        val baseTs = 1_700_000_100_000L
        val dao = db.inputHistoryDao()

        val firstId = dao.insertSession(
            InputHistorySession(
                app_package = APP_CHAT,
                app_label = "Chat",
                start_timestamp = baseTs,
                end_timestamp = baseTs + 500L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "Same phrase",
                user_id = 0,
                record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
                lifecycle_id = "lc_base"
            )
        )

        // Outside 5s window in a different app -> NOT duplicate
        val tooLateDiffApp = InputHistorySession(
            app_package = APP_NOTES,
            app_label = "Notes",
            start_timestamp = baseTs + 10_000L,
            end_timestamp = baseTs + 10_500L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Same phrase",
            user_id = 0,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = "lc_late"
        )
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, tooLateDiffApp).duplicate_group_id)

        // Different case within 5s -> NOT duplicate
        val diffCase = tooLateDiffApp.copy(
            start_timestamp = baseTs + 1_000L,
            end_timestamp = baseTs + 1_200L,
            final_text = "same phrase",
            lifecycle_id = "lc_case"
        )
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, diffCase).duplicate_group_id)

        // Trailing space within 5s -> NOT duplicate
        val trailingSpace = diffCase.copy(final_text = "Same phrase ", lifecycle_id = "lc_space")
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, trailingSpace).duplicate_group_id)

        // Same lifecycle_id within 5s -> NOT duplicate
        val sameLifecycle = diffCase.copy(final_text = "Same phrase", lifecycle_id = "lc_base")
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, sameLifecycle).duplicate_group_id)

        // Password entry within 5s -> NOT duplicate
        val passwordRow = diffCase.copy(
            final_text = "Same phrase",
            lifecycle_id = "lc_pwd",
            is_password_entry = true
        )
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, passwordRow).duplicate_group_id)

        // Empty text within 5s -> NOT duplicate
        val emptyRow = diffCase.copy(final_text = "", lifecycle_id = "lc_empty")
        assertNull(InputHistoryRecordingEngine.checkAndAssignDuplicateGroup(db, emptyRow).duplicate_group_id)

        // Original row must remain unmarked
        assertNull(dao.getSessionById(firstId)!!.duplicate_group_id)
    }
}

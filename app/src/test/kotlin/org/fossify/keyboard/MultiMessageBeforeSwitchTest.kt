package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.adapters.TimeBlockedHistoryAdapter
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.CaptureDiagnostics.FieldClassification
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.fossify.keyboard.models.TimeBlockedItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.util.concurrent.atomic.AtomicLong

/**
 * Regression tests proving that sending multiple messages in the same chat field
 * (especially via an in-app Send button that clears the field without an IME Send action,
 * producing CLEARED_UNKNOWN) before switching apps preserves EVERY message as a distinct
 * Room row and visible adapter entry — never overwriting earlier messages with the last one.
 */
@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class MultiMessageBeforeSwitchTest {

    private companion object {
        const val APP_A = "org.fossify.keyboard.testapp.alpha"
        const val APP_B = "org.fossify.keyboard.testapp.beta"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null
    private val fakeClockMs = AtomicLong(20_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        setDatabaseInstance(db)

        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)

        fakeClockMs.set(20_000L)
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L
        InputHistoryRecordingEngine.monotonicEventClockMs = { fakeClockMs.get() }
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        Config.newInstance(context).apply {
            recordInputHistory = true
            blockedHistoryPackages = mutableSetOf()
        }
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.dbWriteInterceptor = null
        InputHistoryRecordingEngine.flushPendingDbWrites(5000L)
        InputHistoryRecordingEngine.resetForTests()
        setDatabaseInstance(prevDb)
        db.close()
        CaptureDiagnostics.clear(clearDisk = true)
    }

    private fun setDatabaseInstance(instance: Any?) {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        if (prevDb == null && instance === db) {
            prevDb = dbField.get(null)
        }
        dbField.set(null, instance)
    }

    private fun editor(pkg: String, fieldId: Int): EditorInfo = EditorInfo().apply {
        this.packageName = pkg
        this.fieldId = fieldId
        this.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        this.imeOptions = EditorInfo.IME_ACTION_NONE
    }

    @Test
    fun accessibility_fiveInAppSentMessagesClearedWithoutImeAction_thenSwitchApp_preservesAllSixRows() {
        var t = 1_000L
        fakeClockMs.set(t)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_A,
            fieldKey = "chat_input",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 10,
            eventTimeMs = t,
            rootWindowId = 10
        )

        val alphaMessages = listOf("msg1", "msg2", "msg3", "msg4", "msg5")
        for ((idx, msg) in alphaMessages.withIndex()) {
            t += 50L
            fakeClockMs.set(t)
            InputHistoryRecordingEngine.onAccessibilityTextChanged(
                context = context,
                packageName = APP_A,
                fieldKey = "chat_input",
                newText = msg,
                beforeTextHint = "",
                fromIndexHint = 0,
                removedCountHint = 0,
                addedCountHint = msg.length,
                selStart = msg.length,
                selEnd = msg.length,
                isPassword = false,
                isSensitive = false,
                fieldClassification = FieldClassification.DM_COMPOSER,
                windowId = 10,
                eventTimeMs = t,
                rootWindowId = 10
            )
            // First 4 messages are cleared by the app's own Send button (no IME action -> CLEARED_UNKNOWN).
            // The 5th message is still in the field when the user switches to APP_B.
            if (idx < alphaMessages.lastIndex) {
                t += 50L
                fakeClockMs.set(t)
                InputHistoryRecordingEngine.onAccessibilityTextChanged(
                    context = context,
                    packageName = APP_A,
                    fieldKey = "chat_input",
                    newText = "",
                    beforeTextHint = msg,
                    fromIndexHint = 0,
                    removedCountHint = msg.length,
                    addedCountHint = 0,
                    selStart = 0,
                    selEnd = 0,
                    isPassword = false,
                    isSensitive = false,
                    fieldClassification = FieldClassification.DM_COMPOSER,
                    windowId = 10,
                    eventTimeMs = t,
                    rootWindowId = 10
                )
            }
        }

        // Immediate switch to APP_B
        t += 20L
        fakeClockMs.set(t)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_B,
            fieldKey = "beta_input",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 20,
            eventTimeMs = t,
            rootWindowId = 20
        )
        t += 20L
        fakeClockMs.set(t)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = APP_B,
            fieldKey = "beta_input",
            newText = "beta_msg",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 8,
            selStart = 8,
            selEnd = 8,
            isPassword = false,
            isSensitive = false,
            fieldClassification = FieldClassification.DM_COMPOSER,
            windowId = 20,
            eventTimeMs = t,
            rootWindowId = 20
        )

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals("All 5 alpha messages plus 1 beta message must survive in Room", 6, rows.size)
        assertEquals("Every message must have a distinct lifecycle_id", 6, rows.map { it.lifecycle_id }.toSet().size)

        val alphaRows = rows.filter { it.app_package == APP_A }
        assertEquals(alphaMessages.toSet(), alphaRows.map { it.final_text }.toSet())
        assertEquals(
            4,
            alphaRows.count { it.status == InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN }
        )
        assertEquals(
            1,
            alphaRows.count { it.status == InputHistoryRecordingEngine.STATUS_LEFT_FIELD }
        )

        val betaRows = rows.filter { it.app_package == APP_B }
        assertEquals(listOf("beta_msg"), betaRows.map { it.final_text })

        // Verify the UI adapter displays all 5 alpha rows when expanded (none dropped or collapsed).
        val adapter = TimeBlockedHistoryAdapter()
        val withDeletions = rows.map { SessionWithDeletions(it, emptyList()) }
        adapter.setSessions(withDeletions, newestFirst = true)
        val groupItem = adapter.getDisplayItemsForTest()
            .filterIsInstance<TimeBlockedItem.AppGroup>()
            .first { it.appPackage == APP_A }
        assertEquals(5, groupItem.sessionCount)
    }

    @Test
    fun ime_rapidConsecutiveClearedMessagesWithin300msPendingEmpty_preserveAllMessages() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        InputHistoryRecordingEngine.emptyCheckDelayMs = 300L

        val edA = editor(APP_A, 1001)
        InputHistoryRecordingEngine.onStartInput(context, edA)

        // Message 1 -> app clears field (enters PENDING_EMPTY, 300ms has NOT elapsed yet!)
        InputHistoryRecordingEngine.onKeystroke("first", context)
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, null)

        // Message 2 typed immediately within 300ms -> must finalize "first" BEFORE recording "second"
        InputHistoryRecordingEngine.onKeystroke("second", context)
        InputHistoryRecordingEngine.onFieldOrSelectionUpdated(context, null)

        // Message 3 typed immediately within 300ms, then switch immediately to APP_B
        InputHistoryRecordingEngine.onKeystroke("third", context)
        InputHistoryRecordingEngine.onStartInput(context, editor(APP_B, 2001))
        InputHistoryRecordingEngine.onKeystroke("fourth", context)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(4, rows.size)
        assertEquals(4, rows.map { it.lifecycle_id }.toSet().size)
        assertEquals(setOf("first", "second", "third"), rows.filter { it.app_package == APP_A }.map { it.final_text }.toSet())
        assertEquals(listOf("fourth"), rows.filter { it.app_package == APP_B }.map { it.final_text })
    }

    @Test
    fun clearedUnknownThenOnStartInputWithin30sWithDifferentText_neverOverwritesOriginalRowInRoom() {
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(false)
        val edA = editor(APP_A, 1002)

        InputHistoryRecordingEngine.onStartInput(context, edA, initialFieldText = "")
        InputHistoryRecordingEngine.onKeystroke("original_msg", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        // Re-enter same field within 30s and type a completely different message
        InputHistoryRecordingEngine.onStartInput(context, edA, initialFieldText = "")
        InputHistoryRecordingEngine.onKeystroke("second_different_msg", context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals("Room must preserve both original and new messages", 2, rows.size)
        assertEquals(2, rows.map { it.lifecycle_id }.toSet().size)
        assertEquals(setOf("original_msg", "second_different_msg"), rows.map { it.final_text }.toSet())
    }

    @Test
    fun isDraftOrEditableLifecycleMatch_doesNotReviveClearedLeftOrFailedRowsForDifferentText() {
        assertFalse(
            InputHistoryRecordingEngine.isDraftOrEditableLifecycleMatch(
                InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN,
                "old message",
                "new unrelated text"
            )
        )
        assertFalse(
            InputHistoryRecordingEngine.isDraftOrEditableLifecycleMatch(
                InputHistoryRecordingEngine.STATUS_LEFT_FIELD,
                "old message",
                "new unrelated text"
            )
        )
        assertFalse(
            InputHistoryRecordingEngine.isDraftOrEditableLifecycleMatch(
                InputHistoryRecordingEngine.STATUS_SEND_FAILED_SUSPECTED,
                "old message",
                "new unrelated text"
            )
        )
        // Drafts continue to match normally
        assertTrue(
            InputHistoryRecordingEngine.isDraftOrEditableLifecycleMatch(
                InputHistoryRecordingEngine.STATUS_DRAFT,
                "draft text",
                "draft text updated"
            )
        )
    }

    @Test
    fun adapter_doesNotCollapseDistinctTerminalMessagesOrRetryPairSharingLifecycleId() {
        val now = System.currentTimeMillis()
        val s1 = InputHistorySession(
            id = 1L,
            app_package = APP_A,
            app_label = "Alpha",
            start_timestamp = now - 5_000L,
            end_timestamp = now - 4_000L,
            status = InputHistoryRecordingEngine.STATUS_CLEARED_UNKNOWN,
            final_text = "first_msg",
            initial_text = "",
            user_id = null,
            attribution_confidence = 1.0f,
            attribution_evidence = "test",
            field_fingerprint = "fp1",
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            checkpoint_updated_at = null,
            lifecycle_id = "shared_lid",
            retry_of = null,
            duplicate_group_id = null
        )
        val s2 = s1.copy(
            id = 2L,
            start_timestamp = now - 2_000L,
            end_timestamp = now - 1_000L,
            status = InputHistoryRecordingEngine.STATUS_LEFT_FIELD,
            final_text = "second_msg"
        )
        val s3 = s1.copy(
            id = 3L,
            start_timestamp = now - 900L,
            end_timestamp = now - 500L,
            status = InputHistoryRecordingEngine.STATUS_RETRY_SUSPECTED,
            final_text = "first_msg",
            retry_of = 1L
        )

        val adapter = TimeBlockedHistoryAdapter()
        adapter.setSessions(
            listOf(s1, s2, s3).map { SessionWithDeletions(it, emptyList()) },
            newestFirst = true
        )
        val group = adapter.getDisplayItemsForTest()
            .filterIsInstance<TimeBlockedItem.AppGroup>()
            .single()
        assertEquals(3, group.sessionCount)
    }
}

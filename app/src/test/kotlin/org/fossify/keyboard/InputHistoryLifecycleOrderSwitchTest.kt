package org.fossify.keyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.asCoroutineDispatcher
import org.fossify.keyboard.adapters.TimeBlockedHistoryAdapter
import org.fossify.keyboard.helpers.AttributionResolver
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.fossify.keyboard.models.TimeBlockedItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.concurrent.Executors

class InputHistoryLifecycleOrderSwitchTest {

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
        val directDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        InputHistoryRecordingEngine.ioDispatcher = directDispatcher
        InputHistoryRecordingEngine.mainDispatcher = directDispatcher
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.resetForTests()
    }

    @Test
    fun testSameLifecycleVersionsCheckpointsAndClose_ProduceSingleCanonicalEntry() {
        val fieldA = EditorInfo().apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 7001
        }
        InputHistoryRecordingEngine.onStartInput(context, fieldA, "")
        val originalLifecycle = InputHistoryRecordingEngine.currentLifecycleId

        "First draft ".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.saveCheckpoint(context, InputHistoryRecordingEngine.STATUS_DRAFT)

        "second version ".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.flushPendingVersion(context)

        "final".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        val rowsForLifecycle = InputHistoryRecordingEngine.testCommittedSessions.filter {
            it.lifecycle_id == originalLifecycle
        }
        assertEquals("Only one canonical row must exist per lifecycle_id", 1, rowsForLifecycle.size)
        assertEquals("First draft second version final", rowsForLifecycle.first().final_text)
        assertEquals(InputHistoryRecordingEngine.STATUS_LEFT_FIELD, rowsForLifecycle.first().status)
    }

    @Test
    fun testThirtyPlusMinutesLaterEdit_ReusesOriginalLifecycleAndReplacesOlderVersion() {
        val now = System.currentTimeMillis()
        val thirtyFiveMinsAgo = now - (35L * 60_000L)
        val fieldNotes = EditorInfo().apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 7002
        }
        val fingerprint = AttributionResolver.fieldFingerprint(fieldNotes)
        val originalLifecycle = "lifecycle-35min-test"

        val oldEntry = InputHistorySession(
            id = 42L,
            app_package = "com.example.notes",
            app_label = "Notes",
            start_timestamp = thirtyFiveMinsAgo,
            end_timestamp = thirtyFiveMinsAgo + 5_000L,
            status = InputHistoryRecordingEngine.STATUS_DRAFT,
            final_text = "Grocery list: milk",
            initial_text = "",
            user_id = null,
            attribution_confidence = 1.0f,
            attribution_evidence = "editor_package",
            field_fingerprint = fingerprint,
            record_kind = InputHistoryRecordingEngine.RECORD_KIND_TERMINAL,
            lifecycle_id = originalLifecycle
        )
        InputHistoryRecordingEngine.testCommittedSessions.add(oldEntry)
        InputHistoryRecordingEngine.seedFieldLifecycleCacheForTest(
            userId = null,
            packageName = "com.example.notes",
            fieldFingerprint = fingerprint,
            entry = InputHistoryRecordingEngine.FieldLifecycleEntry(
                lifecycleId = originalLifecycle,
                rowId = 42L,
                startTimestamp = thirtyFiveMinsAgo,
                lastText = "Grocery list: milk",
                status = InputHistoryRecordingEngine.STATUS_DRAFT,
                updatedAt = thirtyFiveMinsAgo + 5_000L
            )
        )

        // Return to the same field 35 minutes later while the unsent text is still present
        InputHistoryRecordingEngine.onStartInput(context, fieldNotes, "Grocery list: milk")
        assertEquals(
            "Lifecycle ID must be reused after 30+ minutes when field text/draft remains",
            originalLifecycle,
            InputHistoryRecordingEngine.currentLifecycleId
        )

        ", eggs".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_LEFT_FIELD)

        val matchingRows = InputHistoryRecordingEngine.testCommittedSessions.filter {
            it.lifecycle_id == originalLifecycle
        }
        assertEquals("Older version must be replaced rather than duplicated", 1, matchingRows.size)
        assertEquals("Grocery list: milk, eggs", matchingRows.first().final_text)
        assertEquals(thirtyFiveMinsAgo, matchingRows.first().start_timestamp)
        assertTrue(matchingRows.first().end_timestamp >= now)

        // Contrast: returning to an empty field after a completed SENT entry starts a fresh lifecycle_id
        val sentField = EditorInfo().apply {
            packageName = "com.example.chat"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 7003
        }
        InputHistoryRecordingEngine.onStartInput(context, sentField, "")
        val sentLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        "Hello chat".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        InputHistoryRecordingEngine.onStartInput(context, sentField, "")
        val secondLifecycle = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals(
            "Empty field after completed send should allocate a new lifecycle_id",
            sentLifecycle,
            secondLifecycle
        )
        "Second message".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertEquals(1, InputHistoryRecordingEngine.testCommittedSessions.count { it.lifecycle_id == sentLifecycle && it.final_text == "Hello chat" })
        assertEquals(1, InputHistoryRecordingEngine.testCommittedSessions.count { it.lifecycle_id == secondLifecycle && it.final_text == "Second message" })
    }

    @Test
    fun testAdapterOrdersBlocksAppsAndEntriesByNewestUpdateTime_AndDeduplicatesLifecycle() {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 15)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t10 = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 20)
        val t12 = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 14)
        cal.set(Calendar.MINUTE, 30)
        val t14 = cal.timeInMillis

        val olderEntryBeforeEdit = InputHistorySession(
            id = 1L,
            app_package = "com.app.alpha",
            app_label = "Alpha",
            start_timestamp = t10,
            end_timestamp = t10 + 2_000L,
            status = InputHistoryRecordingEngine.STATUS_DRAFT,
            final_text = "Older note",
            lifecycle_id = "lid-old"
        )
        val duplicateOlderVersion = olderEntryBeforeEdit.copy(
            id = 2L,
            end_timestamp = t10 + 1_000L,
            final_text = "Older note stale version"
        )
        val newerEntry = InputHistorySession(
            id = 3L,
            app_package = "com.app.zeta",
            app_label = "Zeta",
            start_timestamp = t12,
            end_timestamp = t12 + 2_000L,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Newer message",
            lifecycle_id = "lid-new"
        )

        val adapter = TimeBlockedHistoryAdapter()
        adapter.setSessions(
            listOf(
                SessionWithDeletions(olderEntryBeforeEdit, emptyList()),
                SessionWithDeletions(duplicateOlderVersion, emptyList()),
                SessionWithDeletions(newerEntry, emptyList())
            ),
            newestFirst = true
        )

        val initialItems = adapter.getDisplayItemsForTest()
        val initialHeaders = initialItems.filterIsInstance<TimeBlockedItem.TimeBlockHeader>()
        assertEquals("Only two deduplicated sessions total", 2, initialHeaders.sumOf { it.totalSessionsCount })
        assertEquals("Newest block (12:00 - 14:00) must appear first", 6, initialHeaders[0].blockIndex)
        assertEquals("Older block (10:00 - 12:00) must appear second", 5, initialHeaders[1].blockIndex)

        // Now edit the older entry (started at 10:15, updated at 14:30) while keeping its lifecycle_id
        val editedOlderEntry = olderEntryBeforeEdit.copy(
            id = 1L,
            end_timestamp = t14,
            final_text = "Older note edited at 14:30"
        )
        adapter.setSessions(
            listOf(
                SessionWithDeletions(editedOlderEntry, emptyList()),
                SessionWithDeletions(newerEntry, emptyList())
            ),
            newestFirst = true
        )
        adapter.setExpandedForTest(blockIndex = 7, appPackage = "com.app.alpha", expanded = true)

        val updatedItems = adapter.getDisplayItemsForTest()
        val updatedHeaders = updatedItems.filterIsInstance<TimeBlockedItem.TimeBlockHeader>()
        assertEquals("Edited entry block (14:00 - 16:00) must jump to top", 7, updatedHeaders[0].blockIndex)
        assertEquals("Second block should be 12:00 - 14:00", 6, updatedHeaders[1].blockIndex)

        val firstSessionEntry = updatedItems.filterIsInstance<TimeBlockedItem.SessionEntry>().first()
        assertEquals("lid-old", firstSessionEntry.sessionWithDeletions.session.lifecycle_id)
        assertEquals("Older note edited at 14:30", firstSessionEntry.sessionWithDeletions.session.final_text)

        // Toggling to oldest-first places 12:00 block before 14:00 block
        adapter.setSessions(
            listOf(
                SessionWithDeletions(editedOlderEntry, emptyList()),
                SessionWithDeletions(newerEntry, emptyList())
            ),
            newestFirst = false
        )
        val oldestHeaders = adapter.getDisplayItemsForTest().filterIsInstance<TimeBlockedItem.TimeBlockHeader>()
        assertEquals(6, oldestHeaders[0].blockIndex)
        assertEquals(7, oldestHeaders[1].blockIndex)
    }

    @Test
    fun testFastAppSwitching_PreservesTrailingTextAndSeparatesAppsCleanly() {
        val appA = EditorInfo().apply {
            packageName = "com.fast.appA"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 8001
        }
        val appB = EditorInfo().apply {
            packageName = "com.fast.appB"
            inputType = InputType.TYPE_CLASS_TEXT
            fieldId = 8002
        }

        // Start in App A and type without trailing space (would previously sit in 500ms debounce)
        InputHistoryRecordingEngine.onStartInput(context, appA, "")
        "Quick message".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        val lifecycleA = InputHistoryRecordingEngine.currentLifecycleId

        // Immediately switch to App B (fast switch without waiting 500ms)
        InputHistoryRecordingEngine.onStartInput(context, appB, "")
        val lifecycleB = InputHistoryRecordingEngine.currentLifecycleId
        assertNotEquals("Different apps must have distinct lifecycle IDs", lifecycleA, lifecycleB)

        "Reply in B".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }

        // Pause in App B and switch to App A with its draft text still intact
        InputHistoryRecordingEngine.onFinishInput(context, userDismissed = true)
        InputHistoryRecordingEngine.onStartInput(context, appA, "Quick message")

        assertEquals(
            "Returning to App A draft must recover its original lifecycle ID",
            lifecycleA,
            InputHistoryRecordingEngine.currentLifecycleId
        )

        // Append more text in App A after rapid round-trip switch
        " continued".forEach { InputHistoryRecordingEngine.onKeystroke(it, context) }
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)

        val rowsA = InputHistoryRecordingEngine.testCommittedSessions.filter { it.lifecycle_id == lifecycleA }
        val rowsB = InputHistoryRecordingEngine.testCommittedSessions.filter { it.lifecycle_id == lifecycleB }

        assertEquals(1, rowsA.size)
        assertEquals("Quick message continued", rowsA.first().final_text)
        assertEquals("com.fast.appA", rowsA.first().app_package)

        assertEquals(1, rowsB.size)
        assertEquals("Reply in B", rowsB.first().final_text)
        assertEquals("com.fast.appB", rowsB.first().app_package)
        assertEquals(
            "Switching out of paused App B to another app must not mark App B as SENT unless submitted",
            InputHistoryRecordingEngine.STATUS_LEFT_FIELD,
            rowsB.first().status
        )
    }
}

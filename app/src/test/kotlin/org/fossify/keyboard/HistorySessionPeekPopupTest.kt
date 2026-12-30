package org.fossify.keyboard

import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.activities.InputHistoryActivity
import org.fossify.keyboard.adapters.HistoryAppGroupCardAdapter
import org.fossify.keyboard.adapters.HistoryAppGroupData
import org.fossify.keyboard.adapters.HistoryTodayTimelineAdapter
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistorySessionPeekPopupTest {

    private fun sampleSession(): SessionWithDeletions {
        return SessionWithDeletions(
            session = InputHistorySession(
                id = 42L,
                app_package = "com.example.chat",
                app_label = "Chat",
                start_timestamp = 1_700_000_000_000L,
                end_timestamp = 1_700_000_090_000L,
                final_text = "Hello world from history",
                status = InputHistoryRecordingEngine.STATUS_SENT,
                lifecycle_id = "abcd1234efgh5678"
            ),
            deletions = emptyList()
        )
    }

    @Test
    fun appGroupAdapter_tapAndLongPressReleaseWorkIndependently() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
        val parent = FrameLayout(context)
        val item = sampleSession()
        var tapped = 0
        var longPressed = 0
        var dismissed = 0

        val adapter = HistoryAppGroupCardAdapter(
            onSessionClicked = { tapped++ },
            onSessionLongPressed = { _, _ -> longPressed++ },
            onSessionPreviewDismissed = { dismissed++ }
        )
        adapter.submitGroups(
            listOf(
                HistoryAppGroupData(
                    appPackage = "com.example.chat",
                    fallbackLabel = "Chat",
                    sessions = listOf(item)
                )
            )
        )

        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        // Expand group header to inflate compact session rows
        holder.itemView.findViewById<View>(R.id.app_group_header).performClick()
        adapter.onBindViewHolder(holder, 0)

        val compactRow = holder.itemView.findViewById<View>(R.id.compact_row_root)
        assertNotNull(compactRow)

        // Tap still triggers existing bottom sheet callback
        compactRow.performClick()
        assertEquals(1, tapped)
        assertEquals(0, longPressed)

        // Long press triggers floating preview callback and consumes event
        val consumed = compactRow.performLongClick()
        assertTrue(consumed)
        assertEquals(1, longPressed)
        assertEquals(1, tapped)

        // Releasing finger (ACTION_UP) dismisses floating preview
        val now = SystemClock.uptimeMillis()
        val upEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 10f, 10f, 0)
        compactRow.dispatchTouchEvent(upEvent)
        upEvent.recycle()
        assertEquals(1, dismissed)

        // ACTION_CANCEL also dismisses if gesture is cancelled
        compactRow.performLongClick()
        val cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 10f, 10f, 0)
        compactRow.dispatchTouchEvent(cancelEvent)
        cancelEvent.recycle()
        assertEquals(2, dismissed)
    }

    @Test
    fun timelineAdapter_tapAndLongPressReleaseWorkIndependently() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
        val parent = FrameLayout(context)
        val item = sampleSession()
        var tapped = 0
        var longPressed = 0
        var dismissed = 0

        val adapter = HistoryTodayTimelineAdapter(
            onSessionClicked = { tapped++ },
            onSessionLongPressed = { _, _ -> longPressed++ },
            onSessionPreviewDismissed = { dismissed++ }
        )
        adapter.submitSessions(listOf(item), newestFirst = true)

        // Position 0 is hour header; position 1 is session entry
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(holder, 1)

        val entryCard = holder.itemView.findViewById<View>(R.id.timeline_entry_card)
        assertNotNull(entryCard)

        entryCard.performClick()
        assertEquals(1, tapped)
        assertEquals(0, longPressed)

        assertTrue(entryCard.performLongClick())
        assertEquals(1, longPressed)
        assertEquals(1, tapped)

        val now = SystemClock.uptimeMillis()
        val upEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 10f, 10f, 0)
        entryCard.dispatchTouchEvent(upEvent)
        upEvent.recycle()
        assertEquals(1, dismissed)
    }

    @Test
    fun computePeekPopupY_positionsAboveBelowAndClampsWithinScreen() {
        // Enough room above anchor -> show above
        assertEquals(
            380,
            InputHistoryActivity.computePeekPopupY(
                anchorTopY = 700,
                anchorBottomY = 780,
                popupHeight = 300,
                screenHeight = 1600,
                marginPx = 20
            )
        )
        // Not enough room above anchor -> flip below
        assertEquals(
            220,
            InputHistoryActivity.computePeekPopupY(
                anchorTopY = 120,
                anchorBottomY = 200,
                popupHeight = 300,
                screenHeight = 1600,
                marginPx = 20
            )
        )
        // Very tall popup -> clamp cleanly within [marginPx, screenHeight - popupHeight - marginPx]
        assertEquals(
            20,
            InputHistoryActivity.computePeekPopupY(
                anchorTopY = 100,
                anchorBottomY = 180,
                popupHeight = 1580,
                screenHeight = 1600,
                marginPx = 20
            )
        )
    }

    @Test
    fun peekPopupLayout_inflatesAllRequiredDetailViews() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = LayoutInflater.from(context).inflate(R.layout.popup_history_session_peek, null)
        assertNotNull(root.findViewById<TextView>(R.id.peek_app_name))
        assertNotNull(root.findViewById<TextView>(R.id.peek_app_package))
        assertNotNull(root.findViewById<TextView>(R.id.peek_session_time))
        assertNotNull(root.findViewById<TextView>(R.id.peek_status_badge))
        assertNotNull(root.findViewById<TextView>(R.id.peek_deletions_badge))
        assertNotNull(root.findViewById<TextView>(R.id.peek_lifecycle_text))
        assertNotNull(root.findViewById<TextView>(R.id.peek_context_summary))
        assertNotNull(root.findViewById<TextView>(R.id.peek_content_text))
    }
}

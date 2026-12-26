package org.fossify.keyboard

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.adapters.HistoryAppGroupCardAdapter
import org.fossify.keyboard.adapters.HistoryGroupingHelper
import org.fossify.keyboard.adapters.HistorySummaryCard
import org.fossify.keyboard.adapters.HistoryTimelineBuilder
import org.fossify.keyboard.adapters.HistoryTimelineItem
import org.fossify.keyboard.adapters.HistoryTodayTimelineAdapter
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class HistoryRedesignGroupingTest {

    @Test
    fun groupingHelper_buildsDateCardAndTwoHourBlockCards_withDeduplicationAndUniqueAppCounts() {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 24, 20, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t20 = baseCal.timeInMillis
        val t14 = baseCal.apply { set(Calendar.HOUR_OF_DAY, 14) }.timeInMillis

        val s1Old = SessionWithDeletions(
            InputHistorySession(
                id = 1L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = t20,
                end_timestamp = t20 + 1000L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "hi",
                lifecycle_id = "lc-dup"
            ),
            emptyList()
        )
        val s1New = SessionWithDeletions(
            InputHistorySession(
                id = 2L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = t20,
                end_timestamp = t20 + 5000L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "hello",
                lifecycle_id = "lc-dup"
            ),
            emptyList()
        )
        val s2Corrected = SessionWithDeletions(
            InputHistorySession(
                id = 3L,
                app_package = "com.android.systemui",
                app_label = "System UI",
                effective_package_name = "com.instagram.android",
                start_timestamp = t20 + 10_000L,
                end_timestamp = t20 + 12_000L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "reply",
                lifecycle_id = "lc-ig"
            ),
            emptyList()
        )
        val s3Earlier = SessionWithDeletions(
            InputHistorySession(
                id = 4L,
                app_package = "com.whatsapp",
                app_label = "WhatsApp",
                start_timestamp = t14,
                end_timestamp = t14 + 2000L,
                status = InputHistoryRecordingEngine.STATUS_DISCARDED,
                final_text = "draft",
                lifecycle_id = "lc-old"
            ),
            emptyList()
        )

        val blocksNewest = HistoryGroupingHelper.groupByTwoHourBlocks(
            listOf(s1Old, s1New, s2Corrected, s3Earlier),
            newestFirst = true
        )
        assertEquals(listOf(10, 7), blocksNewest.keys.toList())

        val cards = HistoryGroupingHelper.buildSummaryCards(
            dateLabel = "Thu, Dec 24, 2026",
            blocks = blocksNewest,
            selectedBlockIndex = null
        )
        assertEquals(3, cards.size)

        val dateCard = cards[0] as HistorySummaryCard.DateCard
        assertTrue(dateCard.isSelected)
        assertEquals(3, dateCard.totalSessions)
        assertEquals("3 sessions", dateCard.subtitle)

        val block20 = cards[1] as HistorySummaryCard.TimeBlockCard
        assertFalse(block20.isSelected)
        assertEquals(10, block20.blockIndex)
        assertEquals(2, block20.sessionCount)
        assertEquals(2, block20.appCount)
        assertEquals("2 sessions • 2 apps", block20.subtitle)

        val groups = HistoryGroupingHelper.buildAppGroups(blocksNewest[10].orEmpty(), newestFirst = true)
        assertEquals(listOf("com.instagram.android", "com.whatsapp"), groups.map { it.appPackage })
        assertEquals("hello", groups[1].sessions.first().session.final_text)
    }

    @Test
    fun appGroupCardAdapter_masksPasswordRowsUntilRevealed() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val context = android.view.ContextThemeWrapper(baseContext, R.style.AppTheme)
        val now = System.currentTimeMillis()
        val pwSession = SessionWithDeletions(
            InputHistorySession(
                id = 10L,
                app_package = "com.example.login",
                app_label = "Login",
                start_timestamp = now,
                end_timestamp = now,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
                is_password_entry = true,
                vault_entry_id = "vault-10",
                lifecycle_id = "lc-pw"
            ),
            emptyList()
        )

        val adapter = HistoryAppGroupCardAdapter(onSessionClicked = {})
        adapter.submitGroups(HistoryGroupingHelper.buildAppGroups(listOf(pwSession), newestFirst = true))

        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)

        // Cards start collapsed by default (no auto-expand)
        val rowsContainer = holder.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container)
        assertEquals(View.GONE, rowsContainer.visibility)
        assertEquals(0, rowsContainer.childCount)

        // Tap header to expand manually
        holder.itemView.findViewById<View>(R.id.app_group_header).performClick()
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.VISIBLE, rowsContainer.visibility)
        assertEquals(1, rowsContainer.childCount)

        val textViewInitial = holder.itemView.findViewById<TextView>(R.id.compact_row_text)
        assertEquals(HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER, textViewInitial.text.toString())

        adapter.setPasswordRevealed("vault-10", "S3cret!")
        adapter.onBindViewHolder(holder, 0)
        val textViewRevealed = holder.itemView.findViewById<TextView>(R.id.compact_row_text)
        assertEquals("S3cret!", textViewRevealed.text.toString())

        adapter.clearRevealedSecret("vault-10")
        adapter.onBindViewHolder(holder, 0)
        val textViewRemasked = holder.itemView.findViewById<TextView>(R.id.compact_row_text)
        assertEquals(HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER, textViewRemasked.text.toString())
    }

    @Test
    fun appGroupCardAdapter_doesNotAutoExpandAndTogglesOnlyTappedGroup() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val context = android.view.ContextThemeWrapper(baseContext, R.style.AppTheme)
        val now = System.currentTimeMillis()
        val s1 = SessionWithDeletions(
            InputHistorySession(
                id = 1L,
                app_package = "com.app.one",
                app_label = "App One",
                start_timestamp = now,
                end_timestamp = now,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "first",
                lifecycle_id = "lc-1"
            ),
            emptyList()
        )
        val s2 = SessionWithDeletions(
            InputHistorySession(
                id = 2L,
                app_package = "com.app.two",
                app_label = "App Two",
                start_timestamp = now - 5000L,
                end_timestamp = now - 5000L,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = "second",
                lifecycle_id = "lc-2"
            ),
            emptyList()
        )

        val adapter = HistoryAppGroupCardAdapter(onSessionClicked = {})
        adapter.submitGroups(HistoryGroupingHelper.buildAppGroups(listOf(s1, s2), newestFirst = true))

        val parent = FrameLayout(context)
        val holder0 = adapter.onCreateViewHolder(parent, 0)
        val holder1 = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder0, 0)
        adapter.onBindViewHolder(holder1, 1)

        assertEquals(View.GONE, holder0.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container).visibility)
        assertEquals(View.GONE, holder1.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container).visibility)

        holder1.itemView.findViewById<View>(R.id.app_group_header).performClick()
        adapter.onBindViewHolder(holder0, 0)
        adapter.onBindViewHolder(holder1, 1)

        assertEquals(View.GONE, holder0.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container).visibility)
        assertEquals(View.VISIBLE, holder1.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container).visibility)
        assertEquals(1, holder1.itemView.findViewById<LinearLayout>(R.id.app_group_rows_container).childCount)
    }

    @Test
    fun todayTimelineBuilder_ordersChronologicallyAcrossApps_withHourHeadersAndRailFlags() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 25, 9, 10, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t0910 = cal.timeInMillis
        val t0940 = cal.apply { set(Calendar.MINUTE, 40) }.timeInMillis
        val t1005 = cal.apply {
            set(Calendar.HOUR_OF_DAY, 10)
            set(Calendar.MINUTE, 5)
        }.timeInMillis

        val sA = SessionWithDeletions(
            InputHistorySession(1L, "com.whatsapp", "WhatsApp", t0910, t0910, InputHistoryRecordingEngine.STATUS_SENT, "morning"),
            emptyList()
        )
        val sB = SessionWithDeletions(
            InputHistorySession(2L, "com.instagram.android", "Instagram", t0940, t0940, InputHistoryRecordingEngine.STATUS_DISCARDED, "draft"),
            emptyList()
        )
        val sC = SessionWithDeletions(
            InputHistorySession(3L, "com.whatsapp", "WhatsApp", t1005, t1005, InputHistoryRecordingEngine.STATUS_SENT, "later"),
            emptyList()
        )

        val newestItems = HistoryTimelineBuilder.buildItems(listOf(sA, sB, sC), newestFirst = true)
        assertEquals(5, newestItems.size)
        assertEquals(10, (newestItems[0] as HistoryTimelineItem.HourHeader).hour)
        assertEquals("10:00 – 11:00", (newestItems[0] as HistoryTimelineItem.HourHeader).rangeLabel)
        assertEquals(1, (newestItems[0] as HistoryTimelineItem.HourHeader).count)

        val e10 = newestItems[1] as HistoryTimelineItem.Entry
        assertEquals("later", e10.sessionWithDeletions.session.final_text)
        assertTrue(e10.isFirstInHour && e10.isLastInHour)

        val h9 = newestItems[2] as HistoryTimelineItem.HourHeader
        assertEquals(9, h9.hour)
        assertEquals(2, h9.count)

        val e9First = newestItems[3] as HistoryTimelineItem.Entry
        val e9Second = newestItems[4] as HistoryTimelineItem.Entry
        assertEquals("draft", e9First.sessionWithDeletions.session.final_text)
        assertEquals("morning", e9Second.sessionWithDeletions.session.final_text)
        assertTrue(e9First.isFirstInHour && !e9First.isLastInHour)
        assertTrue(!e9Second.isFirstInHour && e9Second.isLastInHour)

        val oldestItems = HistoryTimelineBuilder.buildItems(listOf(sA, sB, sC), newestFirst = false)
        assertEquals(9, (oldestItems[0] as HistoryTimelineItem.HourHeader).hour)
        assertEquals("morning", (oldestItems[1] as HistoryTimelineItem.Entry).sessionWithDeletions.session.final_text)
        assertEquals("draft", (oldestItems[2] as HistoryTimelineItem.Entry).sessionWithDeletions.session.final_text)
        assertEquals("later", (oldestItems[4] as HistoryTimelineItem.Entry).sessionWithDeletions.session.final_text)
    }

    @Test
    fun todayTimelineAdapter_masksPasswordRowsUntilRevealed_andDisplaysAppMetadata() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val context = android.view.ContextThemeWrapper(baseContext, R.style.AppTheme)
        val now = System.currentTimeMillis()
        val pwSession = SessionWithDeletions(
            InputHistorySession(
                id = 20L,
                app_package = "com.example.vault",
                app_label = "Vault App",
                start_timestamp = now,
                end_timestamp = now,
                status = InputHistoryRecordingEngine.STATUS_SENT,
                final_text = HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
                is_password_entry = true,
                vault_entry_id = "vault-20",
                lifecycle_id = "lc-pw-20"
            ),
            emptyList()
        )

        val adapter = HistoryTodayTimelineAdapter(onSessionClicked = {})
        adapter.submitSessions(listOf(pwSession), newestFirst = true)

        val parent = FrameLayout(context)
        val headerHolder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
        adapter.onBindViewHolder(headerHolder, 0)
        assertEquals("1 entry", headerHolder.itemView.findViewById<TextView>(R.id.timeline_header_count).text.toString())

        val entryHolder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(entryHolder, 1)
        assertEquals(
            HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
            entryHolder.itemView.findViewById<TextView>(R.id.timeline_row_text).text.toString()
        )
        assertEquals("Vault App", entryHolder.itemView.findViewById<TextView>(R.id.timeline_row_app_label).text.toString())
        assertEquals(View.VISIBLE, entryHolder.itemView.findViewById<View>(R.id.timeline_row_lock_icon).visibility)

        adapter.setPasswordRevealed("vault-20", "MyPass99")
        adapter.onBindViewHolder(entryHolder, 1)
        assertEquals("MyPass99", entryHolder.itemView.findViewById<TextView>(R.id.timeline_row_text).text.toString())

        adapter.clearRevealedSecrets()
        adapter.onBindViewHolder(entryHolder, 1)
        assertEquals(
            HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
            entryHolder.itemView.findViewById<TextView>(R.id.timeline_row_text).text.toString()
        )
    }
}

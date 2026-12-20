package org.fossify.keyboard

import android.content.Context
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.adapters.TimeBlockedHistoryAdapter
import org.fossify.keyboard.helpers.DeletionDisplayFormatter
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class CalmDeletionDisplayTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        context = ContextThemeWrapper(baseContext, R.style.AppTheme)
    }

    @Test
    fun format_coalescesContiguousBackspacesAndPreservesCleanText() {
        val workingBuffer = "hel" + "p!" + "llo"
        val deletions = listOf(
            DeletionEvent(id = 1, session_id = 10, char_or_word = "o", position = 7, deleted_at = 1003L),
            DeletionEvent(id = 2, session_id = 10, char_or_word = "l", position = 6, deleted_at = 1002L),
            DeletionEvent(id = 3, session_id = 10, char_or_word = "l", position = 5, deleted_at = 1001L)
        )

        val formatted = DeletionDisplayFormatter.format(workingBuffer, deletions)
        assertEquals("help!", formatted.cleanText)
        assertEquals(3, formatted.totalVerifiedSpans)
        assertEquals(1, formatted.clusters.size)
        assertEquals("llo", formatted.clusters[0].deletedText)
        assertEquals(5, formatted.clusters[0].cleanAnchorOffset)
    }

    @Test
    fun format_multipleSeparatedDeletionsMaintainAccurateCleanOffsets() {
        val raw = "Hi there Alice, howw are you?"
        val deletions = listOf(
            DeletionEvent(id = 1, session_id = 11, char_or_word = "there ", position = 3, deleted_at = 200L),
            DeletionEvent(id = 2, session_id = 11, char_or_word = "w", position = 19, deleted_at = 300L)
        )

        val formatted = DeletionDisplayFormatter.format(raw, deletions)
        assertEquals("Hi Alice, how are you?", formatted.cleanText)
        assertEquals(2, formatted.clusters.size)
        assertEquals(3, formatted.clusters[0].cleanAnchorOffset)
        assertEquals(13, formatted.clusters[1].cleanAnchorOffset)
    }

    @Test
    fun buildSentenceText_hidesDeletedByDefaultAndShowsAlongsideKeptWhenToggled() {
        val raw = "The quick brown fox jumpssleeps"
        val deletions = listOf(
            DeletionEvent(id = 1, session_id = 12, char_or_word = "jumps", position = 20, deleted_at = 500L)
        )
        val formatted = DeletionDisplayFormatter.format(raw, deletions)

        val hidden = DeletionDisplayFormatter.buildSentenceText(
            formatted = formatted,
            showDeletedInline = false
        )
        assertEquals("The quick brown fox sleeps", hidden.toString())
        assertFalse(hidden is Spanned)

        val revealed = DeletionDisplayFormatter.buildSentenceText(
            formatted = formatted,
            showDeletedInline = true
        ) as Spanned
        assertEquals("The quick brown fox jumpssleeps", revealed.toString())
        val strikes = revealed.getSpans(0, revealed.length, StrikethroughSpan::class.java)
        val colors = revealed.getSpans(0, revealed.length, ForegroundColorSpan::class.java)
        assertEquals(1, strikes.size)
        assertEquals(1, colors.size)
        assertEquals(20, revealed.getSpanStart(strikes[0]))
        assertEquals(25, revealed.getSpanEnd(strikes[0]))
    }

    @Test
    fun timeBlockedAdapter_hidesDeletedByDefaultAndSideButtonTogglesDeletedLettersInline() {
        val now = System.currentTimeMillis()
        val session = InputHistorySession(
            id = 42L,
            app_package = "com.whatsapp",
            app_label = "WhatsApp",
            start_timestamp = now,
            end_timestamp = now,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "The quick brown fox jumpssleeps",
            lifecycle_id = "life-42"
        )
        val deletions = listOf(
            DeletionEvent(id = 1L, session_id = 42L, char_or_word = "jumps", position = 20, deleted_at = now)
        )

        val adapter = TimeBlockedHistoryAdapter()
        adapter.setSessions(listOf(SessionWithDeletions(session, deletions)))
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        adapter.setExpandedForTest(cal.get(java.util.Calendar.HOUR_OF_DAY) / 2, "com.whatsapp", true)

        val parent = FrameLayout(context)
        val sessionPosition = 2
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(sessionPosition))
        adapter.onBindViewHolder(holder, sessionPosition)

        val root = holder.itemView
        val editsBadge = root.findViewById<TextView>(R.id.session_deletions_count)
        val contentTv = root.findViewById<TextView>(R.id.session_content_text)
        val sideToggleBtn = root.findViewById<ImageButton>(R.id.btn_toggle_show_deleted)

        // Default: pure kept sentence, deleted letters hidden, side button visible
        assertEquals("1 deletion", editsBadge.text.toString())
        assertTrue(sideToggleBtn.isVisible)
        assertEquals("The quick brown fox sleeps", contentTv.text.toString())
        assertEquals(context.getString(R.string.history_show_deleted_letters), sideToggleBtn.contentDescription)

        // Tap side button -> reveals deleted letters alongside kept letters at original spot
        sideToggleBtn.performClick()
        adapter.onBindViewHolder(holder, sessionPosition)

        assertEquals("The quick brown fox jumpssleeps", contentTv.text.toString())
        assertTrue((contentTv.text as Spanned).getSpans(0, contentTv.text.length, StrikethroughSpan::class.java).isNotEmpty())
        assertEquals(context.getString(R.string.history_hide_deleted_letters), sideToggleBtn.contentDescription)

        // Tap side button again -> hides deleted letters again
        sideToggleBtn.performClick()
        adapter.onBindViewHolder(holder, sessionPosition)
        assertEquals("The quick brown fox sleeps", contentTv.text.toString())
    }

    @Test
    fun timeBlockedAdapter_hidesSideButtonWhenNoDeletionsOrPasswordEntry() {
        val now = System.currentTimeMillis()
        val plainSession = InputHistorySession(
            id = 50L,
            app_package = "com.slack",
            app_label = "Slack",
            start_timestamp = now,
            end_timestamp = now,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = "Clean message",
            lifecycle_id = "life-50"
        )
        val passwordSession = InputHistorySession(
            id = 99L,
            app_package = "com.bank.app",
            app_label = "Bank",
            start_timestamp = now,
            end_timestamp = now,
            status = InputHistoryRecordingEngine.STATUS_SENT,
            final_text = HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
            is_password_entry = true,
            vault_entry_id = "vault-99",
            lifecycle_id = "life-99"
        )

        val adapter = TimeBlockedHistoryAdapter()
        adapter.setSessions(
            listOf(
                SessionWithDeletions(plainSession, emptyList()),
                SessionWithDeletions(passwordSession, emptyList())
            )
        )
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val blockIdx = cal.get(java.util.Calendar.HOUR_OF_DAY) / 2
        adapter.setExpandedForTest(blockIdx, "com.slack", true)
        adapter.setExpandedForTest(blockIdx, "com.bank.app", true)

        val displayItems = adapter.getDisplayItemsForTest()
        val plainPos = displayItems.indexOfFirst {
            it is org.fossify.keyboard.models.TimeBlockedItem.SessionEntry && it.appPackage == "com.slack"
        }
        val pwPos = displayItems.indexOfFirst {
            it is org.fossify.keyboard.models.TimeBlockedItem.SessionEntry && it.appPackage == "com.bank.app"
        }

        // Plain session with 0 deletions: side button hidden
        val plainHolder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(plainPos))
        adapter.onBindViewHolder(plainHolder, plainPos)
        assertFalse(plainHolder.itemView.findViewById<ImageButton>(R.id.btn_toggle_show_deleted).isVisible)
        assertEquals("Clean message", plainHolder.itemView.findViewById<TextView>(R.id.session_content_text).text.toString())

        // Password session: side button hidden and text masked
        val pwHolder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(pwPos))
        adapter.onBindViewHolder(pwHolder, pwPos)
        assertFalse(pwHolder.itemView.findViewById<ImageButton>(R.id.btn_toggle_show_deleted).isVisible)
        assertEquals(
            HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER,
            pwHolder.itemView.findViewById<TextView>(R.id.session_content_text).text.toString()
        )
    }
}

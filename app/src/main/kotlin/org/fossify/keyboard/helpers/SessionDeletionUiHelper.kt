package org.fossify.keyboard.helpers

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.widget.ImageViewCompat
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.keyboard.R
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession

/**
 * Shared binder for session card sentence display:
 * - Hides deleted letters by default so sentences read cleanly.
 * - Shows a small toggle button on the side of the sentence when deleted letters exist,
 *   allowing the user to show or hide deleted letters inline alongside kept letters.
 */
class SessionDeletionUiState {
    private val revealedDeletionSessionKeys = HashSet<String>()

    fun sessionKeyFor(session: InputHistorySession): String {
        return when {
            session.id != 0L -> "id:${session.id}"
            session.lifecycle_id.isNotEmpty() && session.lifecycle_id != "legacy" -> "lc:${session.lifecycle_id}"
            else -> "ts:${session.start_timestamp}:${session.app_package}"
        }
    }

    fun isShowingDeleted(sessionKey: String): Boolean = sessionKey in revealedDeletionSessionKeys

    fun toggleShowDeleted(sessionKey: String) {
        if (!revealedDeletionSessionKeys.add(sessionKey)) {
            revealedDeletionSessionKeys.remove(sessionKey)
        }
    }
}

object SessionDeletionUiHelper {

    data class Views(
        val deletionsCountView: TextView,
        val contentTextView: TextView,
        val toggleShowDeletedButton: ImageButton
    )

    fun bindNonPasswordSession(
        views: Views,
        session: InputHistorySession,
        deletions: List<DeletionEvent>,
        uiState: SessionDeletionUiState,
        onRequestRebind: () -> Unit
    ) {
        val context = views.contentTextView.context
        val density = context.resources.displayMetrics.density
        val primaryColor = safePrimaryColor(context)
        val textColor = safeTextColor(context)
        val sessionKey = uiState.sessionKeyFor(session)

        val formatted = DeletionDisplayFormatter.format(session.final_text, deletions)
        val hasDeletions = formatted.clusters.isNotEmpty()
        val showDeleted = hasDeletions && uiState.isShowingDeleted(sessionKey)

        // 1. Header edits count label
        if (!hasDeletions) {
            views.deletionsCountView.text = context.getString(R.string.history_no_edits)
            views.deletionsCountView.alpha = 0.6f
            views.deletionsCountView.background = null
            views.deletionsCountView.setTextColor(textColor)
            views.deletionsCountView.setOnClickListener(null)
            views.deletionsCountView.isClickable = false
        } else {
            val count = formatted.totalVerifiedSpans
            views.deletionsCountView.text = if (count == 1) "1 deletion" else "$count deletions"
            views.deletionsCountView.alpha = 0.78f
            views.deletionsCountView.background = null
            views.deletionsCountView.setTextColor(if (showDeleted) primaryColor else textColor)
            views.deletionsCountView.setOnClickListener {
                uiState.toggleShowDeleted(sessionKey)
                onRequestRebind()
            }
        }

        // 2. Small toggle button on the side of the sentence
        if (!hasDeletions) {
            views.toggleShowDeletedButton.visibility = View.GONE
            views.toggleShowDeletedButton.setOnClickListener(null)
        } else {
            views.toggleShowDeletedButton.visibility = View.VISIBLE
            views.toggleShowDeletedButton.setImageResource(
                if (showDeleted) R.drawable.ic_visibility_off_vector else R.drawable.ic_visibility_vector
            )
            views.toggleShowDeletedButton.contentDescription = context.getString(
                if (showDeleted) R.string.history_hide_deleted_letters else R.string.history_show_deleted_letters
            )
            val tintColor = if (showDeleted) primaryColor else textColor.adjustAlpha(0.65f)
            ImageViewCompat.setImageTintList(
                views.toggleShowDeletedButton,
                ColorStateList.valueOf(tintColor)
            )
            if (showDeleted) {
                views.toggleShowDeletedButton.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(primaryColor.adjustAlpha(0.12f))
                }
            } else {
                val outValue = android.util.TypedValue()
                if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)) {
                    views.toggleShowDeletedButton.setBackgroundResource(outValue.resourceId)
                } else {
                    views.toggleShowDeletedButton.background = null
                }
            }
            views.toggleShowDeletedButton.setOnClickListener {
                uiState.toggleShowDeleted(sessionKey)
                onRequestRebind()
            }
        }

        // 3. Sentence text box: pure kept text by default, or kept + deleted letters inline when toggled ON
        views.contentTextView.setTextIsSelectable(true)
        views.contentTextView.contentDescription = null

        when {
            formatted.cleanText.isEmpty() && !hasDeletions -> {
                views.contentTextView.text = context.getString(R.string.history_empty_session)
                views.contentTextView.alpha = 0.5f
            }
            formatted.cleanText.isEmpty() && !showDeleted -> {
                views.contentTextView.text = context.getString(R.string.history_all_text_cleared)
                views.contentTextView.alpha = 0.55f
            }
            else -> {
                views.contentTextView.alpha = 1.0f
                views.contentTextView.text = DeletionDisplayFormatter.buildSentenceText(
                    formatted = formatted,
                    showDeletedInline = showDeleted
                )
            }
        }
    }

    private fun safePrimaryColor(context: Context): Int {
        return try {
            context.getProperPrimaryColor()
        } catch (_: Exception) {
            Color.parseColor("#3B82F6")
        }
    }

    private fun safeTextColor(context: Context): Int {
        return try {
            context.getProperTextColor()
        } catch (_: Exception) {
            Color.parseColor("#1F2937")
        }
    }
}

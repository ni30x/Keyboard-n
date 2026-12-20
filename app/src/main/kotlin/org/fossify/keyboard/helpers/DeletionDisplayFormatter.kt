package org.fossify.keyboard.helpers

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import org.fossify.keyboard.models.DeletionEvent

/**
 * Computes clean text (with verified deletions hidden) and toggled inline view
 * (all deleted letters shown alongside kept letters at their recorded positions).
 */
object DeletionDisplayFormatter {

    data class DeletionCluster(
        val index: Int,
        val rawStart: Int,
        val rawEnd: Int,
        val cleanAnchorOffset: Int,
        val deletedText: String
    )

    data class FormattedDeletionResult(
        val rawText: String,
        val cleanText: String,
        val clusters: List<DeletionCluster>,
        val totalVerifiedSpans: Int
    )

    fun format(finalText: String, deletions: List<DeletionEvent>): FormattedDeletionResult {
        val verified = DeletionSpanVerifier.verify(finalText, deletions)
        if (verified.verifiedSpans.isEmpty()) {
            return FormattedDeletionResult(
                rawText = finalText,
                cleanText = finalText,
                clusters = emptyList(),
                totalVerifiedSpans = 0
            )
        }

        val sortedSpans = verified.verifiedSpans.sortedBy { it.start }

        val cleanSb = StringBuilder(finalText.length)
        var cursor = 0
        for (span in sortedSpans) {
            if (span.start > cursor) {
                cleanSb.append(finalText, cursor, span.start)
            }
            cursor = maxOf(cursor, span.end)
        }
        if (cursor < finalText.length) {
            cleanSb.append(finalText, cursor, finalText.length)
        }
        val cleanText = cleanSb.toString()

        val rawGroups = ArrayList<MutableList<DeletionSpanVerifier.VerifiedSpan>>()
        for (span in sortedSpans) {
            val prevGroup = rawGroups.lastOrNull()
            if (prevGroup != null && prevGroup.last().end == span.start) {
                prevGroup.add(span)
            } else {
                rawGroups.add(mutableListOf(span))
            }
        }

        val clusters = ArrayList<DeletionCluster>(rawGroups.size)
        var deletedBefore = 0
        rawGroups.forEachIndexed { idx, group ->
            val rawStart = group.first().start
            val rawEnd = group.last().end
            val deletedToken = finalText.substring(rawStart, rawEnd)
            val cleanAnchor = (rawStart - deletedBefore).coerceIn(0, cleanText.length)
            deletedBefore += (rawEnd - rawStart)

            clusters.add(
                DeletionCluster(
                    index = idx + 1,
                    rawStart = rawStart,
                    rawEnd = rawEnd,
                    cleanAnchorOffset = cleanAnchor,
                    deletedText = deletedToken
                )
            )
        }

        return FormattedDeletionResult(
            rawText = finalText,
            cleanText = cleanText,
            clusters = clusters,
            totalVerifiedSpans = verified.verifiedCount
        )
    }

    /**
     * When [showDeletedInline] is false, returns only the clean kept sentence.
     * When [showDeletedInline] is true, returns the full sentence with deleted letters
     * styled inline (crossed out with soft tint) alongside the kept letters.
     */
    fun buildSentenceText(
        formatted: FormattedDeletionResult,
        showDeletedInline: Boolean,
        deletedTextColor: Int = Color.parseColor("#D32F2F"),
        deletedBgColor: Int = Color.parseColor("#1CE53935")
    ): CharSequence {
        if (!showDeletedInline || formatted.clusters.isEmpty()) {
            return formatted.cleanText
        }

        val spannable = SpannableStringBuilder(formatted.rawText)
        for (cluster in formatted.clusters) {
            val start = cluster.rawStart.coerceIn(0, spannable.length)
            val end = cluster.rawEnd.coerceIn(start, spannable.length)
            if (start < end) {
                spannable.setSpan(
                    ForegroundColorSpan(deletedTextColor),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spannable.setSpan(
                    StrikethroughSpan(),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spannable.setSpan(
                    BackgroundColorSpan(deletedBgColor),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        return spannable
    }
}

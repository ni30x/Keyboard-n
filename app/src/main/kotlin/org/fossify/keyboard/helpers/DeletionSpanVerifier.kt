package org.fossify.keyboard.helpers

import org.fossify.keyboard.models.DeletionEvent

object DeletionSpanVerifier {

    data class VerifiedSpan(
        val start: Int,
        val end: Int,
        val event: DeletionEvent
    )

    data class VerificationResult(
        val verifiedSpans: List<VerifiedSpan>,
        val verifiedCount: Int,
        val skippedCount: Int
    )

    /**
     * Verifies DeletionEvent spans against finalText so stale or shifted offsets
     * never strike through unrelated live characters.
     */
    fun verify(finalText: String, deletions: List<DeletionEvent>): VerificationResult {
        if (finalText.isEmpty() || deletions.isEmpty()) {
            return VerificationResult(
                verifiedSpans = emptyList(),
                verifiedCount = 0,
                skippedCount = deletions.size
            )
        }

        val sorted = deletions.sortedWith(compareBy<DeletionEvent> { it.position }.thenBy { it.id })
        val verified = ArrayList<VerifiedSpan>(sorted.size)
        val occupied = BooleanArray(finalText.length)
        var skipped = 0

        for (del in sorted) {
            val token = del.char_or_word
            val start = del.position
            val end = start + token.length
            if (token.isEmpty() || start < 0 || end > finalText.length) {
                skipped++
                continue
            }

            if (!finalText.regionMatches(start, token, 0, token.length, ignoreCase = false)) {
                skipped++
                continue
            }

            var overlaps = false
            for (i in start until end) {
                if (occupied[i]) {
                    overlaps = true
                    break
                }
            }
            if (overlaps) {
                skipped++
                continue
            }

            for (i in start until end) {
                occupied[i] = true
            }
            verified.add(VerifiedSpan(start = start, end = end, event = del))
        }

        return VerificationResult(
            verifiedSpans = verified,
            verifiedCount = verified.size,
            skippedCount = skipped
        )
    }
}

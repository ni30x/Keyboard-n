package org.fossify.keyboard.helpers

import java.util.Locale

/**
 * Lightweight tokenizer and normalization helper for offline suggestions and learning.
 * Supports contractions (don't, I'm, we've) and hyphenated words (well-known)
 * while filtering fragments, numbers, URLs, emails, and standalone punctuation.
 */
object WordTokenizer {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SENTENCE_END_CHARS = charArrayOf('.', '!', '?', '\n', '\r')

    fun normalize(raw: String): String {
        return raw.trim()
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .lowercase(Locale.ROOT)
    }

    /**
     * Returns true if [raw] is a valid word eligible for dictionary lookup/learning.
     * Allows Unicode letters plus internal apostrophes or hyphens (never leading/trailing).
     */
    fun isValidLexicalWord(raw: String): Boolean {
        val clean = normalize(raw)
        if (clean.length < 2 || clean.length > 48) return false
        return hasValidWordChars(clean)
    }

    /**
     * Returns true if [raw] can participate in word transition context (permits "a" and "i").
     */
    fun isValidTransitionToken(raw: String): Boolean {
        val clean = normalize(raw)
        if (clean.isEmpty() || clean.length > 48) return false
        if (clean.length == 1) {
            val ch = clean[0]
            return ch == 'a' || ch == 'i'
        }
        return hasValidWordChars(clean)
    }

    private fun hasValidWordChars(clean: String): Boolean {
        if (clean.contains("://") || clean.contains("www.") || clean.contains('@')) return false
        val first = clean.first()
        val last = clean.last()
        if (!first.isLetter() || !last.isLetter()) return false

        var letterCount = 0
        var prevWasSeparator = false
        for (ch in clean) {
            when {
                ch.isLetter() -> {
                    letterCount++
                    prevWasSeparator = false
                }
                ch == '\'' || ch == '-' -> {
                    if (prevWasSeparator) return false
                    prevWasSeparator = true
                }
                else -> return false
            }
        }
        return letterCount >= 2
    }

    /**
     * Produces deduplicated repeated-character collapsed candidates for expressive typos
     * (e.g., "heeeello" -> ["heello", "hello"], "soooo" -> ["soo", "so"]).
     */
    fun collapsedRepeatedCharVariants(raw: String): List<String> {
        val clean = normalize(raw)
        if (clean.length < 3) return emptyList()

        // Split into (char, runLength) runs
        val runs = ArrayList<Pair<Char, Int>>()
        var prev = clean[0]
        var count = 1
        var hasTriple = false
        for (i in 1 until clean.length) {
            val ch = clean[i]
            if (ch == prev) {
                count++
                if (count >= 3) hasTriple = true
            } else {
                runs.add(prev to count)
                prev = ch
                count = 1
            }
        }
        runs.add(prev to count)
        if (!hasTriple) return emptyList()

        val triplesToOneKeepDoubles = StringBuilder(clean.length)
        val triplesToTwo = StringBuilder(clean.length)
        val allToOne = StringBuilder(clean.length)
        for ((ch, runLen) in runs) {
            // Variant 1: collapse 3+ runs to 1 char, preserve natural double letters (heeeello -> hello)
            val len1 = if (runLen >= 3) 1 else runLen
            repeat(len1) { triplesToOneKeepDoubles.append(ch) }
            // Variant 2: cap 3+ runs to 2 chars (goooood -> good, yessss -> yess)
            val len2 = if (runLen >= 2) 2 else 1
            repeat(len2) { triplesToTwo.append(ch) }
            // Variant 3: cap every run to 1 char
            allToOne.append(ch)
        }

        val results = LinkedHashSet<String>(3)
        for (sb in listOf(triplesToOneKeepDoubles, triplesToTwo, allToOne)) {
            val candidate = sb.toString()
            if (candidate != clean && candidate.length >= 2) {
                results.add(candidate)
            }
        }
        return results.toList()
    }

    /**
     * Extracts up to two preceding words from [textBeforeCursor], stopping at sentence boundaries.
     * Returns Pair(prevWord, prevPrevWord).
     */
    fun extractContextWords(textBeforeCursor: String?): Pair<String?, String?> {
        if (textBeforeCursor.isNullOrEmpty()) return Pair(null, null)

        val trimmedEnd = textBeforeCursor.trimEnd()
        if (trimmedEnd.isEmpty()) return Pair(null, null)

        // If cursor immediately follows sentence-ending punctuation, do not carry context across sentence.
        val lastChar = trimmedEnd.last()
        if (lastChar in SENTENCE_END_CHARS) return Pair(null, null)

        val lastBoundary = trimmedEnd.lastIndexOfAny(SENTENCE_END_CHARS)
        val currentSentence = if (lastBoundary >= 0) trimmedEnd.substring(lastBoundary + 1) else trimmedEnd
        val tokens = currentSentence.trim()
            .split(WHITESPACE_REGEX)
            .map { it.trim(',', ';', ':', '"', '(', ')', '[', ']', '{', '}') }
            .filter { it.isNotEmpty() }

        val prev = tokens.lastOrNull()?.takeIf { isValidTransitionToken(it) }?.let { normalize(it) }
        val prevPrev = if (tokens.size >= 2) {
            tokens[tokens.size - 2].takeIf { isValidTransitionToken(it) }?.let { normalize(it) }
        } else {
            null
        }
        return Pair(prev, prevPrev)
    }

    /**
     * Maps Keyboard-n integer language constants to normalized ISO codes for dictionary scoping.
     */
    fun normalizeLanguageCode(languageId: Int): String {
        return when (languageId) {
            LANGUAGE_ENGLISH_QWERTY,
            LANGUAGE_ENGLISH_QWERTZ,
            LANGUAGE_ENGLISH_DVORAK,
            LANGUAGE_ENGLISH_ASSET,
            LANGUAGE_ENGLISH_COLEMAK,
            LANGUAGE_ENGLISH_COLEMAKDH,
            LANGUAGE_ENGLISH_NIRO,
            LANGUAGE_ENGLISH_SOUL,
            LANGUAGE_ENGLISH_WORKMAN -> "en"
            LANGUAGE_RUSSIAN -> "ru"
            LANGUAGE_FRENCH_AZERTY, LANGUAGE_FRENCH_BEPO -> "fr"
            LANGUAGE_GERMAN, LANGUAGE_GERMAN_QWERTZ -> "de"
            LANGUAGE_SPANISH -> "es"
            LANGUAGE_ITALIAN -> "it"
            LANGUAGE_PORTUGUESE, LANGUAGE_PORTUGUESE_HCESAR -> "pt"
            LANGUAGE_TURKISH_Q, LANGUAGE_TURKISH -> "tr"
            LANGUAGE_POLISH -> "pl"
            LANGUAGE_UKRAINIAN -> "uk"
            LANGUAGE_DUTCH -> "nl"
            LANGUAGE_VIETNAMESE_TELEX -> "vi"
            else -> "en"
        }
    }
}

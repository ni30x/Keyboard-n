package org.fossify.keyboard.helpers

/**
 * Origin dictionary layer for a suggestion candidate (inspired by HeliBoard's dictionary taxonomy).
 */
enum class SuggestionSource {
    MAIN_UNIGRAM,
    MAIN_BIGRAM,
    MAIN_TRIGRAM,
    USER_HISTORY,
    PERSONAL_DICT,
    USER_TRANSITION,
    TYPO_OVERRIDE,
    FUZZY_TYPO,
    REPEATED_CHAR_COLLAPSE,
    SPLIT_WORD,
    LITERAL
}

/**
 * Configurable confidence tier for automatic correction on Space.
 */
enum class AutocorrectMode(val minScore: Float, val minMargin: Float) {
    CONSERVATIVE(minScore = 0.72f, minMargin = 0.18f),
    NORMAL(minScore = 0.65f, minMargin = 0.15f),
    AGGRESSIVE(minScore = 0.56f, minMargin = 0.10f)
}

/**
 * Ranked suggestion entry carrying full score and provenance metadata.
 */
data class SuggestionCandidate(
    val word: String,
    val score: Float,
    val source: SuggestionSource,
    val language: String = "en",
    val contextScore: Float = 0f,
    val personalScore: Float = 0f,
    val reason: String = ""
)

/**
 * Context snapshot describing the active input field and preceding words.
 */
data class SuggestionContext(
    val prevWord: String? = null,
    val prevPrevWord: String? = null,
    val language: String = "en",
    val isSentenceStart: Boolean = false,
    val inputSessionId: String = "",
    val imeOptions: Int = 0,
    val isSensitive: Boolean = false,
    val isNoPersonalizedLearning: Boolean = false,
    val isNoSuggestions: Boolean = false
)

/**
 * Privacy-safe diagnostics for the most recent suggestion computation.
 * Intentionally excludes raw typed text or surrounding sentence content.
 */
data class SuggestionDiagnostics(
    val queryLength: Int,
    val candidateCount: Int,
    val language: String,
    val sourceBreakdown: List<Pair<SuggestionSource, Float>>,
    val elapsedMicros: Long
)

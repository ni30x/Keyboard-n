package org.fossify.keyboard.helpers

import android.content.Context
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.BuildConfig
import org.fossify.keyboard.databases.LearnedWordsDatabase
import org.fossify.keyboard.models.LearnedTransition
import org.fossify.keyboard.models.LearnedWord
import org.fossify.keyboard.models.RejectedSuggestion
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Offline, HeliBoard-inspired layered suggestion and autocorrection engine.
 *
 * Separates vocabulary into distinct dictionary layers:
 * 1. Main dictionary (SCOWL-derived unigrams, bigrams, trigrams — read-only).
 * 2. User history dictionary (multi-session staged words + persistent bounded transitions).
 * 3. Personal dictionary (explicitly user-added words protected from autocorrection).
 * 4. Blacklist & persistent rejection sets (per-language).
 *
 * All operations stay strictly offline and never log raw typed text or sensitive inputs.
 */
object SuggestionEngine {

    private const val TAG = "IME_DEBUG"
    private const val MAX_PREFIX_BUCKET_SCAN = 64
    private const val MAX_USER_TRANSITIONS = 5000
    private const val MAX_HISTORY_WORDS = 2000
    private const val AUTOCORRECT_TIME_CAP_NS = 5_000_000L
    private const val RECENCY_HALF_LIFE_MS = 30L * 24L * 60L * 60L * 1000L // 30 days
    private const val SOURCE_HISTORY = "history"
    private const val SOURCE_PERSONAL = "personal"

    // Separate executors so blocking Room SQLite writes never stall live keystroke suggestions
    private val computeExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    // --- 1. Main Dictionary Layer ---
    @Volatile private var unigramWords: List<String> = emptyList()
    @Volatile private var unigramFreqs: Map<String, Int> = emptyMap()
    @Volatile private var unigramSet: Set<String> = emptySet()
    @Volatile private var wordsByFirstChar: Map<Char, List<String>> = emptyMap()
    @Volatile private var bigrams: Map<String, Map<String, Int>> = emptyMap()
    @Volatile private var trigrams: Map<String, Map<String, Int>> = emptyMap()

    // --- 2. User History & Personal Dictionary Layers (scoped by language key "lang|word") ---
    private val historyWordsMap = ConcurrentHashMap<String, WordEntry>()
    private val personalWordsMap = ConcurrentHashMap<String, WordEntry>()
    private val learnedWordsMap = ConcurrentHashMap<String, Int>() // Unified lowercase view for compatibility
    private val sessionStagingMap = ConcurrentHashMap<String, MutableSet<String>>()
    private val sameSessionCounts = ConcurrentHashMap<String, Int>()
    private val blacklistedWords = ConcurrentHashMap.newKeySet<String>() // "lang|word"

    // --- 3. Persisted User Transitions (keyed by "lang|prev" and "lang|prevPrev prev") ---
    private val userBigrams = ConcurrentHashMap<String, ConcurrentHashMap<String, TransitionEntry>>()
    private val userTrigrams = ConcurrentHashMap<String, ConcurrentHashMap<String, TransitionEntry>>()

    // --- 4. Persistent Rejection Memory (keyed by "lang|typed" -> Set<rejected>) ---
    private val rejectionSets = ConcurrentHashMap<String, MutableSet<String>>()

    // --- 5. Session, Privacy & Concurrency Guards ---
    @Volatile private var currentSessionId: String = ""
    @Volatile private var lastSessionTimestamp: Long = 0L
    @Volatile private var currentPackageName: String = ""
    @Volatile private var currentLanguage: String = "en"
    @Volatile private var isLearningGuarded: Boolean = false
    @Volatile private var isNoPersonalizedLearning: Boolean = false
    @Volatile private var isNoSuggestionsField: Boolean = false
    @Volatile private var autocorrectMode: AutocorrectMode = AutocorrectMode.NORMAL
    @Volatile private var onInitializedListener: (() -> Unit)? = null

    private val isMainReady = AtomicBoolean(false)
    private val isInitializedFlag = AtomicBoolean(false)
    private val isBatchInitializing = AtomicBoolean(false)
    private val isInitInFlight = AtomicBoolean(false)
    private val sessionEpoch = AtomicLong(0L)
    private val queryGeneration = AtomicLong(0L)
    private val nextWordGeneration = AtomicLong(0L)

    @Volatile private var lastDiagnostics: SuggestionDiagnostics? = null
    @Volatile private var lastCandidates: List<SuggestionCandidate> = emptyList()

    private data class WordEntry(
        val word: String,
        val language: String,
        val frequency: Int,
        val lastUsed: Long
    )

    private data class TransitionEntry(
        val count: Int,
        val lastUsed: Long
    )

    // Physical QWERTY key grid coordinates
    private val KEY_COORDS = mapOf(
        'q' to Pair(0.0f, 0.0f), 'w' to Pair(1.0f, 0.0f), 'e' to Pair(2.0f, 0.0f),
        'r' to Pair(3.0f, 0.0f), 't' to Pair(4.0f, 0.0f), 'y' to Pair(5.0f, 0.0f),
        'u' to Pair(6.0f, 0.0f), 'i' to Pair(7.0f, 0.0f), 'o' to Pair(8.0f, 0.0f), 'p' to Pair(9.0f, 0.0f),
        'a' to Pair(0.5f, 1.0f), 's' to Pair(1.5f, 1.0f), 'd' to Pair(2.5f, 1.0f),
        'f' to Pair(3.5f, 1.0f), 'g' to Pair(4.5f, 1.0f), 'h' to Pair(5.5f, 1.0f),
        'j' to Pair(6.5f, 1.0f), 'k' to Pair(7.5f, 1.0f), 'l' to Pair(8.5f, 1.0f),
        'z' to Pair(1.5f, 2.0f), 'x' to Pair(2.5f, 2.0f), 'c' to Pair(3.5f, 2.0f),
        'v' to Pair(4.5f, 2.0f), 'b' to Pair(5.5f, 2.0f), 'n' to Pair(6.5f, 2.0f), 'm' to Pair(7.5f, 2.0f)
    )

    // Curated high-confidence short typo overrides
    private val HIGH_CONFIDENCE_SHORT_TYPOS = mapOf(
        "teh" to "the", "adn" to "and", "taht" to "that", "waht" to "what", "wiht" to "with",
        "thier" to "their", "untill" to "until", "becuase" to "because", "dont" to "don't",
        "cant" to "can't", "wont" to "won't", "im" to "I'm", "youre" to "you're",
        "theyre" to "they're", "weve" to "we've", "isnt" to "isn't", "arent" to "aren't",
        "wasnt" to "wasn't", "hasnt" to "hasn't", "havent" to "haven't", "doesnt" to "doesn't",
        "didnt" to "didn't", "couldnt" to "couldn't", "shouldnt" to "shouldn't", "wouldnt" to "wouldn't",
        "alot" to "a lot", "recieve" to "receive", "seperate" to "separate", "definately" to "definitely",
        "tomo" to "tomorrow", "tmrw" to "tomorrow", "plz" to "please", "thx" to "thanks",
        "hvae" to "have", "knwo" to "know", "mkae" to "make", "liek" to "like", "jsut" to "just"
    )

    private val COMMON_BACKOFF_WORDS = listOf("the", "to", "and", "a", "in", "it", "is", "i", "you", "that")

    private fun scopedKey(language: String, key: String): String = "$language|$key"

    private fun canReadPersonalData(): Boolean = !isLearningGuarded && !isNoPersonalizedLearning && !isNoSuggestionsField

    private fun canWritePersonalData(): Boolean = !isLearningGuarded && !isNoPersonalizedLearning && !isNoSuggestionsField

    private fun logDebug(msg: String) {
        if (!BuildConfig.DEBUG) return
        try {
            Log.d(TAG, msg)
        } catch (_: Throwable) {}
    }

    private fun logError(msg: String, t: Throwable? = null) {
        try {
            Log.e(TAG, msg, t)
        } catch (_: Throwable) {}
    }

    fun setOnInitializedListener(listener: (() -> Unit)?) {
        onInitializedListener = listener
    }

    // --- Initialization ---

    /**
     * Initializes main dictionary assets on [computeExecutor] and Room user tables on [ioExecutor].
     * [isInitialized] only flips true after ALL layers finish loading.
     */
    fun init(context: Context) {
        if (isInitializedFlag.get() || !isInitInFlight.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        logDebug("SuggestionEngine.init requested")
        computeExecutor.execute {
            isBatchInitializing.set(true)
            try {
                loadUnigramsAsset(appContext)
                // Notify listener early once main unigrams are ready so first-letter typing works immediately
                onInitializedListener?.invoke()
                loadBigramsAsset(appContext)
                loadTrigramsAsset(appContext)
                ioExecutor.execute {
                    try {
                        loadUserDatabase(appContext)
                    } catch (e: Exception) {
                        logError("SuggestionEngine DB load failed: ${e.message}", e)
                    } finally {
                        isInitializedFlag.set(true)
                        isBatchInitializing.set(false)
                        isInitInFlight.set(false)
                        logDebug(
                            "SuggestionEngine.init complete: unigrams=${unigramWords.size} " +
                                "bigrams=${bigrams.size} trigrams=${trigrams.size} " +
                                "history=${historyWordsMap.size} personal=${personalWordsMap.size} " +
                                "userBigrams=${userBigrams.size} userTrigrams=${userTrigrams.size}"
                        )
                        onInitializedListener?.invoke()
                    }
                }
            } catch (e: Exception) {
                logError("SuggestionEngine.init failed: ${e.message}", e)
                if (isMainReady.get()) {
                    isInitializedFlag.set(true)
                }
                isBatchInitializing.set(false)
                isInitInFlight.set(false)
            }
        }
    }

    private fun loadUserDatabase(context: Context) {
        val dao = LearnedWordsDatabase.getInstance(context).learnedWordsDao()

        val allWords = dao.getAllIncludingBlacklisted()
        for (item in allWords) {
            val lang = item.language.ifEmpty { "en" }
            val clean = WordTokenizer.normalize(item.word)
            if (clean.isEmpty()) continue
            val key = scopedKey(lang, clean)
            if (item.isBlacklisted) {
                blacklistedWords.add(key)
                historyWordsMap.remove(key)
                personalWordsMap.remove(key)
                continue
            }
            val entry = WordEntry(clean, lang, item.frequency, item.lastUsed)
            if (item.source == SOURCE_PERSONAL) {
                val existing = personalWordsMap[key]
                if (existing == null || item.frequency > existing.frequency) {
                    personalWordsMap[key] = entry
                }
            } else {
                val existing = historyWordsMap[key]
                if (existing == null || item.frequency > existing.frequency) {
                    historyWordsMap[key] = entry
                }
            }
            val existingUnified = learnedWordsMap[clean] ?: 0
            if (item.frequency > existingUnified) {
                learnedWordsMap[clean] = item.frequency
            }
        }

        val allTransitions = dao.getAllTransitions()
        for (t in allTransitions) {
            val lang = t.language.ifEmpty { "en" }
            val prev = WordTokenizer.normalize(t.prevWord)
            val prevPrev = WordTokenizer.normalize(t.prevPrevWord)
            val next = WordTokenizer.normalize(t.nextWord)
            if (prev.isEmpty() || next.isEmpty()) continue
            val entry = TransitionEntry(t.count, t.lastUsed)
            if (prevPrev.isEmpty()) {
                val bKey = scopedKey(lang, prev)
                val map = userBigrams.getOrPut(bKey) { ConcurrentHashMap() }
                val existing = map[next]
                if (existing == null || entry.count > existing.count) {
                    map[next] = entry
                }
            } else {
                val tKey = scopedKey(lang, "$prevPrev $prev")
                val map = userTrigrams.getOrPut(tKey) { ConcurrentHashMap() }
                val existing = map[next]
                if (existing == null || entry.count > existing.count) {
                    map[next] = entry
                }
            }
        }

        val allRejections = dao.getAllRejections()
        for (r in allRejections) {
            val lang = r.language.ifEmpty { "en" }
            val typed = WordTokenizer.normalize(r.typed)
            val rejected = WordTokenizer.normalize(r.rejected)
            if (typed.isEmpty() || rejected.isEmpty()) continue
            rejectionSets.getOrPut(scopedKey(lang, typed)) { ConcurrentHashMap.newKeySet() }.add(rejected)
        }
    }

    fun isInitialized(): Boolean = isInitializedFlag.get()

    fun setAutocorrectMode(mode: AutocorrectMode) {
        autocorrectMode = mode
    }

    fun getAutocorrectMode(): AutocorrectMode = autocorrectMode

    fun getCurrentLanguage(): String = currentLanguage

    fun setCurrentLanguage(language: String) {
        val clean = language.trim().lowercase(Locale.ROOT).ifEmpty { "en" }
        if (clean != currentLanguage) {
            currentLanguage = clean
            sessionEpoch.incrementAndGet()
        }
    }

    fun currentSessionEpoch(): Long = sessionEpoch.get()

    fun currentQueryGeneration(): Long = queryGeneration.get()

    fun getLastDiagnostics(): SuggestionDiagnostics? = lastDiagnostics

    fun getLastCandidates(): List<SuggestionCandidate> = lastCandidates

    /**
     * Blocks until all previously enqueued background init/persistence tasks complete.
     * Intended for deterministic testing.
     */
    fun flushPendingTasksForTests() {
        computeExecutor.submit {}.get()
        ioExecutor.submit {}.get()
        // Drain any follow-up task scheduled by computeExecutor onto ioExecutor
        computeExecutor.submit {}.get()
        ioExecutor.submit {}.get()
    }

    // --- Loading Main Dictionary Assets ---

    fun loadUnigramsFromStream(stream: InputStream) {
        BufferedReader(InputStreamReader(stream, "UTF-8")).use { reader ->
            loadUnigrams(reader)
        }
    }

    fun loadUnigrams(reader: BufferedReader) {
        val tempWords = ArrayList<String>(45000)
        val tempFreqs = HashMap<String, Int>(45000)
        val tempSet = HashSet<String>(45000)
        val tempBucket = HashMap<Char, ArrayList<String>>()

        var line = reader.readLine()
        while (line != null) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty()) {
                val parts = trimmed.split('\t')
                val word = parts[0].lowercase(Locale.ROOT)
                val freq = if (parts.size > 1) parts[1].toIntOrNull() ?: 100 else 100

                if (tempSet.add(word)) {
                    tempWords.add(word)
                    tempFreqs[word] = freq
                    val first = word.firstOrNull()
                    if (first != null && first.isLetter()) {
                        tempBucket.getOrPut(first) { ArrayList() }.add(word)
                    }
                } else if (freq > (tempFreqs[word] ?: 0)) {
                    tempFreqs[word] = freq
                }
            }
            line = reader.readLine()
        }

        // Guarantee descending frequency order per bucket so bounded prefix scans return top words first
        for (list in tempBucket.values) {
            list.sortByDescending { tempFreqs[it] ?: 0 }
        }

        unigramWords = tempWords
        unigramFreqs = tempFreqs
        unigramSet = tempSet
        wordsByFirstChar = tempBucket
        isMainReady.set(true)
        if (!isBatchInitializing.get()) {
            isInitializedFlag.set(true)
        }
    }

    private fun loadUnigramsAsset(context: Context) {
        val assetManager = context.assets
        try {
            assetManager.open("dictionaries/en_unigrams.tsv").use { stream ->
                loadUnigramsFromStream(stream)
            }
        } catch (_: Exception) {
            try {
                assetManager.open("dictionaries/english_words.txt").use { stream ->
                    loadUnigramsFromStream(stream)
                }
            } catch (_: Exception) {}
        }
    }

    fun loadBigramsFromStream(stream: InputStream) {
        BufferedReader(InputStreamReader(stream, "UTF-8")).use { reader ->
            loadBigrams(reader)
        }
    }

    fun loadBigrams(reader: BufferedReader) {
        val temp = HashMap<String, HashMap<String, Int>>(16000)
        var line = reader.readLine()
        while (line != null) {
            val parts = line.trim().split('\t')
            if (parts.size >= 3) {
                val w1 = parts[0].lowercase(Locale.ROOT)
                val w2 = parts[1].lowercase(Locale.ROOT)
                val score = parts[2].toIntOrNull() ?: 100
                temp.getOrPut(w1) { HashMap() }[w2] = score
            }
            line = reader.readLine()
        }
        bigrams = temp
    }

    private fun loadBigramsAsset(context: Context) {
        try {
            context.assets.open("dictionaries/en_bigrams.tsv").use { stream ->
                loadBigramsFromStream(stream)
            }
        } catch (_: Exception) {}
    }

    fun loadTrigramsFromStream(stream: InputStream) {
        BufferedReader(InputStreamReader(stream, "UTF-8")).use { reader ->
            loadTrigrams(reader)
        }
    }

    fun loadTrigrams(reader: BufferedReader) {
        val temp = HashMap<String, HashMap<String, Int>>(4000)
        var line = reader.readLine()
        while (line != null) {
            val parts = line.trim().split('\t')
            if (parts.size >= 4) {
                val key = "${parts[0].lowercase(Locale.ROOT)} ${parts[1].lowercase(Locale.ROOT)}"
                val w3 = parts[2].lowercase(Locale.ROOT)
                val score = parts[3].toIntOrNull() ?: 100
                temp.getOrPut(key) { HashMap() }[w3] = score
            }
            line = reader.readLine()
        }
        trigrams = temp
    }

    private fun loadTrigramsAsset(context: Context) {
        try {
            context.assets.open("dictionaries/en_trigrams.tsv").use { stream ->
                loadTrigramsFromStream(stream)
            }
        } catch (_: Exception) {}
    }

    // --- Spatial Distance & Typo Cost ---

    fun getSubstitutionCost(c1: Char, c2: Char): Float {
        if (c1 == c2) return 0.0f
        val p1 = KEY_COORDS[c1]
        val p2 = KEY_COORDS[c2]
        if (p1 == null || p2 == null) return 1.0f

        val dx = p1.first - p2.first
        val dy = p1.second - p2.second
        val dist = sqrt(dx * dx + dy * dy)
        return (0.35f + 0.35f * (dist - 1.0f)).coerceIn(0.35f, 1.0f)
    }

    fun weightedDistance(s1: String, s2: String, maxAllowed: Float = 2.0f): Float {
        val m = s1.length
        val n = s2.length
        if (abs(m - n) * 0.75f > maxAllowed) return maxAllowed + 1.0f

        val dp = Array(m + 1) { FloatArray(n + 1) }
        for (i in 0..m) dp[i][0] = i * 0.75f
        for (j in 0..n) dp[0][j] = j * 0.75f

        for (i in 1..m) {
            val c1 = s1[i - 1]
            var minInRow = Float.MAX_VALUE
            for (j in 1..n) {
                val c2 = s2[j - 1]
                val subCost = getSubstitutionCost(c1, c2)

                var cost = min(
                    min(dp[i - 1][j] + 0.75f, dp[i][j - 1] + 0.75f),
                    dp[i - 1][j - 1] + subCost
                )

                if (i > 1 && j > 1 && s1[i - 1] == s2[j - 2] && s1[i - 2] == s2[j - 1]) {
                    cost = min(cost, dp[i - 2][j - 2] + 0.50f)
                }

                dp[i][j] = cost
                if (cost < minInRow) minInRow = cost
            }
            if (minInRow > maxAllowed) return maxAllowed + 1.0f
        }
        return dp[m][n]
    }

    // --- Dictionary Lookup & Scoring Helpers ---

    fun isBlacklisted(word: String, language: String = currentLanguage): Boolean {
        return blacklistedWords.contains(scopedKey(language, WordTokenizer.normalize(word)))
    }

    fun isPersonalWord(word: String, language: String = currentLanguage): Boolean {
        if (!canReadPersonalData()) return false
        return personalWordsMap.containsKey(scopedKey(language, WordTokenizer.normalize(word)))
    }

    fun isValidWord(word: String, language: String = currentLanguage): Boolean {
        val lower = WordTokenizer.normalize(word)
        if (lower.isEmpty() || isBlacklisted(lower, language)) return false
        if (unigramSet.contains(lower)) return true
        if (canReadPersonalData()) {
            val key = scopedKey(language, lower)
            if (personalWordsMap.containsKey(key) || historyWordsMap.containsKey(key)) return true
        }
        return false
    }

    private fun recencyDecay(lastUsedMs: Long, nowMs: Long): Float {
        if (lastUsedMs <= 0L) return 0.5f
        val ageMs = (nowMs - lastUsedMs).coerceAtLeast(0L)
        return exp(-ageMs.toDouble() / RECENCY_HALF_LIFE_MS.toDouble()).toFloat().coerceIn(0.25f, 1.0f)
    }

    private fun userBigramBoost(count: Int, lastUsedMs: Long, nowMs: Long): Float {
        val base = when {
            count <= 0 -> 0f
            count == 1 -> 0.24f
            count == 2 -> 0.38f
            count <= 4 -> 0.48f
            else -> 0.58f
        }
        return base * recencyDecay(lastUsedMs, nowMs)
    }

    private fun userTrigramBoost(count: Int, lastUsedMs: Long, nowMs: Long): Float {
        val base = when {
            count <= 0 -> 0f
            count == 1 -> 0.36f
            count == 2 -> 0.52f
            else -> 0.62f
        }
        return base * recencyDecay(lastUsedMs, nowMs)
    }

    private fun contextBoost(
        candidate: String,
        prevWord: String?,
        prevPrevWord: String?,
        language: String,
        nowMs: Long
    ): Float {
        if (prevWord.isNullOrEmpty()) return 0f
        val cleanPrev = WordTokenizer.normalize(prevWord)
        if (!WordTokenizer.isValidTransitionToken(cleanPrev)) return 0f

        var boost = 0f
        val cleanPrevPrev = prevPrevWord?.let { WordTokenizer.normalize(it) }
            ?.takeIf { WordTokenizer.isValidTransitionToken(it) }

        if (cleanPrevPrev != null) {
            val triKey = "$cleanPrevPrev $cleanPrev"
            trigrams[triKey]?.get(candidate)?.let { score ->
                boost += 0.36f * (score.toFloat() / 255.0f).coerceIn(0.05f, 1.0f)
            }
            if (canReadPersonalData()) {
                userTrigrams[scopedKey(language, triKey)]?.get(candidate)?.let { entry ->
                    boost += userTrigramBoost(entry.count, entry.lastUsed, nowMs)
                }
            }
        }

        bigrams[cleanPrev]?.get(candidate)?.let { score ->
            boost += 0.24f * (score.toFloat() / 255.0f).coerceIn(0.05f, 1.0f)
        }
        if (canReadPersonalData()) {
            userBigrams[scopedKey(language, cleanPrev)]?.get(candidate)?.let { entry ->
                boost += userBigramBoost(entry.count, entry.lastUsed, nowMs)
            }
        }
        return boost.coerceAtMost(0.70f)
    }

    fun computeScore(typed: String, candidate: String, editCost: Float): Float {
        val spatialSimilarity = exp(-editCost)
        val freq = unigramFreqs[candidate] ?: learnedWordsMap[candidate] ?: 1
        val normFreq = (freq.toFloat() / 255.0f).coerceIn(0.01f, 1.0f)
        return 0.65f * spatialSimilarity + 0.35f * normFreq
    }

    // --- Suggestion Generation (with Staleness Protection) ---

    fun getSuggestionsAsync(
        query: String,
        prevWord: String? = null,
        callback: (List<String>) -> Unit
    ) {
        getSuggestionsAsync(query, prevWord, null, callback)
    }

    fun getSuggestionsAsync(
        query: String,
        prevWord: String? = null,
        prevPrevWord: String? = null,
        callback: (List<String>) -> Unit
    ) {
        val gen = queryGeneration.incrementAndGet()
        val epoch = sessionEpoch.get()
        computeExecutor.execute {
            if (gen != queryGeneration.get() || epoch != sessionEpoch.get()) return@execute
            val results = getSuggestions(query, prevWord, prevPrevWord)
            if (gen != queryGeneration.get() || epoch != sessionEpoch.get()) return@execute
            callback(results)
        }
    }

    fun getSuggestions(
        query: String,
        prevWord: String? = null,
        prevPrevWord: String? = null
    ): List<String> {
        val startNs = System.nanoTime()
        if (isLearningGuarded || isNoSuggestionsField) {
            lastCandidates = emptyList()
            lastDiagnostics = SuggestionDiagnostics(0, 0, currentLanguage, emptyList(), 0L)
            return emptyList()
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty() || !trimmed.any { it.isLetter() }) {
            lastCandidates = emptyList()
            lastDiagnostics = SuggestionDiagnostics(0, 0, currentLanguage, emptyList(), 0L)
            return emptyList()
        }

        val lang = currentLanguage
        val nowMs = System.currentTimeMillis()
        val lowerQuery = WordTokenizer.normalize(trimmed)
        val candidates = LinkedHashMap<String, SuggestionCandidate>()

        fun putCandidate(cand: SuggestionCandidate) {
            if (cand.word == lowerQuery || isBlacklisted(cand.word, lang)) return
            val existing = candidates[cand.word]
            if (existing == null || cand.score > existing.score) {
                candidates[cand.word] = cand
            }
        }

        val isExactValid = isValidWord(lowerQuery, lang)

        // 1. High-confidence short typo override (unless rejected)
        val typoOverride = HIGH_CONFIDENCE_SHORT_TYPOS[lowerQuery]
        if (typoOverride != null && !isRejected(lowerQuery, typoOverride, lang)) {
            val ctx = contextBoost(typoOverride, prevWord, prevPrevWord, lang, nowMs)
            putCandidate(
                SuggestionCandidate(
                    word = typoOverride,
                    score = 1.05f + ctx,
                    source = SuggestionSource.TYPO_OVERRIDE,
                    language = lang,
                    contextScore = ctx,
                    reason = "short_typo_override"
                )
            )
        }

        // 2. Main dictionary prefix completions (sorted bucket, expanded scan cap = 64)
        val firstChar = lowerQuery.firstOrNull()
        val bucket = if (firstChar != null) wordsByFirstChar[firstChar] else null
        var bucketMatches = 0
        if (bucket != null) {
            for (word in bucket) {
                if (word.startsWith(lowerQuery) && word != lowerQuery && !isBlacklisted(word, lang)) {
                    val freq = unigramFreqs[word] ?: 1
                    val base = 0.48f + 0.42f * (freq.toFloat() / 255.0f).coerceIn(0.01f, 1.0f)
                    val ctx = contextBoost(word, prevWord, prevPrevWord, lang, nowMs)
                    val src = if (ctx > 0.10f) {
                        if (!prevPrevWord.isNullOrEmpty()) SuggestionSource.MAIN_TRIGRAM else SuggestionSource.MAIN_BIGRAM
                    } else {
                        SuggestionSource.MAIN_UNIGRAM
                    }
                    putCandidate(
                        SuggestionCandidate(
                            word = word,
                            score = base + ctx,
                            source = src,
                            language = lang,
                            contextScore = ctx,
                            reason = "prefix"
                        )
                    )
                    bucketMatches++
                    if (bucketMatches >= MAX_PREFIX_BUCKET_SCAN) break
                }
            }
        }

        // 2b. Direct context completions (ensures learned word pairs and contextual bigrams/trigrams
        // surface immediately from the VERY FIRST LETTER even if outside the top-64 bucket or not yet promoted)
        if (!prevWord.isNullOrEmpty()) {
            val cleanPrev = WordTokenizer.normalize(prevWord)
            if (WordTokenizer.isValidTransitionToken(cleanPrev)) {
                val cleanPrevPrev = prevPrevWord?.let { WordTokenizer.normalize(it) }
                    ?.takeIf { WordTokenizer.isValidTransitionToken(it) }
                if (cleanPrevPrev != null) {
                    val triKey = "$cleanPrevPrev $cleanPrev"
                    if (canReadPersonalData()) {
                        userTrigrams[scopedKey(lang, triKey)]?.forEach { (w3, entry) ->
                            if (w3.startsWith(lowerQuery) && w3 != lowerQuery && !isBlacklisted(w3, lang)) {
                                val boost = userTrigramBoost(entry.count, entry.lastUsed, nowMs)
                                putCandidate(
                                    SuggestionCandidate(
                                        word = w3,
                                        score = 0.84f + boost,
                                        source = SuggestionSource.USER_TRANSITION,
                                        language = lang,
                                        contextScore = boost,
                                        personalScore = boost,
                                        reason = "user_trigram_prefix"
                                    )
                                )
                            }
                        }
                    }
                    trigrams[triKey]?.forEach { (w3, count) ->
                        if (w3.startsWith(lowerQuery) && w3 != lowerQuery && !isBlacklisted(w3, lang)) {
                            val boost = 0.36f * (count.toFloat() / 255.0f).coerceIn(0.05f, 1.0f)
                            putCandidate(
                                SuggestionCandidate(
                                    word = w3,
                                    score = 0.68f + boost,
                                    source = SuggestionSource.MAIN_TRIGRAM,
                                    language = lang,
                                    contextScore = boost,
                                    reason = "main_trigram_prefix"
                                )
                            )
                        }
                    }
                }
                if (canReadPersonalData()) {
                    userBigrams[scopedKey(lang, cleanPrev)]?.forEach { (w2, entry) ->
                        if (w2.startsWith(lowerQuery) && w2 != lowerQuery && !isBlacklisted(w2, lang)) {
                            val boost = userBigramBoost(entry.count, entry.lastUsed, nowMs)
                            putCandidate(
                                SuggestionCandidate(
                                    word = w2,
                                    score = 0.78f + boost,
                                    source = SuggestionSource.USER_TRANSITION,
                                    language = lang,
                                    contextScore = boost,
                                    personalScore = boost,
                                    reason = "user_bigram_prefix"
                                )
                            )
                        }
                    }
                }
                bigrams[cleanPrev]?.forEach { (w2, count) ->
                    if (w2.startsWith(lowerQuery) && w2 != lowerQuery && !isBlacklisted(w2, lang)) {
                        val boost = 0.24f * (count.toFloat() / 255.0f).coerceIn(0.05f, 1.0f)
                        putCandidate(
                            SuggestionCandidate(
                                word = w2,
                                score = 0.62f + boost,
                                source = SuggestionSource.MAIN_BIGRAM,
                                language = lang,
                                contextScore = boost,
                                reason = "main_bigram_prefix"
                            )
                        )
                    }
                }
            }
        }

        // 3. Personal & History dictionary prefix completions (language-scoped, recency-decayed)
        if (canReadPersonalData()) {
            val langPrefix = "$lang|"
            for ((key, entry) in personalWordsMap) {
                if (!key.startsWith(langPrefix)) continue
                val word = entry.word
                if (word.startsWith(lowerQuery) && word != lowerQuery && !isBlacklisted(word, lang)) {
                    val ctx = contextBoost(word, prevWord, prevPrevWord, lang, nowMs)
                    val pScore = 0.80f + 0.18f * min(1.0f, entry.frequency.toFloat() / 10.0f)
                    putCandidate(
                        SuggestionCandidate(
                            word = word,
                            score = pScore + ctx,
                            source = SuggestionSource.PERSONAL_DICT,
                            language = lang,
                            contextScore = ctx,
                            personalScore = pScore,
                            reason = "personal_prefix"
                        )
                    )
                }
            }
            for ((key, entry) in historyWordsMap) {
                if (!key.startsWith(langPrefix)) continue
                val word = entry.word
                if (word.startsWith(lowerQuery) && word != lowerQuery && !isBlacklisted(word, lang)) {
                    val ctx = contextBoost(word, prevWord, prevPrevWord, lang, nowMs)
                    val decay = recencyDecay(entry.lastUsed, nowMs)
                    val pScore = 0.62f + 0.25f * min(1.0f, entry.frequency.toFloat() / 12.0f) * decay
                    putCandidate(
                        SuggestionCandidate(
                            word = word,
                            score = pScore + ctx,
                            source = SuggestionSource.USER_HISTORY,
                            language = lang,
                            contextScore = ctx,
                            personalScore = pScore,
                            reason = "history_prefix"
                        )
                    )
                }
            }
        }

        // 4. Repeated-character collapse (e.g., "heeeello" -> "hello")
        if (lowerQuery.length >= 3) {
            for (variant in WordTokenizer.collapsedRepeatedCharVariants(lowerQuery)) {
                if (isValidWord(variant, lang) && !isRejected(lowerQuery, variant, lang)) {
                    val ctx = contextBoost(variant, prevWord, prevPrevWord, lang, nowMs)
                    putCandidate(
                        SuggestionCandidate(
                            word = variant,
                            score = 0.88f + ctx,
                            source = SuggestionSource.REPEATED_CHAR_COLLAPSE,
                            language = lang,
                            contextScore = ctx,
                            reason = "repeated_char_collapse"
                        )
                    )
                }
            }
        }

        // 5. Fuzzy spatial typo candidates when prefix matches are scarce
        if (candidates.size < 8 && lowerQuery.length >= 3) {
            val searchPool = bucket ?: unigramWords.take(4000)
            var checked = 0
            for (word in searchPool) {
                if (checked >= 4500) break
                if (abs(word.length - lowerQuery.length) <= 2 && !isBlacklisted(word, lang)) {
                    checked++
                    val cost = weightedDistance(lowerQuery, word, 1.8f)
                    if (cost <= 1.8f && !isRejected(lowerQuery, word, lang)) {
                        val base = computeScore(lowerQuery, word, cost)
                        val ctx = contextBoost(word, prevWord, prevPrevWord, lang, nowMs)
                        putCandidate(
                            SuggestionCandidate(
                                word = word,
                                score = base + ctx,
                                source = SuggestionSource.FUZZY_TYPO,
                                language = lang,
                                contextScore = ctx,
                                reason = "spatial_fuzzy"
                            )
                        )
                    }
                }
            }
        }

        // 6. Missing-space split check (e.g., "thankyou" -> "thank you")
        if (candidates.isEmpty() && lowerQuery.length >= 5) {
            for (i in 2 until (lowerQuery.length - 2)) {
                val w1 = lowerQuery.substring(0, i)
                val w2 = lowerQuery.substring(i)
                if (isValidWord(w1, lang) && isValidWord(w2, lang)) {
                    putCandidate(
                        SuggestionCandidate(
                            word = "$w1 $w2",
                            score = 0.78f,
                            source = SuggestionSource.SPLIT_WORD,
                            language = lang,
                            reason = "missing_space_split"
                        )
                    )
                    break
                }
            }
        }

        val sorted = candidates.values
            .filter { it.word != lowerQuery }
            .sortedByDescending { it.score }

        val elapsedMicros = (System.nanoTime() - startNs) / 1000L
        lastCandidates = sorted.take(5)
        lastDiagnostics = SuggestionDiagnostics(
            queryLength = lowerQuery.length,
            candidateCount = sorted.size,
            language = lang,
            sourceBreakdown = lastCandidates.map { it.source to it.score },
            elapsedMicros = elapsedMicros
        )

        // Slot 0 preserves literal typed input for reliable tap-to-keep behavior
        val left = applyCasing(trimmed, lowerQuery)
        val primaryWord = when {
            sorted.isNotEmpty() -> sorted[0].word
            isExactValid -> lowerQuery
            else -> ""
        }
        val secondaryWord = if (sorted.size >= 2) sorted[1].word else ""

        return buildList(3) {
            add(left)
            if (primaryWord.isNotEmpty()) {
                add(applyCasing(trimmed, primaryWord))
            }
            if (secondaryWord.isNotEmpty()) {
                add(applyCasing(trimmed, secondaryWord))
            }
        }
    }

    // --- Context-Aware Autocorrection ---

    fun getAutoCorrection(
        word: String,
        prevWord: String? = null,
        prevPrevWord: String? = null
    ): String? {
        val startTimeNs = System.nanoTime()
        if (!isInitializedFlag.get() || isLearningGuarded || isNoSuggestionsField) return null

        val trimmed = word.trim()
        if (trimmed.length < 2) return null

        val lang = currentLanguage
        val lower = WordTokenizer.normalize(trimmed)
        if (!WordTokenizer.isValidLexicalWord(lower)) return null

        // High-confidence typo override (still respects rejection memory)
        val typoOverride = HIGH_CONFIDENCE_SHORT_TYPOS[lower]
        if (typoOverride != null && !isRejected(lower, typoOverride, lang)) {
            return applyCasing(trimmed, typoOverride)
        }

        // Never autocorrect valid main, personal, or history words
        if (isValidWord(lower, lang)) return null

        val nowMs = System.currentTimeMillis()
        val scoredCandidates = ArrayList<Pair<String, Float>>()

        // Repeated-character collapse check (e.g., "heeeello" -> "hello")
        for (variant in WordTokenizer.collapsedRepeatedCharVariants(lower)) {
            if (isValidWord(variant, lang) && !isRejected(lower, variant, lang)) {
                return applyCasing(trimmed, variant)
            }
        }

        val bucket = wordsByFirstChar[lower.first()] ?: unigramWords.take(5000)
        for (candidate in bucket) {
            if (System.nanoTime() - startTimeNs > AUTOCORRECT_TIME_CAP_NS) {
                logDebug("getAutoCorrection aborted (exceeded time cap) len=${lower.length}")
                return null
            }
            if (abs(candidate.length - lower.length) <= 2 && !isBlacklisted(candidate, lang)) {
                val dist = weightedDistance(lower, candidate, 1.6f)
                if (dist <= 1.6f && !isRejected(lower, candidate, lang)) {
                    val base = computeScore(lower, candidate, dist)
                    val ctx = contextBoost(candidate, prevWord, prevPrevWord, lang, nowMs)
                    scoredCandidates.add(Pair(candidate, base + ctx))
                }
            }
        }

        // Also check personal words in case the user misspelled a saved custom word
        if (canReadPersonalData()) {
            val langPrefix = "$lang|"
            for ((key, entry) in personalWordsMap) {
                if (System.nanoTime() - startTimeNs > AUTOCORRECT_TIME_CAP_NS) break
                if (!key.startsWith(langPrefix)) continue
                val candidate = entry.word
                if (candidate.firstOrNull() == lower.firstOrNull() && abs(candidate.length - lower.length) <= 2) {
                    val dist = weightedDistance(lower, candidate, 1.4f)
                    if (dist <= 1.4f && !isRejected(lower, candidate, lang)) {
                        val base = computeScore(lower, candidate, dist) + 0.12f
                        val ctx = contextBoost(candidate, prevWord, prevPrevWord, lang, nowMs)
                        scoredCandidates.add(Pair(candidate, base + ctx))
                    }
                }
            }
        }

        if (scoredCandidates.isEmpty()) return null

        scoredCandidates.sortByDescending { it.second }
        val top = scoredCandidates[0]
        val runnerUp = scoredCandidates.getOrNull(1)
        val margin = if (runnerUp != null) top.second - runnerUp.second else 1.0f

        if (top.second >= autocorrectMode.minScore && margin >= autocorrectMode.minMargin) {
            return applyCasing(trimmed, top.first)
        }
        return null
    }

    // --- Context-Aware Next-Word Prediction ---

    fun getNextWordPredictionsAsync(
        prevWord: String,
        prevPrevWord: String? = null,
        callback: (List<String>) -> Unit
    ) {
        val gen = nextWordGeneration.incrementAndGet()
        val epoch = sessionEpoch.get()
        computeExecutor.execute {
            if (gen != nextWordGeneration.get() || epoch != sessionEpoch.get()) return@execute
            val results = getNextWordPredictions(prevWord, prevPrevWord)
            if (gen != nextWordGeneration.get() || epoch != sessionEpoch.get()) return@execute
            callback(results)
        }
    }

    fun getNextWordPredictions(prevWord: String, prevPrevWord: String? = null): List<String> {
        val startNs = System.nanoTime()
        if (isLearningGuarded || isNoSuggestionsField) return emptyList()

        val lang = currentLanguage
        val cleanPrev = WordTokenizer.normalize(prevWord)
        if (!WordTokenizer.isValidTransitionToken(cleanPrev)) return emptyList()

        val cleanPrevPrev = prevPrevWord?.let { WordTokenizer.normalize(it) }
            ?.takeIf { WordTokenizer.isValidTransitionToken(it) }

        val nowMs = System.currentTimeMillis()
        val scored = HashMap<String, SuggestionCandidate>()

        fun addEvidence(word: String, delta: Float, source: SuggestionSource, isPersonal: Boolean = false) {
            if (word == cleanPrev || isBlacklisted(word, lang)) return
            val existing = scored[word]
            if (existing == null) {
                scored[word] = SuggestionCandidate(
                    word = word,
                    score = delta,
                    source = source,
                    language = lang,
                    contextScore = if (isPersonal) 0f else delta,
                    personalScore = if (isPersonal) delta else 0f
                )
            } else {
                val higherSource = if (source.ordinal < existing.source.ordinal || delta > existing.score * 0.6f) source else existing.source
                scored[word] = existing.copy(
                    score = existing.score + delta,
                    source = higherSource,
                    contextScore = existing.contextScore + if (isPersonal) 0f else delta,
                    personalScore = existing.personalScore + if (isPersonal) delta else 0f
                )
            }
        }

        // 1. Trigram context (strongest signal)
        if (cleanPrevPrev != null) {
            val triKey = "$cleanPrevPrev $cleanPrev"
            trigrams[triKey]?.forEach { (w3, count) ->
                addEvidence(w3, 0.55f * (count.toFloat() / 255.0f).coerceIn(0.05f, 1.0f), SuggestionSource.MAIN_TRIGRAM)
            }
            if (canReadPersonalData()) {
                userTrigrams[scopedKey(lang, triKey)]?.forEach { (w3, entry) ->
                    val strength = userTrigramBoost(entry.count, entry.lastUsed, nowMs)
                    addEvidence(w3, strength, SuggestionSource.USER_TRANSITION, isPersonal = true)
                }
            }
        }

        // 2. Bigram context
        bigrams[cleanPrev]?.forEach { (w2, count) ->
            addEvidence(w2, 0.35f * (count.toFloat() / 255.0f).coerceIn(0.05f, 1.0f), SuggestionSource.MAIN_BIGRAM)
        }
        if (canReadPersonalData()) {
            userBigrams[scopedKey(lang, cleanPrev)]?.forEach { (w2, entry) ->
                val strength = userBigramBoost(entry.count, entry.lastUsed, nowMs)
                addEvidence(w2, strength, SuggestionSource.USER_TRANSITION, isPersonal = true)
            }
        }

        // 3. Conservative backoff ONLY when prevWord is a recognized word and context is thin.
        // Unknown/garbage words return empty rather than spamming unrelated common words.
        val hasRealContext = scored.isNotEmpty()
        if (hasRealContext && scored.size < 3) {
            for (w in COMMON_BACKOFF_WORDS) {
                if (w != cleanPrev && !scored.containsKey(w) && !isBlacklisted(w, lang)) {
                    val weight = 0.08f * ((unigramFreqs[w] ?: 100).toFloat() / 255.0f)
                    addEvidence(w, weight, SuggestionSource.MAIN_UNIGRAM)
                }
            }
        }

        val sorted = scored.values
            .sortedByDescending { it.score }
            .take(3)

        lastCandidates = sorted
        lastDiagnostics = SuggestionDiagnostics(
            queryLength = cleanPrev.length,
            candidateCount = sorted.size,
            language = lang,
            sourceBreakdown = sorted.map { it.source to it.score },
            elapsedMicros = (System.nanoTime() - startNs) / 1000L
        )
        return sorted.map { it.word }
    }

    // --- Dynamic Casing ---

    fun applyCasing(original: String, target: String): String {
        if (target.isEmpty()) return ""
        val isAllCaps = original.length > 1 && original.all { !it.isLetter() || it.isUpperCase() }
        val isCapitalized = original.firstOrNull()?.isUpperCase() == true
        return when {
            isAllCaps -> target.uppercase(Locale.ROOT)
            isCapitalized -> target.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
            }
            else -> target
        }
    }

    // --- Rejection Memory & Autocorrect Reversion ---

    fun recordRejection(
        typed: String,
        rejected: String,
        context: Context? = null,
        language: String = currentLanguage
    ) {
        if (isLearningGuarded || isNoPersonalizedLearning) return
        val cleanTyped = WordTokenizer.normalize(typed)
        val cleanRejected = WordTokenizer.normalize(rejected)
        if (cleanTyped.isEmpty() || cleanRejected.isEmpty()) return

        rejectionSets.getOrPut(scopedKey(language, cleanTyped)) { ConcurrentHashMap.newKeySet() }
            .add(cleanRejected)

        if (context != null) {
            val appCtx = context.applicationContext ?: context
            val now = System.currentTimeMillis()
            ioExecutor.execute {
                try {
                    val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                    dao.insertOrUpdateRejection(
                        RejectedSuggestion(
                            typed = cleanTyped,
                            rejected = cleanRejected,
                            language = language,
                            count = 1,
                            lastUsed = now
                        )
                    )
                } catch (_: Exception) {}
            }
        }
    }

    fun isRejected(typed: String, candidate: String, language: String = currentLanguage): Boolean {
        if (!canReadPersonalData()) return false
        val cleanTyped = WordTokenizer.normalize(typed)
        val cleanCandidate = WordTokenizer.normalize(candidate)
        return rejectionSets[scopedKey(language, cleanTyped)]?.contains(cleanCandidate) == true
    }

    /**
     * Undoes any learned weight added for an autocorrected word and persists the rejection.
     */
    fun revertAutocorrectLearning(
        context: Context,
        typed: String,
        corrected: String,
        prevWord: String? = null,
        prevPrevWord: String? = null,
        language: String = currentLanguage
    ) {
        if (isLearningGuarded || isNoPersonalizedLearning) return
        val cleanTyped = WordTokenizer.normalize(typed)
        val cleanCorrected = WordTokenizer.normalize(corrected)
        if (cleanTyped.isEmpty() || cleanCorrected.isEmpty()) return

        recordRejection(cleanTyped, cleanCorrected, context, language)

        val key = scopedKey(language, cleanCorrected)
        val existingHistory = historyWordsMap[key]
        if (existingHistory != null && existingHistory.frequency <= 1) {
            historyWordsMap.remove(key)
            learnedWordsMap.remove(cleanCorrected)
        } else if (existingHistory != null) {
            val updated = existingHistory.copy(frequency = existingHistory.frequency - 1)
            historyWordsMap[key] = updated
            learnedWordsMap[cleanCorrected] = updated.frequency
        }

        val cleanPrev = prevWord?.let { WordTokenizer.normalize(it) }?.takeIf { WordTokenizer.isValidTransitionToken(it) }
        val cleanPrevPrev = prevPrevWord?.let { WordTokenizer.normalize(it) }?.takeIf { WordTokenizer.isValidTransitionToken(it) }
        if (cleanPrev != null) {
            val bKey = scopedKey(language, cleanPrev)
            userBigrams[bKey]?.let { map ->
                val entry = map[cleanCorrected]
                if (entry != null) {
                    if (entry.count <= 1) map.remove(cleanCorrected)
                    else map[cleanCorrected] = entry.copy(count = entry.count - 1)
                }
            }
            if (cleanPrevPrev != null) {
                val tKey = scopedKey(language, "$cleanPrevPrev $cleanPrev")
                userTrigrams[tKey]?.let { map ->
                    val entry = map[cleanCorrected]
                    if (entry != null) {
                        if (entry.count <= 1) map.remove(cleanCorrected)
                        else map[cleanCorrected] = entry.copy(count = entry.count - 1)
                    }
                }
            }
        }

        val appCtx = context.applicationContext ?: context
        val now = System.currentTimeMillis()
        ioExecutor.execute {
            try {
                val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                dao.decrementHistoryFrequency(cleanCorrected, now)
                dao.deleteIfZeroHistory(cleanCorrected)
                if (cleanPrev != null) {
                    dao.deleteTransitionExact(cleanPrev, "", cleanCorrected, language)
                    if (cleanPrevPrev != null) {
                        dao.deleteTransitionExact(cleanPrev, cleanPrevPrev, cleanCorrected, language)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun clearRejections() {
        rejectionSets.clear()
    }

    // --- Session & Privacy Guards ---

    fun onStartSession(
        packageName: String,
        inputType: Int,
        imeOptions: Int = 0,
        language: String = currentLanguage
    ) {
        val now = System.currentTimeMillis()
        val isNewPackage = packageName != currentPackageName
        val isNewTimeGap = now - lastSessionTimestamp >= 60_000L

        if (isNewPackage || isNewTimeGap) {
            currentSessionId = "sess_${System.nanoTime()}"
            currentPackageName = packageName
        }
        lastSessionTimestamp = now
        currentLanguage = language.trim().lowercase(Locale.ROOT).ifEmpty { "en" }

        isLearningGuarded = isSensitiveField(inputType)
        isNoPersonalizedLearning = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        isNoSuggestionsField = (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        sessionEpoch.incrementAndGet()
        queryGeneration.incrementAndGet()
        nextWordGeneration.incrementAndGet()

        logDebug(
            "onStartSession inputType=$inputType sensitive=$isLearningGuarded " +
                "noPersonalized=$isNoPersonalizedLearning noSuggestions=$isNoSuggestionsField lang=$currentLanguage"
        )
    }

    fun onFinishSession() {
        lastSessionTimestamp = System.currentTimeMillis()
        sessionEpoch.incrementAndGet()
        queryGeneration.incrementAndGet()
        nextWordGeneration.incrementAndGet()
    }

    private fun isSensitiveField(inputType: Int): Boolean {
        if (inputType == 0) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val inputClass = inputType and InputType.TYPE_MASK_CLASS

        val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD

        val isEmailOrUri = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_URI

        val isNumber = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME

        return isPassword || isEmailOrUri || isNumber
    }

    // --- Personal & History Learning ---

    /**
     * Explicitly adds a word to the personal dictionary (immediate promotion, protected from autocorrect).
     */
    fun addPersonalWord(context: Context, word: String, language: String = currentLanguage) {
        val clean = WordTokenizer.normalize(word)
        if (!WordTokenizer.isValidLexicalWord(clean)) return

        val key = scopedKey(language, clean)
        val now = System.currentTimeMillis()
        blacklistedWords.remove(key)
        val nextFreq = (personalWordsMap[key]?.frequency ?: 0) + 1
        personalWordsMap[key] = WordEntry(clean, language, nextFreq, now)
        learnedWordsMap[clean] = maxOf(learnedWordsMap[clean] ?: 0, nextFreq)

        val appCtx = context.applicationContext ?: context
        ioExecutor.execute {
            try {
                LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao().insertOrUpdate(
                    LearnedWord(
                        word = clean,
                        frequency = nextFreq,
                        lastUsed = now,
                        language = language,
                        source = SOURCE_PERSONAL,
                        isBlacklisted = false
                    )
                )
            } catch (_: Exception) {}
        }
    }

    /**
     * Staging-gated history learning.
     * Words require >= 2 distinct sessions before persisting to Room unless [forcePromote] is true.
     */
    fun learnWord(
        context: Context,
        word: String,
        forcePromote: Boolean = false,
        language: String = currentLanguage
    ) {
        if (!canWritePersonalData()) return
        val clean = WordTokenizer.normalize(word)
        if (!WordTokenizer.isValidLexicalWord(clean)) return

        val key = scopedKey(language, clean)
        if (blacklistedWords.contains(key)) return

        val sessions = sessionStagingMap.getOrPut(key) { ConcurrentHashMap.newKeySet() }
        if (currentSessionId.isNotEmpty()) {
            sessions.add(currentSessionId)
        }

        val sessionCount = sameSessionCounts.merge(scopedKey(currentSessionId, key), 1) { old, inc -> old + inc } ?: 1
        if (!forcePromote && sessions.size < 2 && sessionCount < 3 && !personalWordsMap.containsKey(key) && !historyWordsMap.containsKey(key)) {
            return
        }

        val now = System.currentTimeMillis()
        val isPersonal = personalWordsMap.containsKey(key)
        val newFreq = if (isPersonal) {
            val next = (personalWordsMap[key]?.frequency ?: 0) + 1
            personalWordsMap[key] = WordEntry(clean, language, next, now)
            next
        } else {
            val next = (historyWordsMap[key]?.frequency ?: 0) + 1
            historyWordsMap[key] = WordEntry(clean, language, next, now)
            next
        }
        learnedWordsMap[clean] = newFreq

        val source = if (isPersonal) SOURCE_PERSONAL else SOURCE_HISTORY
        val appCtx = context.applicationContext ?: context
        ioExecutor.execute {
            try {
                val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                dao.insertOrUpdate(
                    LearnedWord(
                        word = clean,
                        frequency = newFreq,
                        lastUsed = now,
                        language = language,
                        source = source,
                        isBlacklisted = false
                    )
                )
            } catch (_: Exception) {}
        }
    }

    /**
     * Records a bigram (and optional trigram) transition in memory and optionally persists to Room.
     */
    fun recordWordTransition(
        w1: String,
        w2: String,
        prevPrevWord: String? = null,
        context: Context? = null,
        language: String = currentLanguage
    ) {
        if (!canWritePersonalData()) return
        val c1 = WordTokenizer.normalize(w1)
        val c2 = WordTokenizer.normalize(w2)
        if (!WordTokenizer.isValidTransitionToken(c1) || !WordTokenizer.isValidTransitionToken(c2)) return
        if (isBlacklisted(c2, language)) return

        val now = System.currentTimeMillis()
        val biKey = scopedKey(language, c1)
        val biMap = userBigrams.getOrPut(biKey) { ConcurrentHashMap() }
        val nextBiCount = (biMap[c2]?.count ?: 0) + 1
        biMap[c2] = TransitionEntry(nextBiCount, now)

        val c0 = prevPrevWord?.let { WordTokenizer.normalize(it) }
            ?.takeIf { WordTokenizer.isValidTransitionToken(it) }
        var nextTriCount = 0
        if (c0 != null) {
            val triKey = scopedKey(language, "$c0 $c1")
            val triMap = userTrigrams.getOrPut(triKey) { ConcurrentHashMap() }
            nextTriCount = (triMap[c2]?.count ?: 0) + 1
            triMap[c2] = TransitionEntry(nextTriCount, now)
        }

        if (context != null) {
            val appCtx = context.applicationContext ?: context
            ioExecutor.execute {
                try {
                    val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                    dao.insertOrUpdateTransition(
                        LearnedTransition(
                            prevWord = c1,
                            prevPrevWord = "",
                            nextWord = c2,
                            language = language,
                            count = nextBiCount,
                            lastUsed = now,
                            source = SOURCE_HISTORY
                        )
                    )
                    if (c0 != null) {
                        dao.insertOrUpdateTransition(
                            LearnedTransition(
                                prevWord = c1,
                                prevPrevWord = c0,
                                nextWord = c2,
                                language = language,
                                count = nextTriCount,
                                lastUsed = now,
                                source = SOURCE_HISTORY
                            )
                        )
                    }
                    if (userBigrams.size + userTrigrams.size > MAX_USER_TRANSITIONS) {
                        dao.pruneTransitions(MAX_USER_TRANSITIONS)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    // --- User Management: Cascade Delete, Blacklist & Reset ---

    fun deleteLearnedWord(context: Context, word: String) {
        val clean = WordTokenizer.normalize(word)
        if (clean.isEmpty()) return

        learnedWordsMap.remove(clean)
        historyWordsMap.keys.removeIf { it.endsWith("|$clean") }
        personalWordsMap.keys.removeIf { it.endsWith("|$clean") }
        sessionStagingMap.keys.removeIf { it.endsWith("|$clean") }

        // Cascade remove transitions containing the deleted word
        userBigrams.keys.removeIf { it.endsWith("|$clean") }
        userBigrams.values.forEach { it.remove(clean) }
        userTrigrams.keys.removeIf { key ->
            val phrase = key.substringAfter('|')
            phrase.split(' ').contains(clean)
        }
        userTrigrams.values.forEach { it.remove(clean) }

        rejectionSets.keys.removeIf { it.endsWith("|$clean") }
        rejectionSets.values.forEach { it.remove(clean) }

        val appCtx = context.applicationContext ?: context
        ioExecutor.execute {
            try {
                val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                dao.deleteWord(clean)
                dao.deleteTransitionsContaining(clean)
                dao.deleteRejectionsContaining(clean)
            } catch (_: Exception) {}
        }
    }

    fun blacklistWord(context: Context, word: String, language: String = currentLanguage) {
        val clean = WordTokenizer.normalize(word)
        if (clean.isEmpty()) return

        deleteLearnedWord(context, clean)
        val key = scopedKey(language, clean)
        blacklistedWords.add(key)

        val now = System.currentTimeMillis()
        val appCtx = context.applicationContext ?: context
        ioExecutor.execute {
            try {
                LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao().insertOrUpdate(
                    LearnedWord(
                        word = clean,
                        frequency = 0,
                        lastUsed = now,
                        language = language,
                        source = SOURCE_HISTORY,
                        isBlacklisted = true
                    )
                )
            } catch (_: Exception) {}
        }
    }

    fun clearAllLearnedWords(context: Context) {
        learnedWordsMap.clear()
        historyWordsMap.clear()
        personalWordsMap.clear()
        sessionStagingMap.clear()
        blacklistedWords.clear()
        userBigrams.clear()
        userTrigrams.clear()
        rejectionSets.clear()

        val appCtx = context.applicationContext ?: context
        ioExecutor.execute {
            try {
                val dao = LearnedWordsDatabase.getInstance(appCtx).learnedWordsDao()
                dao.clearAll()
                dao.clearTransitions()
                dao.clearRejections()
            } catch (_: Exception) {}
        }
    }

    fun getLearnedWordsList(): List<Pair<String, Int>> {
        return learnedWordsMap.entries.sortedByDescending { it.value }.map { Pair(it.key, it.value) }
    }

    /**
     * Precomputes next letter frequencies for continuous touch targets.
     */
    fun fillNextCharFrequencies(prefix: String, outFrequencies: IntArray) {
        val lower = prefix.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return
        val first = lower[0]
        val bucket = wordsByFirstChar[first] ?: return

        for (word in bucket) {
            if (word.startsWith(lower) && word.length > lower.length) {
                val nextChar = word[lower.length]
                if (nextChar in 'a'..'z') {
                    outFrequencies[nextChar - 'a']++
                }
            }
        }
    }

    fun resetForTests() {
        unigramWords = emptyList()
        unigramFreqs = emptyMap()
        unigramSet = emptySet()
        wordsByFirstChar = emptyMap()
        bigrams = emptyMap()
        trigrams = emptyMap()
        learnedWordsMap.clear()
        historyWordsMap.clear()
        personalWordsMap.clear()
        sessionStagingMap.clear()
        sameSessionCounts.clear()
        blacklistedWords.clear()
        userBigrams.clear()
        userTrigrams.clear()
        rejectionSets.clear()
        currentSessionId = ""
        currentPackageName = ""
        currentLanguage = "en"
        lastSessionTimestamp = 0L
        isLearningGuarded = false
        isNoPersonalizedLearning = false
        isNoSuggestionsField = false
        autocorrectMode = AutocorrectMode.NORMAL
        onInitializedListener = null
        isMainReady.set(false)
        isInitializedFlag.set(false)
        isBatchInitializing.set(false)
        isInitInFlight.set(false)
        lastDiagnostics = null
        lastCandidates = emptyList()
        sessionEpoch.incrementAndGet()
        queryGeneration.incrementAndGet()
        nextWordGeneration.incrementAndGet()
    }
}

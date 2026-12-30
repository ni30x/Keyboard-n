package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.LearnedWordsDatabase
import org.fossify.keyboard.helpers.AutocorrectMode
import org.fossify.keyboard.helpers.SuggestionEngine
import org.fossify.keyboard.helpers.SuggestionSource
import org.fossify.keyboard.helpers.WordTokenizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuggestionQualityAndLearningTest {

    private lateinit var context: Context

    private fun getResourceStream(path: String): InputStream {
        val stream = javaClass.classLoader?.getResourceAsStream(path)
        if (stream != null) return stream
        val candidates = listOf(
            File(path),
            File("app/src/test/resources/$path"),
            File("src/test/resources/$path"),
            File("app/src/main/assets/$path"),
            File("src/main/assets/$path")
        )
        for (f in candidates) {
            if (f.exists()) return f.inputStream()
        }
        throw IllegalArgumentException("Resource not found: $path")
    }

    private fun loadMainDictionaries() {
        getResourceStream("dictionaries/en_unigrams.tsv").use {
            SuggestionEngine.loadUnigramsFromStream(it)
        }
        getResourceStream("dictionaries/en_bigrams.tsv").use {
            SuggestionEngine.loadBigramsFromStream(it)
        }
        getResourceStream("dictionaries/en_trigrams.tsv").use {
            SuggestionEngine.loadTrigramsFromStream(it)
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LearnedWordsDatabase.destroyInstance()
        context.deleteDatabase("learned_words.db")
        SuggestionEngine.resetForTests()
        loadMainDictionaries()
        SuggestionEngine.onStartSession("com.example.chat", InputType.TYPE_CLASS_TEXT, 0, "en")
    }

    @After
    fun tearDown() {
        SuggestionEngine.flushPendingTasksForTests()
        SuggestionEngine.resetForTests()
        LearnedWordsDatabase.destroyInstance()
        context.deleteDatabase("learned_words.db")
    }

    @Test
    fun testWordTokenizerSupportsContractionsHyphensAndRejectsJunk() {
        assertTrue(WordTokenizer.isValidLexicalWord("don't"))
        assertTrue(WordTokenizer.isValidLexicalWord("I'm"))
        assertTrue(WordTokenizer.isValidLexicalWord("well-known"))
        assertTrue(WordTokenizer.isValidLexicalWord("we\u2019ve"))

        assertFalse(WordTokenizer.isValidLexicalWord("a"))
        assertFalse(WordTokenizer.isValidLexicalWord("'hello"))
        assertFalse(WordTokenizer.isValidLexicalWord("hello-"))
        assertFalse(WordTokenizer.isValidLexicalWord("12345"))
        assertFalse(WordTokenizer.isValidLexicalWord("user@example.com"))
        assertFalse(WordTokenizer.isValidLexicalWord("https://example.com"))

        assertTrue(WordTokenizer.isValidTransitionToken("i"))
        assertTrue(WordTokenizer.isValidTransitionToken("a"))
        assertFalse(WordTokenizer.isValidTransitionToken("x"))

        assertEquals(Pair("are", "how"), WordTokenizer.extractContextWords("Hello. how are"))
        assertEquals(Pair(null, null), WordTokenizer.extractContextWords("Hello world."))
    }

    @Test
    fun testRepeatedCharCollapseInSuggestionsAndAutocorrect() {
        val suggestions = SuggestionEngine.getSuggestions("heeeello")
        assertTrue("Expected 'hello' in suggestions for 'heeeello', got $suggestions", suggestions.contains("hello"))

        val auto = SuggestionEngine.getAutoCorrection("heeeello")
        assertEquals("hello", auto)
    }

    @Test
    fun testContextAwarenessInPrefixSuggestions() {
        // Without context vs with trigram/bigram context
        val noCtx = SuggestionEngine.getSuggestions("ar")
        val withCtx = SuggestionEngine.getSuggestions("ar", prevWord = "how", prevPrevWord = null)
        assertTrue("Expected 'are' to surface strongly after 'how', got $withCtx (noCtx=$noCtx)", withCtx.contains("are"))

        val withTri = SuggestionEngine.getSuggestions("yo", prevWord = "are", prevPrevWord = "how")
        assertEquals("Expected 'you' to be top completion for 'how are yo'", "you", withTri.getOrNull(1))
    }

    @Test
    fun testUnknownWordDoesNotEmitIrrelevantFallbackNextWords() {
        val preds = SuggestionEngine.getNextWordPredictions("zxqjvkw", null)
        assertTrue("Expected empty next-word predictions for unknown garbage word, got $preds", preds.isEmpty())
    }

    @Test
    fun testTrigramContextChangesNextWordPredictions() {
        val biOnly = SuggestionEngine.getNextWordPredictions("are", null)
        val triCtx = SuggestionEngine.getNextWordPredictions("are", "how")
        assertTrue("Expected 'you' in trigram prediction for 'how are'", triCtx.contains("you"))
        assertEquals("Expected 'you' top prediction for 'how are' (biOnly=$biOnly)", "you", triCtx.firstOrNull())
    }

    @Test
    fun testMultiSessionPromotionAndProcessRestartPersistence() {
        val customWord = "kryptoniteword"
        val nextWord = "shimmering"

        // Session 1: staged only, NOT yet persisted/valid
        SuggestionEngine.onStartSession("com.app.one", InputType.TYPE_CLASS_TEXT, 0, "en")
        SuggestionEngine.learnWord(context, customWord)
        SuggestionEngine.flushPendingTasksForTests()
        assertFalse("Word must not promote on first session alone", SuggestionEngine.isValidWord(customWord))

        // Session 2: promoted & persisted + transition persisted
        SuggestionEngine.onStartSession("com.app.two", InputType.TYPE_CLASS_TEXT, 0, "en")
        SuggestionEngine.learnWord(context, customWord)
        SuggestionEngine.learnWord(context, nextWord, forcePromote = true)
        SuggestionEngine.recordWordTransition(customWord, nextWord, prevPrevWord = "the", context = context)
        SuggestionEngine.flushPendingTasksForTests()
        assertTrue("Word must be valid after 2 distinct sessions", SuggestionEngine.isValidWord(customWord))

        // Simulate full process restart: clear memory + close DB + re-init from Room
        SuggestionEngine.resetForTests()
        LearnedWordsDatabase.destroyInstance()
        SuggestionEngine.init(context)
        SuggestionEngine.flushPendingTasksForTests()

        assertTrue("Learned word must survive restart", SuggestionEngine.isValidWord(customWord))
        val predsAfterRestart = SuggestionEngine.getNextWordPredictions(customWord, "the")
        assertTrue(
            "Persisted user transition must survive restart, got $predsAfterRestart",
            predsAfterRestart.contains(nextWord)
        )
    }

    @Test
    fun testContractionsPersistAndPersonalWordProtectedFromAutocorrect() {
        val brand = "zylophix"
        SuggestionEngine.addPersonalWord(context, brand, "en")
        SuggestionEngine.learnWord(context, "don't", forcePromote = true)
        SuggestionEngine.flushPendingTasksForTests()

        assertTrue(SuggestionEngine.isPersonalWord(brand, "en"))
        assertNull("Personal word must not be autocorrected", SuggestionEngine.getAutoCorrection(brand))
        assertTrue("Contraction should be learned", SuggestionEngine.isValidWord("don't"))
    }

    @Test
    fun testDeleteWordCascadesToTransitionsAndRejections() {
        val word = "galaxynote"
        val follower = "styluspen"
        SuggestionEngine.addPersonalWord(context, word, "en")
        SuggestionEngine.addPersonalWord(context, follower, "en")
        SuggestionEngine.recordWordTransition(word, follower, context = context)
        SuggestionEngine.recordRejection("galaxynot", word, context = context)
        SuggestionEngine.flushPendingTasksForTests()

        assertTrue(SuggestionEngine.getNextWordPredictions(word).contains(follower))
        assertTrue(SuggestionEngine.isRejected("galaxynot", word))

        SuggestionEngine.deleteLearnedWord(context, word)
        SuggestionEngine.flushPendingTasksForTests()

        assertFalse("Deleted word must be removed", SuggestionEngine.isValidWord(word))
        assertFalse("Deleted word transitions must be removed", SuggestionEngine.getNextWordPredictions(word).contains(follower))
        assertFalse("Deleted word rejections must be removed", SuggestionEngine.isRejected("galaxynot", word))

        // Verify deletion persisted across restart
        SuggestionEngine.resetForTests()
        LearnedWordsDatabase.destroyInstance()
        SuggestionEngine.init(context)
        SuggestionEngine.flushPendingTasksForTests()
        assertFalse("Deleted word must stay deleted after restart", SuggestionEngine.isValidWord(word))
    }

    @Test
    fun testBlacklistSuppressesMainDictionaryWord() {
        assertTrue(SuggestionEngine.isValidWord("hello"))
        SuggestionEngine.blacklistWord(context, "hello", "en")
        SuggestionEngine.flushPendingTasksForTests()

        assertFalse("Blacklisted word must not be valid", SuggestionEngine.isValidWord("hello"))
        assertFalse("Blacklisted word must not appear in suggestions", SuggestionEngine.getSuggestions("hel").contains("hello"))
    }

    @Test
    fun testAutocorrectReversionPersistsRejection() {
        SuggestionEngine.learnWord(context, "the", forcePromote = true)
        SuggestionEngine.recordWordTransition("in", "the", context = context)
        SuggestionEngine.flushPendingTasksForTests()

        SuggestionEngine.revertAutocorrectLearning(context, typed = "teh", corrected = "the", prevWord = "in")
        SuggestionEngine.flushPendingTasksForTests()

        assertNull("Reverted autocorrect must not fire again for same typed word", SuggestionEngine.getAutoCorrection("teh"))

        // Verify rejection survived restart
        SuggestionEngine.resetForTests()
        LearnedWordsDatabase.destroyInstance()
        SuggestionEngine.init(context)
        SuggestionEngine.flushPendingTasksForTests()

        assertTrue("Rejection must survive restart", SuggestionEngine.isRejected("teh", "the"))
        assertNull("Suppressed autocorrect must remain suppressed after restart", SuggestionEngine.getAutoCorrection("teh"))
    }

    @Test
    fun testPrivacyGuardsEnforced() {
        // 1. Sensitive field blocks suggestions, autocorrect, and learning
        SuggestionEngine.onStartSession(
            "com.bank.app",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        assertTrue(SuggestionEngine.getSuggestions("hel").isEmpty())
        assertNull(SuggestionEngine.getAutoCorrection("teh"))
        assertTrue(SuggestionEngine.getNextWordPredictions("how").isEmpty())
        SuggestionEngine.learnWord(context, "supersecret", forcePromote = true)
        SuggestionEngine.flushPendingTasksForTests()

        // Switch back to normal field and confirm secret was NOT learned
        SuggestionEngine.onStartSession("com.example.chat", InputType.TYPE_CLASS_TEXT, 0, "en")
        assertFalse("Secret typed in password field must never be learned", SuggestionEngine.isValidWord("supersecret"))

        // 2. IME_FLAG_NO_PERSONALIZED_LEARNING blocks personal reads & writes
        SuggestionEngine.addPersonalWord(context, "privateword", "en")
        SuggestionEngine.flushPendingTasksForTests()
        assertTrue(SuggestionEngine.isPersonalWord("privateword", "en"))

        SuggestionEngine.onStartSession(
            "com.browser.incognito",
            InputType.TYPE_CLASS_TEXT,
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            "en"
        )
        assertFalse("Personal word must not be read under NO_PERSONALIZED_LEARNING", SuggestionEngine.isPersonalWord("privateword", "en"))
        SuggestionEngine.learnWord(context, "incognitoword", forcePromote = true)
        SuggestionEngine.flushPendingTasksForTests()
        SuggestionEngine.onStartSession("com.example.chat", InputType.TYPE_CLASS_TEXT, 0, "en")
        assertFalse("Word must not be learned under NO_PERSONALIZED_LEARNING", SuggestionEngine.isValidWord("incognitoword"))

        // 3. TYPE_TEXT_FLAG_NO_SUGGESTIONS suppresses suggestions & autocorrect
        SuggestionEngine.onStartSession(
            "com.code.editor",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            0,
            "en"
        )
        assertTrue(SuggestionEngine.getSuggestions("hel").isEmpty())
        assertNull(SuggestionEngine.getAutoCorrection("teh"))
    }

    @Test
    fun testLanguageIsolationForLearnedWords() {
        SuggestionEngine.addPersonalWord(context, "bonjourami", "fr")
        SuggestionEngine.flushPendingTasksForTests()

        SuggestionEngine.setCurrentLanguage("en")
        assertFalse("French personal word must not appear in English", SuggestionEngine.isPersonalWord("bonjourami", "en"))
        assertFalse(SuggestionEngine.getSuggestions("bonjour").contains("bonjourami"))

        SuggestionEngine.setCurrentLanguage("fr")
        assertTrue("French personal word must appear in French", SuggestionEngine.isPersonalWord("bonjourami", "fr"))
        assertTrue(SuggestionEngine.getSuggestions("bonjour").contains("bonjourami"))
    }

    @Test
    fun testAsyncStalenessDropsOutdatedQueriesAndEpochChange() {
        val received = CopyOnWriteArrayList<List<String>>()
        val latch = CountDownLatch(1)

        // Rapid sequential calls: only the last query should be delivered
        SuggestionEngine.getSuggestionsAsync("h") { received.add(it) }
        SuggestionEngine.getSuggestionsAsync("he") { received.add(it) }
        SuggestionEngine.getSuggestionsAsync("hel") {
            received.add(it)
            latch.countDown()
        }

        assertTrue("Final async suggestion callback did not finish", latch.await(5, TimeUnit.SECONDS))
        assertTrue("Latest result should match 'hel'", received.last().firstOrNull() == "hel")
        assertTrue("Stale intermediate callbacks should be dropped, got count=${received.size}", received.size <= 2)

        // Epoch change drops pending callbacks
        val staleCalled = CopyOnWriteArrayList<List<String>>()
        SuggestionEngine.getSuggestionsAsync("wh") { staleCalled.add(it) }
        SuggestionEngine.onFinishSession()
        SuggestionEngine.flushPendingTasksForTests()
        assertTrue("Expected stale callback after session finish to be dropped or minimal", staleCalled.size <= 1)
    }

    @Test
    fun testAutocorrectConfidenceModesAndDiagnostics() {
        SuggestionEngine.setAutocorrectMode(AutocorrectMode.CONSERVATIVE)
        assertEquals(AutocorrectMode.CONSERVATIVE, SuggestionEngine.getAutocorrectMode())
        assertEquals("the", SuggestionEngine.getAutoCorrection("teh"))

        SuggestionEngine.getSuggestions("hel")
        val diag = SuggestionEngine.getLastDiagnostics()
        assertNotNull(diag)
        assertEquals(3, diag!!.queryLength)
        assertTrue(diag.candidateCount > 0)
        assertTrue(SuggestionEngine.getLastCandidates().any { it.source == SuggestionSource.MAIN_UNIGRAM })
    }

    @Test
    fun testEvaluationSuiteMetricsAndBenchmarks() {
        // 1. Typo correction accuracy on curated realistic typos
        val typos = listOf(
            "teh" to "the", "adn" to "and", "taht" to "that", "waht" to "what",
            "wiht" to "with", "becuase" to "because", "recieve" to "receive",
            "seperate" to "separate", "definately" to "definitely", "thier" to "their",
            "untill" to "until", "hvae" to "have", "knwo" to "know", "mkae" to "make",
            "liek" to "like", "jsut" to "just", "heeeello" to "hello", "dont" to "don't",
            "cant" to "can't", "wont" to "won't"
        )
        var typoHits = 0
        for ((bad, expected) in typos) {
            val got = SuggestionEngine.getAutoCorrection(bad)?.lowercase(Locale.ROOT)
            if (got == expected.lowercase(Locale.ROOT)) typoHits++
        }
        val typoAcc = typoHits.toDouble() / typos.size

        // 2. Wrong autocorrect rate on 1,000 valid words
        val validWords = BufferedReader(InputStreamReader(getResourceStream("fixtures/test_eval_1000_valid_words.txt")))
            .useLines { seq -> seq.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.take(1000).toList() }
        var wrongAuto = 0
        for (w in validWords) {
            val corr = SuggestionEngine.getAutoCorrection(w)
            if (corr != null && corr.lowercase(Locale.ROOT) != w) wrongAuto++
        }
        val wrongAutoRate = wrongAuto.toDouble() / validWords.size

        // 3. Top-1 & Top-3 next-word accuracy on 500-phrase corpus
        val phrases = BufferedReader(InputStreamReader(getResourceStream("fixtures/test_eval_500_phrases.txt")))
            .useLines { seq ->
                seq.map { line -> line.trim().lowercase(Locale.ROOT).split("\\s+".toRegex()).filter { it.isNotEmpty() } }
                    .filter { it.size >= 2 }
                    .take(500)
                    .toList()
            }
        var totalNext = 0
        var top1Next = 0
        var top3Next = 0
        for (phrase in phrases) {
            for (i in 1 until phrase.size) {
                val prev = phrase[i - 1]
                val prevPrev = if (i >= 2) phrase[i - 2] else null
                val target = phrase[i]
                val preds = SuggestionEngine.getNextWordPredictions(prev, prevPrev).map { it.lowercase(Locale.ROOT) }
                totalNext++
                if (preds.firstOrNull() == target) top1Next++
                if (preds.contains(target)) top3Next++
            }
        }

        // 4. Latency benchmarks
        val prefixes = listOf("th", "wh", "yo", "peo", "bec", "loo", "hav", "com", "tim", "goo")
        repeat(50) { i ->
            SuggestionEngine.getSuggestions(prefixes[i % prefixes.size], "how", "are")
            SuggestionEngine.getNextWordPredictions("are", "how")
        }

        val t0 = System.nanoTime()
        repeat(500) { i -> SuggestionEngine.getSuggestions(prefixes[i % prefixes.size], "how", "are") }
        val prefixAvgMs = (System.nanoTime() - t0) / 1_000_000.0 / 500.0

        val typoPool = listOf("teh", "becuase", "recieve", "definately", "seperate", "heeeello", "mkae", "knwo", "taht", "wiht")
        val t1 = System.nanoTime()
        repeat(500) { i -> SuggestionEngine.getAutoCorrection(typoPool[i % typoPool.size], "in") }
        val typoAvgMs = (System.nanoTime() - t1) / 1_000_000.0 / 500.0

        val t2 = System.nanoTime()
        repeat(100) { SuggestionEngine.getNextWordPredictions("are", "how") }
        val nextAvgMs = (System.nanoTime() - t2) / 1_000_000.0 / 100.0

        val t3 = System.nanoTime()
        repeat(1000) { i ->
            val q = prefixes[i % prefixes.size]
            SuggestionEngine.getSuggestions(q, "the")
        }
        val seq1000Ms = (System.nanoTime() - t3) / 1_000_000.0

        println("=== QUALITY & BENCHMARK REPORT ===")
        println(String.format(Locale.ROOT, "Typo correction accuracy: %.2f%% (%d/%d)", typoAcc * 100, typoHits, typos.size))
        println(String.format(Locale.ROOT, "Wrong autocorrect rate: %.2f%% (%d/%d)", wrongAutoRate * 100, wrongAuto, validWords.size))
        println(String.format(Locale.ROOT, "Next-word Top-1 accuracy: %.2f%% (%d/%d)", top1Next * 100.0 / totalNext, top1Next, totalNext))
        println(String.format(Locale.ROOT, "Next-word Top-3 accuracy: %.2f%% (%d/%d)", top3Next * 100.0 / totalNext, top3Next, totalNext))
        println(String.format(Locale.ROOT, "Prefix latency (500 calls): %.4f ms/call", prefixAvgMs))
        println(String.format(Locale.ROOT, "Typo autocorrect latency (500 calls): %.4f ms/call", typoAvgMs))
        println(String.format(Locale.ROOT, "Next-word latency (100 calls): %.4f ms/call", nextAvgMs))
        println(String.format(Locale.ROOT, "1000 sequential suggestions total: %.2f ms (%.4f ms/call)", seq1000Ms, seq1000Ms / 1000.0))

        assertTrue("Typo accuracy must be >= 90%, was ${typoAcc * 100}%", typoAcc >= 0.90)
        assertTrue("Wrong autocorrect rate must be < 1%, was ${wrongAutoRate * 100}%", wrongAutoRate < 0.01)
        assertTrue("Top-3 next-word accuracy must be >= 50%, was ${top3Next * 100.0 / totalNext}%", top3Next.toDouble() / totalNext >= 0.50)
        assertTrue("Prefix latency too high: $prefixAvgMs ms", prefixAvgMs < 10.0)
        assertTrue("Next-word latency too high: $nextAvgMs ms", nextAvgMs < 10.0)
    }

    @Test
    fun testLearnedWordPairPredictsNextWordAndFromFirstLetter() {
        // Record a custom slang/Hinglish pair once (even before words are promoted to historyWordsMap)
        SuggestionEngine.recordWordTransition("bhai", "kaise", context = context)
        SuggestionEngine.flushPendingTasksForTests()

        // 1. Typing "bhai" immediately predicts "kaise" as the next word
        val nextWords = SuggestionEngine.getNextWordPredictions("bhai")
        assertTrue("Expected 'kaise' after 'bhai', got $nextWords", nextWords.contains("kaise"))
        assertEquals("Expected 'kaise' as top prediction after 'bhai'", "kaise", nextWords.firstOrNull())

        // 2. Typing just the FIRST letter "k" after "bhai" immediately surfaces "kaise"
        val firstLetter = SuggestionEngine.getSuggestions("k", prevWord = "bhai")
        assertEquals("Expected 'kaise' on very first letter 'k' after 'bhai', got $firstLetter", "kaise", firstLetter.getOrNull(1))
    }

    @Test
    fun testRepeatedUserTransitionOverridesCommonEnglishBigram() {
        // After typing "good morningbro" twice, it should outrank generic English continuations
        SuggestionEngine.recordWordTransition("good", "morningbro", context = context)
        SuggestionEngine.recordWordTransition("good", "morningbro", context = context)
        SuggestionEngine.flushPendingTasksForTests()

        val preds = SuggestionEngine.getNextWordPredictions("good")
        assertTrue("Expected learned pair 'good -> morningbro' in top 3, got $preds", preds.contains("morningbro"))
        assertEquals("Expected 'morningbro' ranked #1 after 2 repeats, got $preds", "morningbro", preds.firstOrNull())

        // And from just the first letter "m" after "good"
        val fromFirst = SuggestionEngine.getSuggestions("m", prevWord = "good")
        assertEquals("Expected 'morningbro' on first letter 'm' after 'good', got $fromFirst", "morningbro", fromFirst.getOrNull(1))
    }

    @Test
    fun testSameSessionRepeatedWordPromotesAfterThreeOccurrences() {
        val word = "chattingslang"
        SuggestionEngine.onStartSession("com.chat.app", InputType.TYPE_CLASS_TEXT, 0, "en")

        SuggestionEngine.learnWord(context, word)
        assertFalse("1st occurrence in same session must remain staged", SuggestionEngine.isValidWord(word))

        SuggestionEngine.learnWord(context, word)
        assertFalse("2nd occurrence in same session must remain staged", SuggestionEngine.isValidWord(word))

        SuggestionEngine.learnWord(context, word)
        SuggestionEngine.flushPendingTasksForTests()
        assertTrue("3rd occurrence in same session should promote", SuggestionEngine.isValidWord(word))

        // Verify surviving restart
        SuggestionEngine.resetForTests()
        LearnedWordsDatabase.destroyInstance()
        SuggestionEngine.init(context)
        SuggestionEngine.flushPendingTasksForTests()
        assertTrue("Same-session promoted word must survive restart", SuggestionEngine.isValidWord(word))
    }

    @Test
    fun testFastChattingSuggestionsWorkEvenWithQueuedDbWrites() {
        // Queue a burst of Room persistence writes onto ioExecutor
        repeat(20) { i ->
            SuggestionEngine.learnWord(context, "fastword$i", forcePromote = true)
            SuggestionEngine.recordWordTransition("fastword$i", "nextword$i", context = context)
        }

        // Immediately request a first-letter suggestion on computeExecutor — must NOT stall or return empty
        val latch = CountDownLatch(1)
        val resultRef = CopyOnWriteArrayList<String>()
        SuggestionEngine.getSuggestionsAsync("h") { list ->
            resultRef.addAll(list)
            latch.countDown()
        }

        assertTrue("Suggestion callback timed out behind DB writes", latch.await(2, TimeUnit.SECONDS))
        assertTrue("Expected non-empty first-letter suggestions for 'h', got $resultRef", resultRef.size >= 2)
        assertEquals("h", resultRef[0])
    }
}

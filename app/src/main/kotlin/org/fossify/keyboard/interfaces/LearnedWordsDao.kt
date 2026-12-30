package org.fossify.keyboard.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.keyboard.models.LearnedTransition
import org.fossify.keyboard.models.LearnedWord
import org.fossify.keyboard.models.RejectedSuggestion

@Dao
interface LearnedWordsDao {
    // --- Learned / Personal / Blacklisted Words ---

    @Query("SELECT * FROM learned_words WHERE is_blacklisted = 0 ORDER BY frequency DESC, last_used DESC LIMIT 2000")
    fun getAll(): List<LearnedWord>

    @Query("SELECT * FROM learned_words ORDER BY frequency DESC, last_used DESC LIMIT 2500")
    fun getAllIncludingBlacklisted(): List<LearnedWord>

    @Query("SELECT * FROM learned_words WHERE language = :language AND is_blacklisted = 0 ORDER BY frequency DESC, last_used DESC LIMIT 2000")
    fun getAllByLanguage(language: String): List<LearnedWord>

    @Query("SELECT * FROM learned_words WHERE word = :word LIMIT 1")
    fun getWord(word: String): LearnedWord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(learnedWord: LearnedWord)

    @Query("UPDATE learned_words SET frequency = frequency + 1, last_used = :timestamp WHERE word = :word")
    fun incrementFrequency(word: String, timestamp: Long): Int

    @Query("UPDATE learned_words SET frequency = CASE WHEN frequency > 0 THEN frequency - 1 ELSE 0 END, last_used = :timestamp WHERE word = :word AND source = 'history'")
    fun decrementHistoryFrequency(word: String, timestamp: Long): Int

    @Query("DELETE FROM learned_words WHERE word = :word AND frequency <= 0 AND source = 'history' AND is_blacklisted = 0")
    fun deleteIfZeroHistory(word: String)

    @Query("DELETE FROM learned_words WHERE word = :word")
    fun deleteWord(word: String)

    @Query("DELETE FROM learned_words")
    fun clearAll()

    // --- Persisted User Transitions (Bigrams & Trigrams) ---

    @Query("SELECT * FROM learned_transitions ORDER BY count DESC, last_used DESC LIMIT 5000")
    fun getAllTransitions(): List<LearnedTransition>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdateTransition(transition: LearnedTransition)

    @Query("DELETE FROM learned_transitions WHERE prev_word = :word OR prev_prev_word = :word OR next_word = :word")
    fun deleteTransitionsContaining(word: String)

    @Query(
        "DELETE FROM learned_transitions WHERE prev_word = :prevWord AND prev_prev_word = :prevPrevWord " +
            "AND next_word = :nextWord AND language = :language"
    )
    fun deleteTransitionExact(prevWord: String, prevPrevWord: String, nextWord: String, language: String)

    @Query(
        "DELETE FROM learned_transitions WHERE rowid NOT IN (" +
            "SELECT rowid FROM learned_transitions ORDER BY count DESC, last_used DESC LIMIT :keepLimit)"
    )
    fun pruneTransitions(keepLimit: Int)

    @Query("DELETE FROM learned_transitions")
    fun clearTransitions()

    // --- Persisted Rejection Memory ---

    @Query("SELECT * FROM rejected_suggestions ORDER BY last_used DESC LIMIT 1000")
    fun getAllRejections(): List<RejectedSuggestion>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdateRejection(rejection: RejectedSuggestion)

    @Query("DELETE FROM rejected_suggestions WHERE typed = :word OR rejected = :word")
    fun deleteRejectionsContaining(word: String)

    @Query("DELETE FROM rejected_suggestions")
    fun clearRejections()
}

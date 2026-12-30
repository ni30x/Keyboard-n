package org.fossify.keyboard.models

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Persisted user bigram/trigram transition.
 * For bigrams, [prevPrevWord] is "".
 */
@Entity(
    tableName = "learned_transitions",
    primaryKeys = ["prev_word", "prev_prev_word", "next_word", "language"]
)
data class LearnedTransition(
    @ColumnInfo(name = "prev_word")
    val prevWord: String,

    @ColumnInfo(name = "prev_prev_word")
    val prevPrevWord: String = "",

    @ColumnInfo(name = "next_word")
    val nextWord: String,

    @ColumnInfo(name = "language", defaultValue = "en")
    val language: String = "en",

    @ColumnInfo(name = "count")
    val count: Int = 1,

    @ColumnInfo(name = "last_used")
    val lastUsed: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "source", defaultValue = "history")
    val source: String = "history"
)

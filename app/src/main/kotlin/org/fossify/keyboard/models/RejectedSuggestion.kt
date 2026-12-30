package org.fossify.keyboard.models

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Persisted rejection entry recorded when the user reverts or rejects an autocorrect candidate.
 */
@Entity(
    tableName = "rejected_suggestions",
    primaryKeys = ["typed", "rejected", "language"]
)
data class RejectedSuggestion(
    @ColumnInfo(name = "typed")
    val typed: String,

    @ColumnInfo(name = "rejected")
    val rejected: String,

    @ColumnInfo(name = "language", defaultValue = "en")
    val language: String = "en",

    @ColumnInfo(name = "count")
    val count: Int = 1,

    @ColumnInfo(name = "last_used")
    val lastUsed: Long = System.currentTimeMillis()
)

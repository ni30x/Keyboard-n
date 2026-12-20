package org.fossify.keyboard.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "attribution_corrections",
    foreignKeys = [
        ForeignKey(
            entity = InputHistorySession::class,
            parentColumns = ["id"],
            childColumns = ["record_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["record_id"])]
)
data class AttributionCorrection(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "record_id")
    val record_id: Long,

    @ColumnInfo(name = "old_user_id")
    val old_user_id: Int?,

    @ColumnInfo(name = "old_package_name")
    val old_package_name: String,

    @ColumnInfo(name = "new_user_id")
    val new_user_id: Int?,

    @ColumnInfo(name = "new_package_name")
    val new_package_name: String,

    @ColumnInfo(name = "evidence")
    val evidence: String, // 'user_selected' | 'recent_pkg_match'

    @ColumnInfo(name = "created_at")
    val created_at: Long
)

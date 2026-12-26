package org.fossify.keyboard.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "input_history",
    indices = [
        Index(
            value = ["lifecycle_id", "end_timestamp", "id"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC],
            name = "index_input_history_lifecycle_id_end_timestamp_id"
        ),
        Index(
            value = ["start_timestamp"],
            name = "index_input_history_start_timestamp"
        ),
        Index(
            value = ["end_timestamp"],
            name = "index_input_history_end_timestamp"
        )
    ]
)
data class InputHistorySession(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "app_package")
    val app_package: String,

    @ColumnInfo(name = "app_label")
    val app_label: String,

    @ColumnInfo(name = "start_timestamp")
    val start_timestamp: Long,

    @ColumnInfo(name = "end_timestamp")
    val end_timestamp: Long,

    @ColumnInfo(name = "status")
    val status: String,

    @ColumnInfo(name = "final_text")
    val final_text: String,

    @ColumnInfo(name = "initial_text", defaultValue = "")
    val initial_text: String = "",

    @ColumnInfo(name = "user_id")
    val user_id: Int? = null,

    @ColumnInfo(name = "attribution_confidence", defaultValue = "1.0")
    val attribution_confidence: Float = 1.0f,

    @ColumnInfo(name = "attribution_evidence")
    val attribution_evidence: String? = null,

    @ColumnInfo(name = "field_fingerprint", defaultValue = "legacy")
    val field_fingerprint: String = "legacy",

    @ColumnInfo(name = "record_kind", defaultValue = "LEGACY")
    val record_kind: String = "LEGACY",

    @ColumnInfo(name = "checkpoint_updated_at")
    val checkpoint_updated_at: Long? = null,

    @ColumnInfo(name = "lifecycle_id", defaultValue = "legacy")
    val lifecycle_id: String = "legacy",

    @ColumnInfo(name = "retry_of")
    val retry_of: Long? = null,

    @ColumnInfo(name = "duplicate_group_id")
    val duplicate_group_id: String? = null,

    @ColumnInfo(name = "effective_user_id")
    val effective_user_id: Int? = null,

    @ColumnInfo(name = "effective_package_name")
    val effective_package_name: String? = null,

    @ColumnInfo(name = "corrected_at")
    val corrected_at: Long? = null,

    @ColumnInfo(name = "is_password_entry", defaultValue = "0")
    val is_password_entry: Boolean = false,

    @ColumnInfo(name = "vault_entry_id")
    val vault_entry_id: String? = null,

    @ColumnInfo(name = "field_type", defaultValue = "UNKNOWN")
    val field_type: String = "UNKNOWN",

    @ColumnInfo(name = "field_label")
    val field_label: String? = null,

    @ColumnInfo(name = "field_hint")
    val field_hint: String? = null,

    @ColumnInfo(name = "field_resource_id")
    val field_resource_id: String? = null,

    @ColumnInfo(name = "field_confidence", defaultValue = "0.0")
    val field_confidence: Float = 0f,

    @ColumnInfo(name = "field_identity_status", defaultValue = "UNAVAILABLE")
    val field_identity_status: String = "UNAVAILABLE",

    @ColumnInfo(name = "field_detection_source", defaultValue = "UNKNOWN")
    val field_detection_source: String = "UNKNOWN",

    @ColumnInfo(name = "recipient_type", defaultValue = "UNKNOWN")
    val recipient_type: String = "UNKNOWN",

    @ColumnInfo(name = "recipient_display_name")
    val recipient_display_name: String? = null,

    @ColumnInfo(name = "recipient_username")
    val recipient_username: String? = null,

    @ColumnInfo(name = "recipient_email")
    val recipient_email: String? = null,

    @ColumnInfo(name = "recipient_confidence", defaultValue = "UNKNOWN")
    val recipient_confidence: String = "UNKNOWN",

    @ColumnInfo(name = "recipient_source", defaultValue = "NONE")
    val recipient_source: String = "NONE",

    @ColumnInfo(name = "context_last_verified_at")
    val context_last_verified_at: Long? = null
) {
    /**
     * Normalizes fields that may be null at runtime when deserialized via Gson from pre-v9 backups.
     */
    @Suppress("SENSELESS_COMPARISON")
    fun sanitizedForImport(): InputHistorySession {
        return copy(
            app_package = app_package ?: "unknown",
            app_label = app_label ?: "Unknown",
            status = status ?: "LEFT_FIELD",
            final_text = final_text ?: "",
            initial_text = initial_text ?: "",
            field_fingerprint = field_fingerprint ?: "legacy",
            record_kind = record_kind ?: "LEGACY",
            lifecycle_id = lifecycle_id ?: "legacy",
            field_type = field_type ?: "UNKNOWN",
            field_identity_status = field_identity_status ?: "UNAVAILABLE",
            field_detection_source = field_detection_source ?: "UNKNOWN",
            recipient_type = recipient_type ?: "UNKNOWN",
            recipient_confidence = recipient_confidence ?: "UNKNOWN",
            recipient_source = recipient_source ?: "NONE"
        )
    }
}

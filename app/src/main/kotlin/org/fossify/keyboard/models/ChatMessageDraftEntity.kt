package org.fossify.keyboard.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "chat_message_drafts",
    indices = [
        Index(value = ["session_id"], name = "index_chat_message_drafts_session_id"),
        Index(value = ["created_at_millis"], name = "index_chat_message_drafts_created_at"),
        Index(value = ["target_package_name"], name = "index_chat_message_drafts_package")
    ]
)
data class ChatMessageDraftEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "sequence_number")
    val sequenceNumber: Int,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long,
    @ColumnInfo(name = "target_package_name")
    val targetPackageName: String,
    @ColumnInfo(name = "field_type")
    val fieldType: String,
    @ColumnInfo(name = "is_password_entry", defaultValue = "0")
    val isPasswordEntry: Boolean = false,
    @ColumnInfo(name = "message_status")
    val messageStatus: String,
    @ColumnInfo(name = "recipient_token")
    val recipientToken: String? = null,
    @ColumnInfo(name = "recipient_source")
    val recipientSource: String,
    @ColumnInfo(name = "recipient_confidence")
    val recipientConfidence: String,
    @ColumnInfo(name = "masked_preview", defaultValue = "'••••••••'")
    val maskedPreview: String = "••••••••",
    @ColumnInfo(name = "encrypted_content_ref")
    val encryptedContentRef: String,
    @ColumnInfo(name = "deleted_at_millis")
    val deletedAtMillis: Long? = null
)

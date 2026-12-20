package org.fossify.keyboard.helpers

import android.content.Context
import org.fossify.keyboard.R
import org.fossify.keyboard.models.InputHistorySession

/**
 * Formats field identity and recipient metadata stored on [InputHistorySession]
 * into compact, privacy-safe UI display strings.
 */
object InputContextDisplayHelper {

    fun formatFieldTypeLabel(context: Context, fieldTypeName: String?): String? {
        val resId = when (fieldTypeName?.trim()?.uppercase()) {
            "MESSAGE_COMPOSER" -> R.string.field_type_message_composer
            "DM_COMPOSER" -> R.string.field_type_dm_composer
            "EMAIL_BODY" -> R.string.field_type_email_body
            "EMAIL_SUBJECT" -> R.string.field_type_email_subject
            "EMAIL_RECIPIENT_TO" -> R.string.field_type_email_recipient_to
            "EMAIL_RECIPIENT_CC" -> R.string.field_type_email_recipient_cc
            "EMAIL_RECIPIENT_BCC" -> R.string.field_type_email_recipient_bcc
            "WEBSITE_SEARCH" -> R.string.field_type_website_search
            "SEARCH" -> R.string.field_type_search
            "URL" -> R.string.field_type_url
            "EMAIL" -> R.string.field_type_email
            "COMMENT_INPUT" -> R.string.field_type_comment_input
            "MULTILINE_TEXT" -> R.string.field_type_multiline_text
            "SINGLE_LINE_TEXT" -> R.string.field_type_single_line_text
            "NUMBER" -> R.string.field_type_number
            else -> return null
        }
        return context.getString(resId)
    }

    fun formatRecipientSummary(session: InputHistorySession): String? {
        if (session.is_password_entry) return null
        val type = session.recipient_type.trim().uppercase()
        if (type.isEmpty() || type == "UNKNOWN") return null

        val name = session.recipient_display_name?.trim()?.takeIf { it.isNotEmpty() }
        val username = session.recipient_username?.trim()?.takeIf { it.isNotEmpty() }
        val email = session.recipient_email?.trim()?.takeIf { it.isNotEmpty() }

        val target = when (type) {
            "USERNAME" -> when {
                name != null && username != null && !name.equals(username, ignoreCase = true) -> "$name ($username)"
                username != null -> username
                else -> name
            }
            "EMAIL_ADDRESS" -> when {
                name != null && email != null -> "$name <$email>"
                email != null -> email
                else -> name
            }
            "GROUP_TITLE" -> name ?: username ?: email
            "MULTIPLE_RECIPIENTS" -> listOfNotNull(name, email).firstOrNull()?.let { "$it (+more)" }
            else -> name ?: username ?: email
        } ?: return null

        return "To: $target"
    }

    fun formatSessionContext(context: Context, session: InputHistorySession): String? {
        if (session.is_password_entry) return null

        val roleLabel = formatFieldTypeLabel(context, session.field_type)
        val recipientLabel = formatRecipientSummary(session)

        return when {
            roleLabel != null && recipientLabel != null -> "$roleLabel · $recipientLabel"
            recipientLabel != null -> recipientLabel
            roleLabel != null -> roleLabel
            !session.field_label.isNullOrBlank() -> session.field_label.trim()
            else -> null
        }
    }
}

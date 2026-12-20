package org.fossify.keyboard.helpers

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fossify.keyboard.databases.InputHistoryDatabase

object PasswordCaptureService {

    private val NON_PASSWORD_SENSITIVE_HINTS = setOf(
        "credit_card_number", "creditcardnumber", "credit_card_security_code",
        "creditcardsecuritycode", "credit_card_expiration_date", "credit_card_expiration_month",
        "credit_card_expiration_year", "cvv", "cvc", "security_code", "securitycode",
        "otp", "2fa", "one_time_code", "one-time-code", "verification_code", "pin",
        "smsotpcode", "sms_otp_code", "payment", "iban", "routing_number", "account_number"
    )

    private val NON_PASSWORD_SENSITIVE_REGEX = Regex(
        """\b(otp|2fa|cvv|cvc|pin|pin\s*code|one\s*[-_]?\s*time\s*[-_]?\s*code|card\s*number|credit\s*card|debit\s*card|verification\s*code|security\s*code|passcode)\b""",
        RegexOption.IGNORE_CASE
    )

    fun canCapturePasswords(context: Context): Boolean {
        return try {
            val config = Config.newInstance(context)
            config.passwordCaptureBetaSettingEnabled &&
                config.passwordCaptureConsentAccepted &&
                HistorySecurityManager.isPasswordSet(context)
        } catch (_: Exception) {
            false
        }
    }

    fun isNonPasswordSensitiveField(attribute: EditorInfo?): Boolean {
        if (attribute == null) return false

        if ((attribute.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) {
            return true
        }

        val inputType = attribute.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            // Numeric PIN/passcode fields stay blocked as non-password sensitive fields
            return true
        }

        val extrasHints = attribute.extras?.getStringArray("android.view.autofill.extra.HINTS")
        if (extrasHints != null) {
            for (hint in extrasHints) {
                if (hint.lowercase().trim() in NON_PASSWORD_SENSITIVE_HINTS) {
                    return true
                }
            }
        }

        val fieldName = attribute.fieldName ?: ""
        val hintText = attribute.hintText?.toString() ?: ""
        val combined = "$fieldName $hintText".replace('_', ' ').replace('-', ' ')
        return NON_PASSWORD_SENSITIVE_REGEX.containsMatchIn(combined)
    }

    fun isPasswordFieldOnly(attribute: EditorInfo?): Boolean {
        if (attribute == null) return false
        if (isNonPasswordSensitiveField(attribute)) return false

        val inputType = attribute.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
    }

    fun storeCapturedPassword(context: Context, vaultEntryId: String, secret: String) {
        if (!canCapturePasswords(context)) return
        EncryptedPasswordVault.storeSecret(context, vaultEntryId, secret)
    }

    fun readCapturedPassword(
        context: Context,
        vaultEntryId: String,
        isAuthenticated: Boolean
    ): String? {
        if (!isAuthenticated || vaultEntryId.isEmpty()) return null
        return EncryptedPasswordVault.readSecret(context, vaultEntryId)
    }

    fun clearAllCapturedPasswords(context: Context) {
        EncryptedPasswordVault.clearAllSecrets(context)
        try {
            InputHistoryDatabase.getInstance(context.applicationContext)
                .inputHistoryDao()
                .deleteAllPasswordEntries()
        } catch (_: Exception) {
        }
    }
}

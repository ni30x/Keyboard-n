package org.fossify.keyboard.helpers

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest

interface SecureCredentialStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

object HistorySecurityManager {

    private const val PREFS_FILE = "input_history_secure_prefs"
    private const val KEY_PIN_HASH = "history_pin_hash"
    private const val KEY_VAULT_PASSWORD_HASH = "history_vault_password_hash"
    private const val KEY_SALT = "FossifyInputHistorySecuritySalt2026"
    const val MASKED_PASSWORD_PLACEHOLDER = "••••••••"

    @Volatile
    var isUnlocked: Boolean = false

    @Volatile
    var testStoreOverride: SecureCredentialStore? = null

    private fun getSecurePrefs(context: Context): SharedPreferences {
        val appContext = context.applicationContext ?: context
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun getString(context: Context, key: String): String? {
        testStoreOverride?.let { return it.getString(key) }
        return getSecurePrefs(context).getString(key, null)
    }

    private fun putString(context: Context, key: String, value: String) {
        testStoreOverride?.let {
            it.putString(key, value)
            return
        }
        getSecurePrefs(context).edit().putString(key, value).apply()
    }

    private fun removeKey(context: Context, key: String) {
        testStoreOverride?.let {
            it.remove(key)
            return
        }
        getSecurePrefs(context).edit().remove(key).apply()
    }

    fun isPinSet(context: Context): Boolean {
        return try {
            !getString(context, KEY_VAULT_PASSWORD_HASH).isNullOrEmpty() ||
                !getString(context, KEY_PIN_HASH).isNullOrEmpty()
        } catch (e: Exception) {
            false
        }
    }

    fun isPasswordSet(context: Context): Boolean = isPinSet(context)

    fun setPin(context: Context, pin: String) {
        setVaultPassword(context, pin)
    }

    fun setVaultPassword(context: Context, password: String) {
        val hash = hashCredential(password)
        putString(context, KEY_VAULT_PASSWORD_HASH, hash)
        putString(context, KEY_PIN_HASH, hash)
    }

    fun verifyPin(context: Context, inputPin: String): Boolean = verifyVaultPassword(context, inputPin)

    fun verifyVaultPassword(context: Context, inputPassword: String): Boolean {
        if (inputPassword.isEmpty()) return false
        return try {
            val savedVaultHash = getString(context, KEY_VAULT_PASSWORD_HASH)
            val savedPinHash = getString(context, KEY_PIN_HASH)
            val savedHash = savedVaultHash ?: savedPinHash ?: return false
            val inputHash = hashCredential(inputPassword)
            MessageDigest.isEqual(savedHash.toByteArray(Charsets.UTF_8), inputHash.toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            false
        }
    }

    fun clearCredentialsForTest(context: Context? = null) {
        isUnlocked = false
        if (context != null) {
            try {
                removeKey(context, KEY_VAULT_PASSWORD_HASH)
                removeKey(context, KEY_PIN_HASH)
            } catch (_: Exception) {
            }
        }
        testStoreOverride = null
    }

    private fun hashCredential(secret: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val combined = KEY_SALT + secret
        val bytes = digest.digest(combined.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

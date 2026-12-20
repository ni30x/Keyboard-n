package org.fossify.keyboard.helpers

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

interface SecureCredentialStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

object HistorySecurityManager {

    private const val PREFS_FILE = "input_history_secure_prefs"
    private const val KEY_PIN_HASH = "history_pin_hash"
    private const val KEY_VAULT_PASSWORD_HASH = "history_vault_password_hash"
    private const val LEGACY_KEY_SALT = "FossifyInputHistorySecuritySalt2026"
    private const val PBKDF2_PREFIX = "pbkdf2"
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100000
    private const val MIN_PBKDF2_ITERATIONS = 100000
    private const val MAX_PBKDF2_ITERATIONS = 1000000
    private const val SALT_LENGTH_BYTES = 16
    private const val KEY_LENGTH_BITS = 256
    const val MASKED_PASSWORD_PLACEHOLDER = "••••••••"

    private val secureRandom = SecureRandom()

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

            if (savedHash.startsWith("$PBKDF2_PREFIX$")) {
                verifyPbkdf2Hash(inputPassword, savedHash)
            } else {
                val legacyHash = legacySha256Hash(inputPassword)
                val matches = MessageDigest.isEqual(
                    savedHash.toByteArray(Charsets.UTF_8),
                    legacyHash.toByteArray(Charsets.UTF_8)
                )
                if (matches) {
                    // Transparently upgrade legacy static-salt SHA-256 hash to salted PBKDF2
                    try {
                        setVaultPassword(context, inputPassword)
                    } catch (_: Exception) {
                        // Do not fail a valid unlock if secure rehash write transiently fails
                    }
                }
                matches
            }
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
        val salt = ByteArray(SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val derived = derivePbkdf2(secret, salt, PBKDF2_ITERATIONS)
        return try {
            "$PBKDF2_PREFIX$$PBKDF2_ITERATIONS$${salt.toHex()}$${derived.toHex()}"
        } finally {
            derived.fill(0)
        }
    }

    private fun verifyPbkdf2Hash(secret: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != PBKDF2_PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        if (iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) return false
        val salt = parts[2].hexToBytesOrNull() ?: return false
        if (salt.size < SALT_LENGTH_BYTES) return false
        val expected = parts[3].hexToBytesOrNull() ?: return false
        if (expected.isEmpty()) return false

        val actual = derivePbkdf2(secret, salt, iterations)
        return try {
            MessageDigest.isEqual(expected, actual)
        } finally {
            actual.fill(0)
        }
    }

    private fun derivePbkdf2(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val passwordChars = secret.toCharArray()
        val keySpec = PBEKeySpec(passwordChars, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
            passwordChars.fill('\u0000')
        }
    }

    private fun legacySha256Hash(secret: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val combined = LEGACY_KEY_SALT + secret
        val bytes = digest.digest(combined.toByteArray(Charsets.UTF_8))
        return bytes.toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytesOrNull(): ByteArray? {
        if (length % 2 != 0 || isEmpty()) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            if (hi == -1 || lo == -1) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

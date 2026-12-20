package org.fossify.keyboard.helpers

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.concurrent.ConcurrentHashMap

object EncryptedPasswordVault {
    private const val PREFS_FILE = "password_capture_vault_prefs"
    private val inMemoryFallback = ConcurrentHashMap<String, String>()

    @Volatile
    var useInMemoryFallbackForTests: Boolean = false

    private fun getVaultPrefs(context: Context): SharedPreferences? {
        if (useInMemoryFallbackForTests) return null
        return try {
            val appContext = context.applicationContext ?: context
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                PREFS_FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            null
        }
    }

    fun storeSecret(context: Context, vaultId: String, secret: String) {
        if (vaultId.isEmpty() || secret.isEmpty()) return
        val prefs = getVaultPrefs(context)
        if (prefs != null) {
            prefs.edit().putString(vaultId, secret).apply()
        } else {
            inMemoryFallback[vaultId] = secret
        }
    }

    fun readSecret(context: Context, vaultId: String): String? {
        if (vaultId.isEmpty()) return null
        val prefs = getVaultPrefs(context)
        return if (prefs != null) {
            prefs.getString(vaultId, null) ?: inMemoryFallback[vaultId]
        } else {
            inMemoryFallback[vaultId]
        }
    }

    fun deleteSecret(context: Context, vaultId: String) {
        if (vaultId.isEmpty()) return
        inMemoryFallback.remove(vaultId)
        try {
            getVaultPrefs(context)?.edit()?.remove(vaultId)?.apply()
        } catch (_: Exception) {
        }
    }

    fun clearAllSecrets(context: Context) {
        inMemoryFallback.clear()
        try {
            getVaultPrefs(context)?.edit()?.clear()?.apply()
        } catch (_: Exception) {
        }
    }
}

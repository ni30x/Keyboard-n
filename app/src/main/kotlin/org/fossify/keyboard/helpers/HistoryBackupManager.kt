package org.fossify.keyboard.helpers

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.models.DecryptedBackupPayload
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.EncryptedBackupContainer
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object HistoryBackupManager {

    const val BACKUP_FORMAT = "fossify_input_history_encrypted"
    const val CURRENT_SCHEMA_VERSION = 1
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val PBKDF2_ITERATIONS = 100000
    const val MIN_PBKDF2_ITERATIONS = 100000
    const val MAX_PBKDF2_ITERATIONS = 1000000
    const val KEY_LENGTH_BITS = 256
    const val SALT_LENGTH_BYTES = 16
    const val GCM_IV_LENGTH_BYTES = 12
    const val GCM_TAG_LENGTH_BITS = 128

    private val gson = Gson()

    private fun deriveAesKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val passwordChars = password.toCharArray()
        val keySpec = PBEKeySpec(passwordChars, salt, iterations, KEY_LENGTH_BITS)
        var keyBytes: ByteArray? = null
        return try {
            val keyFactory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            keyBytes = keyFactory.generateSecret(keySpec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            keySpec.clearPassword()
            passwordChars.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    fun exportEncryptedHistory(
        context: Context,
        outputStream: OutputStream,
        password: String
    ): Int {
        require(password.isNotEmpty()) { "Backup password must not be empty" }

        val db = InputHistoryDatabase.getInstance(context)
        val dao = db.inputHistoryDao()
        val deletionDao = db.deletionEventDao()

        val allSessions = dao.getAllSessionsList().filter { !it.is_password_entry }
        if (allSessions.isEmpty()) {
            return 0
        }

        val sessionsWithDeletions = allSessions.map { session ->
            val deletions = deletionDao.getDeletionsForSession(session.id)
            SessionWithDeletions(session, deletions)
        }

        val payload = DecryptedBackupPayload(
            schema_version = CURRENT_SCHEMA_VERSION,
            exported_at = System.currentTimeMillis(),
            sessions = sessionsWithDeletions
        )
        val payloadJson = gson.toJson(payload)
        val plaintextBytes = payloadJson.toByteArray(Charsets.UTF_8)

        // 1. Generate random salt and IV
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { random.nextBytes(it) }

        // 2. Derive 256-bit AES key using PBKDF2 with >= 100,000 iterations
        val secretKey = deriveAesKey(password, salt, PBKDF2_ITERATIONS)

        // 3. Encrypt using AES-256-GCM
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, gcmSpec)
        val ciphertext = cipher.doFinal(plaintextBytes)

        // 4. Package container
        val container = EncryptedBackupContainer(
            format = BACKUP_FORMAT,
            version = CURRENT_SCHEMA_VERSION,
            kdf = KDF_ALGORITHM,
            iterations = PBKDF2_ITERATIONS,
            salt = Base64.encodeToString(salt, Base64.NO_WRAP),
            iv = Base64.encodeToString(iv, Base64.NO_WRAP),
            ciphertext = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        )

        val containerJson = gson.toJson(container)
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(containerJson)
        }

        return sessionsWithDeletions.size
    }

    @Suppress("SENSELESS_COMPARISON")
    fun importEncryptedHistory(
        context: Context,
        inputStream: InputStream,
        password: String
    ): ImportResult {
        if (password.isEmpty()) {
            return ImportResult.Error("Backup password must not be empty.")
        }

        val containerJson = try {
            inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            return ImportResult.Error("Unable to read backup file.")
        }

        val container = try {
            gson.fromJson(containerJson, EncryptedBackupContainer::class.java)
        } catch (e: Exception) {
            return ImportResult.Error("Invalid file structure. Not a valid backup.")
        } ?: return ImportResult.Error("Invalid file structure. Not a valid backup.")

        val format = container.format ?: return ImportResult.Error("Invalid backup file: missing format.")
        if (format != BACKUP_FORMAT) {
            return ImportResult.Error("Unsupported backup format: $format")
        }

        if (container.version < 1 || container.version > CURRENT_SCHEMA_VERSION) {
            return ImportResult.Error("Unsupported backup version: ${container.version}. Please update the application.")
        }

        val kdf = container.kdf.orEmpty().ifEmpty { KDF_ALGORITHM }
        if (kdf != KDF_ALGORITHM) {
            return ImportResult.Error("Unsupported key derivation algorithm.")
        }

        if (container.iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            return ImportResult.Error("Invalid backup key derivation parameters.")
        }

        val saltEncoded = container.salt ?: return ImportResult.Error("Corrupted backup file: missing salt.")
        val ivEncoded = container.iv ?: return ImportResult.Error("Corrupted backup file: missing IV.")
        val ciphertextEncoded = container.ciphertext ?: return ImportResult.Error("Corrupted backup file: missing ciphertext.")

        val salt = try {
            Base64.decode(saltEncoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            return ImportResult.Error("Corrupted backup file: invalid salt")
        }
        if (salt.size != SALT_LENGTH_BYTES) {
            return ImportResult.Error("Corrupted backup file: invalid salt length")
        }

        val iv = try {
            Base64.decode(ivEncoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            return ImportResult.Error("Corrupted backup file: invalid IV")
        }
        if (iv.size != GCM_IV_LENGTH_BYTES) {
            return ImportResult.Error("Corrupted backup file: invalid IV length")
        }

        val ciphertext = try {
            Base64.decode(ciphertextEncoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            return ImportResult.Error("Corrupted backup file: invalid ciphertext")
        }
        if (ciphertext.isEmpty()) {
            return ImportResult.Error("Corrupted backup file: empty ciphertext")
        }

        // 1. Derive key with validated KDF, salt, and bounded iterations
        val secretKey = try {
            deriveAesKey(password, salt, container.iterations)
        } catch (e: Exception) {
            return ImportResult.Error("Key derivation failed.")
        }

        // 2. Decrypt with AES-GCM
        val decryptedBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, gcmSpec)
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            return ImportResult.Error("Incorrect password or corrupted backup file.")
        } catch (e: Exception) {
            return ImportResult.Error("Decryption failed: ${e.localizedMessage ?: "Unknown error"}")
        }

        val payloadJson = String(decryptedBytes, Charsets.UTF_8)
        val payload = try {
            gson.fromJson(payloadJson, DecryptedBackupPayload::class.java)
        } catch (e: Exception) {
            return ImportResult.Error("Invalid payload schema.")
        } ?: return ImportResult.Error("Invalid payload schema.")

        if (payload.schema_version < 1 || payload.schema_version > CURRENT_SCHEMA_VERSION) {
            return ImportResult.Error("Payload schema version ${payload.schema_version} is not supported.")
        }

        val importedItems = payload.sessions ?: return ImportResult.Error("Invalid payload schema: missing sessions.")

        // 3. Merge records safely without overwriting unrelated local sessions or hijacking deletion rows
        val db = InputHistoryDatabase.getInstance(context)
        val dao = db.inputHistoryDao()
        val deletionDao = db.deletionEventDao()

        var mergedCount = 0
        db.runInTransaction {
            val existingSessions = dao.getAllSessionsList()
            val existingById = HashMap<Long, InputHistorySession>(existingSessions.size)
            val existingLifecycleIds = HashSet<String>(existingSessions.size)
            val existingLegacySignatures = HashSet<String>()

            for (existing in existingSessions) {
                existingById[existing.id] = existing
                if (existing.lifecycle_id.isNotEmpty() && existing.lifecycle_id != "legacy") {
                    existingLifecycleIds.add(existing.lifecycle_id)
                } else {
                    existingLegacySignatures.add(legacySignature(existing))
                }
            }

            val existingDeletionIds = HashSet<Long>()
            for (existing in existingSessions) {
                for (del in deletionDao.getDeletionsForSession(existing.id)) {
                    existingDeletionIds.add(del.id)
                }
            }

            val importedIdMap = HashMap<Long, Long>()

            for (item in importedItems) {
                if (item == null || item.session == null) continue
                val sanitized = item.session.sanitizedForImport()
                if (sanitized.is_password_entry) {
                    continue
                }

                val isNonLegacyLifecycle = sanitized.lifecycle_id.isNotEmpty() && sanitized.lifecycle_id != "legacy"
                if (isNonLegacyLifecycle && existingLifecycleIds.contains(sanitized.lifecycle_id)) {
                    // Duplicate session lifecycle already stored locally — skip without overwriting
                    continue
                }
                if (!isNonLegacyLifecycle && existingLegacySignatures.contains(legacySignature(sanitized))) {
                    // Exact duplicate legacy session already present locally — skip
                    continue
                }

                val originalId = sanitized.id
                val canPreserveId = originalId > 0L && !existingById.containsKey(originalId)
                val targetId = if (canPreserveId) originalId else 0L
                val remappedRetryOf = sanitized.retry_of?.let { oldRetryId ->
                    importedIdMap[oldRetryId] ?: oldRetryId.takeIf { existingById.containsKey(it) }
                }

                val sessionToInsert = sanitized.copy(
                    id = targetId,
                    retry_of = remappedRetryOf
                )
                val insertedId = dao.insertSession(sessionToInsert)
                if (originalId > 0L) {
                    importedIdMap[originalId] = insertedId
                }
                existingById[insertedId] = sessionToInsert.copy(id = insertedId)
                if (isNonLegacyLifecycle) {
                    existingLifecycleIds.add(sanitized.lifecycle_id)
                } else {
                    existingLegacySignatures.add(legacySignature(sessionToInsert))
                }

                val rawDeletions = item.deletions.orEmpty()
                if (rawDeletions.isNotEmpty()) {
                    val remappedDeletions = ArrayList<DeletionEvent>(rawDeletions.size)
                    for (d in rawDeletions) {
                        if (d == null) continue
                        val safeText = d.char_or_word ?: continue
                        val delId = if (d.id > 0L && !existingDeletionIds.contains(d.id)) d.id else 0L
                        val sanitizedDeletion = DeletionEvent(
                            id = delId,
                            session_id = insertedId,
                            char_or_word = safeText,
                            position = d.position.coerceAtLeast(0),
                            deleted_at = d.deleted_at
                        )
                        remappedDeletions.add(sanitizedDeletion)
                        if (delId > 0L) {
                            existingDeletionIds.add(delId)
                        }
                    }
                    if (remappedDeletions.isNotEmpty()) {
                        deletionDao.insertAll(remappedDeletions)
                    }
                }
                mergedCount++
            }
        }

        return ImportResult.Success(mergedCount)
    }

    private fun legacySignature(session: InputHistorySession): String {
        return "${session.app_package}|${session.start_timestamp}|${session.end_timestamp}|${session.status}|${session.final_text}"
    }

    sealed class ImportResult {
        data class Success(val importedCount: Int) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }
}

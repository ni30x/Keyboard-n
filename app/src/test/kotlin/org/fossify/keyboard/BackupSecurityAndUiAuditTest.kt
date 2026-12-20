package org.fossify.keyboard

import android.content.Context
import android.util.Base64
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import org.fossify.keyboard.adapters.TimeBlockedHistoryAdapter
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.DeletionDisplayFormatter
import org.fossify.keyboard.helpers.EncryptedPasswordVault
import org.fossify.keyboard.helpers.HistoryBackupManager
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.SecureCredentialStore
import org.fossify.keyboard.models.DeletionEvent
import org.fossify.keyboard.models.InputHistorySession
import org.fossify.keyboard.models.SessionWithDeletions
import org.fossify.keyboard.models.TimeBlockedItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class BackupSecurityAndUiAuditTest {

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null
    private val inMemoryStore = mutableMapOf<String, String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        prevDb = dbField.get(null)
        dbField.set(null, db)

        inMemoryStore.clear()
        HistorySecurityManager.isUnlocked = false
        HistorySecurityManager.testStoreOverride = object : SecureCredentialStore {
            override fun getString(key: String): String? = inMemoryStore[key]
            override fun putString(key: String, value: String) {
                inMemoryStore[key] = value
            }
            override fun remove(key: String) {
                inMemoryStore.remove(key)
            }
        }
        EncryptedPasswordVault.useInMemoryFallbackForTests = false
        EncryptedPasswordVault.clearAllSecrets(context)
        InputHistoryRecordingEngine.resetForTests()
    }

    @After
    fun tearDown() {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        dbField.set(null, prevDb)
        db.close()

        HistorySecurityManager.clearCredentialsForTest(context)
        EncryptedPasswordVault.clearAllSecrets(context)
        EncryptedPasswordVault.useInMemoryFallbackForTests = false
        InputHistoryRecordingEngine.resetForTests()
    }

    private fun encryptRawPayload(
        payloadJson: String,
        password: String,
        kdf: String = HistoryBackupManager.KDF_ALGORITHM,
        iterations: Int = HistoryBackupManager.PBKDF2_ITERATIONS,
        salt: ByteArray = ByteArray(16) { 0x3A },
        iv: ByteArray = ByteArray(12) { 0x4B }
    ): ByteArray {
        val keySpec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(payloadJson.toByteArray(Charsets.UTF_8))

        val container = mapOf(
            "format" to HistoryBackupManager.BACKUP_FORMAT,
            "version" to 1,
            "kdf" to kdf,
            "iterations" to iterations,
            "salt" to Base64.encodeToString(salt, Base64.NO_WRAP),
            "iv" to Base64.encodeToString(iv, Base64.NO_WRAP),
            "ciphertext" to Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        )
        return Gson().toJson(container).toByteArray(Charsets.UTF_8)
    }

    @Test
    fun backup_rejectsMalformedJsonAndNullContainer() {
        val inputs = listOf("", "null", "{}", "{not-json")
        for (raw in inputs) {
            val res = HistoryBackupManager.importEncryptedHistory(
                context,
                ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)),
                "SynthPass#123"
            )
            assertTrue("Expected Error for input='$raw'", res is HistoryBackupManager.ImportResult.Error)
        }
    }

    @Test
    fun backup_rejectsArbitraryKdfAndOutOfBoundsIterations() {
        val payload = """{"schema_version":1,"exported_at":1,"sessions":[]}"""
        val badKdf = encryptRawPayload(payload, "SynthPass#123", kdf = "PBKDF2WithHmacSHA1")
        val kdfRes = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(badKdf),
            "SynthPass#123"
        )
        assertTrue(kdfRes is HistoryBackupManager.ImportResult.Error)

        val saltB64 = Base64.encodeToString(ByteArray(16) { 1 }, Base64.NO_WRAP)
        val ivB64 = Base64.encodeToString(ByteArray(12) { 2 }, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ByteArray(24) { 3 }, Base64.NO_WRAP)

        val hugeIterJson = """
            {"format":"${HistoryBackupManager.BACKUP_FORMAT}","version":1,"kdf":"${HistoryBackupManager.KDF_ALGORITHM}","iterations":50000000,"salt":"$saltB64","iv":"$ivB64","ciphertext":"$ctB64"}
        """.trimIndent()
        val startMs = System.currentTimeMillis()
        val hugeIterRes = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(hugeIterJson.toByteArray(Charsets.UTF_8)),
            "SynthPass#123"
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue(hugeIterRes is HistoryBackupManager.ImportResult.Error)
        assertTrue("Excessive iterations must be rejected immediately, took ${elapsedMs}ms", elapsedMs < 2000L)

        val lowIterJson = """
            {"format":"${HistoryBackupManager.BACKUP_FORMAT}","version":1,"kdf":"${HistoryBackupManager.KDF_ALGORITHM}","iterations":1000,"salt":"$saltB64","iv":"$ivB64","ciphertext":"$ctB64"}
        """.trimIndent()
        val lowIterRes = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(lowIterJson.toByteArray(Charsets.UTF_8)),
            "SynthPass#123"
        )
        assertTrue(lowIterRes is HistoryBackupManager.ImportResult.Error)
    }

    @Test
    fun backup_rejectsInvalidSaltAndIvLengthAndWrongPasswordAndTamper() {
        val badSalt = encryptRawPayload(
            """{"schema_version":1,"exported_at":1,"sessions":[]}""",
            "SynthPass#123",
            salt = ByteArray(8) { 1 }
        )
        assertTrue(
            HistoryBackupManager.importEncryptedHistory(context, ByteArrayInputStream(badSalt), "SynthPass#123")
                is HistoryBackupManager.ImportResult.Error
        )

        val badIv = encryptRawPayload(
            """{"schema_version":1,"exported_at":1,"sessions":[]}""",
            "SynthPass#123",
            iv = ByteArray(8) { 2 }
        )
        assertTrue(
            HistoryBackupManager.importEncryptedHistory(context, ByteArrayInputStream(badIv), "SynthPass#123")
                is HistoryBackupManager.ImportResult.Error
        )

        val valid = encryptRawPayload(
            """{"schema_version":1,"exported_at":1,"sessions":[]}""",
            "SynthPass#123"
        )
        assertTrue(
            HistoryBackupManager.importEncryptedHistory(context, ByteArrayInputStream(valid), "WrongPass#999")
                is HistoryBackupManager.ImportResult.Error
        )

        val tamperedJson = String(valid, Charsets.UTF_8).replaceFirst("\"ciphertext\":\"", "\"ciphertext\":\"AA")
        assertTrue(
            HistoryBackupManager.importEncryptedHistory(
                context,
                ByteArrayInputStream(tamperedJson.toByteArray(Charsets.UTF_8)),
                "SynthPass#123"
            ) is HistoryBackupManager.ImportResult.Error
        )
    }

    @Test
    fun backup_preventsIdCollisionOverwriteAndRemapsDeletions() {
        val localSessionId = db.inputHistoryDao().insertSession(
            InputHistorySession(
                id = 1L,
                app_package = "org.fossify.keyboard.testapp.local",
                app_label = "Local Test",
                start_timestamp = 1000L,
                end_timestamp = 1500L,
                status = "SENT",
                final_text = "Existing local note",
                lifecycle_id = "lc-local-1"
            )
        )
        db.deletionEventDao().insertAll(
            listOf(
                DeletionEvent(
                    id = 1L,
                    session_id = localSessionId,
                    char_or_word = "x",
                    position = 5,
                    deleted_at = 1200L
                )
            )
        )

        val remotePayload = """
            {
              "schema_version": 1,
              "exported_at": 2000,
              "sessions": [
                {
                  "session": {
                    "id": 1,
                    "app_package": "org.fossify.keyboard.testapp.remote",
                    "app_label": "Remote Test",
                    "start_timestamp": 5000,
                    "end_timestamp": 6000,
                    "status": "SENT",
                    "final_text": "Imported remote note",
                    "lifecycle_id": "lc-remote-1"
                  },
                  "deletions": [
                    {
                      "id": 1,
                      "session_id": 1,
                      "char_or_word": "z",
                      "position": 3,
                      "deleted_at": 5500
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val encrypted = encryptRawPayload(remotePayload, "BackupPass#1")

        val res1 = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(encrypted),
            "BackupPass#1"
        )
        assertTrue(res1 is HistoryBackupManager.ImportResult.Success)
        assertEquals(1, (res1 as HistoryBackupManager.ImportResult.Success).importedCount)

        val allSessions = db.inputHistoryDao().getAllSessionsList()
        assertEquals("Both local and colliding imported session must exist", 2, allSessions.size)
        val localAfter = allSessions.first { it.lifecycle_id == "lc-local-1" }
        val remoteAfter = allSessions.first { it.lifecycle_id == "lc-remote-1" }
        assertEquals("Existing local note", localAfter.final_text)
        assertEquals("Imported remote note", remoteAfter.final_text)
        assertNotEquals(localAfter.id, remoteAfter.id)

        val localDeletions = db.deletionEventDao().getDeletionsForSession(localAfter.id)
        val remoteDeletions = db.deletionEventDao().getDeletionsForSession(remoteAfter.id)
        assertEquals(1, localDeletions.size)
        assertEquals("x", localDeletions[0].char_or_word)
        assertEquals(1, remoteDeletions.size)
        assertEquals("z", remoteDeletions[0].char_or_word)
        assertEquals(remoteAfter.id, remoteDeletions[0].session_id)

        // Re-importing same backup skips duplicate lifecycle_id cleanly
        val res2 = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(encrypted),
            "BackupPass#1"
        )
        assertTrue(res2 is HistoryBackupManager.ImportResult.Success)
        assertEquals(0, (res2 as HistoryBackupManager.ImportResult.Success).importedCount)
        assertEquals(2, db.inputHistoryDao().getAllSessionsList().size)
    }

    @Test
    fun backup_rejectsEmptyPasswordAndSanitizesMissingRequiredFields() {
        val out = ByteArrayOutputStream()
        var threw = false
        try {
            HistoryBackupManager.exportEncryptedHistory(context, out, "")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        val sparsePayload = """
            {
              "schema_version": 1,
              "exported_at": 1000,
              "sessions": [
                {
                  "session": {
                    "id": 50,
                    "start_timestamp": 1000,
                    "end_timestamp": 1200
                  },
                  "deletions": [null, {"id": 0, "session_id": 50, "position": -3, "deleted_at": 1100}]
                }
              ]
            }
        """.trimIndent()
        val encrypted = encryptRawPayload(sparsePayload, "SynthPass#123")
        val res = HistoryBackupManager.importEncryptedHistory(
            context,
            ByteArrayInputStream(encrypted),
            "SynthPass#123"
        )
        assertTrue(res is HistoryBackupManager.ImportResult.Success)
        val imported = db.inputHistoryDao().getSessionById(50L)
        assertNotNull(imported)
        assertEquals("unknown", imported!!.app_package)
        assertEquals("", imported.final_text)
        assertEquals("LEFT_FIELD", imported.status)
    }

    @Test
    fun securityManager_usesSaltedPbkdf2AndUpgradesLegacyHash() {
        HistorySecurityManager.setVaultPassword(context, "Vault#4829")
        val hash1 = inMemoryStore["history_vault_password_hash"]!!
        assertTrue("Stored hash must use pbkdf2 format", hash1.startsWith("pbkdf2\$100000\$"))
        assertTrue(HistorySecurityManager.verifyVaultPassword(context, "Vault#4829"))
        assertFalse(HistorySecurityManager.verifyVaultPassword(context, "Wrong#0000"))
        assertFalse(HistorySecurityManager.verifyVaultPassword(context, ""))

        HistorySecurityManager.setVaultPassword(context, "Vault#4829")
        val hash2 = inMemoryStore["history_vault_password_hash"]!!
        assertNotEquals("Salted hashes must differ across calls", hash1, hash2)

        // Legacy static-salt SHA-256 hash should still verify and auto-upgrade to PBKDF2
        val digest = MessageDigest.getInstance("SHA-256")
        val legacy = digest.digest(("FossifyInputHistorySecuritySalt2026" + "LegacyPass42").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        inMemoryStore["history_vault_password_hash"] = legacy
        inMemoryStore["history_pin_hash"] = legacy

        assertTrue(HistorySecurityManager.verifyVaultPassword(context, "LegacyPass42"))
        val upgraded = inMemoryStore["history_vault_password_hash"]!!
        assertTrue("Legacy hash must upgrade to PBKDF2 after valid verification", upgraded.startsWith("pbkdf2\$100000\$"))

        // Malformed or excessive-iteration stored hash fails closed
        inMemoryStore["history_vault_password_hash"] = "pbkdf2\$99999999\$00112233445566778899aabbccddeeff\$deadbeef"
        inMemoryStore["history_pin_hash"] = inMemoryStore["history_vault_password_hash"]!!
        assertFalse(HistorySecurityManager.verifyVaultPassword(context, "LegacyPass42"))
    }

    @Test
    fun encryptedPasswordVault_failsClosedInProductionWhenKeystoreUnavailable() {
        EncryptedPasswordVault.useInMemoryFallbackForTests = false
        EncryptedPasswordVault.storeSecret(context, "vault-prod-1", "S3cr3tValue!")
        assertNull(
            "Production fallback must fail closed instead of caching plaintext in memory",
            EncryptedPasswordVault.readSecret(context, "vault-prod-1")
        )

        EncryptedPasswordVault.useInMemoryFallbackForTests = true
        EncryptedPasswordVault.storeSecret(context, "vault-test-1", "SynthSecret!")
        assertEquals("SynthSecret!", EncryptedPasswordVault.readSecret(context, "vault-test-1"))
        EncryptedPasswordVault.deleteSecret(context, "vault-test-1")
        assertNull(EncryptedPasswordVault.readSecret(context, "vault-test-1"))
    }

    @Test
    fun engine_onWordDeletedMidBufferDoesNotDriftCharCounter() {
        val editor = EditorInfo().apply {
            packageName = "org.fossify.keyboard.testapp.editor"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        InputHistoryRecordingEngine.testRecordInputHistory = true
        InputHistoryRecordingEngine.onStartInput(context, editor)
        InputHistoryRecordingEngine.onKeystroke("abcdef", context)
        // Move cursor after "ab" (index 2), then request deleting 5 chars before cursor
        InputHistoryRecordingEngine.onCursorMoved(2)
        InputHistoryRecordingEngine.onWordDeleted(context, 5)

        // Only 2 chars existed before cursor, so 4 live chars ("cdef") must remain!
        assertEquals(4, InputHistoryRecordingEngine.charCounter)
        assertEquals(4, InputHistoryRecordingEngine.getLiveIndicesCountForTest())
    }

    @Test
    fun adapter_deduplicatesByLifecycleGroupsBy2HoursAndFormatterHandlesStaleOffsets() {
        val base = 1_700_000_000_000L
        val sOld = SessionWithDeletions(
            session = InputHistorySession(
                id = 1L,
                app_package = "org.fossify.keyboard.testapp.a",
                app_label = "Test A",
                start_timestamp = base,
                end_timestamp = base + 1000L,
                status = "DRAFT",
                final_text = "hel",
                lifecycle_id = "lc-shared"
            ),
            deletions = emptyList()
        )
        val sNew = SessionWithDeletions(
            session = InputHistorySession(
                id = 2L,
                app_package = "org.fossify.keyboard.testapp.a",
                app_label = "Test A",
                start_timestamp = base,
                end_timestamp = base + 5000L,
                status = "SENT",
                final_text = "hello",
                lifecycle_id = "lc-shared"
            ),
            deletions = emptyList()
        )
        val sLegacy = SessionWithDeletions(
            session = InputHistorySession(
                id = 3L,
                app_package = "org.fossify.keyboard.testapp.a",
                app_label = "Test A",
                start_timestamp = base + 7_200_000L,
                end_timestamp = base + 7_205_000L,
                status = "SENT",
                final_text = "world",
                lifecycle_id = "legacy"
            ),
            deletions = emptyList()
        )

        val adapter = TimeBlockedHistoryAdapter()
        adapter.setSessions(listOf(sOld, sNew, sLegacy), newestFirst = true)
        val items = adapter.getDisplayItemsForTest()
        val headers = items.filterIsInstance<TimeBlockedItem.TimeBlockHeader>()
        assertEquals(2, headers.size)
        assertTrue("Newest-first should order later block first", headers[0].blockIndex > headers[1].blockIndex)
        val totalSessions = headers.sumOf { it.totalSessionsCount }
        assertEquals("Duplicate lifecycle_id should collapse to 1 canonical row", 2, totalSessions)

        val formatted = DeletionDisplayFormatter.format(
            "hello",
            listOf(
                DeletionEvent(id = 1, session_id = 1, char_or_word = "l", position = 2, deleted_at = 100),
                DeletionEvent(id = 2, session_id = 1, char_or_word = "z", position = 99, deleted_at = 200)
            )
        )
        assertEquals("helo", formatted.cleanText)
        assertEquals(1, formatted.totalVerifiedSpans)
    }
}

package org.fossify.keyboard

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.helpers.CaptureDiagnostics
import org.fossify.keyboard.helpers.Config
import org.fossify.keyboard.helpers.EncryptedPasswordVault
import org.fossify.keyboard.helpers.HistorySecurityManager
import org.fossify.keyboard.helpers.InputHistoryRecordingEngine
import org.fossify.keyboard.helpers.PasswordCaptureService
import org.fossify.keyboard.helpers.SecureCredentialStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RobolectricConfig

/**
 * Verifies the explicit opt-in, consent-gated, PIN-locked, encrypted password capture flow:
 * - Works properly even while Accessibility is enabled (Accessibility password notifications
 *   no longer terminate the active IME password session).
 * - Masks plaintext in Room and keeps plaintext out of diagnostics.
 * - Keeps OTP, 2FA, PIN, CVV, incognito, excluded apps, and opted-out states strictly blocked.
 */
@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class OptInPasswordCaptureTest {

    private companion object {
        const val APP_LOGIN = "org.fossify.keyboard.testapp.login"
    }

    private lateinit var context: Context
    private lateinit var db: InputHistoryDatabase
    private var prevDb: Any? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InputHistoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        setDatabaseInstance(db)

        EncryptedPasswordVault.useInMemoryFallbackForTests = true
        EncryptedPasswordVault.clearAllSecrets(context)

        CaptureDiagnostics.init(context)
        CaptureDiagnostics.clear(clearDisk = true)

        InputHistoryRecordingEngine.resetForTests()
        InputHistoryRecordingEngine.isTestMode = false
        InputHistoryRecordingEngine.emptyCheckDelayMs = 0L
        InputHistoryRecordingEngine.snapshotGracePeriodMs = 0L
        InputHistoryRecordingEngine.setAccessibilityServiceConnected(true)

        Config.newInstance(context).apply {
            recordInputHistory = true
            blockedHistoryPackages = mutableSetOf()
            passwordCaptureConsentAccepted = false
            passwordCaptureBetaSettingEnabled = false
        }
        val storeMap = HashMap<String, String>()
        HistorySecurityManager.testStoreOverride = object : SecureCredentialStore {
            override fun putString(key: String, value: String) { storeMap[key] = value }
            override fun getString(key: String): String? = storeMap[key]
            override fun remove(key: String) { storeMap.remove(key) }
        }
    }

    @After
    fun tearDown() {
        InputHistoryRecordingEngine.flushPendingDbWrites(5000L)
        InputHistoryRecordingEngine.resetForTests()
        EncryptedPasswordVault.clearAllSecrets(context)
        EncryptedPasswordVault.useInMemoryFallbackForTests = false
        HistorySecurityManager.clearCredentialsForTest(context)
        HistorySecurityManager.testStoreOverride = null
        setDatabaseInstance(prevDb)
        db.close()
        CaptureDiagnostics.clear(clearDisk = true)
    }

    private fun setDatabaseInstance(instance: Any?) {
        val dbField = InputHistoryDatabase::class.java.getDeclaredField("db")
        dbField.isAccessible = true
        if (prevDb == null && instance === db) {
            prevDb = dbField.get(null)
        }
        dbField.set(null, instance)
    }

    private fun enableOptInPasswordCapture() {
        HistorySecurityManager.setVaultPassword(context, "123456")
        Config.newInstance(context).apply {
            passwordCaptureConsentAccepted = true
            passwordCaptureBetaSettingEnabled = true
        }
        assertTrue(PasswordCaptureService.canCapturePasswords(context))
    }

    private fun passwordEditor(
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        imeOptions: Int = EditorInfo.IME_ACTION_DONE,
        hint: String? = "Password"
    ): EditorInfo = EditorInfo().apply {
        this.packageName = APP_LOGIN
        this.fieldId = 9001
        this.inputType = inputType
        this.imeOptions = imeOptions
        this.hintText = hint
    }

    @Test
    fun optInPasswordCapture_withAccessibilityConnected_recordsMaskedInRoomAndEncryptedInVault() {
        enableOptInPasswordCapture()
        val secret = "Tr0ub4dor&3!"

        InputHistoryRecordingEngine.onStartInput(
            context = context,
            attribute = passwordEditor(),
            initialFieldText = "",
            isCoordinatedAccessibility = false
        )
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(InputHistoryRecordingEngine.isCurrentSessionPassword)

        // Accessibility fires password notifications while user types — must NOT abort IME password session
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "focus_password")
        InputHistoryRecordingEngine.onKeystroke("Tr0ub4", context)
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "password_field")
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "event_password")
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "selection_password")
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "content_change_password")
        InputHistoryRecordingEngine.onKeystroke("dor&3!", context)

        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(InputHistoryRecordingEngine.isCurrentSessionPassword)

        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val rows = db.inputHistoryDao().getAllSessionsList()
        assertEquals(1, rows.size)
        val row = rows.single()
        assertTrue(row.is_password_entry)
        assertEquals(HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER, row.final_text)
        val vaultId = row.vault_entry_id
        assertNotNull(vaultId)

        // Unauthenticated read is blocked; authenticated read returns the exact secret from the vault
        assertNull(PasswordCaptureService.readCapturedPassword(context, vaultId!!, isAuthenticated = false))
        assertEquals(secret, PasswordCaptureService.readCapturedPassword(context, vaultId, isAuthenticated = true))

        // Diagnostics never contain raw password characters
        val report = CaptureDiagnostics.formatReport()
        assertFalse(report.contains(secret))
        assertFalse(report.contains("Tr0ub4"))
    }

    @Test
    fun withoutConsentOrPin_passwordFieldsStayStrictlyBlocked() {
        // Beta enabled without consent or PIN
        Config.newInstance(context).apply {
            passwordCaptureBetaSettingEnabled = true
            passwordCaptureConsentAccepted = false
        }
        assertFalse(PasswordCaptureService.canCapturePasswords(context))

        InputHistoryRecordingEngine.onStartInput(context, passwordEditor(), initialFieldText = "")
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)
        InputHistoryRecordingEngine.onKeystroke("should_not_record", context)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))
        assertTrue(db.inputHistoryDao().getAllSessionsList().isEmpty())
    }

    @Test
    fun optInPasswordCapture_stillBlocksIncognitoOtpNumericPinAndNonPasswordSensitiveReasons() {
        enableOptInPasswordCapture()

        // Incognito flag
        InputHistoryRecordingEngine.onStartInput(
            context,
            passwordEditor(imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        )
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        // Numeric PIN
        InputHistoryRecordingEngine.onStartInput(
            context,
            passwordEditor(
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                hint = "PIN"
            )
        )
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        // OTP hint
        InputHistoryRecordingEngine.onStartInput(
            context,
            passwordEditor(hint = "One-time verification code OTP")
        )
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        // Non-password sensitive reason or excluded app from Accessibility still stops recording immediately
        InputHistoryRecordingEngine.onStartInput(context, passwordEditor())
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "excluded_package")
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        InputHistoryRecordingEngine.onStartInput(context, passwordEditor())
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "focus_sensitive")
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)
    }
}

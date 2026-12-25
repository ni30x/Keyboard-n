package org.fossify.keyboard

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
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
import org.fossify.keyboard.services.InputHistoryAccessibilityService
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

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class LoginUsernameNextPasswordTest {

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

    private fun nullTextInputConnection() = object : InputConnectionWrapper(null, true) {
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? = null
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? = null
    }

    @Test
    fun usernameNextPassword_withAccessibilityAndDelayedEvents_capturesBothSafely() {
        enableOptInPasswordCapture()
        val username = "alice@example.com"
        val secret = "P@ssw0rd!2026"

        val userEditor = EditorInfo().apply {
            packageName = APP_LOGIN
            fieldId = 1001
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            imeOptions = EditorInfo.IME_ACTION_NEXT
            hintText = "Username"
        }
        val passEditor = EditorInfo().apply {
            packageName = APP_LOGIN
            fieldId = 1002
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
            hintText = "Password"
        }

        // Step 1: Enter username with Accessibility active
        InputHistoryRecordingEngine.onStartInput(context, userEditor, initialFieldText = "", isCoordinatedAccessibility = true)
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_LOGIN,
            fieldKey = "username_field",
            currentText = "",
            selStart = 0,
            selEnd = 0,
            isPassword = false,
            isSensitive = false
        )
        InputHistoryRecordingEngine.onKeystroke(username, context)

        // Step 2: Press Next -> closes username session
        InputHistoryRecordingEngine.onActionOrEnter(context, null, userEditor)

        // Step 3: Focus moves to password field (IME starts opt-in password session)
        InputHistoryRecordingEngine.onStartInput(context, passEditor, initialFieldText = "", isCoordinatedAccessibility = false)
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(InputHistoryRecordingEngine.isCurrentSessionPassword)

        // Step 4: Accessibility fires password notifications AND a delayed plain event from username / show-password
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "focus_password")
        InputHistoryRecordingEngine.onAccessibilityFocusOrWindowChanged(
            context = context,
            packageName = APP_LOGIN,
            fieldKey = "username_field",
            currentText = username,
            selStart = username.length,
            selEnd = username.length,
            isPassword = false,
            isSensitive = false
        )
        InputHistoryRecordingEngine.onKeystroke("P@ssw0", context)
        InputHistoryRecordingEngine.onAccessibilityTextChanged(
            context = context,
            packageName = APP_LOGIN,
            fieldKey = "pass_field",
            newText = "P@ssw0",
            beforeTextHint = "",
            fromIndexHint = 0,
            removedCountHint = 0,
            addedCountHint = 6,
            selStart = 6,
            selEnd = 6,
            isPassword = false,
            isSensitive = false
        )
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "selection_password")
        InputHistoryRecordingEngine.onAccessibilityBlockedOrSensitive(context, APP_LOGIN, "content_change_password")
        InputHistoryRecordingEngine.onKeystroke("rd!2026", context)

        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(InputHistoryRecordingEngine.isCurrentSessionPassword)

        // Step 5: Submit password with InputConnection returning null text -> must still persist visible VERSION row
        InputHistoryRecordingEngine.onActionOrEnter(context, nullTextInputConnection(), passEditor)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val visibleRows = db.inputHistoryDao().getAllSessionsList()
            .filter { it.record_kind != InputHistoryRecordingEngine.RECORD_KIND_CHECKPOINT }
        val userRow = visibleRows.firstOrNull { !it.is_password_entry && it.final_text == username }
        val passRow = visibleRows.firstOrNull { it.is_password_entry }

        assertNotNull("Username row should be saved", userRow)
        assertNotNull("Password row must be saved as visible non-CHECKPOINT row", passRow)
        assertEquals(HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER, passRow!!.final_text)
        val vaultId = passRow.vault_entry_id
        assertNotNull(vaultId)
        assertNull(PasswordCaptureService.readCapturedPassword(context, vaultId!!, isAuthenticated = false))
        assertEquals(secret, PasswordCaptureService.readCapturedPassword(context, vaultId, isAuthenticated = true))
    }

    @Test
    fun loginPasswordWithoutInputTypeFlag_detectedEncryptedAndSensitiveBlocksPreserved() {
        val hintOnly = EditorInfo().apply {
            packageName = APP_LOGIN
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
            hintText = "Enter password"
        }
        val autofillOnly = EditorInfo().apply {
            packageName = APP_LOGIN
            inputType = InputType.TYPE_CLASS_TEXT
            extras = Bundle().apply {
                putStringArray("android.view.autofill.extra.HINTS", arrayOf("currentPassword"))
            }
        }
        val camelField = EditorInfo().apply {
            packageName = APP_LOGIN
            inputType = InputType.TYPE_CLASS_TEXT
            fieldName = "loginPassword"
        }
        val otpField = EditorInfo().apply {
            packageName = APP_LOGIN
            inputType = InputType.TYPE_CLASS_TEXT
            hintText = "OTP password"
        }
        val pinField = EditorInfo().apply {
            packageName = APP_LOGIN
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hintText = "Password"
        }

        assertTrue(PasswordCaptureService.isPasswordFieldOnly(hintOnly))
        assertTrue(PasswordCaptureService.isPasswordFieldOnly(autofillOnly))
        assertTrue(PasswordCaptureService.isPasswordFieldOnly(camelField))
        assertFalse(PasswordCaptureService.isPasswordFieldOnly(otpField))
        assertFalse(PasswordCaptureService.isPasswordFieldOnly(pinField))

        assertFalse(InputHistoryAccessibilityService.isMetadataNonPasswordSensitive("com.app:id/login_password", "Password", null))
        assertTrue(InputHistoryAccessibilityService.isMetadataNonPasswordSensitive("com.app:id/otp_input", "Verification code", null))
        assertTrue(InputHistoryAccessibilityService.isMetadataNonPasswordSensitive("com.app:id/card_cvv", "Security code", null))

        // Opted out -> strictly skipped
        InputHistoryRecordingEngine.onStartInput(context, hintOnly, initialFieldText = "")
        assertFalse(InputHistoryRecordingEngine.isRecordingActive)

        // Opted in -> masked in Room and encrypted in vault
        enableOptInPasswordCapture()
        val secret = "CustomLogin#42"
        InputHistoryRecordingEngine.onStartInput(context, hintOnly, initialFieldText = "")
        assertTrue(InputHistoryRecordingEngine.isRecordingActive)
        assertTrue(InputHistoryRecordingEngine.isCurrentSessionPassword)
        InputHistoryRecordingEngine.onKeystroke(secret, context)
        InputHistoryRecordingEngine.closeSessionForTest(context, InputHistoryRecordingEngine.STATUS_SENT)
        assertTrue(InputHistoryRecordingEngine.flushPendingDbWrites(5000L))

        val row = db.inputHistoryDao().getAllSessionsList().single()
        assertTrue(row.is_password_entry)
        assertEquals(HistorySecurityManager.MASKED_PASSWORD_PLACEHOLDER, row.final_text)
        assertEquals(secret, PasswordCaptureService.readCapturedPassword(context, row.vault_entry_id!!, isAuthenticated = true))
    }

    @Test
    fun accessibilityUnmaskedPasswordDetection_catchesLabeledByParentWrapperAndRememberedBounds() {
        // Unmasked password field where EditText itself has no password flag, only labeledBy says "Password"
        val byLabel = InputHistoryAccessibilityService.classifyAccessibilityFieldSensitivity(
            nodeIsPassword = false,
            typePwd = false,
            typePin = false,
            eventIsPassword = false,
            viewIdName = null,
            hintText = null,
            contentDesc = null,
            labeledByRawText = "Password"
        )
        assertTrue(byLabel.isPassword)
        assertFalse(byLabel.isSensitive)

        // Unmasked password field where single-field TextInputLayout parent carries "Password"
        val byParent = InputHistoryAccessibilityService.classifyAccessibilityFieldSensitivity(
            nodeIsPassword = false,
            typePwd = false,
            typePin = false,
            eventIsPassword = false,
            viewIdName = null,
            hintText = null,
            contentDesc = null,
            labeledByRawText = null,
            parentWrapperHintOrDesc = "Enter password"
        )
        assertTrue(byParent.isPassword)
        assertFalse(byParent.isSensitive)

        // Unmasked field that was masked in the same bounds right before "Show password" was tapped
        val byRememberedBounds = InputHistoryAccessibilityService.classifyAccessibilityFieldSensitivity(
            nodeIsPassword = false,
            typePwd = false,
            typePin = false,
            eventIsPassword = false,
            viewIdName = null,
            hintText = null,
            contentDesc = null,
            labeledByRawText = null,
            matchesRememberedPasswordBounds = true
        )
        assertTrue(byRememberedBounds.isPassword)

        // Normal username / search field remains recordable
        val normalUsername = InputHistoryAccessibilityService.classifyAccessibilityFieldSensitivity(
            nodeIsPassword = false,
            typePwd = false,
            typePin = false,
            eventIsPassword = false,
            viewIdName = "com.app:id/username",
            hintText = "Email or username",
            contentDesc = null,
            labeledByRawText = "Username"
        )
        assertFalse(normalUsername.isPassword)
        assertFalse(normalUsername.isSensitive)
    }
}


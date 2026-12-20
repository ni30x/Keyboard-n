package org.fossify.keyboard

import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import org.fossify.keyboard.activities.InputHistoryActivity
import org.fossify.keyboard.activities.SettingsActivity
import org.fossify.keyboard.databases.InputHistoryDatabase
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.helpers.BetaFeatureFlags
import org.fossify.keyboard.helpers.EncryptedPasswordVault
import org.fossify.keyboard.helpers.HistorySecurityManager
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config as RobolectricConfig
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@RobolectricConfig(sdk = [33])
class UnifiedHistorySettingsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        EncryptedPasswordVault.useInMemoryFallbackForTests = true
        EncryptedPasswordVault.clearAllSecrets(context)
        HistorySecurityManager.testStoreOverride = object : SecureCredentialStore {
            private val map = HashMap<String, String>()
            override fun getString(key: String): String? = map[key]
            override fun putString(key: String, value: String) {
                map[key] = value
            }

            override fun remove(key: String) {
                map.remove(key)
            }
        }
        HistorySecurityManager.isUnlocked = false
    }

    @After
    fun tearDown() {
        EncryptedPasswordVault.clearAllSecrets(context)
        EncryptedPasswordVault.useInMemoryFallbackForTests = false
        HistorySecurityManager.clearCredentialsForTest(context)
        InputHistoryDatabase.destroyInstance()
    }

    @Test
    fun passwordCapture_worksWithoutBetaOptIn_whenVaultPasswordConsentAndToggleSet() {
        val config = context.config
        config.betaFeaturesEnabled = false
        config.passwordCaptureConsentAccepted = false
        config.passwordCaptureBetaSettingEnabled = false

        assertFalse(PasswordCaptureService.canCapturePasswords(context))

        // Setting vault password + consent alone is not enough until toggle is enabled
        HistorySecurityManager.setVaultPassword(context, "9482")
        config.passwordCaptureConsentAccepted = true
        assertFalse(PasswordCaptureService.canCapturePasswords(context))

        // Enabling capture toggle activates capture without requiring any Beta opt-in flag
        config.passwordCaptureBetaSettingEnabled = true
        assertTrue(PasswordCaptureService.canCapturePasswords(context))
        assertTrue(BetaFeatureFlags.enablePasswordCaptureBeta(context))

        // Store & read works when authenticated, blocked when unauthenticated
        PasswordCaptureService.storeCapturedPassword(context, "vault-test-1", "s3cr3t!")
        assertNull(PasswordCaptureService.readCapturedPassword(context, "vault-test-1", isAuthenticated = false))
        assertEquals("s3cr3t!", PasswordCaptureService.readCapturedPassword(context, "vault-test-1", isAuthenticated = true))

        // OTP / PIN / CVV fields stay excluded even when password capture is active
        val otpEditor = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        assertTrue(PasswordCaptureService.isNonPasswordSensitiveField(otpEditor))
        assertFalse(PasswordCaptureService.isPasswordFieldOnly(otpEditor))

        val normalPasswordEditor = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        assertFalse(PasswordCaptureService.isNonPasswordSensitiveField(normalPasswordEditor))
        assertTrue(PasswordCaptureService.isPasswordFieldOnly(normalPasswordEditor))
    }

    @Test
    fun settingsActivity_unifiesHistoryAndVaultSettings_withoutSeparateBetaSection() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()

        // No separate Beta chip or Beta container should exist
        assertEquals(0, activity.resources.getIdentifier("chip_category_beta", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("settings_beta_features_container", "id", activity.packageName))

        val historyCard = activity.findViewById<MaterialCardView>(R.id.settings_card_input_history)
        val layoutCard = activity.findViewById<MaterialCardView>(R.id.settings_card_layout)
        val historyVaultHolder = activity.findViewById<View>(R.id.settings_history_security_holder)
        val searchInput = activity.findViewById<EditText>(R.id.settings_search_input)

        assertTrue(historyCard.isVisible)
        assertTrue(historyVaultHolder.isVisible)

        // Search for "vault" surfaces the unified History & Vault Settings entry
        searchInput.setText("vault")
        assertTrue(historyCard.isVisible)
        assertTrue(historyVaultHolder.isVisible)
        assertFalse(layoutCard.isVisible)

        // Clicking opens InputHistoryActivity with EXTRA_OPEN_HISTORY_SETTINGS
        historyVaultHolder.performClick()
        val launchedIntent = Shadows.shadowOf(activity).nextStartedActivity
        assertNotNull(launchedIntent)
        assertEquals(InputHistoryActivity::class.java.name, launchedIntent.component?.className)
        assertTrue(launchedIntent.getBooleanExtra(InputHistoryActivity.EXTRA_OPEN_HISTORY_SETTINGS, false))
    }

    @Test
    fun historySettingsDialog_organizesOptionsIntoExpandableSections_withUnifiedVaultControls() {
        val config = context.config
        config.recordInputHistory = true
        config.historyLockEnabled = false
        config.fingerprintUnlockEnabled = false
        config.historyRetentionDays = 30
        config.blockedHistoryPackages = mutableSetOf("com.example.bank")

        val intent = Intent(context, InputHistoryActivity::class.java).apply {
            putExtra(InputHistoryActivity.EXTRA_OPEN_HISTORY_SETTINGS, true)
        }
        Robolectric.buildActivity(InputHistoryActivity::class.java, intent).setup()

        val dialog = ShadowAlertDialog.getLatestDialog() as? AlertDialog
        assertNotNull("Expected History Settings dialog to open automatically", dialog)
        assertTrue(dialog!!.isShowing)

        // Primary capture card is visible immediately
        val recordSwitch = dialog.findViewById<MaterialSwitch>(R.id.setting_switch_record)!!
        assertTrue(recordSwitch.isVisible)
        assertTrue(recordSwitch.isChecked)

        // Expandable sections start collapsed with live summaries
        val securityHeader = dialog.findViewById<View>(R.id.section_security_header)!!
        val securityContent = dialog.findViewById<View>(R.id.section_security_content)!!
        val securitySummary = dialog.findViewById<TextView>(R.id.section_security_summary)!!
        val privacyHeader = dialog.findViewById<View>(R.id.section_privacy_header)!!
        val privacyContent = dialog.findViewById<View>(R.id.section_privacy_content)!!
        val privacySummary = dialog.findViewById<TextView>(R.id.section_privacy_summary)!!
        val dataHeader = dialog.findViewById<View>(R.id.section_data_header)!!
        val dataContent = dialog.findViewById<View>(R.id.section_data_content)!!

        assertFalse(securityContent.isVisible)
        assertFalse(privacyContent.isVisible)
        assertFalse(dataContent.isVisible)
        assertTrue(securitySummary.text.contains("Vault PIN not set"))
        assertTrue(privacySummary.text.contains("1 app excluded"))

        // Expand Security & Vault -> reveals all vault & unified password capture controls without beta gating
        securityHeader.performClick()
        assertTrue(securityContent.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_lock_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_change_pin_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_fingerprint_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_password_capture_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_clear_passwords_row)!!.isVisible)

        // Tap header again -> collapses section
        securityHeader.performClick()
        assertFalse(securityContent.isVisible)

        // Expand Privacy & Retention
        privacyHeader.performClick()
        assertTrue(privacyContent.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_retention_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_excluded_apps_row)!!.isVisible)

        // Expand Backup & Maintenance
        dataHeader.performClick()
        assertTrue(dataContent.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_export_button)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_import_button)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_debug_logs_row)!!.isVisible)
        assertTrue(dialog.findViewById<View>(R.id.setting_clear_all_row)!!.isVisible)
    }
}

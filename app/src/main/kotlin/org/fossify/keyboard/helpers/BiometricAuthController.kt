package org.fossify.keyboard.helpers

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.fossify.keyboard.R

object BiometricAuthController {

    enum class AuthFlowDecision {
        NO_AUTH_REQUIRED,
        REQUIRES_PASSWORD_SETUP,
        REQUIRE_APP_PASSWORD_FALLBACK,
        PROMPT_BIOMETRIC_WITH_PASSWORD_FALLBACK
    }

    private val AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun getBiometricStatus(context: Context): Int {
        return try {
            BiometricManager.from(context).canAuthenticate(AUTHENTICATORS)
        } catch (_: Exception) {
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
        }
    }

    fun resolveAuthenticationFlow(
        fingerprintUnlockEnabled: Boolean,
        historyLockEnabled: Boolean,
        biometricStatus: Int,
        isPasswordSet: Boolean
    ): AuthFlowDecision {
        if (!fingerprintUnlockEnabled && !historyLockEnabled) {
            return AuthFlowDecision.NO_AUTH_REQUIRED
        }
        if (!isPasswordSet) {
            return AuthFlowDecision.REQUIRES_PASSWORD_SETUP
        }
        if (fingerprintUnlockEnabled && biometricStatus == BiometricManager.BIOMETRIC_SUCCESS) {
            return AuthFlowDecision.PROMPT_BIOMETRIC_WITH_PASSWORD_FALLBACK
        }
        return AuthFlowDecision.REQUIRE_APP_PASSWORD_FALLBACK
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onFallbackPasswordRequired: (canRetryBiometrics: Boolean, reason: String?) -> Unit
    ) {
        val status = getBiometricStatus(activity)
        if (status != BiometricManager.BIOMETRIC_SUCCESS) {
            onFallbackPasswordRequired(false, null)
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                val canRetry = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_TIMEOUT
                val reason = if (canRetry) null else errString.toString()
                onFallbackPasswordRequired(canRetry, reason)
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(activity.getString(R.string.use_app_password))
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()

        try {
            BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
        } catch (e: Exception) {
            onFallbackPasswordRequired(false, e.message)
        }
    }
}

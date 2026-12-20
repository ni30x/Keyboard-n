package org.fossify.keyboard.helpers

import android.content.Context
import org.fossify.keyboard.BuildConfig

object BetaFeatureFlags {
    fun isBetaBuildAvailable(): Boolean = BuildConfig.IS_BETA_BUILD

    fun isBetaTestingOptedIn(context: Context): Boolean = true

    fun enablePasswordCaptureBeta(context: Context): Boolean {
        return PasswordCaptureService.canCapturePasswords(context)
    }
}

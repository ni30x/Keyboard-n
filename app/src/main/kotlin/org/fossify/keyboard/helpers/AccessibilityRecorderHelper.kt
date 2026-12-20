package org.fossify.keyboard.helpers

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.TextUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fossify.keyboard.R
import org.fossify.keyboard.services.InputHistoryAccessibilityService

object AccessibilityRecorderHelper {

    fun isRecorderActive(context: Context): Boolean {
        if (InputHistoryRecordingEngine.isAccessibilityServiceConnected) {
            return true
        }
        return try {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expectedComponent = ComponentName(
                context.packageName,
                InputHistoryAccessibilityService::class.java.name
            )
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val componentNameString = splitter.next()
                val enabledComponent = ComponentName.unflattenFromString(componentNameString)
                if (enabledComponent == expectedComponent) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun showSetupDisclosureAndOpenSettings(activity: Activity) {
        val isActive = isRecorderActive(activity)
        val messageRes = if (isActive) {
            R.string.accessibility_recorder_manage_message
        } else {
            R.string.accessibility_recorder_disclosure_message
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.accessibility_recorder_title)
            .setMessage(messageRes)
            .setPositiveButton(R.string.open_accessibility_settings) { _, _ ->
                try {
                    activity.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Exception) {
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

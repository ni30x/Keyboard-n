package org.fossify.keyboard.helpers

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.darkenColor
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.lightenColor
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.extensions.safeStorageContext

data class Material3Palette(
    @ColorInt val backgroundColor: Int,
    @ColorInt val letterKeyColor: Int,
    @ColorInt val letterKeyColorPressed: Int,
    @ColorInt val functionalKeyColor: Int,
    @ColorInt val functionalKeyColorPressed: Int,
    @ColorInt val enterKeyColor: Int,
    @ColorInt val enterKeyColorPressed: Int,
    @ColorInt val enterTextColor: Int,
    @ColorInt val textColor: Int,
    @ColorInt val secondaryTextColor: Int,
    @ColorInt val accentColor: Int,
    @ColorInt val strokeColor: Int,
    val isDark: Boolean,
    @ColorInt val pillColor: Int = backgroundColor
) {
    companion object {
        private val DARK_KEYBOARD_BG = Color.parseColor("#1F1F1F")
        private val DARK_NORMAL_KEY = Color.parseColor("#393939")
        private val DARK_NORMAL_KEY_PRESSED = Color.parseColor("#4D4D4D")
        private val DARK_SPECIAL_KEY = Color.parseColor("#474747")
        private val DARK_SPECIAL_KEY_PRESSED = Color.parseColor("#5C5C5C")
        private val DARK_TEXT_AND_ICON = Color.parseColor("#E0E0E0")
        private val DARK_PILL = Color.parseColor("#303030")
        private val DARK_ACTION_KEY = Color.parseColor("#4C4C4C")
        private val DARK_ACTION_KEY_PRESSED = Color.parseColor("#5E5E5E")
        private val DARK_ACTION_ICON = Color.parseColor("#E8EAED")

        fun resolve(context: Context): Material3Palette {
            val config = context.config
            val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            val autoSync = config.autoSyncMaterialYou

            if (autoSync && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12+ (API 31+) Material You Dynamic Colors from Monet palette
                val res = context.resources
                val theme = context.theme

                val bg = if (isDark) {
                    DARK_KEYBOARD_BG
                } else {
                    res.getColor(android.R.color.system_neutral1_50, theme)
                }

                val letterKey = if (isDark) {
                    DARK_NORMAL_KEY
                } else {
                    Color.WHITE
                }

                val letterKeyPressed = if (isDark) {
                    DARK_NORMAL_KEY_PRESSED
                } else {
                    res.getColor(android.R.color.system_neutral1_100, theme)
                }

                val funcKey = if (isDark) {
                    DARK_SPECIAL_KEY
                } else {
                    res.getColor(android.R.color.system_neutral2_100, theme)
                }

                val funcKeyPressed = if (isDark) {
                    DARK_SPECIAL_KEY_PRESSED
                } else {
                    res.getColor(android.R.color.system_neutral2_200, theme)
                }

                val enterKey = if (isDark) {
                    DARK_ACTION_KEY
                } else {
                    res.getColor(android.R.color.system_accent1_600, theme)
                }

                val enterKeyPressed = if (isDark) {
                    DARK_ACTION_KEY_PRESSED
                } else {
                    res.getColor(android.R.color.system_accent1_700, theme)
                }

                val enterText = if (isDark) {
                    DARK_ACTION_ICON
                } else {
                    Color.WHITE
                }

                val text = if (isDark) {
                    DARK_TEXT_AND_ICON
                } else {
                    res.getColor(android.R.color.system_neutral1_900, theme)
                }

                val secondaryText = if (isDark) {
                    DARK_TEXT_AND_ICON
                } else {
                    res.getColor(android.R.color.system_neutral2_700, theme)
                }

                val accent = if (isDark) {
                    res.getColor(android.R.color.system_accent1_200, theme)
                } else {
                    res.getColor(android.R.color.system_accent1_600, theme)
                }

                val stroke = if (isDark) {
                    DARK_PILL
                } else {
                    res.getColor(android.R.color.system_neutral2_200, theme)
                }

                val pill = if (isDark) DARK_PILL else bg

                return Material3Palette(
                    backgroundColor = bg,
                    letterKeyColor = letterKey,
                    letterKeyColorPressed = letterKeyPressed,
                    functionalKeyColor = funcKey,
                    functionalKeyColorPressed = funcKeyPressed,
                    enterKeyColor = enterKey,
                    enterKeyColorPressed = enterKeyPressed,
                    enterTextColor = enterText,
                    textColor = text,
                    secondaryTextColor = secondaryText,
                    accentColor = accent,
                    strokeColor = stroke,
                    isDark = isDark,
                    pillColor = pill
                )
            } else if (autoSync) {
                // Pre-Android 12 Material 3 Tonal Palette fallback
                val bg = if (isDark) DARK_KEYBOARD_BG else Color.parseColor("#FEF7FF")
                val letterKey = if (isDark) DARK_NORMAL_KEY else Color.WHITE
                val letterKeyPressed = if (isDark) DARK_NORMAL_KEY_PRESSED else Color.parseColor("#E6E0E9")
                val funcKey = if (isDark) DARK_SPECIAL_KEY else Color.parseColor("#E7E0EC")
                val funcKeyPressed = if (isDark) DARK_SPECIAL_KEY_PRESSED else Color.parseColor("#D0C9D4")
                val enterKey = if (isDark) DARK_ACTION_KEY else Color.parseColor("#6750A4")
                val enterKeyPressed = if (isDark) DARK_ACTION_KEY_PRESSED else Color.parseColor("#7D5260")
                val enterText = if (isDark) DARK_ACTION_ICON else Color.WHITE
                val text = if (isDark) DARK_TEXT_AND_ICON else Color.parseColor("#1D1B20")
                val secondaryText = if (isDark) DARK_TEXT_AND_ICON else Color.parseColor("#49454F")
                val accent = if (isDark) Color.parseColor("#D0BCFF") else Color.parseColor("#6750A4")
                val stroke = if (isDark) DARK_PILL else Color.parseColor("#CAC4D0")
                val pill = if (isDark) DARK_PILL else bg

                return Material3Palette(
                    backgroundColor = bg,
                    letterKeyColor = letterKey,
                    letterKeyColorPressed = letterKeyPressed,
                    functionalKeyColor = funcKey,
                    functionalKeyColorPressed = funcKeyPressed,
                    enterKeyColor = enterKey,
                    enterKeyColorPressed = enterKeyPressed,
                    enterTextColor = enterText,
                    textColor = text,
                    secondaryTextColor = secondaryText,
                    accentColor = accent,
                    strokeColor = stroke,
                    isDark = isDark,
                    pillColor = pill
                )
            } else {
                // User custom theme from settings
                val bg = context.safeStorageContext.getProperBackgroundColor()
                val text = context.safeStorageContext.getProperTextColor()
                val primary = context.safeStorageContext.getProperPrimaryColor()
                val letterKey = if (bg == Color.BLACK) Color.parseColor("#222222") else bg.lightenColor()
                val letterKeyPressed = letterKey.lightenColor()
                val funcKey = letterKey.darkenColor(if (isDark) 2 else -2)
                val funcKeyPressed = funcKey.lightenColor()
                val enterKey = primary
                val enterKeyPressed = primary.lightenColor()
                val enterText = if (isDark) Color.BLACK else Color.WHITE
                val secondaryText = text.adjustAlpha(0.7f)
                val stroke = bg.lightenColor()

                return Material3Palette(
                    backgroundColor = bg,
                    letterKeyColor = letterKey,
                    letterKeyColorPressed = letterKeyPressed,
                    functionalKeyColor = funcKey,
                    functionalKeyColorPressed = funcKeyPressed,
                    enterKeyColor = enterKey,
                    enterKeyColorPressed = enterKeyPressed,
                    enterTextColor = enterText,
                    textColor = text,
                    secondaryTextColor = secondaryText,
                    accentColor = primary,
                    strokeColor = stroke,
                    isDark = isDark,
                    pillColor = bg
                )
            }
        }
    }
}

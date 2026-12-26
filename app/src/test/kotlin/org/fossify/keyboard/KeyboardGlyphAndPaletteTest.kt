package org.fossify.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.fossify.commons.helpers.FontHelper
import org.fossify.keyboard.extensions.config
import org.fossify.keyboard.helpers.Material3Palette
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.views.KeyboardRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardGlyphAndPaletteTest {

    @Test
    fun singleLetterGlyphs_shiftUpwardBy2dp_whileNumberLegendsAndKeyBoundsStayUnchanged() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val density = baseContext.resources.displayMetrics.density
        val keyboard = MyKeyboard(baseContext, R.xml.keys_letters_english_qwerty, 0)
        val keys = keyboard.mKeys.orEmpty()
        assertTrue(keys.isNotEmpty())

        val renderer = KeyboardRenderer(baseContext, View(baseContext))
        val keyTextSize = baseContext.resources.getDimension(R.dimen.keyboard_text_size)
        val labelTextSize = baseContext.resources.getDimension(R.dimen.label_text_size)
        val spaceTextSize = baseContext.resources.getDimension(R.dimen.space_bar_text_size)
        val topSmallSize = baseContext.resources.getDimension(R.dimen.small_text_size)
        val topMarginW = baseContext.resources.getDimension(R.dimen.top_small_number_margin_width)
        val topMarginH = baseContext.resources.getDimension(R.dimen.top_small_number_margin_height)

        renderer.updateTheme(
            textColor = Color.parseColor("#E0E0E0"),
            backgroundColor = Color.parseColor("#1F1F1F"),
            keyboardBackgroundColor = Color.parseColor("#1F1F1F"),
            primaryColor = Color.parseColor("#D0BCFF"),
            keyColor = Color.parseColor("#393939"),
            keyColorPressed = Color.parseColor("#4D4D4D"),
            showKeyBorders = false,
            keyBackground = null,
            keyTextSize = keyTextSize,
            labelTextSize = labelTextSize,
            spaceBarTextSize = spaceTextSize,
            topSmallNumberSize = topSmallSize,
            topSmallNumberMarginWidth = topMarginW,
            topSmallNumberMarginHeight = topMarginH
        )
        renderer.precompute(keys, keyboard, width = 1080, height = 600, isShifted = false)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = keyTextSize
            typeface = FontHelper.getTypeface(baseContext)
        }
        val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = topSmallSize
            typeface = FontHelper.getTypeface(baseContext)
        }

        val qIndex = keys.indexOfFirst { it.label.toString() == "q" }
        assertTrue(qIndex >= 0)
        val qKey = keys[qIndex]
        val qInfo = renderer.getRenderInfoForTest(qIndex)!!
        val expectedOpticalBaseline = qKey.y + (qKey.height / 2f) - ((paint.ascent() + paint.descent()) / 2f)
        assertEquals(keyTextSize, qInfo.labelTextSize, 0.01f)
        assertEquals(expectedOpticalBaseline, qInfo.labelY, 0.01f)

        // Key bounds unchanged
        assertEquals(qKey.x, qInfo.keyRect.left)
        assertEquals(qKey.y, qInfo.keyRect.top)
        assertEquals(qKey.x + qKey.width, qInfo.keyRect.right)
        assertEquals(qKey.y + qKey.height, qInfo.keyRect.bottom)

        // Upper-right number legend stays anchored at 10sp, ~3dp top, ~4dp right
        assertTrue(qInfo.hasTopNumber)
        assertEquals("1", qInfo.topNumber)
        assertEquals(10f * baseContext.resources.displayMetrics.scaledDensity, topSmallSize, 0.01f)
        assertEquals(3f * density, topMarginH, 0.01f)
        assertEquals(4f * density, topMarginW, 0.01f)
        assertTrue(qInfo.topNumberX > qKey.x + qKey.width * 0.5f)
        val legendBounds = android.graphics.Rect()
        smallPaint.getTextBounds("1", 0, 1, legendBounds)
        val expectedLegendY = if (legendBounds.top < 0) {
            qKey.y + topMarginH - legendBounds.top
        } else {
            qKey.y + topSmallSize * 0.72f + topMarginH
        }
        assertEquals(expectedLegendY, qInfo.topNumberY, 0.5f)

        // Non-letter punctuation key (".") keeps standard baseline formula
        val dotIndex = keys.indexOfFirst { it.label.toString() == "." }
        assertTrue(dotIndex >= 0)
        val dotKey = keys[dotIndex]
        val dotInfo = renderer.getRenderInfoForTest(dotIndex)!!
        val dotBaseline = dotKey.y + (dotKey.height / 2f) + ((keyTextSize - paint.descent()) / 2f)
        assertEquals(dotBaseline, dotInfo.labelY, 0.01f)

        // Uppercase shifted letter ("Q") also optically centers
        renderer.precompute(keys, keyboard, width = 1080, height = 600, isShifted = true)
        val qShiftedInfo = renderer.getRenderInfoForTest(qIndex)!!
        assertEquals("Q", qShiftedInfo.label)
        assertEquals(expectedOpticalBaseline, qShiftedInfo.labelY, 0.01f)
    }

    @Test
    fun darkModePalette_matchesExactReferenceColors() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val darkConfig = Configuration(baseContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val darkContext = baseContext.createConfigurationContext(darkConfig)
        darkContext.config.autoSyncMaterialYou = true

        val palette = Material3Palette.resolve(darkContext)
        assertTrue(palette.isDark)
        assertEquals(Color.parseColor("#1F1F1F"), palette.backgroundColor)
        assertEquals(Color.parseColor("#393939"), palette.letterKeyColor)
        assertEquals(Color.parseColor("#474747"), palette.functionalKeyColor)
        assertEquals(Color.parseColor("#E0E0E0"), palette.textColor)
        assertEquals(Color.parseColor("#E0E0E0"), palette.secondaryTextColor)
        assertEquals(Color.parseColor("#303030"), palette.pillColor)
        assertEquals(Color.parseColor("#4C4C4C"), palette.enterKeyColor)
        assertEquals(Color.parseColor("#5E5E5E"), palette.enterKeyColorPressed)
        assertEquals(Color.parseColor("#E8EAED"), palette.enterTextColor)
    }
}

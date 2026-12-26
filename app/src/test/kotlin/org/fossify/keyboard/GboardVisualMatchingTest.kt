package org.fossify.keyboard

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.fossify.keyboard.helpers.EMOJI_SPEC_FILE_PATH
import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.helpers.parseRawEmojiSpecsFile
import org.fossify.keyboard.helpers.searchEmojis
import org.fossify.keyboard.views.KeyboardRenderer
import org.fossify.keyboard.views.MyKeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GboardVisualMatchingTest {

    @Test
    fun toolbar_dimensionsAndFourEqualControlsPreserved() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = context.resources
        val density = res.displayMetrics.density

        assertEquals(45f * density, res.getDimension(R.dimen.toolbar_height), 0.5f)
        assertEquals(20f * density, res.getDimension(R.dimen.toolbar_icon_size), 0.5f)

        val root = LayoutInflater.from(context).inflate(R.layout.keyboard_view_keyboard, null)
        assertNotNull(root.findViewById<ImageView>(R.id.toolbar_expand_button))
        assertNotNull(root.findViewById<ImageView>(R.id.toolbar_emoji_button))
        assertNotNull(root.findViewById<ImageView>(R.id.pinned_clipboard_items))
        assertNotNull(root.findViewById<ImageView>(R.id.settings_cog))
        assertEquals(View.GONE, root.findViewById<View>(R.id.suggestions_holder).visibility)

        // Word suggestions use equal 1:1:1 weights
        val left = root.findViewById<TextView>(R.id.suggestion_left).layoutParams as android.widget.LinearLayout.LayoutParams
        val center = root.findViewById<TextView>(R.id.suggestion_center).layoutParams as android.widget.LinearLayout.LayoutParams
        val right = root.findViewById<TextView>(R.id.suggestion_right).layoutParams as android.widget.LinearLayout.LayoutParams
        assertEquals(1f, left.weight, 0.01f)
        assertEquals(1f, center.weight, 0.01f)
        assertEquals(1f, right.weight, 0.01f)
    }

    @Test
    fun emojiPanel_dimensionsColorsGridAndSentenceCaseHeadingsMatchSpec() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = context.resources
        val density = res.displayMetrics.density

        assertEquals(404f * density, res.getDimension(R.dimen.emoji_panel_total_height), 0.5f)
        assertEquals(40f * density, res.getDimension(R.dimen.emoji_nav_bar_height), 0.5f)
        assertEquals(40f * density, res.getDimension(R.dimen.emoji_nav_touch_size), 0.5f)
        assertEquals(48f * density, res.getDimension(R.dimen.emoji_item_size), 0.5f)
        assertEquals(33f * res.displayMetrics.scaledDensity, res.getDimension(R.dimen.emoji_text_size), 0.5f)
        assertEquals(16f * density, res.getDimension(R.dimen.emoji_category_item_size), 0.5f)
        assertEquals(30f * density, res.getDimension(R.dimen.emoji_category_indicator_size), 0.5f)
        assertEquals(12f * res.displayMetrics.scaledDensity, res.getDimension(R.dimen.emoji_category_text_size), 0.5f)
        assertEquals(8, MyKeyboardView.EMOJI_GRID_SPAN_COUNT)
        assertEquals(120L, MyKeyboardView.EMOJI_PANEL_FADE_DURATION_MS)

        assertEquals(Color.parseColor("#1A1A1A"), ContextCompat.getColor(context, R.color.emoji_panel_bg))
        assertEquals(Color.parseColor("#1A1A1A"), ContextCompat.getColor(context, R.color.emoji_nav_bg))
        assertEquals(Color.parseColor("#2F2F2F"), ContextCompat.getColor(context, R.color.emoji_search_bg))
        assertEquals(Color.parseColor("#F1F3F4"), ContextCompat.getColor(context, R.color.emoji_category_selected_bg))
        assertEquals(Color.parseColor("#202124"), ContextCompat.getColor(context, R.color.emoji_category_selected_icon))
        assertEquals(Color.parseColor("#9AA0A6"), ContextCompat.getColor(context, R.color.emoji_category_unselected_icon))
        assertEquals(Color.parseColor("#9AA0A6"), ContextCompat.getColor(context, R.color.emoji_section_heading))

        assertEquals("Recent emoji", context.getString(R.string.recently_used))
        assertEquals("Smileys and emotions", context.getString(R.string.smileys_and_emotions))

        val root = LayoutInflater.from(context).inflate(R.layout.keyboard_view_keyboard, null)
        // Large "Emojis" text heading removed
        assertNull(root.findViewById<View>(res.getIdentifier("emoji_palette_label", "id", context.packageName)))
        // Categories moved into top HorizontalScrollView
        assertNotNull(root.findViewById<View>(R.id.emoji_categories_scroll))
        assertNotNull(root.findViewById<View>(R.id.emoji_categories_strip))
        // Dedicated emoji search bar present and expanded bottom ABC/Delete bar hidden
        assertNotNull(root.findViewById<View>(R.id.emoji_search_bar))
        assertNotNull(root.findViewById<View>(R.id.emoji_search_strip_holder))
        assertEquals(View.GONE, root.findViewById<View>(R.id.emoji_palette_bottom_bar).visibility)

        // Heading is sentence case (isAllCaps == false)
        val heading = LayoutInflater.from(context).inflate(R.layout.item_emoji_category_title, null) as TextView
        assertEquals(false, heading.isAllCaps)

        // Category icon touch target is 40dp
        val parent = android.widget.LinearLayout(context)
        val catBtn = LayoutInflater.from(context).inflate(R.layout.item_emoji_category, parent, false) as ImageButton
        assertEquals(res.getDimensionPixelSize(R.dimen.emoji_nav_touch_size), catBtn.layoutParams.width)
        assertEquals(res.getDimensionPixelSize(R.dimen.emoji_nav_touch_size), catBtn.layoutParams.height)
    }

    @Test
    fun expandedEmojiHeightHelper_respects404dpTargetAndResponsiveMax() {
        // Normal phone: 404dp target, 24dp bottom nav inset, 800dp screen -> 380dp panel + 24dp inset = 404dp
        assertEquals(
            380,
            MyKeyboardView.computeExpandedEmojiPanelHeightPx(
                targetTotalHeightPx = 404,
                bottomNavInsetPx = 24,
                screenHeightPx = 800,
                minHeightPx = 291
            )
        )
        // Small screen: cap at 65% of screen height (600 * 0.65 = 390)
        assertEquals(
            390,
            MyKeyboardView.computeExpandedEmojiPanelHeightPx(
                targetTotalHeightPx = 404,
                bottomNavInsetPx = 0,
                screenHeightPx = 600,
                minHeightPx = 291
            )
        )
        // Very small screen: never shrink below minHeightPx
        assertEquals(
            291,
            MyKeyboardView.computeExpandedEmojiPanelHeightPx(
                targetTotalHeightPx = 404,
                bottomNavInsetPx = 200,
                screenHeightPx = 420,
                minHeightPx = 291
            )
        )
    }

    @Test
    fun keyPreviewPopup_is58dpCircleWithClampingAnd9dpGap() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = context.resources
        val density = res.displayMetrics.density

        assertEquals(58f * density, res.getDimension(R.dimen.key_popup_size), 0.5f)
        assertEquals(29f * density, res.getDimension(R.dimen.key_popup_corner_radius), 0.5f)
        assertEquals(23f * res.displayMetrics.scaledDensity, res.getDimension(R.dimen.key_popup_text_size), 0.5f)
        assertEquals(9f * density, res.getDimension(R.dimen.key_popup_gap), 0.5f)
        assertEquals(Color.parseColor("#393939"), ContextCompat.getColor(context, R.color.key_popup_bg))

        val out = RectF()
        // Middle key: centered, 9dp gap above key
        KeyboardRenderer.computePreviewBubbleRect(
            keyRect = Rect(150, 120, 180, 168),
            viewWidth = 360,
            popupSize = 58f,
            popupGap = 9f,
            edgePadding = 4f,
            outRect = out
        )
        assertEquals(58f, out.width(), 0.01f)
        assertEquals(58f, out.height(), 0.01f)
        assertEquals(165f, out.centerX(), 0.01f)
        assertEquals(111f, out.bottom, 0.01f)

        // Left edge key ("q"): clamped to edgePadding (4f)
        KeyboardRenderer.computePreviewBubbleRect(
            keyRect = Rect(4, 120, 35, 168),
            viewWidth = 360,
            popupSize = 58f,
            popupGap = 9f,
            edgePadding = 4f,
            outRect = out
        )
        assertEquals(4f, out.left, 0.01f)

        // Right edge key ("p"): clamped to viewWidth - edgePadding (356f)
        KeyboardRenderer.computePreviewBubbleRect(
            keyRect = Rect(325, 120, 356, 168),
            viewWidth = 360,
            popupSize = 58f,
            popupGap = 9f,
            edgePadding = 4f,
            outRect = out
        )
        assertEquals(356f, out.right, 0.01f)
    }

    @Test
    fun bottomActionKey_has22dpCenteredIconAndCommaKeyMatchesGboard() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = context.resources
        val keyboard = MyKeyboard(context, R.xml.keys_letters_english_qwerty, EditorInfo.IME_ACTION_SEARCH)
        val keys = keyboard.mKeys.orEmpty()

        // Bottom-row tools key uses comma to match Gboard while preserving popup keyboard
        val commaKey = keys.firstOrNull { it.label.toString() == "," }
        assertNotNull(commaKey)
        assertEquals(R.xml.popup_tools_with_emoji_key, commaKey!!.popupResId)

        val enterIdx = keys.indexOfFirst { it.code == MyKeyboard.KEYCODE_ENTER }
        assertTrue(enterIdx >= 0)
        val enterKey = keys[enterIdx]

        val renderer = KeyboardRenderer(context, View(context))
        renderer.precompute(keys, keyboard, width = keyboard.mMinWidth, height = keyboard.mHeight, isShifted = false)
        val info = renderer.getRenderInfoForTest(enterIdx)!!
        val expectedIconSize = res.getDimensionPixelSize(R.dimen.action_key_icon_size)

        assertEquals(22f * res.displayMetrics.density, expectedIconSize.toFloat(), 1f)
        assertEquals(expectedIconSize, info.iconBounds.width())
        assertEquals(expectedIconSize, info.iconBounds.height())
        assertEquals((enterKey.x + enterKey.width / 2f), info.iconBounds.exactCenterX(), 1f)
        assertEquals((enterKey.y + enterKey.height / 2f), info.iconBounds.exactCenterY(), 1f)
    }

    @Test
    fun symbolsAndCalculatorKeypad_matchGboardCurrenciesAndColumnAlignment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sym1 = MyKeyboard(context, R.xml.keys_symbols, EditorInfo.IME_ACTION_DONE)
        val sym2 = MyKeyboard(context, R.xml.keys_symbols_shift, EditorInfo.IME_ACTION_DONE)
        val calcPad = MyKeyboard(context, R.xml.keys_symbols_alt, EditorInfo.IME_ACTION_DONE)

        // Symbol page 1 row 2 matches @ # £ _ & - + ( ) /
        val sym1Row2Y = sym1.mKeys.orEmpty().map { it.y }.distinct().sorted()[1]
        val sym1Row2 = sym1.mKeys.orEmpty().filter { it.y == sym1Row2Y }.sortedBy { it.x }.map { it.label.toString() }
        assertEquals(listOf("@", "#", "£", "_", "&", "-", "+", "(", ")", "/"), sym1Row2)

        // Symbol page 2 retains $ so no currency symbol is lost
        assertTrue(sym2.mKeys.orEmpty().any { it.label.toString() == "$" })

        // Calculator keypad aligns 1/4/7 columns vertically across rows 0..2
        val calcKeys = calcPad.mKeys.orEmpty()
        val row0One = calcKeys.first { it.label.toString() == "1" }
        val row1Four = calcKeys.first { it.label.toString() == "4" }
        val row2Seven = calcKeys.first { it.label.toString() == "7" }
        assertEquals(row0One.x, row1Four.x)
        assertEquals(row1Four.x, row2Seven.x)
        assertFalse(calcPad.isNumberPad)
    }

    @Test
    fun emojiSearch_findsMatchesByUnicodeNameAndAlias() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val allEmojis = parseRawEmojiSpecsFile(context, EMOJI_SPEC_FILE_PATH)
        assertTrue(allEmojis.isNotEmpty())

        assertTrue(searchEmojis(allEmojis, "fire").any { it.emoji == "\uD83D\uDD25" })
        assertTrue(searchEmojis(allEmojis, "heart").any { it.emoji.contains("\u2764") || it.emoji.contains("\uD83D\uDC99") })
        assertTrue(searchEmojis(allEmojis, "smile").isNotEmpty())
        assertTrue(searchEmojis(allEmojis, "zzzz_no_such_emoji_xyz").isEmpty())
    }
}

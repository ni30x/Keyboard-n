package org.fossify.keyboard.helpers

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.content.res.TypedArray
import android.content.res.XmlResourceParser
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.util.Xml
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.EditorInfo.IME_ACTION_NONE
import androidx.annotation.XmlRes
import org.fossify.keyboard.R
import org.fossify.keyboard.extensions.config
import kotlin.math.roundToInt

/**
 * Loads an XML description of a keyboard and stores the attributes of the keys. A keyboard consists of rows of keys.
 * @attr ref android.R.styleable#Keyboard_keyWidth
 * @attr ref android.R.styleable#Keyboard_horizontalGap
 */
class MyKeyboard {
    /** Horizontal gap default for all rows  */
    private var mDefaultHorizontalGap = 0

    /** Default key width  */
    private var mDefaultWidth = 0

    /** Default key height  */
    private var mDefaultHeight = 0

    /** Multiplier for the keyboard height */
    var mKeyboardHeightMultiplier: Float = 1F

    /** Is the keyboard in the shifted state  */
    var mShiftState = ShiftState.OFF

    /** Total height of the keyboard, including the padding and keys  */
    var mHeight = 0

    /** Total width of the keyboard, including left side gaps and keys, but not any gaps on the right side. */
    var mMinWidth = 0

    /** List of keys in this keyboard  */
    var mKeys: MutableList<Key>? = null

    /** Width of the screen available to fit the keyboard  */
    private var mDisplayWidth = 0

    /** What icon should we show at Enter key  */
    private var mEnterKeyType = IME_ACTION_NONE

    /** Keyboard rows  */
    private val mRows = ArrayList<Row?>()

    /** Whether this keyboard is a numeric/phone pad layout */
    var isNumberPad = false

    /** Whether this keyboard is the calculator/symbols-alt keypad layout */
    var isCalculatorPad = false

    /** Unified rounded panel bounds for the stacked (+, -, *, /) left operator column on calculator pad */
    val calcOpPanelBounds = Rect()

    companion object {
        private const val TAG_KEYBOARD = "Keyboard"
        private const val TAG_ROW = "Row"
        private const val TAG_KEY = "Key"
        private const val EDGE_LEFT = 0x01
        private const val EDGE_RIGHT = 0x02
        private val DIGITS_REGEX = Regex("\\d+")
        const val KEYCODE_SHIFT = -1
        const val KEYCODE_MODE_CHANGE = -2
        const val KEYCODE_SYMBOLS_MODE_CHANGE = -3
        const val KEYCODE_ENTER = -4
        const val KEYCODE_DELETE = -5
        const val KEYCODE_SPACE = 32
        const val KEYCODE_EMOJI_OR_LANGUAGE = -6
        const val KEYCODE_POPUP_EMOJI = -7
        const val KEYCODE_POPUP_SETTINGS = -8

        // Key roles for special keys
        const val KEY_ROLE_TOOLS = "tools"
        const val KEY_ROLE_CALC_OP = "calc_op"

        // Gboard layout geometry constants (dp)
        const val KEY_HEIGHT_DP = 47.7f
        const val BOTTOM_KEY_HEIGHT_DP = 48.3f
        const val ROW_GAP_DP = 11.3f
        const val ROW_PITCH_DP = 59f
        const val TOP_PADDING_DP = 10f
        const val GAP_BELOW_ROW4_DP = 10.7f
        const val KEY_SIDE_PADDING_DP = 4.5f
        const val KEY_INSET_H_DP = 2.7f
        const val KEY_GAP_H_DP = 5.4f
        const val TOOLBAR_H_DP = 44f
        const val BOTTOM_STRIP_H_DP = 0f
        const val TOTAL_KEYBOARD_H_DP = 338f
        const val CORNER_RADIUS_DP = 8f

        fun getDimensionOrFraction(a: TypedArray, index: Int, base: Int, defValue: Int): Int {
            val value = a.peekValue(index) ?: return defValue
            return when (value.type) {
                TypedValue.TYPE_DIMENSION -> a.getDimensionPixelOffset(index, defValue)
                TypedValue.TYPE_FRACTION -> Math.round(a.getFraction(index, base, base, defValue.toFloat()))
                else -> defValue
            }
        }

        fun getPresetHeightPercentage(preset: Int): Int {
            return when (preset) {
                0 -> 70
                1 -> 80
                2 -> 90
                3 -> 100
                4 -> 120
                5 -> 140
                6 -> 160
                else -> 100
            }
        }
    }

    /**
     * Container for keys in the keyboard. All keys in a row are at the same Y-coordinate. Some of the key size defaults can be overridden per row from
     * what the [MyKeyboard] defines.
     * @attr ref android.R.styleable#Keyboard_keyWidth
     * @attr ref android.R.styleable#Keyboard_horizontalGap
     */
    class Row {
        /** Default width of a key in this row.  */
        var defaultWidth = 0

        /** Default height of a key in this row.  */
        var defaultHeight = 0

        /** Default horizontal gap between keys in this row.  */
        var defaultHorizontalGap = 0

        var mKeys = ArrayList<Key>()

        var parent: MyKeyboard

        var isNumbersRow: Boolean = false

        constructor(parent: MyKeyboard) {
            this.parent = parent
        }

        constructor(res: Resources, parent: MyKeyboard, parser: XmlResourceParser?) {
            this.parent = parent
            val a = res.obtainAttributes(Xml.asAttributeSet(parser), R.styleable.MyKeyboard)
            defaultWidth = getDimensionOrFraction(a, R.styleable.MyKeyboard_keyWidth, parent.mDisplayWidth, parent.mDefaultWidth)
            defaultHeight = (res.getDimension(R.dimen.key_height) * this.parent.mKeyboardHeightMultiplier).roundToInt()
            defaultHorizontalGap = getDimensionOrFraction(a, R.styleable.MyKeyboard_horizontalGap, parent.mDisplayWidth, parent.mDefaultHorizontalGap)
            isNumbersRow = a.getBoolean(R.styleable.MyKeyboard_isNumbersRow, false)
            a.recycle()
        }
    }

    /**
     * Class for describing the position and characteristics of a single key in the keyboard.
     *
     * @attr ref android.R.styleable#Keyboard_keyWidth
     * @attr ref android.R.styleable#Keyboard_keyHeight
     * @attr ref android.R.styleable#Keyboard_horizontalGap
     * @attr ref android.R.styleable#Keyboard_Key_codes
     * @attr ref android.R.styleable#Keyboard_Key_keyIcon
     * @attr ref android.R.styleable#Keyboard_Key_keyLabel
     * @attr ref android.R.styleable#Keyboard_Key_isRepeatable
     * @attr ref android.R.styleable#Keyboard_Key_popupKeyboard
     * @attr ref android.R.styleable#Keyboard_Key_popupCharacters
     * @attr ref android.R.styleable#Keyboard_Key_keyEdgeFlags
     */
    class Key(parent: Row) {
        /** Key code that this key generates.  */
        var code = 0

        /** Label to display  */
        var label: CharSequence = ""

        /** First row of letters can also be used for inserting numbers by long pressing them, show those numbers  */
        var topSmallNumber: String = ""

        /** Sublabel to display next to the primary label (e.g. "ABC" for "2") */
        var keySublabel: String = ""

        /** Icon to display instead of a label. Icon takes precedence over a label  */
        var icon: Drawable? = null

        /** Icon to display top left of an icon.*/
        var secondaryIcon: Drawable? = null

        /** Width of the key, not including the gap  */
        var width: Int

        /** Height of the key, not including the gap  */
        var height: Int

        /** The horizontal gap before this key  */
        var gap: Int

        /** X coordinate of the key in the keyboard layout  */
        var x = 0

        /** Y coordinate of the key in the keyboard layout  */
        var y = 0

        /** The current pressed state of this key  */
        var pressed = false

        /** Focused state, used after long pressing a key and swiping to alternative keys  */
        var focused = false

        /** Popup characters showing after long pressing the key  */
        var popupCharacters: CharSequence? = null

        /** Role identifier for special keys (e.g., "tools" for the tools popup host key) */
        var role: String? = null

        /**
         * Flags that specify the anchoring to edges of the keyboard for detecting touch events that are just out of the boundary of the key.
         * This is a bit mask of [MyKeyboard.EDGE_LEFT], [MyKeyboard.EDGE_RIGHT].
         */
        private var edgeFlags = 0

        /** The keyboard that this key belongs to  */
        private val keyboard = parent.parent

        /** If this key pops up a mini keyboard, this is the resource id for the XML layout for that keyboard.  */
        var popupResId = 0

        /** Whether this key repeats itself when held down  */
        var repeatable = false

        /** Create a key with the given top-left coordinate and extract its attributes from the XML parser.
         * @param res resources associated with the caller's context
         * @param parent the row that this key belongs to. The row must already be attached to a [MyKeyboard].
         * @param x the x coordinate of the top-left
         * @param y the y coordinate of the top-left
         * @param parser the XML parser containing the attributes for this key
         */
        constructor(res: Resources, parent: Row, x: Int, y: Int, parser: XmlResourceParser?) : this(parent) {
            this.x = x
            this.y = y
            var a = res.obtainAttributes(Xml.asAttributeSet(parser), R.styleable.MyKeyboard)
            width = getDimensionOrFraction(a, R.styleable.MyKeyboard_keyWidth, keyboard.mDisplayWidth, parent.defaultWidth)
            height = parent.defaultHeight
            gap = getDimensionOrFraction(a, R.styleable.MyKeyboard_horizontalGap, keyboard.mDisplayWidth, parent.defaultHorizontalGap)
            this.x += gap

            a.recycle()
            a = res.obtainAttributes(Xml.asAttributeSet(parser), R.styleable.MyKeyboard_Key)

            label = a.getText(R.styleable.MyKeyboard_Key_keyLabel) ?: ""
            code = a.getInt(R.styleable.MyKeyboard_Key_code, 0)

            if (label.isNotEmpty() && code == 0) {
                code = label[0].code
            }

            popupCharacters = a.getText(R.styleable.MyKeyboard_Key_popupCharacters)
            popupResId = a.getResourceId(R.styleable.MyKeyboard_Key_popupKeyboard, 0)
            repeatable = a.getBoolean(R.styleable.MyKeyboard_Key_isRepeatable, false)
            if (code == KEYCODE_SPACE) {
                repeatable = false
            }
            edgeFlags = a.getInt(R.styleable.MyKeyboard_Key_keyEdgeFlags, 0)
            icon = a.getDrawable(R.styleable.MyKeyboard_Key_keyIcon)
            icon?.setBounds(0, 0, icon!!.intrinsicWidth, icon!!.intrinsicHeight)

            secondaryIcon = a.getDrawable(R.styleable.MyKeyboard_Key_secondaryKeyIcon)
            secondaryIcon?.setBounds(0, 0, secondaryIcon!!.intrinsicWidth, secondaryIcon!!.intrinsicHeight)

            topSmallNumber = a.getString(R.styleable.MyKeyboard_Key_topSmallNumber) ?: ""
            keySublabel = a.getString(R.styleable.MyKeyboard_Key_keySublabel) ?: ""
            role = a.getString(R.styleable.MyKeyboard_Key_keyRole)

            a.recycle()
        }

        /**
         * Content description for talkback functional
         */
        fun getContentDescription(context: Context): CharSequence {
            return when (code) {
                KEYCODE_SHIFT -> context.getString(R.string.keycode_shift)
                KEYCODE_MODE_CHANGE -> context.getString(R.string.keycode_mode_change)
                KEYCODE_SYMBOLS_MODE_CHANGE -> context.getString(R.string.keycode_mode_change)
                KEYCODE_ENTER -> context.getString(R.string.keycode_enter)
                KEYCODE_DELETE -> context.getString(R.string.keycode_delete)
                KEYCODE_SPACE -> context.getString(R.string.keycode_space)
                KEYCODE_EMOJI_OR_LANGUAGE -> context.getString(
                    if (context.config.showEmojiKey) R.string.emojis else R.string.keyboard_language
                )
                else -> label
            }
        }

        /** Create an empty key with no attributes.  */
        init {
            height = parent.defaultHeight
            width = parent.defaultWidth
            gap = parent.defaultHorizontalGap
        }

        /**
         * Detects if a point falls inside this key.
         * @param x the x-coordinate of the point
         * @param y the y-coordinate of the point
         * @return whether or not the point falls inside the key. If the key is attached to an edge, it will assume that all points between the key and
         * the edge are considered to be inside the key.
         */
        fun isInside(x: Int, y: Int): Boolean {
            val leftEdge = edgeFlags and EDGE_LEFT > 0
            val rightEdge = edgeFlags and EDGE_RIGHT > 0
            return ((x >= this.x || leftEdge && x <= this.x + width) && (x < this.x + width || rightEdge && x >= this.x) && (y >= this.y && y <= this.y + height) && (y < this.y + height && y >= this.y))
        }
    }

    internal constructor()

    /**
     * Creates a keyboard from the given xml key layout file. Weeds out rows that have a keyboard mode defined but don't match the specified mode.
     * @param context the application or service context
     * @param xmlLayoutResId the resource file that contains the keyboard layout and keys.
     * @param enterKeyType determines what icon should we show on Enter key
     */
    constructor(context: Context, @XmlRes xmlLayoutResId: Int, enterKeyType: Int) {
        mDisplayWidth = context.resources.displayMetrics.widthPixels
        mDefaultHorizontalGap = 0
        mDefaultWidth = mDisplayWidth / 10
        mDefaultHeight = mDefaultWidth
        mKeyboardHeightMultiplier = getKeyboardHeightMultiplier(getPresetHeightPercentage(context.config.keyboardHeightPreset))
        mKeys = ArrayList()
        mEnterKeyType = enterKeyType
        loadKeyboard(context, context.resources.getXml(xmlLayoutResId))
    }

    /**
     * Creates a blank keyboard from the given resource file and populates it with the specified characters in left-to-right, top-to-bottom fashion,
     * using the specified number of columns. If the specified number of columns is -1, then the keyboard will fit as many keys as possible in each row.
     * @param context the application or service context
     * @param layoutTemplateResId the layout template file, containing no keys.
     * @param characters the list of characters to display on the keyboard. One key will be created for each character.
     * @param keyWidth the width of the popup key, make sure it is the same as the key itself
     */
    constructor(context: Context, layoutTemplateResId: Int, characters: CharSequence, keyWidth: Int) : this(context, layoutTemplateResId, 0) {
        var x = 0
        var y = 0
        var column = 0
        mMinWidth = 0
        val row = Row(this)
        row.defaultHeight = mDefaultHeight
        row.defaultWidth = keyWidth
        row.defaultHorizontalGap = mDefaultHorizontalGap
        mKeyboardHeightMultiplier = getKeyboardHeightMultiplier(getPresetHeightPercentage(context.config.keyboardHeightPreset))

        characters.forEach { character ->
            val key = Key(row)
            if (column >= MAX_KEYS_PER_MINI_ROW) {
                column = 0
                x = 0
                y += mDefaultHeight
                mRows.add(row)
                row.mKeys.clear()
            }

            key.x = x
            key.y = y
            key.label = character.toString()
            key.code = character.code
            column++
            x += key.width + key.gap
            mKeys!!.add(key)
            row.mKeys.add(key)
            if (x > mMinWidth) {
                mMinWidth = x
            }
        }
        mHeight = y + mDefaultHeight
        mRows.add(row)
    }

    fun setShifted(shiftState: ShiftState): Boolean {
        if (this.mShiftState != shiftState) {
            this.mShiftState = shiftState
            return true
        }
        return false
    }

    private fun createRowFromXml(res: Resources, parser: XmlResourceParser?): Row {
        return Row(res, this, parser)
    }

    private fun createKeyFromXml(res: Resources, parent: Row, x: Int, y: Int, parser: XmlResourceParser?): Key {
        return Key(res, parent, x, y, parser)
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun loadKeyboard(context: Context, parser: XmlResourceParser) {
        var inKey = false
        var inRow = false
        var row = 0
        var x = 0
        var y = 0
        var key: Key? = null
        var currentRow: Row? = null
        val res = context.resources
        try {
            var event: Int
            while (parser.next().also { event = it } != XmlResourceParser.END_DOCUMENT) {
                if (event == XmlResourceParser.START_TAG) {
                    when (parser.name) {
                        TAG_ROW -> {
                            currentRow = createRowFromXml(res, parser)
                            if (currentRow.isNumbersRow && !context.config.showNumbersRow) {
                                continue
                            }
                            inRow = true
                            x = 0
                            mRows.add(currentRow)
                        }

                        TAG_KEY -> {
                            if (currentRow?.isNumbersRow == true && !context.config.showNumbersRow) {
                                continue
                            }
                            inKey = true
                            key = createKeyFromXml(res, currentRow!!, x, y, parser)
                            if (context.config.showNumbersRow) {
                                // Removes numbers (i.e 0-9) from the popupCharacters if numbers row is enabled
                                key.apply {
                                    val hadPopupCharacters = popupCharacters != null
                                    popupCharacters = popupCharacters?.replace(DIGITS_REGEX, "")
                                    if (hadPopupCharacters && popupCharacters.isNullOrEmpty()) {
                                        popupResId = 0
                                    }
                                }

                            }
                            mKeys!!.add(key)
                            if (key.code == KEYCODE_ENTER) {
                                val enterResourceId = when (mEnterKeyType) {
                                    EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search_vector
                                    EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_tab_next_vector
                                    EditorInfo.IME_ACTION_GO -> R.drawable.ic_arrow_right_vector
                                    EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send_vector
                                    else -> R.drawable.ic_enter_vector
                                }
                                key.icon = context.resources.getDrawable(enterResourceId, context.theme)
                            }
                            currentRow.mKeys.add(key)
                        }

                        TAG_KEYBOARD -> {
                            parseKeyboardAttributes(res, parser)
                        }
                    }
                } else if (event == XmlResourceParser.END_TAG) {
                    if (inKey) {
                        inKey = false
                        x += key!!.gap + key.width
                        if (x > mMinWidth) {
                            mMinWidth = x
                        }
                    } else if (inRow) {
                        inRow = false
                        y += currentRow!!.defaultHeight
                        row++
                    }
                }
            }
        } catch (e: Exception) {
        }
        mHeight = y
        applyGboardLayout(context)
    }

    internal data class GboardLayoutParams(
        val keyHeight: Int,
        val bottomKeyHeight: Int,
        val rowPitch: Int,
        val topPadding: Int,
        val gapBelowRow4: Int,
        val sideMargin: Int,
        val visibleGap: Int
    )

    internal fun applyGboardLayout(context: Context) {
        if (mRows.isEmpty() || mKeys.isNullOrEmpty()) return
        val activeRows = mRows.filterNotNull().filter { it.mKeys.isNotEmpty() }
        if (activeRows.isEmpty()) return

        val scale = mDisplayWidth / 1080f
        val allKeys = mKeys ?: return

        val digits = setOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9")
        isNumberPad = activeRows.size in 4..5 && activeRows.all { it.mKeys.size in 3..4 } &&
            allKeys.count { it.label.trim() in digits } >= 10

        if (isNumberPad) {
            val numpadCols = activeRows.maxOfOrNull { it.mKeys.size } ?: 4
            val numpadMargin = (14f * scale).roundToInt()
            val numpadGapX = (16f * scale).roundToInt()
            val numpadGapY = (16f * scale * mKeyboardHeightMultiplier).roundToInt()
            val numpadKeyWidth = ((mDisplayWidth - 2 * numpadMargin - (numpadCols - 1) * numpadGapX) / numpadCols.toFloat()).roundToInt()
            val numpadKeyHeight = (142f * scale * mKeyboardHeightMultiplier).roundToInt()
            val numpadTopPadding = (16f * scale * mKeyboardHeightMultiplier).roundToInt()

            for ((rowIndex, row) in activeRows.withIndex()) {
                val keys = row.mKeys
                if (keys.isEmpty()) continue
                row.defaultHeight = numpadKeyHeight

                val rowY = numpadTopPadding + rowIndex * (numpadKeyHeight + numpadGapY)
                var curX = numpadMargin
                for ((keyIndex, key) in keys.withIndex()) {
                    key.x = curX
                    key.y = rowY
                    key.width = numpadKeyWidth
                    key.height = numpadKeyHeight
                    key.gap = if (keyIndex == 0) numpadMargin else numpadGapX
                    curX += numpadKeyWidth + numpadGapX
                }
            }

            mDefaultWidth = numpadKeyWidth
            mDefaultHeight = numpadKeyHeight
            mDefaultHorizontalGap = numpadGapX
            mMinWidth = mDisplayWidth
            mHeight = (numpadTopPadding * 2 + 4 * numpadKeyHeight + 3 * numpadGapY)
            return
        }

        val opKeys = allKeys.filter { it.role == KEY_ROLE_CALC_OP }
        isCalculatorPad = activeRows.size == 4 &&
            opKeys.size == 4 &&
            allKeys.count { it.label.trim() in digits } >= 10 &&
            allKeys.any { it.label.trim() == "=" || it.label.trim() == "%" }

        if (isCalculatorPad) {
            val res = context.resources
            val density = res.displayMetrics.density
            // Gboard calculator keypad vertical metrics (matches total 4-row height within ~0.5dp)
            val calcRowHeight = (53.3f * density * mKeyboardHeightMultiplier).roundToInt()
            val calcBottomHeight = (47.6f * density * mKeyboardHeightMultiplier).roundToInt()
            val calcRowGap = (5.7f * density * mKeyboardHeightMultiplier).roundToInt()
            val calcRowPitch = calcRowHeight + calcRowGap
            val topPadding = (res.getDimension(R.dimen.keyboard_top_padding) * mKeyboardHeightMultiplier).roundToInt()
            val gapBelowRow4 = (res.getDimension(R.dimen.gap_below_row4) * mKeyboardHeightMultiplier).roundToInt()
            val sideMargin = minOf(
                (4.2f * density).roundToInt(),
                (mDisplayWidth * 0.012f).roundToInt()
            ).coerceAtLeast(1)
            val visibleGap = minOf(
                (5.0f * density).roundToInt(),
                (mDisplayWidth * 0.014f).roundToInt()
            ).coerceAtLeast(1)

            // 5-column master grid: [op 14.6%] [col1 23.6%] [col2 23.6%] [col3 23.6%] [right 14.6%]
            val colWeights = floatArrayOf(0.146f, 0.236f, 0.236f, 0.236f, 0.146f)
            val gridUsableW = (mDisplayWidth - 2 * sideMargin - 4 * visibleGap).coerceAtLeast(5)
            val colLefts = IntArray(5)
            val colRights = IntArray(5)
            var cx = sideMargin.toFloat()
            for (c in 0 until 5) {
                val cw = gridUsableW * colWeights[c]
                colLefts[c] = cx.roundToInt()
                colRights[c] = if (c == 4) mDisplayWidth - sideMargin else (cx + cw).roundToInt()
                cx += cw + visibleGap
            }

            // Unified vertical operator panel (+, -, *, /) spanning Rows 0..2
            val opPanelTop = topPadding
            val opPanelBottom = topPadding + 2 * calcRowPitch + calcRowHeight
            calcOpPanelBounds.set(colLefts[0], opPanelTop, colRights[0], opPanelBottom)
            val opTotalHeight = (opPanelBottom - opPanelTop).coerceAtLeast(4)
            for ((idx, opKey) in opKeys.withIndex()) {
                val sliceTop = opPanelTop + (idx * opTotalHeight) / 4
                val sliceBottom = if (idx == opKeys.lastIndex) opPanelBottom else opPanelTop + ((idx + 1) * opTotalHeight) / 4
                opKey.x = colLefts[0]
                opKey.width = (colRights[0] - colLefts[0]).coerceAtLeast(1)
                opKey.y = sliceTop
                opKey.height = (sliceBottom - sliceTop).coerceAtLeast(1)
                opKey.gap = sideMargin
            }

            // Rows 0..2 main keys mapped to columns 1..4 (digits + %, space, backspace)
            for (rowIndex in 0..2) {
                val row = activeRows[rowIndex]
                row.defaultHeight = calcRowHeight
                val rowY = topPadding + rowIndex * calcRowPitch
                val mainKeys = row.mKeys.filter { it.role != KEY_ROLE_CALC_OP }
                for ((i, key) in mainKeys.withIndex()) {
                    val col = (i + 1).coerceAtMost(4)
                    key.x = colLefts[col]
                    key.width = (colRights[col] - colLefts[col]).coerceAtLeast(1)
                    key.y = rowY
                    key.height = calcRowHeight
                    key.gap = visibleGap
                }
            }

            // Row 3 (bottom row) locked strictly to master columns above:
            // [ABC = col0] [, + !?# = col1 (9.9 : 13.7)] [0 = col2] [= + . = col3 (13.7 : 9.9)] [Enter = col4]
            val bottomRow = activeRows[3]
            bottomRow.defaultHeight = calcBottomHeight
            val bottomY = opPanelBottom + calcRowGap
            val bKeys = bottomRow.mKeys
            if (bKeys.size == 7) {
                val col1InnerW = (colRights[1] - colLefts[1] - visibleGap).coerceAtLeast(2)
                val commaW = (col1InnerW * (9.9f / 23.6f)).roundToInt().coerceAtLeast(1)
                val col3InnerW = (colRights[3] - colLefts[3] - visibleGap).coerceAtLeast(2)
                val eqW = (col3InnerW * (13.7f / 23.6f)).roundToInt().coerceAtLeast(1)

                val bounds = arrayOf(
                    colLefts[0] to colRights[0],                                       // ABC
                    colLefts[1] to (colLefts[1] + commaW),                             // ,
                    (colLefts[1] + commaW + visibleGap) to colRights[1],               // !?#
                    colLefts[2] to colRights[2],                                       // 0
                    colLefts[3] to (colLefts[3] + eqW),                                // =
                    (colLefts[3] + eqW + visibleGap) to colRights[3],                  // .
                    colLefts[4] to colRights[4]                                        // Enter
                )
                for (i in 0..6) {
                    val key = bKeys[i]
                    val (l, r) = bounds[i]
                    key.x = l
                    key.width = (r - l).coerceAtLeast(1)
                    key.y = bottomY
                    key.height = calcBottomHeight
                    key.gap = if (i == 0) sideMargin else visibleGap
                }
            }

            mDefaultWidth = (colRights[1] - colLefts[1]).coerceAtLeast(1)
            mDefaultHeight = calcRowHeight
            mDefaultHorizontalGap = visibleGap
            mMinWidth = mDisplayWidth
            mHeight = bottomY + calcBottomHeight + gapBelowRow4
            return
        }

        val res = context.resources
        val keyHeight = (res.getDimension(R.dimen.key_height) * mKeyboardHeightMultiplier).roundToInt()
        val bottomKeyHeight = (res.getDimension(R.dimen.bottom_key_height) * mKeyboardHeightMultiplier).roundToInt()
        val rowPitch = (res.getDimension(R.dimen.row_pitch) * mKeyboardHeightMultiplier).roundToInt()
        val topPadding = (res.getDimension(R.dimen.keyboard_top_padding) * mKeyboardHeightMultiplier).roundToInt()
        val gapBelowRow4 = (res.getDimension(R.dimen.gap_below_row4) * mKeyboardHeightMultiplier).roundToInt()

        val sideMargin = minOf(
            res.getDimension(R.dimen.keyboard_side_padding).roundToInt(),
            (mDisplayWidth * 0.015f).roundToInt()
        ).coerceAtLeast(1)
        val visibleGap = minOf(
            res.getDimension(R.dimen.key_gap_horizontal).roundToInt(),
            (mDisplayWidth * 0.016f).roundToInt()
        ).coerceAtLeast(1)

        applyGboardMetrics(
            activeRows = activeRows,
            displayWidth = mDisplayWidth,
            params = GboardLayoutParams(
                keyHeight = keyHeight,
                bottomKeyHeight = bottomKeyHeight,
                rowPitch = rowPitch,
                topPadding = topPadding,
                gapBelowRow4 = gapBelowRow4,
                sideMargin = sideMargin,
                visibleGap = visibleGap
            )
        )
    }

    internal fun applyGboardMetrics(
        activeRows: List<Row>,
        displayWidth: Int,
        params: GboardLayoutParams
    ) {
        if (activeRows.isEmpty() || displayWidth <= 0) return

        val sideMargin = params.sideMargin.coerceAtLeast(0)
        val visibleGap = params.visibleGap.coerceAtLeast(1)
        val usableWidth = (displayWidth - 2 * sideMargin).coerceAtLeast(10)
        val normalKeyWidthF = (usableWidth - 9f * visibleGap) / 10f
        val normalKeyWidth = normalKeyWidthF.roundToInt().coerceAtLeast(1)

        // Standard Shift & Backspace / ?123 & Enter widths derived from 7-middle-key Row 3
        val remainingEdges7 = (usableWidth - 7f * normalKeyWidthF - 8f * visibleGap).coerceAtLeast(normalKeyWidthF * 2f)
        val standardShiftWidth = (remainingEdges7 / 2f).toInt().coerceAtLeast(1)
        val standardZStart = sideMargin + standardShiftWidth + visibleGap
        val standardMEnd = (standardZStart + 7f * normalKeyWidthF + 6f * visibleGap).roundToInt()
        val standardBackspaceWidth = ((displayWidth - sideMargin) - (standardMEnd + visibleGap))
            .coerceAtLeast(standardShiftWidth)

        var maxBottomY = params.topPadding
        for ((rowIndex, row) in activeRows.withIndex()) {
            val keys = row.mKeys
            if (keys.isEmpty()) continue
            val hasSpace = keys.any { it.code == KEYCODE_SPACE }
            val hasShiftOrDelete = keys.any { it.code == KEYCODE_SHIFT || it.code == KEYCODE_DELETE }
            val rowHeight = if (hasSpace) params.bottomKeyHeight else params.keyHeight
            row.defaultHeight = rowHeight
            val rowY = params.topPadding + rowIndex * params.rowPitch
            if (rowY + rowHeight > maxBottomY) {
                maxBottomY = rowY + rowHeight
            }

            when {
                // Row 4 (Bottom Spacebar row): ?123 matches Shift, Period/@/Emoji match normal keys, Enter matches Backspace, Space fills middle
                hasSpace -> {
                    val spaceIndex = keys.indexOfFirst { it.code == KEYCODE_SPACE }
                    val keysBeforeSpace = keys.subList(0, spaceIndex)
                    val keysAfterSpace = keys.subList(spaceIndex + 1, keys.size)

                    var leftCurX = sideMargin
                    for ((idx, key) in keysBeforeSpace.withIndex()) {
                        val isLeftEdgeModeKey = idx == 0 && (
                            key.code == KEYCODE_MODE_CHANGE || key.code == KEYCODE_SYMBOLS_MODE_CHANGE
                        )
                        val keyW = if (isLeftEdgeModeKey) standardShiftWidth else normalKeyWidth
                        key.x = leftCurX
                        key.width = keyW
                        key.y = rowY
                        key.height = rowHeight
                        key.gap = if (idx == 0) sideMargin else visibleGap
                        leftCurX += keyW + visibleGap
                    }

                    var rightBoundary = displayWidth - sideMargin
                    for (idx in keysAfterSpace.indices.reversed()) {
                        val key = keysAfterSpace[idx]
                        val keyW = if (idx == keysAfterSpace.lastIndex && key.code == KEYCODE_ENTER) {
                            standardBackspaceWidth
                        } else {
                            normalKeyWidth
                        }
                        val keyLeft = rightBoundary - keyW
                        key.x = keyLeft
                        key.width = keyW
                        key.y = rowY
                        key.height = rowHeight
                        key.gap = visibleGap
                        rightBoundary = keyLeft - visibleGap
                    }

                    val spaceKey = keys[spaceIndex]
                    val spaceLeft = leftCurX
                    val spaceRight = if (keysAfterSpace.isEmpty()) displayWidth - sideMargin else rightBoundary
                    spaceKey.x = spaceLeft
                    spaceKey.width = (spaceRight - spaceLeft).coerceAtLeast(1)
                    spaceKey.y = rowY
                    spaceKey.height = rowHeight
                    spaceKey.gap = if (keysBeforeSpace.isEmpty()) sideMargin else visibleGap
                }

                // Row 3: Shift + middle keys + Backspace
                hasShiftOrDelete && keys.size > 2 -> {
                    val middleCount = keys.size - 2
                    val remainingForEdges = usableWidth - middleCount * normalKeyWidthF - (middleCount + 1) * visibleGap
                    val (leftEdgeW, middleKeyW) = if (middleCount == 7) {
                        standardShiftWidth to normalKeyWidthF
                    } else if (remainingForEdges / 2f >= 1.15f * normalKeyWidthF) {
                        (remainingForEdges / 2f).toInt() to normalKeyWidthF
                    } else {
                        val edgeW = (1.35f * normalKeyWidthF).roundToInt().coerceAtLeast(1)
                        val midW = ((usableWidth - 2f * edgeW - (middleCount + 1) * visibleGap) / middleCount.toFloat())
                            .coerceAtLeast(1f)
                        edgeW to midW
                    }

                    val firstKey = keys.first()
                    firstKey.x = sideMargin
                    firstKey.width = leftEdgeW
                    firstKey.height = rowHeight
                    firstKey.gap = sideMargin
                    firstKey.y = rowY

                    var curX = (sideMargin + leftEdgeW + visibleGap).toFloat()
                    for (i in 1 until keys.size - 1) {
                        val key = keys[i]
                        val left = curX.roundToInt()
                        val right = (curX + middleKeyW).roundToInt()
                        key.x = left
                        key.width = (right - left).coerceAtLeast(1)
                        key.height = rowHeight
                        key.gap = visibleGap
                        key.y = rowY
                        curX += middleKeyW + visibleGap
                    }

                    val lastKey = keys.last()
                    val lastLeft = curX.roundToInt()
                    lastKey.x = lastLeft
                    lastKey.width = ((displayWidth - sideMargin) - lastLeft).coerceAtLeast(1)
                    lastKey.height = rowHeight
                    lastKey.gap = visibleGap
                    lastKey.y = rowY
                }

                // Row 2: 9 keys, inset symmetrically to stagger cleanly beneath Row 1 gaps
                keys.size == 9 -> {
                    val row2SideMargin = sideMargin + (0.51f * (normalKeyWidthF + visibleGap)).roundToInt()
                    val row2Usable = (displayWidth - 2 * row2SideMargin).coerceAtLeast(9)
                    val row2KeyWidthF = (row2Usable - 8f * visibleGap) / 9f
                    var curX = row2SideMargin.toFloat()
                    for ((keyIndex, key) in keys.withIndex()) {
                        val left = curX.roundToInt()
                        val right = if (keyIndex == keys.lastIndex) {
                            displayWidth - row2SideMargin
                        } else {
                            (curX + row2KeyWidthF).roundToInt()
                        }
                        key.x = left
                        key.width = (right - left).coerceAtLeast(1)
                        key.height = rowHeight
                        key.gap = if (keyIndex == 0) row2SideMargin else visibleGap
                        key.y = rowY
                        curX += row2KeyWidthF + visibleGap
                    }
                }

                // Row 1 (and 10-key symbol/number rows): 10 equal keys
                keys.size == 10 -> {
                    var curX = sideMargin.toFloat()
                    for (keyIndex in keys.indices) {
                        val key = keys[keyIndex]
                        val left = curX.roundToInt()
                        val right = if (keyIndex == keys.lastIndex) {
                            displayWidth - sideMargin
                        } else {
                            (curX + normalKeyWidthF).roundToInt()
                        }
                        key.x = left
                        key.width = (right - left).coerceAtLeast(1)
                        key.height = rowHeight
                        key.gap = if (keyIndex == 0) sideMargin else visibleGap
                        key.y = rowY
                        curX += normalKeyWidthF + visibleGap
                    }
                }

                // General fallback for any other row configuration
                else -> {
                    val fallbackKeyWF = (usableWidth - (keys.size - 1) * visibleGap) / keys.size.toFloat()
                    var curX = sideMargin.toFloat()
                    for (keyIndex in keys.indices) {
                        val key = keys[keyIndex]
                        val left = curX.roundToInt()
                        val right = if (keyIndex == keys.lastIndex) {
                            displayWidth - sideMargin
                        } else {
                            (curX + fallbackKeyWF).roundToInt()
                        }
                        key.x = left
                        key.width = (right - left).coerceAtLeast(1)
                        key.height = rowHeight
                        key.gap = if (keyIndex == 0) sideMargin else visibleGap
                        key.y = rowY
                        curX += fallbackKeyWF + visibleGap
                    }
                }
            }
        }

        mDefaultWidth = normalKeyWidth
        mDefaultHeight = params.keyHeight
        mDefaultHorizontalGap = visibleGap
        mMinWidth = displayWidth
        mHeight = maxBottomY + params.gapBelowRow4
    }

    private fun parseKeyboardAttributes(res: Resources, parser: XmlResourceParser) {
        val a = res.obtainAttributes(Xml.asAttributeSet(parser), R.styleable.MyKeyboard)
        mDefaultWidth = getDimensionOrFraction(a, R.styleable.MyKeyboard_keyWidth, mDisplayWidth, mDisplayWidth / 10)
        mDefaultHeight = res.getDimension(R.dimen.key_height).toInt()
        mDefaultHorizontalGap = getDimensionOrFraction(a, R.styleable.MyKeyboard_horizontalGap, mDisplayWidth, 0)
        a.recycle()
    }

    private fun getKeyboardHeightMultiplier(percentage: Int): Float = percentage / 100.0F
}

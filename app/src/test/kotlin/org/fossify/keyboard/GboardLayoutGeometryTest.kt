package org.fossify.keyboard

import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.views.KeyDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class GboardLayoutGeometryTest {

    private fun buildQwertyKeyboardAndRows(
        displayWidth: Int,
        density: Float
    ): Pair<MyKeyboard, List<MyKeyboard.Row>> {
        val keyboard = MyKeyboard()
        val params = paramsForDensity(displayWidth, density)

        val rows = ArrayList<MyKeyboard.Row>()

        // Row 1: q..p (10 keys)
        val row1 = MyKeyboard.Row(keyboard)
        "qwertyuiop".forEach { ch ->
            row1.mKeys.add(MyKeyboard.Key(row1).apply {
                code = ch.code
                label = ch.toString()
            })
        }
        rows.add(row1)

        // Row 2: a..l (9 keys)
        val row2 = MyKeyboard.Row(keyboard)
        "asdfghjkl".forEach { ch ->
            row2.mKeys.add(MyKeyboard.Key(row2).apply {
                code = ch.code
                label = ch.toString()
            })
        }
        rows.add(row2)

        // Row 3: Shift + z..m + Backspace (9 keys)
        val row3 = MyKeyboard.Row(keyboard)
        row3.mKeys.add(MyKeyboard.Key(row3).apply { code = MyKeyboard.KEYCODE_SHIFT })
        "zxcvbnm".forEach { ch ->
            row3.mKeys.add(MyKeyboard.Key(row3).apply {
                code = ch.code
                label = ch.toString()
            })
        }
        row3.mKeys.add(MyKeyboard.Key(row3).apply { code = MyKeyboard.KEYCODE_DELETE })
        rows.add(row3)

        // Row 4: ?123, @, Emoji, Space, Period, Enter (6 keys)
        val row4 = MyKeyboard.Row(keyboard)
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = MyKeyboard.KEYCODE_MODE_CHANGE; label = "?123" })
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = '@'.code; label = "@" })
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = MyKeyboard.KEYCODE_EMOJI_OR_LANGUAGE })
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = MyKeyboard.KEYCODE_SPACE; label = "English" })
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = '.'.code; label = "." })
        row4.mKeys.add(MyKeyboard.Key(row4).apply { code = MyKeyboard.KEYCODE_ENTER })
        rows.add(row4)

        keyboard.mKeys = rows.flatMap { it.mKeys }.toMutableList()
        keyboard.applyGboardMetrics(rows, displayWidth, params)
        return keyboard to rows
    }

    private fun paramsForDensity(displayWidth: Int, density: Float): MyKeyboard.GboardLayoutParams {
        val sideMargin = minOf(
            (4.5f * density).roundToInt(),
            (displayWidth * 0.015f).roundToInt()
        ).coerceAtLeast(1)
        val visibleGap = minOf(
            (5.4f * density).roundToInt(),
            (displayWidth * 0.016f).roundToInt()
        ).coerceAtLeast(1)
        return MyKeyboard.GboardLayoutParams(
            keyHeight = (47.7f * density).roundToInt(),
            bottomKeyHeight = (48.3f * density).roundToInt(),
            rowPitch = (59.0f * density).roundToInt(),
            topPadding = (10.0f * density).roundToInt(),
            gapBelowRow4 = (10.7f * density).roundToInt(),
            sideMargin = sideMargin,
            visibleGap = visibleGap
        )
    }

    @Test
    fun gboardReferenceScale_matchesTargetDimensionsAndRowStarts() {
        val width = 926
        val density = 2.2234f
        val (keyboard, rows) = buildQwertyKeyboardAndRows(width, density)

        val row1 = rows[0].mKeys
        val row2 = rows[1].mKeys
        val row3 = rows[2].mKeys
        val row4 = rows[3].mKeys

        // 1. Horizontal positioning
        assertEquals(10, row1.first().x)
        assertEquals(57, row2.first().x)
        assertEquals(10, row3.first().x)
        assertEquals(10, row4.first().x)

        // 2. Normal key dimensions: 79-80 wide, 106 high
        row1.forEach { key ->
            assertTrue("Row 1 key width ${key.width} expected in 79..80", key.width in 79..80)
            assertEquals(106, key.height)
        }
        row2.forEach { key ->
            assertTrue("Row 2 key width ${key.width} expected in 79..80", key.width in 79..80)
            assertEquals(106, key.height)
        }
        for (i in 1..7) {
            val key = row3[i]
            assertTrue("Row 3 letter key width ${key.width} expected in 79..80", key.width in 79..80)
            assertEquals(106, key.height)
        }

        // 3. Special buttons
        val shift = row3.first()
        val backspace = row3.last()
        assertEquals(125, shift.width)
        assertEquals(106, shift.height)
        assertTrue("Backspace width ${backspace.width} expected in 126..127", backspace.width in 126..127)
        assertEquals(106, backspace.height)

        val modeKey = row4[0]
        val spaceKey = row4[3]
        val periodKey = row4[4]
        val enterKey = row4[5]
        assertEquals(125, modeKey.width)
        assertTrue("Mode key height ${modeKey.height} expected in 107..108", modeKey.height in 107..108)
        assertTrue("Spacebar width ${spaceKey.width} expected in 354..355", spaceKey.width in 354..355)
        assertTrue("Spacebar height ${spaceKey.height} expected in 107..108", spaceKey.height in 107..108)
        assertEquals(80, periodKey.width)
        assertTrue("Period height ${periodKey.height} expected in 107..108", periodKey.height in 107..108)
        assertTrue("Enter width ${enterKey.width} expected in 126..127", enterKey.width in 126..127)
        assertTrue("Enter height ${enterKey.height} expected in 107..108", enterKey.height in 107..108)

        // 4. Vertical alignment & preserved 246dp total height (~546-547px at 2.2234)
        assertTrue("Total height ${keyboard.mHeight} expected in 546..547", keyboard.mHeight in 546..547)
        assertEquals(row1.first().x, row3.first().x)
        assertEquals(row3.last().x, row4.last().x)
        assertEquals(row3.last().x + row3.last().width, row1.last().x + row1.last().width)
    }

    @Test
    fun native1080pScale_preservesTotalHeightAndEdgeAlignment() {
        val width = 1080
        val density = 2.625f
        val (keyboard, rows) = buildQwertyKeyboardAndRows(width, density)

        assertEquals(646, keyboard.mHeight)
        assertEquals(1080, keyboard.mMinWidth)

        // Shift and ?123 align left and right; Backspace and Enter align left and right
        val shift = rows[2].mKeys.first()
        val modeKey = rows[3].mKeys.first()
        assertEquals(shift.x, modeKey.x)
        assertEquals(shift.width, modeKey.width)

        val backspace = rows[2].mKeys.last()
        val enter = rows[3].mKeys.last()
        assertEquals(backspace.x, enter.x)
        assertEquals(backspace.width, enter.width)

        // Row 2 is symmetric
        val row2 = rows[1].mKeys
        val leftMargin = row2.first().x
        val rightMargin = width - (row2.last().x + row2.last().width)
        assertEquals(leftMargin, rightMargin)
    }

    @Test
    fun keyDetector_coversEveryKeyCenterAndGapWithNoDeadZones() {
        val width = 1080
        val density = 2.625f
        val (keyboard, _) = buildQwertyKeyboardAndRows(width, density)
        val keys = keyboard.mKeys!!
        val detector = KeyDetector(keys, keyboard.mMinWidth, keyboard.mHeight)

        // Every key's geometric center must detect itself
        keys.forEachIndexed { idx, key ->
            val cx = key.x + key.width / 2f
            val cy = key.y + key.height / 2f
            assertEquals("Center of key ${key.label} (${key.code}) missed", idx, detector.detectBestKeyIndex(cx, cy))
        }

        // Sweep grid across entire keyboard bounds: zero dead (-1) hits
        for (x in 0 until keyboard.mMinWidth step 15) {
            for (y in 0 until keyboard.mHeight step 15) {
                assertNotEquals("Dead zone found at ($x, $y)", -1, detector.detectBestKeyIndex(x.toFloat(), y.toFloat()))
            }
        }
    }
}

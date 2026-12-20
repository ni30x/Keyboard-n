package org.fossify.keyboard

import org.fossify.keyboard.helpers.MyKeyboard
import org.fossify.keyboard.views.PointerTracker
import org.fossify.keyboard.views.PointerTrackerDelegate
import org.fossify.keyboard.views.PointerTrackerPool
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class TwoFingerTypingOptimizationTest {

    private class RecordingDelegate(
        private val keys: List<MyKeyboard.Key>,
        private val glideEnabled: Boolean = false
    ) : PointerTrackerDelegate {
        val committedCodes = ArrayList<Int>()
        val committedText = StringBuilder()
        val pressedStates = HashMap<Int, Boolean>()
        val previewHistory = ArrayList<Int>()
        var currentPreviewKeyIndex: Int = PointerTracker.NOT_A_KEY
        lateinit var pool: PointerTrackerPool
        var shiftToggleCount = 0

        override fun getKeyAt(x: Int, y: Int): Int {
            return keys.indexOfFirst { k ->
                x >= k.x && x < k.x + k.width && y >= k.y && y < k.y + k.height
            }
        }

        override fun getKey(keyIndex: Int): MyKeyboard.Key? = keys.getOrNull(keyIndex)

        override fun onKeyPressFeedback(key: MyKeyboard.Key) {}

        override fun onKeyCommit(key: MyKeyboard.Key, touchX: Float, touchY: Float) {
            committedCodes.add(key.code)
            when (key.code) {
                MyKeyboard.KEYCODE_SHIFT -> {
                    shiftToggleCount++
                    committedText.append("<SHIFT>")
                }
                else -> committedText.append(key.code.toChar())
            }
        }

        override fun onKeyRepeat(key: MyKeyboard.Key) {}

        override fun onSpaceSlide(dx: Float) {}

        override fun setKeyPressed(keyIndex: Int, pressed: Boolean) {
            pressedStates[keyIndex] = pressed
        }

        override fun showPreview(keyIndex: Int) {
            currentPreviewKeyIndex = keyIndex
            previewHistory.add(keyIndex)
        }

        override fun dismissPreviewForKey(keyIndex: Int) {
            if (currentPreviewKeyIndex == keyIndex || currentPreviewKeyIndex == PointerTracker.NOT_A_KEY) {
                val fallback = pool.getTopActiveKeyIndex()
                showPreview(fallback)
            }
        }

        override fun getActivePointerCount(): Int = pool.getActivePointerCount()

        override fun isGlideTypingEnabled(): Boolean = glideEnabled

        override fun getHysteresisFraction(): Float = PointerTrackerPool.DEFAULT_HYSTERESIS_FRACTION
        override fun getPhantomMoveFraction(): Float = PointerTrackerPool.DEFAULT_PHANTOM_MOVE_FRACTION
        override fun getTouchNoiseTimeThresholdMs(): Long = PointerTrackerPool.DEFAULT_TOUCH_NOISE_TIME_THRESHOLD_MS
        override fun getTouchNoiseDistanceThresholdPx(): Float = PointerTrackerPool.DEFAULT_TOUCH_NOISE_DISTANCE_THRESHOLD_PX
    }

    private lateinit var keys: List<MyKeyboard.Key>
    private lateinit var delegate: RecordingDelegate
    private lateinit var pool: PointerTrackerPool

    // Key indices: 0='t', 1='h', 2='e', 3='o', 4='a', 5='b', 6=SHIFT
    private fun keyCenter(idx: Int): Pair<Float, Float> {
        val k = keys[idx]
        return (k.x + k.width / 2f) to (k.y + k.height / 2f)
    }

    @Before
    fun setUp() {
        val kb = MyKeyboard()
        val row = MyKeyboard.Row(kb)
        val specs = listOf(
            't'.code to 0,
            'h'.code to 100,
            'e'.code to 200,
            'o'.code to 300,
            'a'.code to 400,
            'b'.code to 500,
            MyKeyboard.KEYCODE_SHIFT to 600
        )
        keys = specs.map { (code, xPos) ->
            MyKeyboard.Key(row).apply {
                this.code = code
                this.x = xPos
                this.y = 0
                this.width = 90
                this.height = 110
            }
        }
        delegate = RecordingDelegate(keys)
        pool = PointerTrackerPool(delegate)
        delegate.pool = pool
    }

    @Test
    fun twoFingerRollover_commitsFirstKeyImmediatelyOnSecondDownInExactOrder() {
        val (tx, ty) = keyCenter(0) // 't'
        val (hx, hy) = keyCenter(1) // 'h'

        pool.onActionDown(0, tx, ty, 1000L)
        assertEquals("", delegate.committedText.toString())

        // Second finger presses 'h' before first lifts -> 't' must commit immediately
        pool.onActionPointerDown(1, hx, hy, 1020L)
        assertEquals("t", delegate.committedText.toString())

        pool.onActionPointerUp(0, tx, ty, 1040L)
        assertEquals("t", delegate.committedText.toString())

        pool.onActionUp(1, hx, hy, 1060L)
        assertEquals("th", delegate.committedText.toString())
    }

    @Test
    fun twoFingerRollover_reverseLiftOrder_preservesPressOrderWithNoDuplicates() {
        val (tx, ty) = keyCenter(0) // 't'
        val (hx, hy) = keyCenter(1) // 'h'

        pool.onActionDown(0, tx, ty, 2000L)
        pool.onActionPointerDown(1, hx, hy, 2015L)
        // Lift second finger first while first finger is still held
        pool.onActionPointerUp(1, hx, hy, 2035L)
        pool.onActionUp(0, tx, ty, 2055L)

        assertEquals("th", delegate.committedText.toString())
    }

    @Test
    fun threeFingerFastRollover_commitsAllKeysInPressOrder() {
        val (tx, ty) = keyCenter(0) // 't'
        val (hx, hy) = keyCenter(1) // 'h'
        val (ex, ey) = keyCenter(2) // 'e'

        pool.onActionDown(0, tx, ty, 3000L)
        pool.onActionPointerDown(1, hx, hy, 3015L)
        pool.onActionPointerDown(2, ex, ey, 3030L)
        assertEquals("th", delegate.committedText.toString())

        pool.onActionPointerUp(0, tx, ty, 3045L)
        pool.onActionPointerUp(1, hx, hy, 3060L)
        pool.onActionUp(2, ex, ey, 3075L)
        assertEquals("the", delegate.committedText.toString())
    }

    @Test
    fun fastDoubleLetterAlternatingTaps_notDroppedByTouchNoiseFilter() {
        val (ox, oy) = keyCenter(3) // 'o'

        // First tap
        pool.onActionDown(0, ox, oy, 4000L)
        pool.onActionUp(0, ox, oy, 4030L)

        // Second tap 15ms later, 15px away -> must NOT be treated as touch noise
        pool.onActionDown(1, ox + 15f, oy, 4045L)
        pool.onActionUp(1, ox + 15f, oy, 4070L)

        assertEquals("oo", delegate.committedText.toString())
    }

    @Test
    fun overlappingDoubleLetterOnSameKey_commitsTwice() {
        val (ox, oy) = keyCenter(3) // 'o'

        pool.onActionDown(0, ox, oy, 5000L)
        pool.onActionPointerDown(1, ox + 5f, oy, 5008L)
        pool.onActionPointerUp(0, ox, oy, 5025L)
        pool.onActionUp(1, ox + 5f, oy, 5040L)

        assertEquals("oo", delegate.committedText.toString())
    }

    @Test
    fun rapidIntraKeySlide_doesNotTriggerFalsePhantomDuplicateCommit() {
        val (ax, ay) = keyCenter(4) // 'a', width = 90

        pool.onActionDown(0, ax - 15f, ay, 6000L)
        // Single MOVE jumping 45px (0.50 * keyWidth) stays within the 1.50x phantom threshold
        pool.onActionMoveSample(0, ax + 30f, ay, 6012L)
        pool.onActionUp(0, ax + 30f, ay, 6030L)

        assertEquals("a", delegate.committedText.toString())
    }

    @Test
    fun shiftChord_keepsShiftUntilCharacterLiftAndDoesNotDoubleToggle() {
        val (sx, sy) = keyCenter(6) // SHIFT
        val (ax, ay) = keyCenter(4) // 'a'

        pool.onActionDown(0, sx, sy, 7000L)
        // Pressing 'a' while holding Shift keeps Shift active
        pool.onActionPointerDown(1, ax, ay, 7020L)
        assertEquals("", delegate.committedText.toString())

        // Lifting 'a' virtually releases Shift first, then commits 'a'
        pool.onActionPointerUp(1, ax, ay, 7050L)
        assertEquals("<SHIFT>a", delegate.committedText.toString())

        // Lifting Shift afterward must NOT toggle Shift a second time
        pool.onActionUp(0, sx, sy, 7080L)
        assertEquals(1, delegate.shiftToggleCount)
        assertEquals("<SHIFT>a", delegate.committedText.toString())
    }

    @Test
    fun shiftChordFollowedByTwoLetters_commitsShiftBeforeFirstLetter() {
        val (sx, sy) = keyCenter(6) // SHIFT
        val (ax, ay) = keyCenter(4) // 'a'
        val (bx, by) = keyCenter(5) // 'b'

        pool.onActionDown(0, sx, sy, 8000L)
        pool.onActionPointerDown(1, ax, ay, 8015L)
        // Pressing 'b' while Shift & 'a' are both held must release Shift THEN 'a'
        pool.onActionPointerDown(2, bx, by, 8030L)
        assertEquals("<SHIFT>a", delegate.committedText.toString())

        pool.onActionPointerUp(1, ax, ay, 8045L)
        pool.onActionPointerUp(2, bx, by, 8060L)
        pool.onActionUp(0, sx, sy, 8075L)
        assertEquals("<SHIFT>ab", delegate.committedText.toString())
    }

    @Test
    fun letterThenShiftThenLetter_commitsLowercaseFirstThenShiftChord() {
        val (tx, ty) = keyCenter(0) // 't'
        val (sx, sy) = keyCenter(6) // SHIFT
        val (ax, ay) = keyCenter(4) // 'a'

        pool.onActionDown(0, tx, ty, 9000L)
        // Pressing Shift while 't' is held commits 't' immediately and holds Shift
        pool.onActionPointerDown(1, sx, sy, 9015L)
        assertEquals("t", delegate.committedText.toString())

        // Pressing 'a' keeps Shift held
        pool.onActionPointerDown(2, ax, ay, 9030L)
        assertEquals("t", delegate.committedText.toString())

        pool.onActionPointerUp(2, ax, ay, 9050L)
        pool.onActionPointerUp(0, tx, ty, 9065L)
        pool.onActionUp(1, sx, sy, 9080L)
        assertEquals("t<SHIFT>a", delegate.committedText.toString())
    }

    @Test
    fun previewTransfer_liftingOlderFingerKeepsNewerFingerPreviewActive() {
        val (tx, ty) = keyCenter(0) // index 0 = 't'
        val (hx, hy) = keyCenter(1) // index 1 = 'h'

        pool.onActionDown(0, tx, ty, 10000L)
        assertEquals(0, delegate.currentPreviewKeyIndex)

        pool.onActionPointerDown(1, hx, hy, 10020L)
        // Eager rollover dismisses 0 -> falls back to active, then 1's onDown shows 1
        assertEquals(1, delegate.currentPreviewKeyIndex)

        // Physically lifting pointer 0 must NOT clobber pointer 1's preview
        pool.onActionPointerUp(0, tx, ty, 10040L)
        assertEquals(1, delegate.currentPreviewKeyIndex)

        // Lifting pointer 1 finally dismisses preview to NOT_A_KEY
        pool.onActionUp(1, hx, hy, 10060L)
        assertEquals(PointerTracker.NOT_A_KEY, delegate.currentPreviewKeyIndex)
    }
}

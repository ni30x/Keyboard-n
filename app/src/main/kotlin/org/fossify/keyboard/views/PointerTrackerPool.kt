package org.fossify.keyboard.views

import android.view.MotionEvent

/**
 * Preallocated pool of [PointerTracker]s managing pointer-to-tracker mapping,
 * batched historical events consumption, touch-noise suppression, and two-thumb rollover.
 */
class PointerTrackerPool(
    private val delegate: PointerTrackerDelegate
) {
    companion object {
        const val MAX_TRACKERS = 8
        private const val MAX_POINTER_ID = 32
        const val DEFAULT_TOUCH_NOISE_TIME_THRESHOLD_MS = 12L
        const val DEFAULT_TOUCH_NOISE_DISTANCE_THRESHOLD_PX = 10f
        const val DEFAULT_HYSTERESIS_FRACTION = 0.35f
        const val DEFAULT_PHANTOM_MOVE_FRACTION = 1.50f
    }

    // Preallocated tracker objects (supports at least 4 pointers, pool of 8)
    private val trackers = Array(MAX_TRACKERS) { index ->
        PointerTracker(index, delegate)
    }

    // Mapping from MotionEvent pointerId (0..31) to tracker index in `trackers`
    private val pointerIdToTrackerIndex = IntArray(MAX_POINTER_ID) { -1 }

    // Active pointers stack tracking arrival order for rollover
    private val activePointerIds = IntArray(MAX_TRACKERS) { -1 }
    private var activePointerCount = 0

    // Touch noise filter tracking
    private var lastUpTime: Long = 0L
    private var lastUpX: Float = -1000f
    private var lastUpY: Float = -1000f

    fun getActivePointerCount(): Int = activePointerCount

    /**
     * Returns the key index of the newest active pointer that is still held down and not virtually released,
     * or [PointerTracker.NOT_A_KEY] if none.
     */
    fun getTopActiveKeyIndex(): Int {
        for (i in activePointerCount - 1 downTo 0) {
            val tracker = getTracker(activePointerIds[i])
            if (tracker != null && tracker.isDown && !tracker.hasVirtualReleased &&
                !tracker.isSlidOff && tracker.currentKeyIndex != PointerTracker.NOT_A_KEY
            ) {
                return tracker.currentKeyIndex
            }
        }
        return PointerTracker.NOT_A_KEY
    }

    /**
     * Finds or allocates a preallocated tracker for the given pointerId.
     */
    fun getTracker(pointerId: Int): PointerTracker? {
        if (pointerId in 0 until MAX_POINTER_ID) {
            val idx = pointerIdToTrackerIndex[pointerId]
            if (idx in 0 until MAX_TRACKERS) {
                return trackers[idx]
            }
        }
        return null
    }

    private fun allocateTracker(pointerId: Int): PointerTracker? {
        if (pointerId !in 0 until MAX_POINTER_ID) return null

        val existingIdx = pointerIdToTrackerIndex[pointerId]
        if (existingIdx in 0 until MAX_TRACKERS) {
            return trackers[existingIdx]
        }

        // Find an idle tracker
        for (i in 0 until MAX_TRACKERS) {
            val tracker = trackers[i]
            if (!tracker.isDown && tracker.pointerId == -1) {
                tracker.bind(pointerId)
                pointerIdToTrackerIndex[pointerId] = i
                return tracker
            }
        }

        // Fallback: any tracker that is not down
        for (i in 0 until MAX_TRACKERS) {
            val tracker = trackers[i]
            if (!tracker.isDown) {
                if (tracker.pointerId in 0 until MAX_POINTER_ID) {
                    pointerIdToTrackerIndex[tracker.pointerId] = -1
                }
                tracker.bind(pointerId)
                pointerIdToTrackerIndex[pointerId] = i
                return tracker
            }
        }

        return null
    }

    private fun releaseTrackerBinding(pointerId: Int) {
        if (pointerId in 0 until MAX_POINTER_ID) {
            val idx = pointerIdToTrackerIndex[pointerId]
            if (idx in 0 until MAX_TRACKERS) {
                trackers[idx].reset()
            }
            pointerIdToTrackerIndex[pointerId] = -1
        }
        removeActivePointer(pointerId)
    }

    private fun addActivePointer(pointerId: Int) {
        removeActivePointer(pointerId)
        if (activePointerCount < MAX_TRACKERS) {
            activePointerIds[activePointerCount++] = pointerId
        }
    }

    private fun removeActivePointer(pointerId: Int) {
        var foundIndex = -1
        for (i in 0 until activePointerCount) {
            if (activePointerIds[i] == pointerId) {
                foundIndex = i
                break
            }
        }
        if (foundIndex != -1) {
            for (i in foundIndex until activePointerCount - 1) {
                activePointerIds[i] = activePointerIds[i + 1]
            }
            activePointerIds[--activePointerCount] = -1
        }
    }

    /**
     * Eager rollover on ACTION_POINTER_DOWN: when a second finger presses a key while an older
     * non-Shift pointer is still held, commit all unreleased pointers up to the last non-Shift key
     * immediately in exact press order so rapid overlapping thumb typing never drops, reorders, or
     * glides away keys. A trailing Shift key with no non-Shift key after it remains held for chording.
     */
    private fun processRolloverOnPointerDown(eventTime: Long) {
        var lastNonShiftIndex = -1
        for (i in activePointerCount - 1 downTo 0) {
            val tracker = getTracker(activePointerIds[i]) ?: continue
            if (!tracker.isDown || tracker.hasVirtualReleased) continue
            val heldKey = delegate.getKey(tracker.currentKeyIndex)
            if (heldKey == null || heldKey.code != org.fossify.keyboard.helpers.MyKeyboard.KEYCODE_SHIFT) {
                lastNonShiftIndex = i
                break
            }
        }
        if (lastNonShiftIndex < 0) return

        for (i in 0..lastNonShiftIndex) {
            val olderPointerId = activePointerIds[i]
            val olderTracker = getTracker(olderPointerId) ?: continue
            if (!olderTracker.isDown || olderTracker.hasVirtualReleased) continue
            olderTracker.onVirtualRelease(eventTime)
        }
    }

    /**
     * Rollover: when a newer pointer is released while an older pointer is still down
     * (e.g., Shift chord), give the older one a "virtual release" so keys register in press order.
     */
    private fun processRollover(releasingPointerId: Int, eventTime: Long) {
        var releasingIndex = -1
        for (i in 0 until activePointerCount) {
            if (activePointerIds[i] == releasingPointerId) {
                releasingIndex = i
                break
            }
        }

        if (releasingIndex > 0) {
            // Older pointers arrived before this one (index 0 until releasingIndex)
            for (i in 0 until releasingIndex) {
                val olderPointerId = activePointerIds[i]
                val olderTracker = getTracker(olderPointerId)
                if (olderTracker != null && olderTracker.isDown && !olderTracker.hasVirtualReleased) {
                    olderTracker.onVirtualRelease(eventTime)
                }
            }
        }
    }

    /**
     * Touch-noise filter: ignore a new DOWN that happens within a very short time
     * and tiny distance of the previous UP.
     */
    private fun isTouchNoise(x: Float, y: Float, eventTime: Long): Boolean {
        val timeDiff = eventTime - lastUpTime
        val timeThreshold = delegate.getTouchNoiseTimeThresholdMs()
        if (timeDiff in 0 until timeThreshold) {
            val dx = x - lastUpX
            val dy = y - lastUpY
            val distSq = dx * dx + dy * dy
            val distThreshold = delegate.getTouchNoiseDistanceThresholdPx()
            if (distSq < distThreshold * distThreshold) {
                return true
            }
        }
        return false
    }

    /**
     * Main touch processing method with zero allocations in onTouchEvent.
     */
    fun processTouchEvent(event: MotionEvent, verticalCorrection: Int): Boolean {
        val action = event.actionMasked
        val actionIndex = event.actionIndex
        val eventTime = event.eventTime

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val pointerId = event.getPointerId(0)
                val x = event.getX(0)
                val y = adjustY(event.getY(0), verticalCorrection)
                onActionDown(pointerId, x, y, eventTime)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val pointerId = event.getPointerId(actionIndex)
                val x = event.getX(actionIndex)
                val y = adjustY(event.getY(actionIndex), verticalCorrection)
                onActionPointerDown(pointerId, x, y, eventTime)
            }

            MotionEvent.ACTION_MOVE -> {
                val historySize = event.historySize
                val pointerCount = event.pointerCount

                // 1. Consume ALL historical samples from batched MOVE events in time order
                for (h in 0 until historySize) {
                    val histTime = event.getHistoricalEventTime(h)
                    for (p in 0 until pointerCount) {
                        val pointerId = event.getPointerId(p)
                        val hx = event.getHistoricalX(p, h)
                        val hy = adjustY(event.getHistoricalY(p, h), verticalCorrection)
                        onActionMoveSample(pointerId, hx, hy, histTime, event)
                    }
                }

                // 2. Consume current sample
                for (p in 0 until pointerCount) {
                    val pointerId = event.getPointerId(p)
                    val cx = event.getX(p)
                    val cy = adjustY(event.getY(p), verticalCorrection)
                    onActionMoveSample(pointerId, cx, cy, eventTime, event)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = event.getPointerId(actionIndex)
                val x = event.getX(actionIndex)
                val y = adjustY(event.getY(actionIndex), verticalCorrection)
                onActionPointerUp(pointerId, x, y, eventTime)
            }

            MotionEvent.ACTION_UP -> {
                val pointerId = event.getPointerId(0)
                val x = event.getX(0)
                val y = adjustY(event.getY(0), verticalCorrection)
                onActionUp(pointerId, x, y, eventTime)
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelAll()
            }
        }
        return true
    }

    private fun adjustY(y: Float, verticalCorrection: Int): Float {
        return if (y >= -verticalCorrection) y + verticalCorrection else y
    }

    internal fun onActionDown(pointerId: Int, x: Float, y: Float, eventTime: Long) {
        if (isTouchNoise(x, y, eventTime)) {
            return
        }
        val tracker = allocateTracker(pointerId)
        if (tracker != null) {
            addActivePointer(pointerId)
            tracker.onDown(x, y, eventTime)
        }
    }

    internal fun onActionPointerDown(pointerId: Int, x: Float, y: Float, eventTime: Long) {
        delegate.glideTraceTracker?.cancel()
        // Commit any older non-Shift held key immediately in exact press order
        processRolloverOnPointerDown(eventTime)
        val tracker = allocateTracker(pointerId)
        if (tracker != null) {
            addActivePointer(pointerId)
            tracker.onDown(x, y, eventTime)
        }
    }

    internal fun onActionMoveSample(pointerId: Int, x: Float, y: Float, eventTime: Long, event: MotionEvent? = null) {
        val tracker = getTracker(pointerId)
        if (tracker != null && tracker.isDown) {
            tracker.onMove(x, y, eventTime, event)
        }
    }

    internal fun onActionPointerUp(pointerId: Int, x: Float, y: Float, eventTime: Long) {
        // Rollover: if newer pointer is released, older pointer gets virtual release
        processRollover(pointerId, eventTime)

        val tracker = getTracker(pointerId)
        if (tracker != null) {
            tracker.onUp(x, y, eventTime)
            releaseTrackerBinding(pointerId)
        }

        lastUpTime = eventTime
        lastUpX = x
        lastUpY = y
    }

    internal fun onActionUp(pointerId: Int, x: Float, y: Float, eventTime: Long) {
        // Rollover: if newer pointer is released, older pointer gets virtual release
        processRollover(pointerId, eventTime)

        val tracker = getTracker(pointerId)
        if (tracker != null) {
            tracker.onUp(x, y, eventTime)
            releaseTrackerBinding(pointerId)
        }

        // Clean up any remaining trackers
        for (i in 0 until MAX_TRACKERS) {
            if (trackers[i].isDown) {
                trackers[i].onUp(x, y, eventTime)
            }
            trackers[i].reset()
        }
        pointerIdToTrackerIndex.fill(-1)
        activePointerIds.fill(-1)
        activePointerCount = 0

        lastUpTime = eventTime
        lastUpX = x
        lastUpY = y
    }

    /**
     * Cancels all active trackers and releases pressed states without committing.
     */
    fun cancelAll() {
        for (i in 0 until MAX_TRACKERS) {
            if (trackers[i].isDown) {
                trackers[i].onCancel()
            }
            trackers[i].reset()
        }
        pointerIdToTrackerIndex.fill(-1)
        activePointerIds.fill(-1)
        activePointerCount = 0
    }
}

package com.wayshim.consumer

import android.content.Context
import android.graphics.Matrix
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Laptop-style touchpad: interprets finger contacts as relative cursor motion,
 * taps/clicks, long-press drag and two-finger scroll.
 */
class Touchpad internal constructor(
    context: Context,
    private val output: Output,
    private val synthesizeDoubleTap: Boolean
) {
    internal interface Output {
        fun onMotion(dx: Float, dy: Float)
        fun onScroll(axis: Int, value: Float)
        fun onButton(button: Int, pressed: Boolean)
        fun onTouch(action: Int, pointerId: Int, x: Float, y: Float)
        fun onTouchFrame()
        fun cursorX(): Float
        fun cursorY(): Float
    }

    private var currentState = STATE_IDLE

    private var lastX1 = 0f
    private var lastY1 = 0f
    private var startX1 = 0f
    private var startY1 = 0f
    private var lastX2 = 0f
    private var lastY2 = 0f
    private var downTime1 = 0L
    private var clickpadBaselineValid = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var tapToClick = true
    private var scrollGuardMs = 0
    private var scrollGuardUntil = Long.MIN_VALUE / 2
    private var gestureEventTime = 0L
    private var scrollInStream = false
    private var debug = false

    private var isSingleTapCandidate = false
    private var isTwoFingerTapCandidate = false
    private var isDraggingActive = false

    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var isDoubleTapPending = false

    private var hasLongPressed = false
    private var isLongPressPossible = false
    private var isMultiFinger = false

    private var twoFingerMode = TWO_FINGER_UNDECIDED
    private val twoFingerTapSlop = touchSlop * TWO_FINGER_TAP_SLOP_FACTOR
    private var twoFingerMaxTravel = 0f
    private var streamDownTime = 0L
    private var multiFingerIgnored = false
    private var twoFingerStartX1 = 0f
    private var twoFingerStartY1 = 0f
    private var twoFingerStartX2 = 0f
    private var twoFingerStartY2 = 0f

    private var gestureUnhandled = false

    private var scrollDistanceThreshold = 0f
    private var moveDistanceThreshold = 0f
    private var scrollSpeed = DEFAULT_SCROLL_SPEED
    private var scrollReversed = false

    private var inputMinX = 0f
    private var inputMinY = 0f
    private var inputRangeX = 0f
    private var inputRangeY = 0f
    private var outputWidth = 0
    private var outputHeight = 0

    private var gestureScale = DEFAULT_GESTURE_SCALE
    private var mouseAccelStrength = 1.0f
    private var mouseAccelEnabled = false
    private var multiFingerGesturesDisabled = false

    private var smoothedDx = 0f
    private var smoothedDy = 0f
    private var accumulatedX = 0f
    private var accumulatedY = 0f
    private var smoothInitialized = false

    private val forwardedIds = IntArray(MAX_FORWARDED)
    private val forwardedX = FloatArray(MAX_FORWARDED)
    private val forwardedY = FloatArray(MAX_FORWARDED)
    private var forwardedCount = 0

    private val normalizeTransform = Matrix()
    private var gestureFactor = 1f
    private var gestureOffsetX = 0f
    private var gestureOffsetY = 0f
    private val mappedPoint = FloatArray(2)

    init {
        setGestureThresholds(DEFAULT_SCROLL_THRESHOLD_FACTOR, DEFAULT_MOVE_THRESHOLD_FACTOR)
    }

    internal fun setTapFilter(enabled: Boolean, guardMs: Int, debug: Boolean) {
        tapToClick = enabled
        scrollGuardMs = guardMs.coerceIn(0, 1000)
        this.debug = debug
    }

    private fun tapAllowed(time: Long): Boolean =
        tapToClick && !scrollInStream && time >= scrollGuardUntil

    private fun extendScrollGuard() {
        scrollGuardUntil = gestureEventTime + scrollGuardMs
    }

    private fun markScroll() {
        scrollInStream = true
        extendScrollGuard()
        isSingleTapCandidate = false
        isTwoFingerTapCandidate = false
        isLongPressPossible = false
    }

    internal fun setInputBounds(minX: Float, minY: Float, rangeX: Float, rangeY: Float) {
        inputMinX = minX
        inputMinY = minY
        inputRangeX = maxOf(0f, rangeX)
        inputRangeY = maxOf(0f, rangeY)
    }

    internal fun setOutputSize(width: Int, height: Int) {
        if (width == outputWidth && height == outputHeight) return
        outputWidth = width
        outputHeight = height
        resetSmoothing()
    }

    internal fun setGestureScale(scale: Float) {
        gestureScale = scale.coerceIn(50f, 4000f)
    }

    internal fun setAccelStrength(strength: Float) {
        mouseAccelStrength = strength.coerceIn(0.5f, 10.0f)
    }

    internal fun setAccelEnabled(enabled: Boolean) {
        mouseAccelEnabled = enabled
    }

    internal fun setScrollSpeed(speed: Float) {
        scrollSpeed = speed.coerceIn(0.05f, 5.0f)
    }

    internal fun setScrollReversed(reversed: Boolean) {
        scrollReversed = reversed
    }

    internal fun setMultiFingerGesturesDisabled(disabled: Boolean) {
        multiFingerGesturesDisabled = disabled
        if (disabled) {
            multiFingerIgnored = false
            twoFingerMode = TWO_FINGER_UNDECIDED
        }
    }

    internal fun setGestureThresholds(scrollFactor: Float, moveFactor: Float) {
        scrollDistanceThreshold = touchSlop * scrollFactor.coerceIn(0.05f, 5.0f)
        moveDistanceThreshold = touchSlop * moveFactor.coerceIn(0.1f, 10.0f)
    }

    val isForwardingTouch: Boolean
        get() = forwardedCount > 0

    internal fun cancel() {
        releaseForwardedTouches()
        if (isDraggingActive) sendButton(0x110, false)
        resetTouchpadState()
        resetSmoothing()
        lastTapTime = 0L
        lastTapX = 0f
        lastTapY = 0f
    }

    internal fun clickpadButton(event: MotionEvent): Int {
        if (!clickpadBaselineValid || event.pointerCount <= 0) return 0x110
        val longHeldSingleContact = currentState == STATE_ONE_FINGER && !isMultiFinger &&
            event.pointerCount == 1 && (event.eventTime - downTime1) >= TOUCH_LONG_PRESS_TIMEOUT
        if (isDraggingActive || longHeldSingleContact) {
            if (debug) Log.d("WayshimTouchpad", "clickpad press during long hold -> BTN_LEFT")
            return 0x110
        }

        val limit = minOf(event.pointerCount, 2)
        var slowestIndex = 0
        var slowestSpeed = Float.MAX_VALUE
        for (i in 0 until limit) {
            val lastX = if (i == 0) lastX1 else lastX2
            val lastY = if (i == 0) lastY1 else lastY2
            val dx = toOutputX(event.getX(i)) - lastX
            val dy = toOutputY(event.getY(i)) - lastY
            val speed = dx * dx + dy * dy
            if (speed < slowestSpeed) {
                slowestSpeed = speed
                slowestIndex = i
            }
        }
        val curX = toOutputX(event.getX(slowestIndex))
        val mid = if (outputWidth > 0) outputWidth / 2f else curX
        return if (curX < mid) 0x110 else 0x111
    }

    private fun toOutputX(x: Float): Float =
        if (inputRangeX > 0f && outputWidth > 0) (x - inputMinX) * (outputWidth / inputRangeX) else x

    private fun toOutputY(y: Float): Float =
        if (inputRangeY > 0f && outputHeight > 0) (y - inputMinY) * (outputHeight / inputRangeY) else y

    internal fun onTouch(event: MotionEvent) {
        val normalized = normalizeToOutput(event)
        val handled = try {
            recognize(normalized ?: event)
        } finally {
            normalized?.recycle()
        }
        if (!handled) forwardAsTouch(event)
    }

    private fun normalizeToOutput(event: MotionEvent): MotionEvent? {
        if (inputRangeX <= 0f || inputRangeY <= 0f || outputWidth <= 0 || outputHeight <= 0) return null
        val sx = outputWidth / inputRangeX
        val sy = outputHeight / inputRangeY
        if (sx == 1f && sy == 1f && inputMinX == 0f && inputMinY == 0f) return null

        return MotionEvent.obtain(event).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
            normalizeTransform.setScale(sx, sy)
            normalizeTransform.postTranslate(-inputMinX * sx, -inputMinY * sy)
            transform(normalizeTransform)
        }
    }

    private fun classifyTwoFinger(x1: Float, y1: Float, x2: Float, y2: Float): Int {
        val dx1 = x1 - twoFingerStartX1
        val dy1 = y1 - twoFingerStartY1
        val dx2 = x2 - twoFingerStartX2
        val dy2 = y2 - twoFingerStartY2

        val largeDx = maxMag(dx1, dx2)
        val largeDy = maxMag(dy1, dy2)
        val large: Float
        var small: Float
        if (abs(largeDx) > abs(largeDy)) {
            large = largeDx
            small = minMag(dx1, dx2)
        } else {
            large = largeDy
            small = minMag(dy1, dy2)
        }
        if (abs(small) < scrollDistanceThreshold) small = 0f

        if (small != 0f && large * small > 0f) {
            return if (abs(large) < scrollDistanceThreshold) TWO_FINGER_UNDECIDED else TWO_FINGER_SCROLL
        }
        if (abs(large) < moveDistanceThreshold) return TWO_FINGER_UNDECIDED
        if (small == 0f) return TWO_FINGER_ONE_MOVING
        return TWO_FINGER_NOT_SCROLL
    }

    private fun declineGesture(): Boolean {
        if (isDraggingActive) sendButton(0x110, false)
        isDraggingActive = false
        isSingleTapCandidate = false
        isTwoFingerTapCandidate = false
        isLongPressPossible = false
        gestureUnhandled = true
        resetSmoothing()
        return false
    }

    private fun sendButton(button: Int, pressed: Boolean) {
        if (debug) Log.d("WayshimTouchpad", "synthetic button=$button pressed=$pressed t=$gestureEventTime")
        output.onButton(button, pressed)
    }

    private fun updateTwoFingerTapTravel(event: MotionEvent) {
        val action = event.actionMasked
        if (currentState != STATE_TWO_FINGER || event.pointerCount != 2 ||
            (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_POINTER_UP)
        ) return
        val travel1 = hypot((event.getX(0) - twoFingerStartX1).toDouble(), (event.getY(0) - twoFingerStartY1).toDouble()).toFloat()
        val travel2 = hypot((event.getX(1) - twoFingerStartX2).toDouble(), (event.getY(1) - twoFingerStartY2).toDouble()).toFloat()
        twoFingerMaxTravel = maxOf(twoFingerMaxTravel, maxOf(travel1, travel2))
        if (twoFingerMaxTravel > twoFingerTapSlop) {
            isTwoFingerTapCandidate = false
            if (debug) Log.d("WayshimTouchpad", "two-finger tap rejected: travel=$twoFingerMaxTravel slop=$twoFingerTapSlop")
        }
    }

    private fun recognize(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val pointerCount = event.pointerCount
        gestureEventTime = event.eventTime
        if (action == MotionEvent.ACTION_DOWN) {
            scrollInStream = false
            streamDownTime = gestureEventTime
        }
        if (scrollInStream) extendScrollGuard()
        if (debug) Log.d("WayshimTouchpad", "action=$action n=$pointerCount t=$gestureEventTime scrolling=$scrollInStream")

        updateTwoFingerTapTravel(event)

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_MOVE) {
            clickpadBaselineValid = true
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            clickpadBaselineValid = false
        }

        if (gestureUnhandled) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetTouchpadState()
                resetSmoothing()
            }
            return false
        }

        if (multiFingerIgnored) {
            if (action == MotionEvent.ACTION_POINTER_UP && (event.pointerCount - 1) <= 1) {
                multiFingerIgnored = false
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                multiFingerIgnored = false
                resetTouchpadState()
                resetSmoothing()
                return true
            } else {
                return true
            }
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                startX1 = x; lastX1 = x
                startY1 = y; lastY1 = y
                downTime1 = event.eventTime
                hasLongPressed = false
                isLongPressPossible = true
                isSingleTapCandidate = true
                isTwoFingerTapCandidate = false
                isDraggingActive = false
                isMultiFinger = false
                currentState = STATE_ONE_FINGER
                twoFingerMode = TWO_FINGER_UNDECIDED
                twoFingerMaxTravel = 0f
                resetSmoothing()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                isMultiFinger = true
                isSingleTapCandidate = false
                isLongPressPossible = false
                if (currentState == STATE_DRAGGING) {
                    sendButton(0x110, false)
                    isDraggingActive = false
                }
                if (pointerCount == 2) {
                    currentState = STATE_TWO_FINGER
                    isTwoFingerTapCandidate = true
                    twoFingerStartX1 = event.getX(0); lastX1 = twoFingerStartX1
                    twoFingerStartY1 = event.getY(0); lastY1 = twoFingerStartY1
                    twoFingerStartX2 = event.getX(1); lastX2 = twoFingerStartX2
                    twoFingerStartY2 = event.getY(1); lastY2 = twoFingerStartY2
                    twoFingerMode = TWO_FINGER_UNDECIDED
                    twoFingerMaxTravel = 0f
                } else if (pointerCount >= 3) {
                    if (multiFingerGesturesDisabled) {
                        multiFingerIgnored = true
                        isMultiFinger = true
                    } else {
                        return declineGesture()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointerCount == 1 && !isMultiFinger) {
                    val x = event.x
                    val y = event.y
                    val rawDx = x - lastX1
                    val rawDy = y - lastY1
                    val dist = hypot((x - startX1).toDouble(), (y - startY1).toDouble()).toFloat()

                    if (tapToClick && isLongPressPossible && !hasLongPressed &&
                        (event.eventTime - downTime1) >= TOUCH_LONG_PRESS_TIMEOUT
                    ) {
                        hasLongPressed = true
                        currentState = STATE_DRAGGING
                        isDraggingActive = true
                        isSingleTapCandidate = false
                        isTwoFingerTapCandidate = false
                        sendButton(0x110, true)
                        if (debug) Log.d("WayshimTouchpad", "long-press drag down t=${event.eventTime}")
                        resetSmoothing()
                        return true
                    }

                    if (dist > touchSlop) {
                        isLongPressPossible = false
                        isSingleTapCandidate = false
                        isTwoFingerTapCandidate = false
                    }

                    val smoothed = applySmoothing(rawDx, rawDy)
                    val smoothDx = smoothed[0]
                    val smoothDy = smoothed[1]
                    if (smoothDx != 0f || smoothDy != 0f) {
                        val dynamicScale = if (mouseAccelEnabled) {
                            val distance = hypot(smoothDx.toDouble(), smoothDy.toDouble()).toFloat()
                            val speedFactor = distance / 10.0f
                            (1.0f + (mouseAccelStrength - 1.0f) * (speedFactor / (1.0f + speedFactor)))
                                .coerceIn(0.3f, 10.0f)
                        } else {
                            mouseAccelStrength
                        }
                        output.onMotion(smoothDx * dynamicScale, smoothDy * dynamicScale)
                    }
                    lastX1 = x
                    lastY1 = y
                } else if (pointerCount == 2 && currentState == STATE_TWO_FINGER) {
                    val x1 = event.getX(0)
                    val y1 = event.getY(0)
                    val x2 = event.getX(1)
                    val y2 = event.getY(1)

                    if (twoFingerMode == TWO_FINGER_UNDECIDED || twoFingerMode == TWO_FINGER_ONE_MOVING) {
                        val classified = classifyTwoFinger(x1, y1, x2, y2)
                        if (classified == TWO_FINGER_NOT_SCROLL) {
                            if (multiFingerGesturesDisabled) {
                                twoFingerMode = TWO_FINGER_IGNORED
                            } else {
                                return declineGesture()
                            }
                        } else if (classified != TWO_FINGER_UNDECIDED) {
                            twoFingerMode = classified
                        }
                    }

                    if (twoFingerMode == TWO_FINGER_SCROLL) {
                        markScroll()
                        val avgDx = ((x1 - lastX1) + (x2 - lastX2)) / 2f
                        val avgDy = ((y1 - lastY1) + (y2 - lastY2)) / 2f
                        if (abs(avgDx) > 0.05f || abs(avgDy) > 0.05f) {
                            isTwoFingerTapCandidate = false
                            val scale = if (scrollReversed) -scrollSpeed else scrollSpeed
                            if (abs(avgDy) > abs(avgDx) * AXIS_DOMINANCE_RATIO) {
                                output.onScroll(0, -avgDy * scale)
                            }
                            if (abs(avgDx) > abs(avgDy) * AXIS_DOMINANCE_RATIO) {
                                output.onScroll(1, avgDx * scale)
                            }
                            lastX1 = x1; lastY1 = y1
                            lastX2 = x2; lastY2 = y2
                        }
                    } else {
                        lastX1 = x1; lastY1 = y1
                        lastX2 = x2; lastY2 = y2
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pointerCount - 1 == 1) {
                    isMultiFinger = false
                    isSingleTapCandidate = false
                    isLongPressPossible = false
                    val idx = if (event.actionIndex == 0) 1 else 0
                    lastX1 = event.getX(idx); startX1 = lastX1
                    lastY1 = event.getY(idx); startY1 = lastY1
                    downTime1 = event.eventTime
                    hasLongPressed = false
                    currentState = STATE_ONE_FINGER
                    resetSmoothing()
                }
            }
            MotionEvent.ACTION_UP -> {
                val duration = event.eventTime - streamDownTime
                val isQuickTap = duration < 300

                if (isDraggingActive) {
                    sendButton(0x110, false)
                    isDraggingActive = false
                    resetTouchpadState()
                    resetSmoothing()
                    return true
                }
                if (tapAllowed(event.eventTime) && isTwoFingerTapCandidate &&
                    twoFingerMaxTravel <= twoFingerTapSlop && isQuickTap
                ) {
                    sendButton(0x111, true)
                    sendButton(0x111, false)
                    resetTouchpadState()
                    resetSmoothing()
                    return true
                }
                if (tapAllowed(event.eventTime) && currentState == STATE_ONE_FINGER &&
                    isSingleTapCandidate && isQuickTap
                ) {
                    val gap = event.eventTime - lastTapTime
                    val dist = hypot((lastX1 - lastTapX).toDouble(), (lastY1 - lastTapY).toDouble()).toFloat()
                    if (synthesizeDoubleTap && gap < 300 && dist < touchSlop && !isDoubleTapPending) {
                        isDoubleTapPending = true
                        sendButton(0x110, true)
                        sendButton(0x110, false)
                        sendButton(0x110, true)
                        sendButton(0x110, false)
                        isDoubleTapPending = false
                        lastTapTime = 0
                    } else {
                        sendButton(0x110, true)
                        sendButton(0x110, false)
                        lastTapTime = event.eventTime
                        lastTapX = lastX1
                        lastTapY = lastY1
                        isDoubleTapPending = false
                    }
                    resetTouchpadState()
                    resetSmoothing()
                    return true
                }
                resetTouchpadState()
                resetSmoothing()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (isDraggingActive) {
                    sendButton(0x110, false)
                    isDraggingActive = false
                }
                resetTouchpadState()
                resetSmoothing()
            }
        }
        return true
    }

    private fun forwardAsTouch(event: MotionEvent) {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) {
            releaseForwardedTouches()
            return
        }
        if (!computeGestureTransform()) return

        val upIndex = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            event.actionIndex
        } else {
            -1
        }
        var sent = false

        for (i in 0 until event.pointerCount) {
            if (i == upIndex) continue
            val id = event.getPointerId(i)
            mapToCursorSquare(event.getX(i), event.getY(i))
            val slot = forwardedSlot(id)
            if (slot < 0) {
                if (addForwarded(id, mappedPoint[0], mappedPoint[1])) {
                    output.onTouch(TOUCH_DOWN, id, mappedPoint[0], mappedPoint[1])
                    sent = true
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                forwardedX[slot] = mappedPoint[0]
                forwardedY[slot] = mappedPoint[1]
                output.onTouch(TOUCH_MOVE, id, mappedPoint[0], mappedPoint[1])
                sent = true
            }
        }

        if (upIndex >= 0) {
            val id = event.getPointerId(upIndex)
            mapToCursorSquare(event.getX(upIndex), event.getY(upIndex))
            if (removeForwarded(id)) {
                output.onTouch(TOUCH_UP, id, mappedPoint[0], mappedPoint[1])
                sent = true
            }
        }

        if (sent) output.onTouchFrame()
    }

    private fun releaseForwardedTouches() {
        if (forwardedCount == 0) return
        for (i in 0 until forwardedCount) {
            output.onTouch(TOUCH_UP, forwardedIds[i], forwardedX[i], forwardedY[i])
        }
        forwardedCount = 0
        output.onTouchFrame()
    }

    private fun computeGestureTransform(): Boolean {
        if (inputRangeX <= 0f || inputRangeY <= 0f) return false
        val cursorX = output.cursorX()
        val cursorY = output.cursorY()
        if (!cursorX.isFinite() || !cursorY.isFinite()) return false
        gestureFactor = gestureScale / maxOf(inputRangeX, inputRangeY)
        gestureOffsetX = cursorX - (inputMinX + inputRangeX / 2f) * gestureFactor
        gestureOffsetY = cursorY - (inputMinY + inputRangeY / 2f) * gestureFactor
        return true
    }

    private fun mapToCursorSquare(x: Float, y: Float) {
        mappedPoint[0] = x * gestureFactor + gestureOffsetX
        mappedPoint[1] = y * gestureFactor + gestureOffsetY
    }

    private fun forwardedSlot(pointerId: Int): Int {
        for (i in 0 until forwardedCount) {
            if (forwardedIds[i] == pointerId) return i
        }
        return -1
    }

    private fun addForwarded(pointerId: Int, x: Float, y: Float): Boolean {
        if (forwardedCount >= MAX_FORWARDED) return false
        forwardedIds[forwardedCount] = pointerId
        forwardedX[forwardedCount] = x
        forwardedY[forwardedCount] = y
        forwardedCount++
        return true
    }

    private fun removeForwarded(pointerId: Int): Boolean {
        val slot = forwardedSlot(pointerId)
        if (slot < 0) return false
        forwardedCount--
        for (i in slot until forwardedCount) {
            forwardedIds[i] = forwardedIds[i + 1]
            forwardedX[i] = forwardedX[i + 1]
            forwardedY[i] = forwardedY[i + 1]
        }
        return true
    }

    private fun resetTouchpadState() {
        currentState = STATE_IDLE
        isSingleTapCandidate = false
        isTwoFingerTapCandidate = false
        isDoubleTapPending = false
        hasLongPressed = false
        isDraggingActive = false
        isLongPressPossible = false
        isMultiFinger = false
        twoFingerMode = TWO_FINGER_UNDECIDED
        twoFingerMaxTravel = 0f
        scrollInStream = false
        streamDownTime = 0L
        multiFingerIgnored = false
        gestureUnhandled = false
    }

    private fun resetSmoothing() {
        smoothedDx = 0f
        smoothedDy = 0f
        accumulatedX = 0f
        accumulatedY = 0f
        smoothInitialized = false
    }

    private fun applySmoothing(rawDx: Float, rawDy: Float): FloatArray {
        if (rawDx == 0f && rawDy == 0f) return floatArrayOf(0f, 0f)
        if (!mouseAccelEnabled) {
            accumulatedX += rawDx
            accumulatedY += rawDy
        } else {
            if (!smoothInitialized) {
                smoothedDx = rawDx
                smoothedDy = rawDy
                smoothInitialized = true
            } else {
                smoothedDx = SMOOTHING_FACTOR * rawDx + (1 - SMOOTHING_FACTOR) * smoothedDx
                smoothedDy = SMOOTHING_FACTOR * rawDy + (1 - SMOOTHING_FACTOR) * smoothedDy
            }
            accumulatedX += smoothedDx
            accumulatedY += smoothedDy
        }

        var outX = 0f
        var outY = 0f
        if (abs(accumulatedX) >= ACCUMULATED_THRESHOLD) {
            outX = accumulatedX
            accumulatedX = 0f
        }
        if (abs(accumulatedY) >= ACCUMULATED_THRESHOLD) {
            outY = accumulatedY
            accumulatedY = 0f
        }
        return floatArrayOf(outX, outY)
    }

    companion object {
        const val TOUCH_DOWN = 0
        const val TOUCH_UP = 1
        const val TOUCH_MOVE = 2

        private const val STATE_IDLE = 0
        private const val STATE_ONE_FINGER = 1
        private const val STATE_TWO_FINGER = 2
        private const val STATE_DRAGGING = 3

        private const val TOUCH_LONG_PRESS_TIMEOUT = 500L

        private const val TWO_FINGER_UNDECIDED = 0
        private const val TWO_FINGER_ONE_MOVING = 1
        private const val TWO_FINGER_SCROLL = 2
        private const val TWO_FINGER_NOT_SCROLL = 3
        private const val TWO_FINGER_IGNORED = 4

        private const val TWO_FINGER_TAP_SLOP_FACTOR = 2.0f

        const val DEFAULT_SCROLL_THRESHOLD_FACTOR = 0.5f
        const val DEFAULT_MOVE_THRESHOLD_FACTOR = 2.35f
        private const val AXIS_DOMINANCE_RATIO = 0.5f
        const val DEFAULT_SCROLL_SPEED = 0.5f
        const val DEFAULT_GESTURE_SCALE = 800f

        private const val SMOOTHING_FACTOR = 0.45f
        private const val ACCUMULATED_THRESHOLD = 0.1f
        private const val MAX_FORWARDED = 10

        private fun maxMag(a: Float, b: Float): Float = if (abs(a) > abs(b)) a else b
        private fun minMag(a: Float, b: Float): Float = if (abs(a) < abs(b)) a else b
    }
}

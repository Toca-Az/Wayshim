package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * Owns touch, mouse, touchpad, stylus, and button-state translation between
 * Android MotionEvents/KeyEvents and the native Wayland consumer.
 */
internal class InputBridgeController(
    private val viewport: DisplayViewport,
    private val sessionController: DisplaySessionController,
    private val pointerController: CapturedPointerController
) {
    private var screenTouchpad: Touchpad? = null
    private var isTouchpadMode = false
    private var disableMultiFingerGestures = false
    private var pointerAccelEnabled = false
    private var touchpadScrollSpeed = Touchpad.DEFAULT_SCROLL_SPEED
    private var touchpadScrollReversed = false
    private var lastTouchpadBtnPressed = 0
    private var savedBS = 0

    @JvmField
    val tabletBridge = TabletBridge(this)

    private val ledgerSender = object : TouchLedger.Sender {
        override fun touch(action: Int, id: Int, x: Float, y: Float) {
            sessionController.native?.sendTouch(action, x, y, id)
        }

        override fun frame() {
            sessionController.native?.sendTouchFrame()
        }

        override fun touchBatch(
            actions: IntArray,
            xs: FloatArray,
            ys: FloatArray,
            ids: IntArray,
            count: Int,
            withFrame: Boolean
        ) {
            sessionController.native?.sendTouchBatch(actions, xs, ys, ids, count, withFrame)
        }
    }

    private val forwardedTouches = TouchLedger(ledgerSender)

    fun getNative(): Native? = sessionController.native

    fun dispatchScreenTouchpad(event: MotionEvent) {
        screenTouchpad?.onTouch(event)
    }

    fun initTouchpads(ctx: Context, prefs: SharedPreferences) {
        isTouchpadMode = prefs.getBoolean(AppSettingsStore.KEY_TOUCHPAD_MODE, false)
        screenTouchpad = Touchpad(ctx, TouchpadOutput(true, SLOT_OFFSET_SCREEN_TOUCHPAD), true)
        pointerController.initTouchpad(Touchpad(ctx, TouchpadOutput(false, SLOT_OFFSET_CAPTURED_TOUCHPAD), false))
        applyTouchpadPrefs(prefs)
    }

    fun setTouchpadMode(enabled: Boolean) {
        isTouchpadMode = enabled
    }

    fun applyTouchpadPrefs(prefs: SharedPreferences) {
        val capturedTouchpadAccel = prefs.getFloat(AppSettingsStore.KEY_MOUSE_SPEED, 1.0f).coerceIn(0.5f, 10.0f)
        val evdevMouseSpeed = prefs.getFloat(
            AppSettingsStore.KEY_EVDEV_MOUSE_SPEED,
            AppSettingsStore.DEFAULT_EVDEV_MOUSE_SPEED
        ).coerceIn(0.5f, 10.0f)
        pointerAccelEnabled = prefs.getBoolean(AppSettingsStore.KEY_POINTER_ACCEL, false)
        touchpadScrollSpeed = prefs.getFloat(AppSettingsStore.KEY_SCROLL_SPEED, Touchpad.DEFAULT_SCROLL_SPEED)
            .coerceIn(0.05f, 5.0f)
        touchpadScrollReversed = prefs.getBoolean(AppSettingsStore.KEY_SCROLL_REVERSE, false)
        disableMultiFingerGestures = prefs.getBoolean(AppSettingsStore.KEY_DISABLE_MULTI_FINGER_GESTURES, false)
        pointerController.applyPrefs(prefs, capturedTouchpadAccel, evdevMouseSpeed, pointerAccelEnabled)
        applyTouchpadPrefs(prefs, screenTouchpad)
        applyTouchpadPrefs(prefs, pointerController.capturedTouchpad)
    }

    private fun applyTouchpadPrefs(prefs: SharedPreferences, pad: Touchpad?) {
        if (pad == null) return
        if (pad !== screenTouchpad) {
            pad.setTapFilter(
                prefs.getBoolean(AppSettingsStore.KEY_PAD_TAP, true),
                prefs.getInt(AppSettingsStore.KEY_PAD_SCROLL_GUARD_MS, 0),
                false
            )
        }
        pad.setAccelStrength(prefs.getFloat(AppSettingsStore.KEY_MOUSE_SPEED, 1.0f).coerceIn(0.5f, 10.0f))
        pad.setAccelEnabled(pointerAccelEnabled)
        pad.setScrollSpeed(prefs.getFloat(AppSettingsStore.KEY_SCROLL_SPEED, Touchpad.DEFAULT_SCROLL_SPEED))
        pad.setScrollReversed(prefs.getBoolean(AppSettingsStore.KEY_SCROLL_REVERSE, false))
        pad.setGestureThresholds(
            prefs.getFloat(AppSettingsStore.KEY_SCROLL_THRESHOLD, Touchpad.DEFAULT_SCROLL_THRESHOLD_FACTOR),
            prefs.getFloat(AppSettingsStore.KEY_MOVE_THRESHOLD, Touchpad.DEFAULT_MOVE_THRESHOLD_FACTOR)
        )
        pad.setGestureScale(prefs.getFloat(AppSettingsStore.KEY_GESTURE_SCALE, Touchpad.DEFAULT_GESTURE_SCALE))
        pad.setMultiFingerGesturesDisabled(
            prefs.getBoolean(AppSettingsStore.KEY_DISABLE_MULTI_FINGER_GESTURES, false)
        )
    }

    fun updateTouchpadBounds(capturedEvent: MotionEvent?) {
        val width = viewport.pointerViewWidth()
        val height = viewport.pointerViewHeight()
        screenTouchpad?.let {
            it.setInputBounds(0f, 0f, width.toFloat(), height.toFloat())
            it.setOutputSize(width, height)
        }
        pointerController.updateCapturedTouchpadBounds(capturedEvent, width, height)
    }

    fun onPointerCaptureChanged(hasCapture: Boolean) {
        tabletBridge.cancelAll(SystemClock.uptimeMillis())
        if (!hasCapture) {
            releaseAllMouseButtons()
            pointerController.resetCapturedTouchpadGesture()
        }
    }

    fun releaseScreenTouches() {
        forwardedTouches.releaseAll()
        screenTouchpad?.cancel()
        tabletBridge.cancelAll(SystemClock.uptimeMillis())
    }

    fun handleTouchEventFromActivity(event: MotionEvent): Boolean {
        tabletBridge.handleTabletMotionEvent(event)
        val mouseEvent = isMouseEvent(event)
        val root = viewport.root
        if (mouseEvent && event.actionMasked == MotionEvent.ACTION_DOWN &&
            pointerController.pointerCaptureWanted() && root != null && !root.hasPointerCapture()
        ) {
            pointerController.requestPointerCaptureAfterClick()
        }

        if (isTouchpadMode && !mouseEvent) {
            updateTouchpadBounds(null)
            tabletBridge.dispatchTouchpadWithoutTablet(event)
            return true
        }

        if (mouseEvent) {
            return when (event.classification) {
                CLASSIFICATION_TWO_FINGER_SWIPE -> handleTouchpadScroll(event)
                CLASSIFICATION_MULTI_FINGER_SWIPE, CLASSIFICATION_PINCH ->
                    disableMultiFingerGestures || handleTouchEvent(event)
                else -> handleMouseEvent(event)
            }
        }
        return handleTouchEvent(event)
    }

    fun handleGenericMotionEventFromActivity(event: MotionEvent): Boolean {
        if (TabletBridge.containsTabletPointer(event)) {
            tabletBridge.handleTabletMotionEvent(event)
            return true
        }
        if (isMouseEvent(event)) {
            val action = event.actionMasked
            val root = viewport.root
            if (action == MotionEvent.ACTION_BUTTON_PRESS &&
                pointerController.pointerCaptureWanted() && root != null && !root.hasPointerCapture()
            ) {
                pointerController.requestPointerCaptureAfterClick()
            }
            when (action) {
                MotionEvent.ACTION_HOVER_MOVE -> {
                    val nativeCoords = convertToNativeCoords(event.x, event.y)
                    pointerController.setPointerPosition(event.x, event.y)
                    sessionController.native?.sendMouseMotion(
                        nativeCoords[0], nativeCoords[1],
                        event.getAxisValue(MotionEvent.AXIS_RELATIVE_X),
                        event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                    )
                    return true
                }
                MotionEvent.ACTION_SCROLL -> {
                    val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                    sessionController.native?.let { n ->
                        if (vScroll != 0f) n.sendMouseScroll(0, -vScroll * 10)
                        if (hScroll != 0f) n.sendMouseScroll(1, hScroll * 10)
                    }
                    return true
                }
                MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                    updateMouseButtonStateFromEvent(event)
                    return true
                }
            }
        }
        return false
    }

    fun resetLastTouchpadBtnPressed() {
        lastTouchpadBtnPressed = 0
    }

    fun updateMouseButtonState(currentBS: Int) {
        val n = sessionController.native
        for (btn in BUTTON_MAP) {
            val wasDown = (savedBS and btn[0]) != 0
            val isDown = (currentBS and btn[0]) != 0
            if (wasDown != isDown) n?.sendMouseButton(btn[1], isDown)
        }
        savedBS = currentBS
    }

    fun updateMouseButtonStateFromEvent(event: MotionEvent) {
        updateMouseButtonState(MotionEventFilter.effectiveButtonState(event))
    }

    fun updateTouchpadButtonStateFromEvent(event: MotionEvent) {
        val action = event.actionMasked
        var bs = event.buttonState
        if (action == MotionEvent.ACTION_BUTTON_PRESS) {
            val wire = pointerController.clickpadButton(event)
            lastTouchpadBtnPressed = if (wire == 0x111) {
                MotionEvent.BUTTON_SECONDARY
            } else {
                MotionEvent.BUTTON_PRIMARY
            }
            bs = (bs and (MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY).inv()) or lastTouchpadBtnPressed
        } else if (action == MotionEvent.ACTION_BUTTON_RELEASE) {
            bs = bs and (MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY).inv()
            lastTouchpadBtnPressed = 0
        } else if (lastTouchpadBtnPressed != 0) {
            bs = (bs and (MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY).inv()) or lastTouchpadBtnPressed
        }
        updateMouseButtonState(bs)
    }

    fun releaseAllMouseButtons() {
        if (savedBS == 0) return
        val n = sessionController.native
        for (btn in BUTTON_MAP) {
            if ((savedBS and btn[0]) != 0) n?.sendMouseButton(btn[1], false)
        }
        savedBS = 0
    }

    fun isMouseKeyEvent(event: KeyEvent): Boolean =
        event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)

    fun touchpadScrollScale(): Float {
        val stretch = viewport.isAutoStretch
        val customH = viewport.customHeight
        val vh = viewport.viewHeight
        val scale = viewport.surfaceScale
        val nativeScale = if (stretch) {
            if (customH > 0 && vh > 0) customH.toFloat() / vh else 0.5f
        } else {
            if (scale > 0f) 1.0f / scale else 0.5f
        }
        val dir = if (touchpadScrollReversed) -1.0f else 1.0f
        return nativeScale * touchpadScrollSpeed * 0.4f * dir
    }

    fun convertToNativeCoords(x: Float, y: Float): FloatArray =
        viewport.convertToNativeCoords(x, y)

    private fun isMouseEvent(event: MotionEvent): Boolean {
        val source = event.source
        if (event.pointerCount == 0) return false
        val toolType = event.getToolType(minOf(event.actionIndex, event.pointerCount - 1))
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) return false
        if ((source and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) return false
        if ((source and InputDevice.SOURCE_MOUSE) != InputDevice.SOURCE_MOUSE) return false
        return toolType == MotionEvent.TOOL_TYPE_MOUSE || toolType == MotionEvent.TOOL_TYPE_FINGER
    }

    private fun handleMouseEvent(event: MotionEvent): Boolean {
        var dx = 0f
        var dy = 0f
        val nativeCoords = convertToNativeCoords(event.x, event.y)
        if (event.historySize > 0) {
            val last = event.historySize - 1
            dx = (event.x - event.getHistoricalX(0, last)) * viewport.nativeScaleX()
            dy = (event.y - event.getHistoricalY(0, last)) * viewport.nativeScaleY()
        }
        if (event.x.isFinite() && event.y.isFinite()) {
            pointerController.setPointerPosition(event.x, event.y)
        }
        sessionController.native?.sendMouseMotion(nativeCoords[0], nativeCoords[1], dx, dy)
        updateMouseButtonStateFromEvent(event)
        return true
    }

    private fun handleTouchpadScroll(event: MotionEvent): Boolean {
        val n = sessionController.native ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                var scrollX = 0f
                var scrollY = 0f
                for (i in 0 until event.historySize) {
                    scrollX += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, i)
                    scrollY += event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, i)
                }
                scrollX += event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE)
                scrollY += event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE)
                val scale = touchpadScrollScale()
                if (scrollY != 0f) n.sendMouseScroll(0, scrollY * scale)
                if (scrollX != 0f) n.sendMouseScroll(1, scrollX * scale)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                n.sendMouseScroll(0, 0f)
                n.sendMouseScroll(1, 0f)
            }
        }
        return true
    }

    private fun handleTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val pointerIdx = event.actionIndex
        val pointerId = event.getPointerId(pointerIdx)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                forwardedTouches.releaseAll()
                if (TabletBridge.isTabletTool(event.getToolType(pointerIdx))) return true
                val downCoords = convertToNativeCoords(event.getX(pointerIdx), event.getY(pointerIdx))
                forwardedTouches.send(0, pointerId, downCoords[0], downCoords[1])
                forwardedTouches.frame()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (TabletBridge.isTabletTool(event.getToolType(pointerIdx))) return true
                val downCoords = convertToNativeCoords(event.getX(pointerIdx), event.getY(pointerIdx))
                forwardedTouches.send(0, pointerId, downCoords[0], downCoords[1])
                forwardedTouches.frame()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (TabletBridge.isTabletTool(event.getToolType(pointerIdx))) return true
                val upCoords = convertToNativeCoords(event.getX(pointerIdx), event.getY(pointerIdx))
                forwardedTouches.send(1, pointerId, upCoords[0], upCoords[1])
                if (action == MotionEvent.ACTION_UP) forwardedTouches.releaseAll()
                forwardedTouches.frame()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    if (TabletBridge.isTabletTool(event.getToolType(i))) continue
                    val moveCoords = convertToNativeCoords(event.getX(i), event.getY(i))
                    forwardedTouches.send(2, event.getPointerId(i), moveCoords[0], moveCoords[1])
                }
                forwardedTouches.frame()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                forwardedTouches.releaseAll()
                return true
            }
        }
        return false
    }

    private inner class TouchpadOutput(
        private val emitMotion: Boolean,
        private val slotOffset: Int
    ) : Touchpad.Output {
        private val batch = TouchLedger.BatchBuffer(8)

        override fun onMotion(dx: Float, dy: Float) {
            if (emitMotion) pointerController.movePointerBy(dx, dy)
        }

        override fun onScroll(axis: Int, value: Float) {
            sessionController.native?.sendMouseScroll(axis, value)
        }

        override fun onButton(button: Int, pressed: Boolean) {
            sessionController.native?.sendMouseButton(button, pressed)
        }

        override fun onTouch(action: Int, pointerId: Int, x: Float, y: Float) {
            if (pointerId !in 0 until TOUCHPAD_SLOT_RANGE) return
            val coords = convertToNativeCoords(x, y)
            batch.enqueue(action, slotOffset + pointerId, coords[0], coords[1])
        }

        override fun onTouchFrame() {
            batch.flush(ledgerSender)
        }

        override fun cursorX(): Float = pointerController.pointerX
        override fun cursorY(): Float = pointerController.pointerY
    }

    companion object {
        private const val CLASSIFICATION_TWO_FINGER_SWIPE = 3
        private const val CLASSIFICATION_MULTI_FINGER_SWIPE = 4
        private const val CLASSIFICATION_PINCH = 5

        private val BUTTON_MAP = arrayOf(
            intArrayOf(MotionEvent.BUTTON_PRIMARY, 0x110),
            intArrayOf(MotionEvent.BUTTON_SECONDARY, 0x111),
            intArrayOf(MotionEvent.BUTTON_TERTIARY, 0x112),
            intArrayOf(MotionEvent.BUTTON_BACK, 0x113),
            intArrayOf(MotionEvent.BUTTON_FORWARD, 0x114)
        )

        const val SLOT_OFFSET_CAPTURED_TOUCHPAD = 32
        const val SLOT_OFFSET_SCREEN_TOUCHPAD = 64
        private const val TOUCHPAD_SLOT_RANGE = 32
    }
}

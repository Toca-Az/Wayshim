package com.wayshim.consumer

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.util.SparseArray
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.hypot

/**
 * Manages virtual pointer coordinates, Android Pointer Capture state,
 * relative mouse / raw hardware touchpad delta scaling, and click-drag
 * tracking.
 */
internal class CapturedPointerController(
    private val context: Context,
    private val viewport: DisplayViewport,
    private val sessionController: DisplaySessionController,
    private val uiHandler: Handler
) {
    private var inputBridge: InputBridgeController? = null
    private var immersive: ImmersiveInputController? = null

    var capturedTouchpad: Touchpad? = null
        private set
    private var capturedPadDeviceId = -1

    private var pointerCaptureEnabled = false
    private var pointerCaptureSuppressed = false
    @Volatile
    private var captureMouseForced = false

    private var pointerCaptureBackUpPending = false
    private var pointerCaptureBackWildcard = false
    private var pointerCaptureBackDeviceId = 0
    private var pointerCaptureBackDownTime = 0L

    private var _pointerX = Float.NaN
    private var _pointerY = Float.NaN

    private var capturedTouchpadAccel = 1.0f
    private var evdevMouseSpeed = AppSettingsStore.DEFAULT_EVDEV_MOUSE_SPEED
    private var pointerAccelEnabled = false

    private var capturedTouchpadBaselineValid = false
    private var capturedTouchpadBaselinePointers = 0
    private var capturedTouchpadLastCentroidX = 0f
    private var capturedTouchpadLastCentroidY = 0f
    private val capturedTouchpadResolvedDelta = FloatArray(2)

    private val buttonDragLastX = SparseArray<Float>()
    private val buttonDragLastY = SparseArray<Float>()

    fun attachDependencies(inputBridge: InputBridgeController?, immersive: ImmersiveInputController?) {
        this.inputBridge = inputBridge
        this.immersive = immersive
    }

    fun setImmersive(immersive: ImmersiveInputController?) {
        this.immersive = immersive
    }

    fun initTouchpad(pad: Touchpad?) {
        capturedTouchpad = pad
    }

    fun clickpadButton(event: MotionEvent): Int =
        capturedTouchpad?.clickpadButton(event) ?: 0x110

    fun applyPrefs(
        prefs: SharedPreferences,
        capturedTouchpadAccel: Float,
        evdevMouseSpeed: Float,
        pointerAccelEnabled: Boolean
    ) {
        this.capturedTouchpadAccel = capturedTouchpadAccel
        this.evdevMouseSpeed = evdevMouseSpeed
        this.pointerAccelEnabled = pointerAccelEnabled
        this.pointerCaptureEnabled = prefs.getBoolean(AppSettingsStore.KEY_POINTER_CAPTURE, false)
    }

    fun setPointerCaptureEnabled(enabled: Boolean) {
        pointerCaptureEnabled = enabled
    }

    fun clearSuppressed() {
        pointerCaptureSuppressed = false
    }

    fun resetCaptureMouseForced() {
        captureMouseForced = false
    }

    fun pointerCaptureWanted(): Boolean {
        val directPointers = immersive?.usesDirectPointers() == true
        return !directPointers && (pointerCaptureEnabled || captureMouseForced)
    }

    fun onPointerConstraintChanged(active: Boolean) {
        uiHandler.post {
            captureMouseForced = active
            viewport.root?.post { syncPointerCapture() }
        }
    }

    fun syncPointerCapture() {
        val root = viewport.root ?: return
        val shouldCapture = pointerCaptureWanted() && !pointerCaptureSuppressed && root.hasWindowFocus()
        if (shouldCapture) {
            if (!root.hasPointerCapture()) root.requestPointerCapture()
        } else if (root.hasPointerCapture()) {
            root.releasePointerCapture()
        }
    }

    fun releasePointerCapture(suppressUntilClick: Boolean) {
        if (suppressUntilClick) pointerCaptureSuppressed = true
        inputBridge?.releaseAllMouseButtons()
        resetCapturedTouchpadGesture()
        viewport.root?.let { root ->
            if (root.hasPointerCapture()) root.releasePointerCapture()
        }
    }

    fun releasePointerCaptureFromBack() {
        releasePointerCapture(true)
        trackPointerCaptureBack(null)
        showPointerCaptureReleasedToast()
    }

    fun requestPointerCaptureAfterClick() {
        val root = viewport.root
        if (!pointerCaptureWanted() || root == null) return
        pointerCaptureSuppressed = false
        root.post { syncPointerCapture() }
    }

    fun handlePointerCaptureBackKey(event: KeyEvent): Boolean {
        val isMouse = inputBridge?.isMouseKeyEvent(event) == true
        if (event.keyCode != KeyEvent.KEYCODE_BACK || isMouse || isKeyboardBackKey(event)) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) return matchesTrackedPointerCaptureBack(event)
            clearPointerCaptureBackTracking()
            val root = viewport.root
            if (root != null && root.hasPointerCapture()) {
                releasePointerCapture(true)
                trackPointerCaptureBack(event)
                showPointerCaptureReleasedToast()
                return true
            }
            return false
        }
        if (event.action == KeyEvent.ACTION_UP && matchesTrackedPointerCaptureBack(event)) {
            clearPointerCaptureBackTracking()
            return true
        }
        return false
    }

    private fun clearPointerCaptureBackTracking() {
        pointerCaptureBackUpPending = false
        pointerCaptureBackWildcard = false
        pointerCaptureBackDeviceId = 0
        pointerCaptureBackDownTime = 0L
    }

    private fun trackPointerCaptureBack(event: KeyEvent?) {
        pointerCaptureBackUpPending = true
        pointerCaptureBackWildcard = event == null
        if (event != null) {
            pointerCaptureBackDeviceId = event.deviceId
            pointerCaptureBackDownTime = event.downTime
        }
    }

    private fun matchesTrackedPointerCaptureBack(event: KeyEvent): Boolean =
        pointerCaptureBackUpPending && (
            pointerCaptureBackWildcard ||
                (pointerCaptureBackDeviceId == event.deviceId && pointerCaptureBackDownTime == event.downTime)
            )

    private fun showPointerCaptureReleasedToast() {
        EditorialUi.showToast(context, R.string.pointer_capture_released)
    }

    fun ensurePointerPosition() {
        val width = viewport.pointerViewWidth()
        val height = viewport.pointerViewHeight()
        if (width <= 0 || height <= 0) return
        val originX = viewport.pointerOriginX()
        val originY = viewport.pointerOriginY()
        if (!_pointerX.isFinite()) _pointerX = originX + width / 2f
        if (!_pointerY.isFinite()) _pointerY = originY + height / 2f
        _pointerX = _pointerX.coerceIn(originX, originX + width)
        _pointerY = _pointerY.coerceIn(originY, originY + height)
    }

    fun setPointerPosition(x: Float, y: Float) {
        _pointerX = x
        _pointerY = y
        ensurePointerPosition()
    }

    val pointerX: Float
        get() {
            ensurePointerPosition()
            return _pointerX
        }

    val pointerY: Float
        get() {
            ensurePointerPosition()
            return _pointerY
        }

    fun movePointerBy(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite() || (dx == 0f && dy == 0f)) return
        ensurePointerPosition()
        val width = viewport.pointerViewWidth()
        val height = viewport.pointerViewHeight()
        if (width <= 0 || height <= 0) return

        val originX = viewport.pointerOriginX()
        val originY = viewport.pointerOriginY()
        _pointerX = (_pointerX + dx).coerceIn(originX, originX + width)
        _pointerY = (_pointerY + dy).coerceIn(originY, originY + height)
        val scaleX = viewport.pointerScaleX()
        val scaleY = viewport.pointerScaleY()
        sessionController.native?.sendMouseMotion(
            (_pointerX - originX) * scaleX,
            (_pointerY - originY) * scaleY,
            dx * scaleX,
            dy * scaleY
        )
    }

    fun updateCapturedTouchpadBounds(capturedEvent: MotionEvent?, width: Int, height: Int) {
        val pad = capturedTouchpad ?: return
        pad.setOutputSize(width, height)
        if (capturedEvent == null || capturedEvent.deviceId == capturedPadDeviceId) return
        val xRange = capturedPadRange(capturedEvent, MotionEvent.AXIS_X)
        val yRange = capturedPadRange(capturedEvent, MotionEvent.AXIS_Y)
        if (xRange == null || yRange == null || xRange.range <= 0f || yRange.range <= 0f) return
        capturedPadDeviceId = capturedEvent.deviceId
        pad.setInputBounds(xRange.min, yRange.min, xRange.range, yRange.range)
    }

    fun resetCapturedTouchpadGesture() {
        capturedTouchpad?.cancel()
        capturedTouchpadBaselineValid = false
        capturedTouchpadBaselinePointers = 0
        capturedTouchpadLastCentroidX = 0f
        capturedTouchpadLastCentroidY = 0f
        inputBridge?.resetLastTouchpadBtnPressed()
    }

    fun handleCapturedPointerEvent(event: MotionEvent): Boolean {
        if (TabletBridge.containsTabletPointer(event)) {
            inputBridge?.tabletBridge?.handleTabletMotionEvent(event)
            return true
        }
        val touchpad = event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
        val relativeMouse = !touchpad && event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
        if (!relativeMouse && !touchpad) return false
        val nativeHandle = sessionController.native ?: return true
        if (touchpad) return handleCapturedTouchpadEvent(event)

        val action = event.actionMasked
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) {
            val isTouchpadDevice = event.device?.supportsSource(InputDevice.SOURCE_TOUCHPAD) == true
            for (i in 0 until event.historySize) {
                val hx = event.getHistoricalX(0, i)
                val hy = event.getHistoricalY(0, i)
                if (isTouchpadDevice) sendCapturedTouchpadMotion(hx, hy) else sendCapturedMouseMotion(hx, hy)
            }
            if (isTouchpadDevice) sendCapturedTouchpadMotion(event.x, event.y)
            else sendCapturedMouseMotion(event.x, event.y)
        }

        if (action == MotionEvent.ACTION_SCROLL) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            if (vScroll != 0f) nativeHandle.sendMouseScroll(0, -vScroll * 10f)
            if (hScroll != 0f) nativeHandle.sendMouseScroll(1, hScroll * 10f)
        }

        if (action == MotionEvent.ACTION_CANCEL) {
            inputBridge?.releaseAllMouseButtons()
        } else {
            inputBridge?.updateMouseButtonStateFromEvent(event)
        }
        return true
    }

    private fun handleCapturedTouchpadEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val pointerCount = event.pointerCount
        val hasButton = event.buttonState != 0 ||
            action == MotionEvent.ACTION_BUTTON_PRESS ||
            action == MotionEvent.ACTION_BUTTON_RELEASE
        val canceled = action == MotionEvent.ACTION_CANCEL ||
            ((action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) &&
                (event.flags and MotionEvent.FLAG_CANCELED) != 0)
        val explicitScroll = (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) &&
            hasCapturedTouchpadScrollAxes(event)
        val scrollEvent = action == MotionEvent.ACTION_SCROLL || explicitScroll

        val leftOrRightHeld = (MotionEventFilter.effectiveButtonState(event) and
            (MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY)) != 0
        if (!leftOrRightHeld) {
            buttonDragLastX.clear()
            buttonDragLastY.clear()
        }

        when {
            canceled -> {
                capturedTouchpad?.cancel()
                capturedTouchpadBaselineValid = false
            }
            scrollEvent -> {
                capturedTouchpad?.cancel()
                for (i in 0 until event.historySize) sendCapturedTouchpadScrollAxes(event, i)
                sendCapturedTouchpadScrollAxes(event, -1)
                capturedTouchpadBaselineValid = false
            }
            hasButton -> capturedTouchpad?.cancel()
            else -> capturedTouchpad?.let { pad ->
                updateCapturedTouchpadBounds(event, viewport.pointerViewWidth(), viewport.pointerViewHeight())
                pad.onTouch(event)
            }
        }

        if (!canceled && !scrollEvent && capturedTouchpad?.isForwardingTouch != true) {
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    setCapturedTouchpadBaseline(event, -1)
                    for (i in 0 until event.historySize) {
                        val rx = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_X, 0, i)
                        val ry = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_Y, 0, i)
                        if (rx != 0f || ry != 0f) sendCapturedTouchpadMotion(rx, ry)
                    }
                    val rx = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_X, 0, -1)
                    val ry = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_Y, 0, -1)
                    if (rx != 0f || ry != 0f) sendCapturedTouchpadMotion(rx, ry)
                    buttonDragLastX.clear()
                    buttonDragLastY.clear()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    capturedTouchpadBaselineValid = false
                    buttonDragLastX.clear()
                    buttonDragLastY.clear()
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerCount == 2) {
                        val remIdx = if (event.actionIndex == 0) 1 else 0
                        capturedTouchpadLastCentroidX = event.getX(remIdx)
                        capturedTouchpadLastCentroidY = event.getY(remIdx)
                        capturedTouchpadBaselinePointers = 1
                        capturedTouchpadBaselineValid = true
                    } else {
                        capturedTouchpadBaselineValid = false
                    }
                    buttonDragLastX.clear()
                    buttonDragLastY.clear()
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                    if (pointerCount == 1) {
                        for (i in 0 until event.historySize) processCapturedTouchpadMotionSample(event, i)
                        processCapturedTouchpadMotionSample(event, -1)
                    } else if (leftOrRightHeld) {
                        processCapturedTouchpadButtonDrag(event)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    capturedTouchpadBaselineValid = false
                    buttonDragLastX.clear()
                    buttonDragLastY.clear()
                }
            }
        }

        if (action == MotionEvent.ACTION_CANCEL) {
            inputBridge?.resetLastTouchpadBtnPressed()
            inputBridge?.releaseAllMouseButtons()
        } else {
            inputBridge?.updateTouchpadButtonStateFromEvent(event)
        }
        return true
    }

    private fun processCapturedTouchpadMotionSample(event: MotionEvent, historyPos: Int) {
        if (event.pointerCount != 1) return
        val dx = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_X, 0, historyPos)
        val dy = capturedTouchpadAxis(event, MotionEvent.AXIS_RELATIVE_Y, 0, historyPos)
        val fallback = applyCapturedTouchpadAbsoluteFallback(event, historyPos, dx, dy)
        sendCapturedTouchpadMotion(fallback[0], fallback[1])
    }

    private fun processCapturedTouchpadButtonDrag(event: MotionEvent) {
        val pointerCount = event.pointerCount
        if (pointerCount < 2) return
        val scaleX = capturedTouchpadCoordinateScale(event, MotionEvent.AXIS_X, true)
        val scaleY = capturedTouchpadCoordinateScale(event, MotionEvent.AXIS_Y, false)

        for (i in buttonDragLastX.size() - 1 downTo 0) {
            val id = buttonDragLastX.keyAt(i)
            if (event.findPointerIndex(id) < 0) {
                buttonDragLastX.removeAt(i)
                buttonDragLastY.delete(id)
            }
        }

        var bestDx = 0f
        var bestDy = 0f
        var bestMag = -1f
        for (i in 0 until pointerCount) {
            val id = event.getPointerId(i)
            val lastX = buttonDragLastX.get(id, Float.NaN)
            val lastY = buttonDragLastY.get(id, Float.NaN)
            if (lastX.isNaN() || lastY.isNaN()) continue
            val dx = (event.getX(i) - lastX) * scaleX
            val dy = (event.getY(i) - lastY) * scaleY
            val mag = dx * dx + dy * dy
            if (mag > bestMag) {
                bestMag = mag
                bestDx = dx
                bestDy = dy
            }
        }

        for (i in 0 until pointerCount) {
            val id = event.getPointerId(i)
            buttonDragLastX.put(id, event.getX(i))
            buttonDragLastY.put(id, event.getY(i))
        }

        if (bestMag > 0f) sendCapturedTouchpadMotion(bestDx, bestDy)
    }

    private fun applyCapturedTouchpadAbsoluteFallback(
        event: MotionEvent,
        historyPos: Int,
        dxIn: Float,
        dyIn: Float
    ): FloatArray {
        var dx = dxIn
        var dy = dyIn
        val pointerCount = event.pointerCount
        val centroidX = capturedTouchpadCentroid(event, historyPos, true)
        val centroidY = capturedTouchpadCentroid(event, historyPos, false)
        if (dx == 0f && dy == 0f && capturedTouchpadBaselineValid &&
            capturedTouchpadBaselinePointers == pointerCount
        ) {
            dx = (centroidX - capturedTouchpadLastCentroidX) *
                capturedTouchpadCoordinateScale(event, MotionEvent.AXIS_X, true)
            dy = (centroidY - capturedTouchpadLastCentroidY) *
                capturedTouchpadCoordinateScale(event, MotionEvent.AXIS_Y, false)
        }
        capturedTouchpadLastCentroidX = centroidX
        capturedTouchpadLastCentroidY = centroidY
        capturedTouchpadBaselinePointers = pointerCount
        capturedTouchpadBaselineValid = true
        capturedTouchpadResolvedDelta[0] = dx
        capturedTouchpadResolvedDelta[1] = dy
        return capturedTouchpadResolvedDelta
    }

    private fun capturedTouchpadCoordinateScale(event: MotionEvent, axis: Int, xAxis: Boolean): Float {
        val device = event.device ?: return 0f
        val range = device.getMotionRange(axis, InputDevice.SOURCE_TOUCHPAD) ?: device.getMotionRange(axis)
        val span = range?.range ?: 0f
        val size = if (xAxis) viewport.pointerViewWidth() else viewport.pointerViewHeight()
        return if (span > 0f && size > 0) size / span else 0f
    }

    private fun computePointerScale(baseSpeed: Float, speedRatio: Float): Float {
        if (!pointerAccelEnabled) return baseSpeed
        val scale = 1.0f + (baseSpeed - 1.0f) * (speedRatio / (1.0f + speedRatio))
        return scale.coerceIn(0.3f, 10.0f)
    }

    private fun sendCapturedPointerMotion(dx: Float, dy: Float, baseSpeed: Float) {
        if (dx == 0f && dy == 0f) return
        val scale = if (captureMouseForced) {
            baseSpeed
        } else {
            val distance = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            computePointerScale(baseSpeed, distance / 10.0f)
        }
        movePointerBy(dx * scale, dy * scale)
    }

    private fun sendCapturedMouseMotion(dx: Float, dy: Float) =
        sendCapturedPointerMotion(dx, dy, evdevMouseSpeed)

    fun sendCapturedTouchpadMotion(dx: Float, dy: Float) =
        sendCapturedPointerMotion(dx, dy, capturedTouchpadAccel)

    private fun sendCapturedTouchpadScrollAxes(event: MotionEvent, historyPos: Int) {
        if (event.pointerCount <= 0) return
        val nativeHandle = sessionController.native ?: return
        val vScroll = capturedTouchpadAxis(event, MotionEvent.AXIS_VSCROLL, 0, historyPos)
        val hScroll = capturedTouchpadAxis(event, MotionEvent.AXIS_HSCROLL, 0, historyPos)
        if (vScroll != 0f || hScroll != 0f) {
            if (vScroll != 0f) nativeHandle.sendMouseScroll(0, -vScroll * 10f)
            if (hScroll != 0f) nativeHandle.sendMouseScroll(1, hScroll * 10f)
            return
        }
        val gestureX = capturedTouchpadAxis(event, MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 0, historyPos)
        val gestureY = capturedTouchpadAxis(event, MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, 0, historyPos)
        val scale = inputBridge?.touchpadScrollScale() ?: 0.4f
        if (gestureY != 0f) nativeHandle.sendMouseScroll(0, gestureY * scale)
        if (gestureX != 0f) nativeHandle.sendMouseScroll(1, gestureX * scale)
    }

    private fun hasCapturedTouchpadScrollAxes(event: MotionEvent): Boolean {
        if (event.pointerCount <= 0) return false
        for (i in 0 until event.historySize) {
            if (hasScrollAxesAt(event, i)) return true
        }
        return hasScrollAxesAt(event, -1)
    }

    private fun hasScrollAxesAt(event: MotionEvent, historyPos: Int): Boolean =
        capturedTouchpadAxis(event, MotionEvent.AXIS_VSCROLL, 0, historyPos) != 0f ||
            capturedTouchpadAxis(event, MotionEvent.AXIS_HSCROLL, 0, historyPos) != 0f ||
            capturedTouchpadAxis(event, MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 0, historyPos) != 0f ||
            capturedTouchpadAxis(event, MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, 0, historyPos) != 0f

    private fun setCapturedTouchpadBaseline(event: MotionEvent, historyPos: Int) {
        capturedTouchpadLastCentroidX = capturedTouchpadCentroid(event, historyPos, true)
        capturedTouchpadLastCentroidY = capturedTouchpadCentroid(event, historyPos, false)
        capturedTouchpadBaselinePointers = event.pointerCount
        capturedTouchpadBaselineValid = capturedTouchpadBaselinePointers > 0
    }

    companion object {
        private fun isKeyboardBackKey(event: KeyEvent): Boolean {
            if (event.scanCode == 0) return false
            val device = InputDevice.getDevice(event.deviceId)
            return device != null && !device.isVirtual &&
                device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        }

        private fun capturedPadRange(event: MotionEvent, axis: Int): InputDevice.MotionRange? {
            val device = event.device ?: return null
            return device.getMotionRange(axis, InputDevice.SOURCE_TOUCHPAD) ?: device.getMotionRange(axis)
        }

        private fun capturedTouchpadAxis(event: MotionEvent, axis: Int, pointerIndex: Int, historyPos: Int): Float =
            if (historyPos >= 0) event.getHistoricalAxisValue(axis, pointerIndex, historyPos)
            else event.getAxisValue(axis, pointerIndex)

        private fun capturedTouchpadCentroid(event: MotionEvent, historyPos: Int, xAxis: Boolean): Float {
            val pointerCount = event.pointerCount
            if (pointerCount <= 0) return 0f
            var total = 0f
            for (i in 0 until pointerCount) {
                total += if (historyPos >= 0) {
                    if (xAxis) event.getHistoricalX(i, historyPos) else event.getHistoricalY(i, historyPos)
                } else {
                    if (xAxis) event.getX(i) else event.getY(i)
                }
            }
            return total / pointerCount
        }
    }
}

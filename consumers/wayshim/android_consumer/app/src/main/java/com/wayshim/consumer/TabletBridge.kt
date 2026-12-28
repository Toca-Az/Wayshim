package com.wayshim.consumer

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

/**
 * Translates Android stylus/eraser MotionEvents into [TabletInput] frames,
 * and filters stylus pointers out of multi-touch streams before they reach
 * [Touchpad].
 */
internal class TabletBridge(private val controller: InputBridgeController) {
    private val tabletInput = TabletInput { frame ->
        controller.getNative()?.sendTabletSample(
            frame.toolId, frame.toolType, frame.capabilities,
            frame.deviceId, frame.x, frame.y, frame.pressure,
            frame.tiltX, frame.tiltY, frame.distance,
            frame.flags, frame.buttons, frame.timeMsec
        )
    }
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {}
        override fun onInputDeviceRemoved(deviceId: Int) {
            tabletInput.cancelDevice(deviceId, SystemClock.uptimeMillis())
        }
        override fun onInputDeviceChanged(deviceId: Int) {
            tabletInput.cancelDevice(deviceId, SystemClock.uptimeMillis())
        }
    }
    private var inputManager: InputManager? = null
    private var deviceListenerRegistered = false

    fun registerDeviceListener(context: Context, handler: Handler) {
        if (inputManager == null) {
            inputManager = context.getSystemService(InputManager::class.java)
        }
        val im = inputManager
        if (im != null && !deviceListenerRegistered) {
            im.registerInputDeviceListener(deviceListener, handler)
            deviceListenerRegistered = true
        }
    }

    fun unregisterDeviceListener() {
        val im = inputManager
        if (im != null && deviceListenerRegistered) {
            im.unregisterInputDeviceListener(deviceListener)
            deviceListenerRegistered = false
        }
    }

    fun cancelAll(timeMsec: Long) = tabletInput.cancelAll(timeMsec)

    fun resetIdentitySession() = tabletInput.resetSession()

    fun handleTabletMotionEvent(event: MotionEvent) {
        val action = event.actionMasked
        val eventTime = event.eventTime
        if (action == MotionEvent.ACTION_CANCEL) {
            tabletInput.cancelDevice(event.deviceId, eventTime)
            return
        }
        if (!containsTabletPointer(event)) return

        val capabilities = tabletCapabilities(event)
        val buttons = tabletButtons(event)
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) {
            for (history in 0 until event.historySize) {
                val time = event.getHistoricalEventTime(history)
                for (pointer in 0 until event.pointerCount) {
                    if (isTabletTool(event.getToolType(pointer))) {
                        sendTabletPointerSample(event, pointer, history, capabilities, buttons, action, time)
                    }
                }
            }
        }
        for (pointer in 0 until event.pointerCount) {
            if (isTabletTool(event.getToolType(pointer))) {
                sendTabletPointerSample(event, pointer, -1, capabilities, buttons, action, eventTime)
            }
        }
    }

    fun dispatchTouchpadWithoutTablet(event: MotionEvent) {
        if (!containsTabletPointer(event) || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            controller.dispatchScreenTouchpad(event)
            return
        }
        val fingers = filterTabletPointers(event, false) ?: return
        try {
            controller.dispatchScreenTouchpad(fingers)
        } finally {
            fingers.recycle()
        }
    }

    private fun sendTabletPointerSample(
        event: MotionEvent,
        pointer: Int,
        history: Int,
        capabilities: Int,
        buttons: Int,
        action: Int,
        timeMsec: Long
    ) {
        val tool = if (event.getToolType(pointer) == MotionEvent.TOOL_TYPE_ERASER) {
            TabletInput.TOOL_ERASER
        } else {
            TabletInput.TOOL_PEN
        }
        val current = history < 0
        val actionIndex = event.actionIndex
        val pressure = normalizedTabletAxis(event, MotionEvent.AXIS_PRESSURE, pointer, history)
        val hoveringAction = action == MotionEvent.ACTION_HOVER_ENTER ||
            action == MotionEvent.ACTION_HOVER_MOVE ||
            action == MotionEvent.ACTION_HOVER_EXIT
        var tipDown = !hoveringAction && pressure > 0f
        if (current && pointer == actionIndex) {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                tipDown = true
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                tipDown = false
            }
        }
        val proximity = !(current && pointer == actionIndex && action == MotionEvent.ACTION_HOVER_EXIT)
        val sampleButtons = if (proximity) buttons else 0

        val x = if (current) event.getX(pointer) else event.getHistoricalX(pointer, history)
        val y = if (current) event.getY(pointer) else event.getHistoricalY(pointer, history)
        val nativeCoords = controller.convertToNativeCoords(x, y)

        var tiltX = 0f
        var tiltY = 0f
        if ((capabilities and TabletInput.CAP_TILT) != 0) {
            val tilt = tabletAxis(event, MotionEvent.AXIS_TILT, pointer, history)
            val orientation = tabletAxis(event, MotionEvent.AXIS_ORIENTATION, pointer, history)
            val projected = TabletInput.projectTilt(tilt, orientation)
            tiltX = projected[0]
            tiltY = projected[1]
        }
        val distance = if ((capabilities and TabletInput.CAP_DISTANCE) != 0) {
            normalizedTabletAxis(event, MotionEvent.AXIS_DISTANCE, pointer, history)
        } else {
            0f
        }

        val tipState = when {
            hoveringAction -> TabletInput.TIP_STATE_UP
            current && pointer == actionIndex &&
                (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) ->
                TabletInput.TIP_STATE_DOWN
            current && pointer == actionIndex &&
                (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) ->
                TabletInput.TIP_STATE_UP
            else -> TabletInput.TIP_STATE_UNKNOWN
        }

        tabletInput.update(
            TabletInput.Sample(
                event.deviceId, event.getPointerId(pointer),
                tool, capabilities, nativeCoords[0], nativeCoords[1], pressure,
                tiltX, tiltY, distance, proximity, tipDown, tipState,
                false, sampleButtons, timeMsec
            )
        )
    }

    companion object {
        @JvmStatic
        fun isTabletTool(toolType: Int): Boolean =
            toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

        @JvmStatic
        fun containsTabletPointer(event: MotionEvent): Boolean {
            for (i in 0 until event.pointerCount) {
                if (isTabletTool(event.getToolType(i))) return true
            }
            return false
        }

        @JvmStatic
        fun filterTabletPointers(source: MotionEvent, keepTablet: Boolean): MotionEvent? {
            val buttonMask = if (keepTablet) {
                0.inv()
            } else {
                (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY).inv()
            }
            return MotionEventFilter.filterPointers(
                source,
                { ev, idx -> isTabletTool(ev.getToolType(idx)) == keepTablet },
                true,
                buttonMask
            )
        }

        private fun tabletButtons(event: MotionEvent): Int {
            val state = MotionEventFilter.effectiveButtonState(event)
            var buttons = 0
            if ((state and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) buttons = buttons or TabletInput.BUTTON_PRIMARY
            if ((state and MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) buttons = buttons or TabletInput.BUTTON_SECONDARY
            return buttons
        }

        private fun tabletCapabilities(event: MotionEvent): Int {
            var capabilities = 0
            if (tabletMotionRange(event, MotionEvent.AXIS_PRESSURE) != null) capabilities = capabilities or TabletInput.CAP_PRESSURE
            if (tabletMotionRange(event, MotionEvent.AXIS_TILT) != null &&
                tabletMotionRange(event, MotionEvent.AXIS_ORIENTATION) != null
            ) {
                capabilities = capabilities or TabletInput.CAP_TILT
            }
            if (tabletMotionRange(event, MotionEvent.AXIS_DISTANCE) != null) capabilities = capabilities or TabletInput.CAP_DISTANCE
            return capabilities
        }

        private fun tabletMotionRange(event: MotionEvent, axis: Int): InputDevice.MotionRange? {
            val device = event.device ?: return null
            return device.getMotionRange(axis, event.source) ?: device.getMotionRange(axis)
        }

        private fun tabletAxis(event: MotionEvent, axis: Int, pointer: Int, history: Int): Float =
            if (history < 0) event.getAxisValue(axis, pointer) else event.getHistoricalAxisValue(axis, pointer, history)

        private fun normalizedTabletAxis(event: MotionEvent, axis: Int, pointer: Int, history: Int): Float {
            var value = tabletAxis(event, axis, pointer, history)
            val range = tabletMotionRange(event, axis)
            if (range != null && range.max > range.min) {
                value = (value - range.min) / (range.max - range.min)
            }
            return if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        }
    }
}

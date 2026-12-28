package com.wayshim.consumer

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Tracks active pen tools and commits each sample as one native tablet frame. */
internal class TabletInput(private val sender: Sender) {
    fun interface Sender {
        fun send(frame: Frame)
    }

    /** One timestamped Android sample before assigning its stable active-tool id. */
    class Sample(
        @JvmField val deviceId: Int,
        @JvmField val pointerId: Int,
        @JvmField val toolType: Int,
        @JvmField val capabilities: Int,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Float,
        tiltY: Float,
        distance: Float,
        @JvmField val proximity: Boolean,
        @JvmField val tipDown: Boolean,
        @JvmField val tipState: Int,
        @JvmField val canceled: Boolean,
        buttons: Int,
        @JvmField val timeMsec: Long
    ) {
        @JvmField val x: Float = if (x.isFinite()) x else 0f
        @JvmField val y: Float = if (y.isFinite()) y else 0f
        @JvmField val pressure: Float = if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0f
        @JvmField val tiltX: Float = if (tiltX.isFinite()) tiltX.coerceIn(-90f, 90f) else 0f
        @JvmField val tiltY: Float = if (tiltY.isFinite()) tiltY.coerceIn(-90f, 90f) else 0f
        @JvmField val distance: Float = if (distance.isFinite()) distance.coerceIn(0f, 1f) else 0f
        @JvmField val buttons: Int = buttons and (BUTTON_PRIMARY or BUTTON_SECONDARY)

        constructor(
            deviceId: Int,
            pointerId: Int,
            toolType: Int,
            capabilities: Int,
            x: Float,
            y: Float,
            pressure: Float,
            tiltX: Float,
            tiltY: Float,
            distance: Float,
            proximity: Boolean,
            tipDown: Boolean,
            canceled: Boolean,
            buttons: Int,
            timeMsec: Long
        ) : this(
            deviceId, pointerId, toolType, capabilities, x, y, pressure,
            tiltX, tiltY, distance, proximity, tipDown,
            TIP_STATE_UNKNOWN, canceled, buttons, timeMsec
        )
    }

    /** Immutable native call; FRAME state is the final field group committed. */
    class Frame(
        @JvmField val toolId: Int,
        sample: Sample,
        @JvmField val flags: Int,
        @JvmField val buttons: Int,
        @JvmField val timeMsec: Long
    ) {
        @JvmField val toolType: Int = sample.toolType
        @JvmField val capabilities: Int = sample.capabilities
        @JvmField val deviceId: Int = sample.deviceId
        @JvmField val x: Float = sample.x
        @JvmField val y: Float = sample.y
        @JvmField val pressure: Float = sample.pressure
        @JvmField val tiltX: Float = sample.tiltX
        @JvmField val tiltY: Float = sample.tiltY
        @JvmField val distance: Float = sample.distance
    }

    private class ActiveTool(val id: Int, var last: Sample) {
        var tipDown: Boolean = last.tipDown
        var tipStateKnown: Boolean = last.tipState != TIP_STATE_UNKNOWN
    }

    private data class Identity(
        val deviceId: Int,
        val pointerId: Int,
        val toolType: Int,
        val capabilities: Int
    ) {
        constructor(sample: Sample) : this(
            sample.deviceId, sample.pointerId, sample.toolType, sample.capabilities
        )
    }

    private val active = HashMap<Long, ActiveTool>()
    private val identities = HashMap<Identity, Int>()
    private var nextToolId = 1

    fun update(sample: Sample?) {
        if (sample == null) return
        val key = key(sample.deviceId, sample.pointerId)
        var tool = active[key]

        if (sample.canceled) {
            cancel(tool, sample.timeMsec)
            active.remove(key)
            return
        }
        if (!sample.proximity) {
            if (tool != null) {
                tool.last = sample
                sender.send(Frame(tool.id, sample, 0, 0, sample.timeMsec))
                active.remove(key)
            }
            return
        }

        if (tool == null || tool.last.toolType != sample.toolType ||
            tool.last.capabilities != sample.capabilities
        ) {
            if (tool != null) {
                cancel(tool, sample.timeMsec)
                active.remove(key)
            }
            val toolId = allocateToolId(sample)
            if (toolId == 0) return
            tool = ActiveTool(toolId, sample)
            active[key] = tool
        }

        when (sample.tipState) {
            TIP_STATE_DOWN -> {
                tool.tipDown = true
                tool.tipStateKnown = true
            }
            TIP_STATE_UP -> {
                tool.tipDown = false
                tool.tipStateKnown = true
            }
            else -> if (!tool.tipStateKnown) {
                tool.tipDown = sample.tipDown
            }
        }
        tool.last = sample
        val flags = FLAG_PROXIMITY or (if (tool.tipDown) FLAG_TIP_DOWN else 0)
        sender.send(Frame(tool.id, sample, flags, sample.buttons, sample.timeMsec))
    }

    fun cancelDevice(deviceId: Int, timeMsec: Long) {
        val it = active.values.iterator()
        while (it.hasNext()) {
            val tool = it.next()
            if (tool.last.deviceId == deviceId) {
                cancel(tool, timeMsec)
                it.remove()
            }
        }
    }

    fun cancelAll(timeMsec: Long) {
        active.values.forEach { cancel(it, timeMsec) }
        active.clear()
    }

    fun resetSession() {
        check(active.isEmpty()) { "tablet tools must be canceled before session reset" }
        identities.clear()
        nextToolId = 1
    }

    fun hasActiveTools(): Boolean = active.isNotEmpty()

    private fun cancel(tool: ActiveTool?, timeMsec: Long) {
        if (tool != null) sender.send(Frame(tool.id, tool.last, FLAG_CANCELED, 0, timeMsec))
    }

    private fun allocateToolId(sample: Sample): Int {
        val identity = Identity(sample)
        identities[identity]?.let { return it }
        if (nextToolId <= 0) return 0
        val id = nextToolId++
        identities[identity] = id
        return id
    }

    companion object {
        const val TOOL_PEN = 1
        const val TOOL_ERASER = 2

        const val TIP_STATE_UNKNOWN = 0
        const val TIP_STATE_DOWN = 1
        const val TIP_STATE_UP = 2

        const val CAP_PRESSURE = 1
        const val CAP_TILT = 2
        const val CAP_DISTANCE = 4

        const val FLAG_PROXIMITY = 1
        const val FLAG_TIP_DOWN = 2
        const val FLAG_CANCELED = 4

        const val BUTTON_PRIMARY = 1
        const val BUTTON_SECONDARY = 2

        @JvmStatic
        fun projectTilt(tiltRadians: Float, azimuthRadians: Float): FloatArray {
            if (!tiltRadians.isFinite() || !azimuthRadians.isFinite()) return floatArrayOf(0f, 0f)
            val tilt = tiltRadians.toDouble().coerceIn(0.0, Math.PI / 2.0)
            val tangent = tan(tilt)
            val tiltX = -atan(tangent * sin(azimuthRadians.toDouble()))
            val tiltY = atan(tangent * cos(azimuthRadians.toDouble()))
            return floatArrayOf(Math.toDegrees(tiltX).toFloat(), Math.toDegrees(tiltY).toFloat())
        }

        private fun key(deviceId: Int, pointerId: Int): Long =
            (deviceId.toLong() shl 32) or (pointerId.toLong() and 0xffffffffL)
    }
}

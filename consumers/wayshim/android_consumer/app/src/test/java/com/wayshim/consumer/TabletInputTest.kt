package com.wayshim.consumer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabletInputTest {
    private val frames = ArrayList<TabletInput.Frame>()
    private val input = TabletInput { frames.add(it) }

    private fun sample(
        device: Int,
        pointer: Int,
        type: Int,
        proximity: Boolean,
        tipDown: Boolean,
        buttons: Int,
        time: Long
    ) = TabletInput.Sample(
        device, pointer, type,
        TabletInput.CAP_PRESSURE or TabletInput.CAP_TILT or TabletInput.CAP_DISTANCE,
        100f, 200f, 0.6f, 12f, -8f, 0.25f, proximity, tipDown,
        if (tipDown) TabletInput.TIP_STATE_DOWN else TabletInput.TIP_STATE_UP,
        false, buttons, time
    )

    @Test
    fun hoverContactButtonAndExitKeepOneToolIdAndCommitStateLast() {
        input.update(sample(4, 2, TabletInput.TOOL_PEN, true, false, TabletInput.BUTTON_PRIMARY, 1000))
        input.update(sample(4, 2, TabletInput.TOOL_PEN, true, true, TabletInput.BUTTON_PRIMARY, 1016))
        input.update(sample(4, 2, TabletInput.TOOL_PEN, false, false, 0, 1032))

        assertEquals(3, frames.size)
        assertEquals(frames[0].toolId, frames[1].toolId)
        assertEquals(frames[1].toolId, frames[2].toolId)
        assertEquals(TabletInput.FLAG_PROXIMITY, frames[0].flags)
        assertEquals(TabletInput.FLAG_PROXIMITY or TabletInput.FLAG_TIP_DOWN, frames[1].flags)
        assertEquals(0, frames[2].flags)
        assertEquals(0, frames[2].buttons)
        assertEquals(1032, frames[2].timeMsec)
        assertFalse(input.hasActiveTools())
    }

    @Test
    fun devicesAndPointersRemainIndependentDuringMixedInput() {
        input.update(sample(3, 0, TabletInput.TOOL_PEN, true, true, 0, 10))
        input.update(sample(3, 1, TabletInput.TOOL_ERASER, true, false, 0, 11))
        input.update(sample(8, 0, TabletInput.TOOL_PEN, true, false, 0, 12))

        assertEquals(3, frames.size)
        assertNotEquals(frames[0].toolId, frames[1].toolId)
        assertNotEquals(frames[0].toolId, frames[2].toolId)
        assertEquals(TabletInput.TOOL_ERASER, frames[1].toolType)
        input.cancelDevice(3, 13)
        assertEquals(5, frames.size)
        assertEquals(TabletInput.FLAG_CANCELED, frames[3].flags)
        assertEquals(TabletInput.FLAG_CANCELED, frames[4].flags)
        assertEquals(0, frames[3].buttons)
        assertTrue(input.hasActiveTools())
    }

    @Test
    fun cancelAllReleasesEveryToolAndClampsInvalidAxes() {
        input.update(
            TabletInput.Sample(
                1, 0, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
                Float.NaN, 200f, 1.5f, 120f, -120f, -1f,
                true, true, false, TabletInput.BUTTON_SECONDARY, 20
            )
        )
        input.update(sample(2, 0, TabletInput.TOOL_ERASER, true, false, 0, 21))
        assertEquals(0f, frames[0].x, 0f)
        assertEquals(1f, frames[0].pressure, 0f)
        assertEquals(90f, frames[0].tiltX, 0f)
        assertEquals(-90f, frames[0].tiltY, 0f)
        assertEquals(0f, frames[0].distance, 0f)

        input.cancelAll(22)
        assertEquals(4, frames.size)
        assertEquals(TabletInput.FLAG_CANCELED, frames[2].flags)
        assertEquals(TabletInput.FLAG_CANCELED, frames[3].flags)
        assertFalse(input.hasActiveTools())
    }

    @Test
    fun repeatedProximityCyclesReuseTheSameBackendToolId() {
        for (cycle in 0 until 24) {
            val time = cycle * 2L
            input.update(sample(5, 7, TabletInput.TOOL_PEN, true, false, 0, time))
            input.update(sample(5, 7, TabletInput.TOOL_PEN, false, false, 0, time + 1))
        }

        assertEquals(48, frames.size)
        val firstId = frames[0].toolId
        assertTrue(firstId in 1..16)
        for (frame in frames) assertEquals(firstId, frame.toolId)
        assertFalse(input.hasActiveTools())
    }

    @Test
    fun explicitTipContactSurvivesZeroPressureMoveSamples() {
        val down = TabletInput.Sample(
            2, 4, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
            10f, 20f, 0f, 0f, 0f, 0f,
            true, false, TabletInput.TIP_STATE_DOWN, false, 0, 100
        )
        val move = TabletInput.Sample(
            2, 4, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
            11f, 21f, 0f, 0f, 0f, 0f,
            true, false, TabletInput.TIP_STATE_UNKNOWN, false, 0, 116
        )
        input.update(down)
        input.update(move)

        assertEquals(TabletInput.FLAG_PROXIMITY or TabletInput.FLAG_TIP_DOWN, frames[0].flags)
        assertEquals(TabletInput.FLAG_PROXIMITY or TabletInput.FLAG_TIP_DOWN, frames[1].flags)
        assertEquals(0f, frames[1].pressure, 0f)
    }

    @Test
    fun unknownInitialContactFallsBackToPressureUntilStateBecomesExplicit() {
        val pressurized = TabletInput.Sample(
            2, 4, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
            10f, 20f, 0.5f, 0f, 0f, 0f,
            true, true, TabletInput.TIP_STATE_UNKNOWN, false, 0, 100
        )
        val pressureReleased = TabletInput.Sample(
            2, 4, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
            11f, 21f, 0f, 0f, 0f, 0f,
            true, false, TabletInput.TIP_STATE_UNKNOWN, false, 0, 116
        )
        input.update(pressurized)
        input.update(pressureReleased)

        assertEquals(TabletInput.FLAG_PROXIMITY or TabletInput.FLAG_TIP_DOWN, frames[0].flags)
        assertEquals(TabletInput.FLAG_PROXIMITY, frames[1].flags)
    }

    @Test
    fun androidTiltAzimuthProjectsToSignedWaylandAxes() {
        val towardScreenBottom = TabletInput.projectTilt((Math.PI / 4).toFloat(), 0f)
        val towardScreenRight = TabletInput.projectTilt((Math.PI / 4).toFloat(), (-Math.PI / 2).toFloat())
        val towardScreenTop = TabletInput.projectTilt((Math.PI / 4).toFloat(), Math.PI.toFloat())

        assertEquals(0f, towardScreenBottom[0], 0.001f)
        assertEquals(45f, towardScreenBottom[1], 0.001f)
        assertEquals(45f, towardScreenRight[0], 0.001f)
        assertEquals(0f, towardScreenRight[1], 0.001f)
        assertEquals(0f, towardScreenTop[0], 0.001f)
        assertEquals(-45f, towardScreenTop[1], 0.001f)
    }

    @Test
    fun cancelOfOnePointerDoesNotCancelAnotherOrReleaseTwice() {
        input.update(sample(9, 1, TabletInput.TOOL_PEN, true, true, 0, 10))
        input.update(sample(9, 2, TabletInput.TOOL_ERASER, true, true, 0, 11))
        val cancelFirst = TabletInput.Sample(
            9, 1, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE,
            100f, 200f, 0f, 0f, 0f, 0f, true, false,
            TabletInput.TIP_STATE_UNKNOWN, true, 0, 12
        )
        input.update(cancelFirst)

        assertEquals(3, frames.size)
        assertEquals(TabletInput.FLAG_CANCELED, frames[2].flags)
        assertTrue(input.hasActiveTools())
        input.cancelAll(13)
        assertEquals(4, frames.size)
        assertEquals(TabletInput.FLAG_CANCELED, frames[3].flags)
        assertEquals(frames[1].toolId, frames[3].toolId)
        assertFalse(input.hasActiveTools())
    }

    @Test
    fun capabilityChangesAllocateMetadataStableIdentity() {
        input.update(sample(6, 0, TabletInput.TOOL_PEN, true, false, 0, 1))
        val changed = TabletInput.Sample(
            6, 0, TabletInput.TOOL_PEN, TabletInput.CAP_PRESSURE or TabletInput.CAP_TILT,
            100f, 200f, 0.2f, 10f, 15f, 0f, true, false, false, 0, 2
        )
        input.update(changed)

        assertEquals(3, frames.size)
        assertEquals(TabletInput.FLAG_CANCELED, frames[1].flags)
        assertNotEquals(frames[0].toolId, frames[2].toolId)
        assertEquals(TabletInput.CAP_PRESSURE or TabletInput.CAP_TILT, frames[2].capabilities)
    }

    @Test
    fun identitiesBeyondSixteenReachProducerAndResetOnlyAfterCancel() {
        for (device in 0 until 20) {
            input.update(sample(device, 0, TabletInput.TOOL_PEN, true, false, 0, device.toLong()))
        }
        assertEquals(20, frames.size)
        for (i in 0 until 20) assertEquals(i + 1, frames[i].toolId)

        input.cancelAll(30)
        assertEquals(40, frames.size)
        for (i in 20 until 40) assertEquals(TabletInput.FLAG_CANCELED, frames[i].flags)
        input.resetSession()

        input.update(sample(50, 0, TabletInput.TOOL_PEN, true, false, 0, 31))
        assertEquals(41, frames.size)
        assertEquals(1, frames[40].toolId)
    }
}

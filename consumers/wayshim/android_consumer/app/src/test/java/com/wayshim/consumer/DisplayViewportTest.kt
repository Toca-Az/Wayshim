package com.wayshim.consumer

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayViewportTest {
    @Test
    fun autoStretchMapsViewToCustomResolution() {
        val vp = DisplayViewport()
        vp.setViewSize(1000, 500)
        vp.updateDisplayConfig(2000, 1000, true)

        val coords = vp.convertToNativeCoords(250f, 125f)
        assertEquals(500f, coords[0], 0.001f)
        assertEquals(250f, coords[1], 0.001f)
        assertEquals(0f, vp.pointerOriginX(), 0.001f)
        assertEquals(0f, vp.pointerOriginY(), 0.001f)
        assertEquals(2.0f, vp.pointerScaleX(), 0.001f)
        assertEquals(2.0f, vp.pointerScaleY(), 0.001f)
    }

    @Test
    fun autoStretchWithoutCustomSizeIsIdentity() {
        val vp = DisplayViewport()
        vp.setViewSize(1920, 1080)
        vp.updateDisplayConfig(0, 0, true)

        val coords = vp.convertToNativeCoords(123f, 456f)
        assertEquals(123f, coords[0], 0.001f)
        assertEquals(456f, coords[1], 0.001f)
        assertEquals(1.0f, vp.nativeScaleX(), 0.001f)
        assertEquals(1.0f, vp.nativeScaleY(), 0.001f)
    }
}

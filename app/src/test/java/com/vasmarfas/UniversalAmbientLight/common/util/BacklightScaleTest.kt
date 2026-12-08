package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BacklightScaleTest {

    private fun frame(value: Int) = ByteArray(6) { value.toByte() }

    private fun ByteArray.first() = this[0].toInt() and 0xFF

    @Test
    fun `target follows the backlight but not below the minimum`() {
        assertEquals(0.5f, BacklightScale.target(backlight = 50, minPercent = 15), 0.001f)
        assertEquals(0.15f, BacklightScale.target(backlight = 5, minPercent = 15), 0.001f)
        assertEquals(1f, BacklightScale.target(backlight = 100, minPercent = 15), 0.001f)
        assertEquals(1f, BacklightScale.target(backlight = 140, minPercent = 15), 0.001f)
        assertEquals(0f, BacklightScale.target(backlight = 0, minPercent = 0), 0.001f)
    }

    @Test
    fun `full level returns the same array`() {
        val scale = BacklightScale()
        val rgb = frame(200)

        assertSame(rgb, scale.apply(rgb, nowMs = 0))
    }

    @Test
    fun `level moves to a new target in half a second`() {
        val scale = BacklightScale()
        scale.setTarget(0.5f, nowMs = 1000)

        assertEquals(200, scale.apply(frame(200), nowMs = 1000).first())
        assertEquals(150, scale.apply(frame(200), nowMs = 1250).first())
        assertEquals(100, scale.apply(frame(200), nowMs = 1500).first())
        assertEquals(100, scale.apply(frame(200), nowMs = 5000).first())
    }

    @Test
    fun `changing the target midway continues from the current level`() {
        val scale = BacklightScale()
        scale.setTarget(0.5f, nowMs = 0)
        // На полпути уровень 0,75
        scale.setTarget(1f, nowMs = 250)

        assertEquals(150, scale.apply(frame(200), nowMs = 250).first())
        assertEquals(175, scale.apply(frame(200), nowMs = 500).first())
        val rgb = frame(200)
        assertSame(rgb, scale.apply(rgb, nowMs = 750))
    }

    @Test
    fun `the same target does not restart the transition`() {
        val scale = BacklightScale()
        scale.setTarget(0.5f, nowMs = 0)
        scale.setTarget(0.5f, nowMs = 400)

        assertEquals(100, scale.apply(frame(200), nowMs = 500).first())
    }

    @Test
    fun `scaling does not modify the input frame`() {
        val scale = BacklightScale()
        scale.setTarget(0.5f, nowMs = 0)
        val rgb = frame(200)

        scale.apply(rgb, nowMs = 1000)

        assertEquals(200, rgb.first())
    }
}

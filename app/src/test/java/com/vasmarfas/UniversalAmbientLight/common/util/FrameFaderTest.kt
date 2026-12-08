package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameFaderTest {

    private fun frame(value: Int) = ByteArray(6) { value.toByte() }

    private fun ByteArray.first() = this[0].toInt() and 0xFF

    @Test
    fun `at full level the same array is returned`() {
        val fader = FrameFader()
        val rgb = frame(200)

        assertSame(rgb, fader.apply(rgb, 2, 1, nowMs = 0))
    }

    @Test
    fun `fade out halves the brightness midway and reaches zero after one second`() {
        val fader = FrameFader()
        fader.apply(frame(200), 2, 1, nowMs = 0)

        fader.fadeOut(nowMs = 1000)

        assertEquals(100, fader.fadedLast(nowMs = 1500)!!.rgb.first())
        assertFalse(fader.isDark(nowMs = 1999))
        assertEquals(0, fader.fadedLast(nowMs = 2000)!!.rgb.first())
        assertTrue(fader.isDark(nowMs = 2000))
    }

    @Test
    fun `fade in brings brightness back in half a second`() {
        val fader = FrameFader()
        fader.fadeOut(nowMs = 0)

        fader.fadeIn(nowMs = 1000)

        assertEquals(100, fader.apply(frame(200), 2, 1, nowMs = 1250).first())
        val rgb = frame(200)
        assertSame(rgb, fader.apply(rgb, 2, 1, nowMs = 1500))
    }

    @Test
    fun `reversing midway continues from the current level`() {
        val fader = FrameFader()
        fader.fadeOut(nowMs = 0)
        // Через 400 мс угасания уровень 0,6
        fader.fadeIn(nowMs = 400)

        assertEquals(0.6f, fader.level(nowMs = 400), 0.001f)
        // Разгорание от 0,6 до 1 занимает те же 500 мс
        assertEquals(0.8f, fader.level(nowMs = 650), 0.001f)
    }

    @Test
    fun `a repeated fade out does not restart the transition`() {
        val fader = FrameFader()
        fader.fadeOut(nowMs = 0)
        fader.fadeOut(nowMs = 500)

        assertEquals(0f, fader.level(nowMs = 1000), 0.001f)
    }

    @Test
    fun `the last frame is kept unscaled`() {
        val fader = FrameFader()
        fader.fadeOut(nowMs = 0)
        fader.apply(frame(200), 2, 1, nowMs = 500)

        assertEquals(200, fader.lastFrame!!.rgb.first())
    }

    @Test
    fun `without frames there is nothing to fade`() {
        assertNull(FrameFader().fadedLast(nowMs = 0))
    }

    @Test
    fun `reset returns to full level and forgets the frame`() {
        val fader = FrameFader()
        fader.apply(frame(10), 2, 1, nowMs = 0)
        fader.fadeOut(nowMs = 0)

        fader.reset()

        assertEquals(1f, fader.level(nowMs = 5000), 0f)
        assertNull(fader.lastFrame)
        assertFalse(fader.isFadingOrDark())
    }
}

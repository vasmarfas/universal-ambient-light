package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FadeOutTest {

    private fun frame(value: Int) = ByteArray(6) { value.toByte() }

    private fun ByteArray.first() = this[0].toInt() and 0xFF

    @Test
    fun `awake frames pass unchanged`() {
        val fadeOut = FadeOut()
        val rgb = frame(200)

        assertSame(rgb, fadeOut.apply(rgb, nowMs = 0, asleep = false))
    }

    @Test
    fun `falling asleep fades to black`() {
        val fadeOut = FadeOut(durationMs = 1000)

        assertEquals(200, fadeOut.apply(frame(200), nowMs = 1000, asleep = true).first())
        assertEquals(50, fadeOut.apply(frame(200), nowMs = 1500, asleep = true).first())
        assertEquals(0, fadeOut.apply(frame(200), nowMs = 2000, asleep = true).first())
        assertEquals(0, fadeOut.apply(frame(200), nowMs = 9000, asleep = true).first())
    }

    @Test
    fun `waking up restores frames and the next sleep fades again`() {
        val fadeOut = FadeOut(durationMs = 1000)
        fadeOut.apply(frame(200), nowMs = 0, asleep = true)
        fadeOut.apply(frame(200), nowMs = 2000, asleep = true)

        val rgb = frame(200)
        assertSame(rgb, fadeOut.apply(rgb, nowMs = 3000, asleep = false))
        assertEquals(200, fadeOut.apply(frame(200), nowMs = 4000, asleep = true).first())
        assertEquals(50, fadeOut.apply(frame(200), nowMs = 4500, asleep = true).first())
    }

    @Test
    fun `fade does not modify the input frame`() {
        val fadeOut = FadeOut(durationMs = 1000)
        val rgb = frame(200)
        fadeOut.apply(rgb, nowMs = 0, asleep = true)
        fadeOut.apply(rgb, nowMs = 500, asleep = true)

        assertEquals(200, rgb.first())
    }
}

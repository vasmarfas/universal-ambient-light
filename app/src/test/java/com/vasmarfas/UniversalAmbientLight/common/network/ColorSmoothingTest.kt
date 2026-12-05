package com.vasmarfas.UniversalAmbientLight.common.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сглаживание с включённым таймером живёт на HandlerThread, поэтому здесь проверяется
 * только то, что работает без Android-рантайма: пресеты и прямая отдача кадров.
 */
class ColorSmoothingTest {

    @Test
    fun `the off preset disables smoothing`() {
        val smoothing = ColorSmoothing(null)
        smoothing.applyPreset("off")
        assertFalse(smoothing.isEnabled())
    }

    @Test
    fun `a named preset enables smoothing`() {
        val smoothing = ColorSmoothing(null)
        smoothing.applyPreset("off")
        smoothing.applyPreset("smooth")
        assertTrue(smoothing.isEnabled())
    }

    @Test
    fun `an unknown preset falls back to an enabled one`() {
        val smoothing = ColorSmoothing(null)
        smoothing.applyPreset("off")
        smoothing.applyPreset("nonsense")
        assertTrue(smoothing.isEnabled())
    }

    @Test
    fun `preset names are case insensitive`() {
        val smoothing = ColorSmoothing(null)
        smoothing.applyPreset("OFF")
        assertFalse(smoothing.isEnabled())
    }

    @Test
    fun `disabled smoothing passes colors straight through`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        smoothing.setTargetColors(arrayOf(ColorRgb(10, 20, 30), ColorRgb(40, 50, 60)))
        assertArrayEquals(
            arrayOf(ColorRgb(10, 20, 30), ColorRgb(40, 50, 60)),
            sender.lastFrame
        )
    }

    @Test
    fun `the forwarded frame does not alias the source array`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        val source = arrayOf(ColorRgb(10, 20, 30))
        smoothing.setTargetColors(source)
        source[0].set(200, 200, 200)
        assertEquals(ColorRgb(10, 20, 30), sender.lastFrame?.get(0))
    }

    @Test
    fun `an output delay holds frames back even without smoothing`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        smoothing.setOutputDelay(200)
        smoothing.setTargetColors(arrayOf(ColorRgb(10, 20, 30)))
        assertEquals(0, sender.frames)
    }

    @Test
    fun `removing the delay passes frames straight through again`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        smoothing.setOutputDelay(200)
        smoothing.setOutputDelay(0)
        smoothing.setTargetColors(arrayOf(ColorRgb(10, 20, 30)))
        assertEquals(1, sender.frames)
    }

    @Test
    fun `an empty frame is not forwarded`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        smoothing.setTargetColors(emptyArray())
        assertEquals(0, sender.frames)
    }

    @Test
    fun `a null frame is not forwarded`() {
        val sender = RecordingSender()
        val smoothing = ColorSmoothing(sender)
        smoothing.setEnabled(false)
        smoothing.setTargetColors(null)
        assertEquals(0, sender.frames)
    }

    @Test
    fun `converged frame suppresses duplicate sends until idle resend interval`() {
        val smoothing = ColorSmoothing(null)
        smoothing.setEnabled(false)
        smoothing.setTargetColors(arrayOf(ColorRgb(0, 0, 0)))

        val t0 = 10_000L
        val f1 = smoothing.interpolateFrame(t0, t0 * 1_000_000L)
        assertNotNull(f1)
        assertEquals(ColorRgb(0, 0, 0), f1!![0])

        val f2 = smoothing.interpolateFrame(t0 + 16, (t0 + 16) * 1_000_000L)
        assertNull(f2)
    }

    @Test
    fun `1Hz throttled smoothing accounts for full elapsed second`() {
        val smoothing = newEnabledSmoothing(settlingTimeMs = 1000, updateFrequencyHz = 1)
        val t0 = 1_000L
        // Establish initial tick timestamp at 0
        smoothing.interpolateFrame(t0, t0 * 1_000_000L)

        setTargetNow(smoothing, 255)
        val t1 = t0 + 1_000L
        val out = smoothing.interpolateFrame(t1, t1 * 1_000_000L)
        assertNotNull(out)
        // alpha = 1 - exp(-3 * 1000 / 1000) ≈ 0.95021 -> round(255 * 0.95021) = 242
        assertEquals(242, out!![0].red)
    }

    @Test
    fun `60Hz smoothing is independent of target update offset from the tick`() {
        // Two instances updated at different real-time offsets before their ticks (1ms vs 15ms)
        // must produce identical output for the same tick dt.
        val nearTick = newEnabledSmoothing(settlingTimeMs = 50, updateFrequencyHz = 60)
        val farFromTick = newEnabledSmoothing(settlingTimeMs = 50, updateFrequencyHz = 60)
        val t0 = 1_000L
        nearTick.interpolateFrame(t0, t0 * 1_000_000L)
        farFromTick.interpolateFrame(t0, t0 * 1_000_000L)

        setTargetNow(farFromTick, 255)
        Thread.sleep(15)
        setTargetNow(nearTick, 255)
        Thread.sleep(1)

        val t1 = t0 + 17L
        val outNear = nearTick.interpolateFrame(t1, t1 * 1_000_000L)
        val outFar = farFromTick.interpolateFrame(t1, t1 * 1_000_000L)
        assertNotNull(outNear)
        assertNotNull(outFar)
        assertEquals(outFar!![0].red, outNear!![0].red)

        // Constant-velocity 60Hz ramp with target updates at varying offsets (1ms, 8ms, 15ms)
        val ramp = newEnabledSmoothing(settlingTimeMs = 50, updateFrequencyHz = 60)
        var prevR = 0
        var nowMs = 1_000L
        ramp.interpolateFrame(nowMs, nowMs * 1_000_000L)
        val offsetsMs = longArrayOf(1L, 8L, 15L)
        for (step in 1..15) {
            val targetR = minOf(255, step * 8)
            setTargetNow(ramp, targetR)
            Thread.sleep(offsetsMs[(step - 1) % offsetsMs.size])
            nowMs += 17L
            val out = ramp.interpolateFrame(nowMs, nowMs * 1_000_000L)
            assertNotNull("Frame $step should not be dropped", out)
            val r = out!![0].red
            val delta = r - prevR
            assertTrue("Step $step stalled or jumped unexpectedly: delta=$delta (prev=$prevR, r=$r)", delta in 4..10)
            prevR = r
        }
    }

    private fun newEnabledSmoothing(settlingTimeMs: Int, updateFrequencyHz: Int): ColorSmoothing {
        val smoothing = ColorSmoothing(null)
        smoothing.setEnabled(false)
        smoothing.setUpdateFrequency(updateFrequencyHz)
        smoothing.setSettlingTime(settlingTimeMs)
        smoothing.setTargetColors(arrayOf(ColorRgb(0, 0, 0)))
        val enabledField = ColorSmoothing::class.java.getDeclaredField("mEnabled")
        enabledField.isAccessible = true
        enabledField.setBoolean(smoothing, true)
        return smoothing
    }

    private fun setTargetNow(smoothing: ColorSmoothing, red: Int) {
        val lastUpdField = ColorSmoothing::class.java.getDeclaredField("mLastUpdateTime")
        lastUpdField.isAccessible = true
        lastUpdField.setLong(smoothing, 0L)
        smoothing.setTargetColors(arrayOf(ColorRgb(red, 0, 0)))
    }

    private class RecordingSender : ColorSmoothing.LedDataSender {
        var lastFrame: Array<ColorRgb>? = null
        var frames = 0

        override fun sendLedData(colors: Array<ColorRgb>) {
            lastFrame = colors
            frames++
        }
    }
}

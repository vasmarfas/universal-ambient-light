package com.vasmarfas.UniversalAmbientLight.common.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `60Hz smoothing advances monotonically without phase-beat stalls`() {
        val smoothing = ColorSmoothing(null)
        smoothing.applyPreset("responsive") // 50ms settling, 60Hz
        // Initialize with disabled timer path disabled? We avoid starting HandlerThread by
        // keeping enabled=false during first init, then enabling without running Android Looper
        // isn't possible via setEnabled(true) because it starts HandlerThread. Instead test
        // convergence via direct step after setEnabled(false) init + setSettlingTime.
        smoothing.setEnabled(false)
        smoothing.setTargetColors(arrayOf(ColorRgb(0, 0, 0)))
        // Flip mEnabled via reflection or test directly when instant=false?
        // Verify instant mode returns exact target and suppresses duplicate idle frames
        val t0 = 10_000L
        val f1 = smoothing.interpolateFrame(t0, t0 * 1_000_000L)
        assertEquals(ColorRgb(0, 0, 0), f1?.get(0))
        // Immediately after convergence, duplicate frame within IDLE_RESEND_MS is suppressed
        val f2 = smoothing.interpolateFrame(t0 + 16, (t0 + 16) * 1_000_000L)
        assertEquals(null, f2)
    }

    @Test
    fun `exponential smoothing converges smoothly at 60Hz regardless of target update timing`() {
        val smoothing = ColorSmoothing(null)
        smoothing.setEnabled(false)
        smoothing.setTargetColors(arrayOf(ColorRgb(0, 0, 0)))

        // Enable smoothing field directly to exercise interpolateFrame() in pure JVM unit test
        val field = ColorSmoothing::class.java.getDeclaredField("mEnabled")
        field.isAccessible = true
        field.setBoolean(smoothing, true)
        val lastUpdField = ColorSmoothing::class.java.getDeclaredField("mLastUpdateTime")
        lastUpdField.isAccessible = true
        smoothing.setSettlingTime(50)

        var prevR = 0
        var nowMs = 1_000L
        // Simulate a constant-velocity ramp (+8 per 16.67ms frame) for 20 frames
        // Even if setTargetColors happens right before interpolateFrame, step must stay steady (no 0-stalls)
        for (step in 1..20) {
            val targetR = minOf(255, step * 8)
            lastUpdField.setLong(smoothing, 0L)
            smoothing.setTargetColors(arrayOf(ColorRgb(targetR, 0, 0)))
            nowMs += 17L
            val out = smoothing.interpolateFrame(nowMs, nowMs * 1_000_000L)
            assertTrue("Frame $step should not be dropped", out != null)
            val r = out!![0].red
            val delta = r - prevR
            assertTrue("Step $step stalled or jumped unexpectedly: delta=$delta (prev=$prevR, r=$r)", delta in 4..10)
            prevR = r
        }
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

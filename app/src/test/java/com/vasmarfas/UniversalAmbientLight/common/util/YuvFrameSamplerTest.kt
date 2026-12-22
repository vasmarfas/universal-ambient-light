package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class YuvFrameSamplerTest {

    @Test
    fun `macroblock alignment rounds 270 up to 272`() {
        assertEquals(272, YuvFrameSampler.alignToMacroblock(270))
    }

    @Test
    fun `macroblock alignment keeps exact multiples of 16`() {
        assertEquals(256, YuvFrameSampler.alignToMacroblock(256))
    }

    @Test
    fun `macroblock alignment never drops below 16`() {
        assertEquals(16, YuvFrameSampler.alignToMacroblock(4))
    }

    @Test
    fun `resolve crop keeps valid bounds inside the frame`() {
        assertEquals(
            YuvFrameSampler.Crop(0, 16, 480, 256),
            YuvFrameSampler.resolveCrop(480, 272, 0, 16, 480, 272)
        )
    }

    @Test
    fun `empty crop falls back to the full frame`() {
        assertEquals(
            YuvFrameSampler.Crop(0, 0, 480, 256),
            YuvFrameSampler.resolveCrop(480, 256, 0, 0, 0, 0)
        )
    }

    @Test
    fun `narrow frame computes grid without throwing`() {
        // Регрессия TUVIO TD55UFBHH11: кадр шириной 16 при captureQuality=128
        assertEquals(
            YuvFrameSampler.Grid(step = 1, width = 16, height = 16),
            YuvFrameSampler.computeGrid(cropWidth = 16, cropHeight = 16, captureQuality = 128)
        )
    }

    @Test
    fun `rgb sampling skips cropped green rows in NV12 layout`() {
        // 4x4 NV12: верхние две строки зелёные (Y=16, U=0, V=0), нижние белые (Y=235, U=128, V=128)
        val y = ByteArray(4 * 4) { idx -> if (idx < 8) 16 else 235.toByte() }
        val uv = ByteArray(4 * 2) { idx -> if (idx < 4) 0 else 128.toByte() }
        val yBuf = ByteBuffer.wrap(y)
        val uBuf = ByteBuffer.wrap(uv, 0, uv.size)
        val vBuf = ByteBuffer.wrap(uv, 1, uv.size - 1).slice()

        val crop = YuvFrameSampler.Crop(left = 0, top = 2, width = 4, height = 2)
        val grid = YuvFrameSampler.Grid(step = 2, width = 2, height = 1)
        val out = ByteArray(grid.width * grid.height * 3)

        YuvFrameSampler.sampleRgb(
            yBuf, uBuf, vBuf, crop, grid,
            yRowStride = 4, yPixelStride = 1,
            uRowStride = 4, uPixelStride = 2,
            vRowStride = 4, vPixelStride = 2,
            out = out
        )

        val w = 255.toByte()
        assertArrayEquals(byteArrayOf(w, w, w, w, w, w), out)
    }

    @Test
    fun `rgb sampling respects padded row stride in I420 layout`() {
        // 4x2 I420 с выравниванием строк Y до 8 байт и UV до 4 байт, чистый белый (Y=235, U=V=128)
        val y = ByteArray(8 * 2)
        for (row in 0 until 2) {
            for (col in 0 until 4) {
                y[row * 8 + col] = 235.toByte()
            }
        }
        val u = ByteArray(4) { 128.toByte() }
        val v = ByteArray(4) { 128.toByte() }

        val crop = YuvFrameSampler.Crop(0, 0, 4, 2)
        val grid = YuvFrameSampler.Grid(step = 2, width = 2, height = 1)
        val out = ByteArray(6)

        YuvFrameSampler.sampleRgb(
            ByteBuffer.wrap(y), ByteBuffer.wrap(u), ByteBuffer.wrap(v), crop, grid,
            yRowStride = 8, yPixelStride = 1,
            uRowStride = 4, uPixelStride = 1,
            vRowStride = 4, vPixelStride = 1,
            out = out
        )

        val w = 255.toByte()
        assertArrayEquals(byteArrayOf(w, w, w, w, w, w), out)
    }

    @Test
    fun `truncated plane buffer produces black pixels instead of throwing`() {
        val yBuf = ByteBuffer.wrap(ByteArray(4 * 2) { 235.toByte() })
        val emptyUv = ByteBuffer.wrap(ByteArray(0))
        val crop = YuvFrameSampler.Crop(0, 0, 4, 2)
        val grid = YuvFrameSampler.Grid(step = 2, width = 2, height = 1)
        val out = ByteArray(6) { 99 }

        YuvFrameSampler.sampleRgb(
            yBuf, emptyUv, emptyUv, crop, grid,
            yRowStride = 4, yPixelStride = 1,
            uRowStride = 4, uPixelStride = 1,
            vRowStride = 4, vPixelStride = 1,
            out = out
        )

        assertArrayEquals(ByteArray(6), out)
    }

    @Test
    fun `average sampling skips cropped rows and returns packed RGB`() {
        val y = ByteArray(4 * 4) { idx -> if (idx < 8) 16 else 235.toByte() }
        val u = ByteArray(2 * 2) { idx -> if (idx < 2) 0 else 128.toByte() }
        val v = ByteArray(2 * 2) { idx -> if (idx < 2) 0 else 128.toByte() }

        val avg = YuvFrameSampler.sampleAverageRgb(
            ByteBuffer.wrap(y), ByteBuffer.wrap(u), ByteBuffer.wrap(v),
            YuvFrameSampler.Crop(left = 0, top = 2, width = 4, height = 2),
            YuvFrameSampler.Grid(step = 2, width = 2, height = 1),
            yRowStride = 4, yPixelStride = 1,
            uRowStride = 2, uPixelStride = 1,
            vRowStride = 2, vPixelStride = 1
        )

        assertEquals(0xFFFFFF, avg)
    }
}

package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class CameraGeometryTest {

    @Test
    fun `corners without sensor rotation are just scaled to the buffer`() {
        val out = FloatArray(8)
        CameraGeometry.mapCornersToRaw(CORNERS, out, width = 1000, height = 500, rotation = 0)
        assertArrayEquals(
            floatArrayOf(100f, 100f, 900f, 100f, 900f, 400f, 100f, 400f),
            out,
            0.001f
        )
    }

    @Test
    fun `corners come back unchanged when the sensor is not rotated`() {
        val out = FloatArray(8)
        CameraGeometry.rawToDisplayCorners(MAPPED_NORMALIZED, out, rotation = 0)
        assertArrayEquals(MAPPED_NORMALIZED, out, 0.001f)
    }

    @Test
    fun `a quarter turn of the sensor rotates the corners and renames them`() {
        val out = FloatArray(8)
        CameraGeometry.rawToDisplayCorners(MAPPED_NORMALIZED, out, rotation = 90)
        assertArrayEquals(
            floatArrayOf(0.2f, 0.1f, 0.8f, 0.1f, 0.8f, 0.9f, 0.2f, 0.9f),
            out,
            0.001f
        )
    }

    @Test
    fun `a half turn of the sensor mirrors the corners`() {
        val out = FloatArray(8)
        CameraGeometry.rawToDisplayCorners(SKEWED, out, rotation = 180)
        assertArrayEquals(
            floatArrayOf(0.2f, 0.4f, 0.8f, 0.5f, 0.9f, 0.9f, 0.3f, 0.8f),
            out,
            0.001f
        )
    }

    @Test
    fun `three quarter turns land on the same quad as one`() {
        val out = FloatArray(8)
        CameraGeometry.rawToDisplayCorners(MAPPED_NORMALIZED, out, rotation = 270)
        assertArrayEquals(
            floatArrayOf(0.2f, 0.1f, 0.8f, 0.1f, 0.8f, 0.9f, 0.2f, 0.9f),
            out,
            0.001f
        )
    }

    @Test
    fun `corners arriving out of order are sorted into TL TR BR BL`() {
        val out = FloatArray(8)
        val shuffled = floatArrayOf(0.9f, 0.8f, 0.1f, 0.8f, 0.1f, 0.2f, 0.9f, 0.2f)
        CameraGeometry.rawToDisplayCorners(shuffled, out, rotation = 0)
        assertArrayEquals(MAPPED_NORMALIZED, out, 0.001f)
    }

    @Test
    fun `the idle box is inset from the corner quad`() {
        val out = IntArray(4)
        CameraGeometry.computeIdleBounds(MAPPED, out, width = 1000, height = 500, inset = 0.1f)
        assertArrayEquals(intArrayOf(180, 130, 820, 370), out)
    }

    @Test
    fun `the idle box is clamped to the frame`() {
        val out = IntArray(4)
        val outside = floatArrayOf(-50f, -50f, 1200f, -50f, 1200f, 900f, -50f, 900f)
        CameraGeometry.computeIdleBounds(outside, out, width = 1000, height = 500, inset = 0f)
        assertArrayEquals(intArrayOf(0, 0, 999, 499), out)
    }

    @Test
    fun `an inset eating the whole box never inverts it`() {
        val out = IntArray(4)
        CameraGeometry.computeIdleBounds(MAPPED, out, width = 1000, height = 500, inset = 0.5f)
        assertArrayEquals(intArrayOf(500, 250, 500, 250), out)
    }

    @Test
    fun `mean deviation averages the absolute difference`() {
        assertEquals(
            3,
            CameraGeometry.meanDeviation(
                intArrayOf(10, 20, 30, 40),
                intArrayOf(12, 18, 30, 50)
            )
        )
    }

    @Test
    fun `mean deviation of identical grids is zero`() {
        val samples = intArrayOf(10, 20, 30, 40)
        assertEquals(0, CameraGeometry.meanDeviation(samples, samples))
    }

    @Test
    fun `whole frame sampling takes pixels from the centers of the output cells`() {
        val out = ByteArray(2 * 3)
        CameraGeometry.sampleFullFrame(gradient(), 4 * 4, 4, 2, rotation = 0, out, 2, 1)
        // Красный канал пикселя (x, y) в кадре равен 10 * x + y
        assertArrayEquals(byteArrayOf(11, 0, 0, 31, 0, 0), out)
    }

    @Test
    fun `whole frame sampling follows a quarter turn of the sensor`() {
        val out = ByteArray(2 * 3)
        CameraGeometry.sampleFullFrame(gradient(), 4 * 4, 4, 2, rotation = 90, out, 2, 1)
        // Левая половина экрана после поворота на 90 градусов лежит внизу буфера
        assertArrayEquals(byteArrayOf(21, 0, 0, 20, 0, 0), out)
    }

    /** Кадр RGBA 4x2, красный канал пикселя (x, y) равен 10 * x + y. */
    private fun gradient(): ByteBuffer {
        val bytes = ByteArray(4 * 2 * 4)
        for (y in 0 until 2) {
            for (x in 0 until 4) {
                bytes[(y * 4 + x) * 4] = (10 * x + y).toByte()
            }
        }
        return ByteBuffer.wrap(bytes)
    }

    private companion object {
        /** Нормализованные углы телевизора: TL, TR, BR, BL. */
        val CORNERS = floatArrayOf(0.1f, 0.2f, 0.9f, 0.2f, 0.9f, 0.8f, 0.1f, 0.8f)

        /** Те же углы в пикселях буфера 1000×500. */
        val MAPPED = floatArrayOf(100f, 100f, 900f, 100f, 900f, 400f, 100f, 400f)

        /** Прямоугольник в нормализованных координатах, TL, TR, BR, BL. */
        val MAPPED_NORMALIZED = floatArrayOf(0.1f, 0.2f, 0.9f, 0.2f, 0.9f, 0.8f, 0.1f, 0.8f)

        /** Несимметричный четырёхугольник: на нём видно, что поворот не совпал сам с собой. */
        val SKEWED = floatArrayOf(0.1f, 0.1f, 0.7f, 0.2f, 0.8f, 0.6f, 0.2f, 0.5f)
    }
}

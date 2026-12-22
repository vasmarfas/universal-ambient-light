package com.vasmarfas.UniversalAmbientLight.common.util

import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Прореживание кадров YUV_420_888 с MediaCodec прямо в RGB без выделения Bitmap.
 *
 * Учитывает cropRect декодера и границы буферов плоскостей: аппаратные кодеки (в частности
 * Amlogic) нередко выравнивают высоту кратно 16 или отдают сдвинутый crop, и без обрезки по
 * cropRect на край кадра попадают служебные зелёные строки.
 */
object YuvFrameSampler {

    data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

    data class Grid(val step: Int, val width: Int, val height: Int)

    /** Выравнивает сторону кадра до ближайшего кратного 16 (размер макроблока H.264). */
    fun alignToMacroblock(value: Int): Int = ((value + 8) and 15.inv()).coerceAtLeast(16)

    /**
     * Зажимает cropRect в пределах кадра [width]x[height]. Если кодек вернул пустой или
     * некорректный прямоугольник, берётся весь кадр.
     */
    fun resolveCrop(
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Crop {
        val l = left.coerceIn(0, width)
        val t = top.coerceIn(0, height)
        val r = right.coerceIn(0, width)
        val b = bottom.coerceIn(0, height)
        return if (r > l && b > t) {
            Crop(l, t, r - l, b - t)
        } else {
            Crop(0, 0, width, height)
        }
    }

    /**
     * Шаг и размеры уменьшенной сетки по целевой ширине [captureQuality].
     * На TUVIO TD55UFBHH11 (Android 11) декодер отдавал кадр шириной 16: нижняя граница 64
     * оказывалась выше верхней, поэтому она ограничена шириной кадра.
     */
    fun computeGrid(cropWidth: Int, cropHeight: Int, captureQuality: Int): Grid {
        val targetW = captureQuality.coerceIn(minOf(64, cropWidth), cropWidth)
        val step = max(1, cropWidth / targetW)
        val sw = (cropWidth / step).coerceAtLeast(1)
        val sh = (cropHeight / step).coerceAtLeast(1)
        return Grid(step, sw, sh)
    }

    /** Выбирает пиксели YUV_420_888 по сетке [grid] внутри [crop] и пишет RGB в [out]. */
    fun sampleRgb(
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        crop: Crop,
        grid: Grid,
        yRowStride: Int,
        yPixelStride: Int,
        uRowStride: Int,
        uPixelStride: Int,
        vRowStride: Int,
        vPixelStride: Int,
        out: ByteArray,
    ) {
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()
        var dst = 0
        for (sy in 0 until grid.height) {
            val srcY = crop.top + sy * grid.step
            val uvRow = srcY / 2
            val yRowOff = srcY * yRowStride
            val uRowOff = uvRow * uRowStride
            val vRowOff = uvRow * vRowStride
            for (sx in 0 until grid.width) {
                val srcX = crop.left + sx * grid.step
                val uvCol = srcX / 2
                val yOff = yRowOff + srcX * yPixelStride
                val uOff = uRowOff + uvCol * uPixelStride
                val vOff = vRowOff + uvCol * vPixelStride
                if (yOff in 0 until yLimit && uOff in 0 until uLimit && vOff in 0 until vLimit) {
                    val y = yBuf.get(yOff).toInt() and 0xFF
                    val u = uBuf.get(uOff).toInt() and 0xFF
                    val v = vBuf.get(vOff).toInt() and 0xFF
                    val c = y - 16
                    val d = u - 128
                    val e = v - 128
                    out[dst++] = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255).toByte()
                    out[dst++] = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255).toByte()
                    out[dst++] = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255).toByte()
                } else {
                    out[dst++] = 0
                    out[dst++] = 0
                    out[dst++] = 0
                }
            }
        }
    }

    /**
     * Средний цвет по сетке [grid] внутри [crop]. Возвращает упакованный 0xRRGGBB либо -1,
     * если ни один пиксель не попал в границы буфера.
     */
    fun sampleAverageRgb(
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        crop: Crop,
        grid: Grid,
        yRowStride: Int,
        yPixelStride: Int,
        uRowStride: Int,
        uPixelStride: Int,
        vRowStride: Int,
        vPixelStride: Int,
    ): Int {
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var cnt = 0
        for (sy in 0 until grid.height) {
            val srcY = crop.top + sy * grid.step
            val uvRow = srcY / 2
            val yRowOff = srcY * yRowStride
            val uRowOff = uvRow * uRowStride
            val vRowOff = uvRow * vRowStride
            for (sx in 0 until grid.width) {
                val srcX = crop.left + sx * grid.step
                val uvCol = srcX / 2
                val yOff = yRowOff + srcX * yPixelStride
                val uOff = uRowOff + uvCol * uPixelStride
                val vOff = vRowOff + uvCol * vPixelStride
                if (yOff in 0 until yLimit && uOff in 0 until uLimit && vOff in 0 until vLimit) {
                    val y = yBuf.get(yOff).toInt() and 0xFF
                    val u = uBuf.get(uOff).toInt() and 0xFF
                    val v = vBuf.get(vOff).toInt() and 0xFF
                    val c = y - 16
                    val d = u - 128
                    val e = v - 128
                    rSum += ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
                    gSum += ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
                    bSum += ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
                    cnt++
                }
            }
        }
        if (cnt == 0) return -1
        val r = (rSum / cnt).toInt()
        val g = (gSum / cnt).toInt()
        val b = (bSum / cnt).toInt()
        return (r shl 16) or (g shl 8) or b
    }
}

package com.vasmarfas.UniversalAmbientLight.common.util

/**
 * Плавное угасание ленты, когда ТВ засыпает.
 *
 * Захват после выключения экрана может отдавать картинку дальше (видео на паузе), а сеть
 * закрывается сразу после SCREEN_OFF, и WLED держит последний дошедший кадр. Поэтому с
 * начала засыпания лента гаснет сама за [durationMs] и дальше получает только чёрное.
 * Засыпание видно примерно за секунду до SCREEN_OFF, угасание успевает закончиться.
 *
 * Яркость падает по кривой (1 - t)², зеркально разгоранию [FadeIn].
 *
 * Время передаётся снаружи, поэтому класс проверяется без Android и без часов.
 * Вне засыпания [apply] возвращает тот же массив без копий и выделений.
 */
class FadeOut(private val durationMs: Long = 700L) {

    // Начало угасания; -1 — ТВ не засыпает
    @Volatile
    private var mStartMs = -1L

    private var mDark: ByteArray? = null

    /** Кадр с яркостью угасания. Входной массив не меняется. */
    fun apply(rgb: ByteArray, nowMs: Long, asleep: Boolean): ByteArray {
        if (!asleep) {
            mStartMs = -1L
            return rgb
        }
        var start = mStartMs
        if (start < 0) {
            start = nowMs
            mStartMs = nowMs
        }
        val t = (nowMs - start).toFloat() / durationMs
        if (t >= 1f) return dark(rgb.size)
        val left = 1f - t.coerceAtLeast(0f)
        val level = left * left
        val out = ByteArray(rgb.size)
        for (i in rgb.indices) {
            out[i] = ((rgb[i].toInt() and 0xFF) * level + 0.5f).toInt().toByte()
        }
        return out
    }

    // Чёрный кадр не меняется, поэтому один на все вызовы
    private fun dark(size: Int): ByteArray {
        var dark = mDark
        if (dark == null || dark.size != size) {
            dark = ByteArray(size)
            mDark = dark
        }
        return dark
    }
}

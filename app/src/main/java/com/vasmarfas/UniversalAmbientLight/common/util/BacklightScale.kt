package com.vasmarfas.UniversalAmbientLight.common.util

/**
 * Яркость ленты вслед за подсветкой ТВ: коэффициент 0..1, к которому кадр масштабируется.
 *
 * Новую цель задаёт опрос подсветки, уровень идёт к ней линейно за [transitionMs] от
 * текущего значения, поэтому смена подсветки в меню ТВ не даёт ступенек на ленте.
 *
 * Время передаётся снаружи, поэтому класс проверяется без Android и без часов. Цель
 * задаёт поток опроса, кадры приходят с потока захвата: состояние перехода хранится
 * в одном неизменяемом объекте под volatile-ссылкой.
 *
 * На полном уровне [apply] возвращает тот же массив без копий и выделений.
 */
class BacklightScale(private val transitionMs: Long = 500L) {

    private class Transition(val from: Float, val to: Float, val startMs: Long)

    @Volatile
    private var mTransition = Transition(1f, 1f, 0L)

    fun setTarget(target: Float, nowMs: Long) {
        val current = mTransition
        if (current.to == target) return
        mTransition = Transition(level(current, nowMs), target, nowMs)
    }

    /** Кадр с текущим коэффициентом. Входной массив не меняется. */
    fun apply(rgb: ByteArray, nowMs: Long): ByteArray {
        val level = level(mTransition, nowMs)
        if (level >= FULL) return rgb
        val out = ByteArray(rgb.size)
        if (level <= 0f) return out
        for (i in rgb.indices) {
            out[i] = ((rgb[i].toInt() and 0xFF) * level + 0.5f).toInt().toByte()
        }
        return out
    }

    private fun level(t: Transition, nowMs: Long): Float {
        val progress = ((nowMs - t.startMs).toFloat() / transitionMs).coerceIn(0f, 1f)
        return t.from + (t.to - t.from) * progress
    }

    companion object {
        private const val FULL = 0.999f

        /** Коэффициент для подсветки ТВ 0..100: пропорционально, но не ниже порога. */
        fun target(backlight: Int, minPercent: Int): Float =
            (maxOf(backlight, minPercent) / 100f).coerceIn(0f, 1f)
    }
}

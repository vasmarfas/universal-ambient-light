package com.vasmarfas.UniversalAmbientLight.common.util

/**
 * Плавное угасание и разгорание ленты, когда захват временно недоступен (источник защищён).
 *
 * Хранит последний кадр и множитель яркости 0..1, который линейно идёт к цели: к нулю за
 * [fadeOutMs], к единице за [fadeInMs]. Смена направления посреди перехода продолжается
 * с текущего уровня, без скачка. Время передаётся снаружи, поэтому класс проверяется без
 * Android и без часов.
 *
 * В обычном режиме (множитель 1) [apply] возвращает тот же массив без копий и выделений.
 */
class FrameFader(
    private val fadeOutMs: Long = 1000L,
    private val fadeInMs: Long = 500L,
) {
    class Frame(val rgb: ByteArray, val width: Int, val height: Int)

    private var mFrom = 1f
    private var mTarget = 1f
    private var mStartMs = 0L
    private var mDurationMs = 0L

    /** Последний кадр до угасания — его гасит таймер, пока новых кадров нет. */
    var lastFrame: Frame? = null
        private set

    fun level(nowMs: Long): Float {
        if (mDurationMs <= 0L) return mTarget
        val t = ((nowMs - mStartMs).toFloat() / mDurationMs).coerceIn(0f, 1f)
        return mFrom + (mTarget - mFrom) * t
    }

    fun fadeOut(nowMs: Long) = startTransition(0f, fadeOutMs, nowMs)

    fun fadeIn(nowMs: Long) = startTransition(1f, fadeInMs, nowMs)

    /** Угасание запрошено и дошло до нуля. */
    fun isDark(nowMs: Long): Boolean = mTarget == 0f && level(nowMs) <= 0f

    /** Угасание запрошено (возможно, ещё идёт). */
    fun isFadingOrDark(): Boolean = mTarget == 0f

    /** Запоминает кадр и возвращает его с текущей яркостью. */
    fun apply(rgb: ByteArray, width: Int, height: Int, nowMs: Long): ByteArray {
        lastFrame = Frame(rgb, width, height)
        return scale(rgb, level(nowMs))
    }

    /** Последний кадр с текущей яркостью, без замены запомненного; null — кадров ещё не было. */
    fun fadedLast(nowMs: Long): Frame? {
        val last = lastFrame ?: return null
        return Frame(scale(last.rgb, level(nowMs)), last.width, last.height)
    }

    fun reset() {
        mFrom = 1f
        mTarget = 1f
        mDurationMs = 0L
        lastFrame = null
    }

    private fun startTransition(target: Float, durationMs: Long, nowMs: Long) {
        if (mTarget == target) return
        mFrom = level(nowMs)
        mTarget = target
        mStartMs = nowMs
        mDurationMs = durationMs
    }

    private fun scale(rgb: ByteArray, level: Float): ByteArray {
        if (level >= 1f) return rgb
        val out = ByteArray(rgb.size)
        if (level <= 0f) return out
        for (i in rgb.indices) {
            out[i] = ((rgb[i].toInt() and 0xFF) * level + 0.5f).toInt().toByte()
        }
        return out
    }
}

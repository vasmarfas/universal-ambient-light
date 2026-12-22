package com.vasmarfas.UniversalAmbientLight.common.network

import com.vasmarfas.UniversalAmbientLight.common.util.LedLayout
import com.vasmarfas.UniversalAmbientLight.common.util.LedLayoutTestPattern
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Отправляет адресные цвета только при изменении раскладки. Старые позиции гасим
 * явно: ряд контроллеров не очищает хвост после сокращения числа LED.
 *
 * Во включённом состоянии лента не статична: раз в [FRAME_MS] по ней в порядке
 * нумерации пробегает белая комета поверх приглушённых цветов сторон. По бегущей
 * точке видно старт, направление обхода и раскладку сторон — ошибки вроде
 * перевёрнутой стороны заметны сразу.
 */
internal class LedLayoutTestController(
    private val mPrefs: Preferences,
    private val mSend: (Array<ColorRgb>) -> Unit,
) {
    @Volatile
    var enabled = false
        private set

    private var mLayout: LedLayout? = null
    private var mMaxLedCount = 0
    private var mFrame = 0
    private var mAnimator: ScheduledExecutorService? = null

    @Synchronized
    fun setEnabled(value: Boolean, previousLedCount: Int = 0) {
        if (enabled == value) return
        enabled = value
        if (value) {
            mMaxLedCount = previousLedCount.coerceAtLeast(0)
            mFrame = 0
            refresh()
            startAnimator()
        } else {
            stopAnimator()
            if (mMaxLedCount > 0) {
                mSend(Array(mMaxLedCount) { ColorRgb(0, 0, 0) })
            }
            mLayout = null
            mMaxLedCount = 0
        }
    }

    @Synchronized
    fun refresh() {
        if (!enabled) return
        mLayout = LedLayout.from(mPrefs)
        sendFrame()
    }

    private fun startAnimator() {
        stopAnimator()
        mAnimator = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "LedLayoutTest").apply { isDaemon = true }
        }.apply {
            scheduleWithFixedDelay({ tick() }, FRAME_MS, FRAME_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun stopAnimator() {
        mAnimator?.shutdownNow()
        mAnimator = null
    }

    @Synchronized
    private fun tick() {
        if (!enabled) return
        mFrame++
        sendFrame()
    }

    private fun sendFrame() {
        val layout = mLayout ?: return
        val colors = LedLayoutTestPattern.build(layout, mFrame)
        val count = maxOf(mMaxLedCount, colors.size)
        if (count > 0) {
            mSend(Array(count) { i -> if (i < colors.size) colors[i] else ColorRgb(0, 0, 0) })
        }
        mMaxLedCount = count
    }

    companion object {
        /** Скорость кометы: один светодиод за кадр. */
        private const val FRAME_MS = 100L
    }
}

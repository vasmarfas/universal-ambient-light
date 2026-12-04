package com.vasmarfas.UniversalAmbientLight.common.network

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ColorSmoothing - класс для устранения стробоскопического эффекта при обновлении LED.
 */
class ColorSmoothing(private val mDataSender: LedDataSender?) {

    // Значения по умолчанию
    companion object {
        private const val TAG = "ColorSmoothing"
        private const val DEBUG = false
        private const val DEFAULT_UPDATE_FREQUENCY_HZ = 60
        private const val DEFAULT_SETTLING_TIME_MS = 50
        private const val DEFAULT_OUTPUT_DELAY_MS = 0L
        private const val MIN_UPDATE_INTERVAL_MS = 1L

        // Пауза между повторами сошедшегося кадра. Совсем замолчать нельзя: часть прошивок
        // по таймауту тишины уходит в собственный эффект, у WLED это staytime ~10 секунд.
        private const val IDLE_RESEND_MS = 1000L
    }

    // Конфигурация
    private var mUpdateFrequencyHz = DEFAULT_UPDATE_FREQUENCY_HZ
    private var mSettlingTimeMs = DEFAULT_SETTLING_TIME_MS

    // Меняется на ходу из потока настроек, читается циклом отправки
    @Volatile
    private var mOutputDelayMs: Long = DEFAULT_OUTPUT_DELAY_MS
    private var mEnabled = true

    // Состояние
    private var mPreviousValues: Array<ColorRgb>? = null
    private var mCurrentFloat: FloatArray? = null
    private var mTargetValues: Array<ColorRgb>? = null
    private var mLastStepNs: Long = 0L

    // Кадр после схождения интерполяции уже отправлен: дальше цикл шлёт только редкие
    // повторы. Гнать одинаковые кадры на полной частоте нельзя — сплошной поток без пауз
    // переполняет приёмник Adalight, протокол рассинхронизируется, и лента мигает даже
    // на статичной картинке (issue #42).
    private var mIdleFrameSent = false

    @Volatile
    private var mLastSendMs = 0L

    // Очередь вывода (Output Delay) - хранит пары (время добавления, кадр)
    private data class TimedFrame(val timestamp: Long, val colors: Array<ColorRgb>)

    private val mOutputQueue = ArrayDeque<TimedFrame>()

    // Таймер
    private var mHandlerThread: HandlerThread? = null
    private var mHandler: Handler? = null

    @Volatile
    private var mRunning = false

    // Поколение цикла: доигрывающий тик остановленного цикла иначе перепощивал бы себя в
    // очередь нового HandlerThread'а параллельно с постом из start() — две цепочки тиков
    // дают двойную частоту отправки навсегда
    @Volatile
    private var mGeneration = 0

    // Отслеживание времени последнего обновления (дебаунсинг)
    private var mLastUpdateTime: Long = 0

    // Интерфейс для отправки данных
    fun interface LedDataSender {
        fun sendLedData(colors: Array<ColorRgb>)
    }

    private val mUpdateRunnable = object : Runnable {
        override fun run() {
            val generation = mGeneration
            if (!mRunning || !needsTimer()) return

            val tickStartNs = System.nanoTime()
            updateLeds()
            val elapsedMs = (System.nanoTime() - tickStartNs) / 1_000_000L

            if (mRunning && generation == mGeneration && mHandler != null) {
                val intervalMs = 1000L / mUpdateFrequencyHz
                mHandler?.postDelayed(this, max(1L, intervalMs - elapsedMs))
            }
        }
    }

    fun setTargetColors(targetColors: Array<ColorRgb>?) {
        if (targetColors == null || targetColors.isEmpty()) {
            return
        }

        // Дебаунсинг
        val now = System.currentTimeMillis()
        if (now - mLastUpdateTime < MIN_UPDATE_INTERVAL_MS) {
            return
        }
        mLastUpdateTime = now

        synchronized(this) {
            // Инициализация при первом вызове или изменении размера
            val current = mTargetValues
            if (current == null || current.size != targetColors.size) {
                val targets = Array(targetColors.size) { ColorRgb(0, 0, 0) }
                val previous = Array(targetColors.size) { ColorRgb(0, 0, 0) }
                val floats = FloatArray(targetColors.size * 3)
                mTargetValues = targets
                mPreviousValues = previous
                mCurrentFloat = floats
                mLastStepNs = 0L
                mIdleFrameSent = false

                // Копируем начальное состояние
                for (i in targetColors.indices) {
                    val c = targetColors[i]
                    targets[i].set(c)
                    previous[i].set(c)
                    val base = i * 3
                    floats[base] = c.red.toFloat()
                    floats[base + 1] = c.green.toFloat()
                    floats[base + 2] = c.blue.toFloat()
                }

                if (needsTimer()) {
                    start()
                }
            } else {
                // Обновление без мусора: копируем значения на месте
                var changed = false
                for (i in targetColors.indices) {
                    val c = targetColors[i]
                    val cur = current[i]
                    if (cur.red != c.red || cur.green != c.green || cur.blue != c.blue) {
                        cur.set(c)
                        changed = true
                    }
                }
                if (changed) {
                    mIdleFrameSent = false
                }
            }
        }

        // Ни сглаживания, ни задержки - отправляем данные напрямую (клонируем для безопасности)
        if (!needsTimer()) {
            val colorsCopy = Array(targetColors.size) { i -> targetColors[i].clone() }
            sendToDevice(colorsCopy)
        }
    }

    private fun updateLeds() {
        val colorsToSend: Array<ColorRgb>?
        val nowMs = System.currentTimeMillis()
        val nowNs = System.nanoTime()

        synchronized(this) {
            colorsToSend = interpolateFrame(nowMs, nowNs)
        }

        if (colorsToSend != null) {
            queueColors(colorsToSend)
        } else if (mOutputDelayMs != 0L) {
            // Новый кадр в паузе между повторами не добавился, но хвост очереди задержки
            // обязан дойти до ленты и без него
            drainOutputQueue(nowMs)
        }
    }

    /**
     * Frame-rate- and phase-independent exponential smoothing in float space:
     * alpha = 1 - exp(-3 * dt / settlingTimeMs) reaches ~95% in mSettlingTimeMs,
     * depends strictly on elapsed dt between smoothing ticks (never on phase offset
     * from setTargetColors()), and preserves fractional progress between ticks.
     */
    internal fun interpolateFrame(nowMs: Long, nowNs: Long): Array<ColorRgb>? {
        val targets = mTargetValues ?: return null
        val previous = mPreviousValues ?: return null
        val floats = mCurrentFloat ?: return null

        val dtMs = if (mLastStepNs == 0L) {
            1000.0 / mUpdateFrequencyHz.coerceAtLeast(1)
        } else {
            ((nowNs - mLastStepNs) / 1_000_000.0).coerceIn(0.5, 250.0)
        }
        mLastStepNs = nowNs

        val instant = !mEnabled || mSettlingTimeMs <= 0
        val alpha = if (instant) {
            1.0f
        } else {
            (1.0 - exp(-3.0 * dtMs / mSettlingTimeMs.toDouble())).toFloat().coerceIn(0.0f, 1.0f)
        }

        val length = min(previous.size, targets.size)
        var allConverged = true
        for (i in 0 until length) {
            val base = i * 3
            val tr = targets[i].red.toFloat()
            val tg = targets[i].green.toFloat()
            val tb = targets[i].blue.toFloat()

            var cr: Float
            var cg: Float
            var cb: Float
            if (instant) {
                cr = tr; cg = tg; cb = tb
            } else {
                cr = floats[base] + alpha * (tr - floats[base])
                cg = floats[base + 1] + alpha * (tg - floats[base + 1])
                cb = floats[base + 2] + alpha * (tb - floats[base + 2])
                if (abs(tr - cr) < 0.35f) cr = tr else allConverged = false
                if (abs(tg - cg) < 0.35f) cg = tg else allConverged = false
                if (abs(tb - cb) < 0.35f) cb = tb else allConverged = false
            }

            floats[base] = cr
            floats[base + 1] = cg
            floats[base + 2] = cb

            previous[i].set(
                cr.roundToInt().coerceIn(0, 255),
                cg.roundToInt().coerceIn(0, 255),
                cb.roundToInt().coerceIn(0, 255),
            )
        }

        if (allConverged) {
            if (mIdleFrameSent && nowMs - mLastSendMs < IDLE_RESEND_MS) return null
            mIdleFrameSent = true
        } else {
            mIdleFrameSent = false
        }

        if (mOutputDelayMs == 0L) return previous

        return Array(previous.size) { i -> previous[i].clone() }
    }

    private fun queueColors(ledColors: Array<ColorRgb>) {
        if (mOutputDelayMs == 0L) {
            sendToDevice(ledColors)
        } else {
            val now = System.currentTimeMillis()
            synchronized(mOutputQueue) {
                mOutputQueue.addLast(TimedFrame(now, ledColors))
            }
            drainOutputQueue(now)
        }
    }

    /**
     * Отдаёт все кадры, отлежавшие свою задержку. Под блокировкой только работа с очередью.
     * Отправка — снаружи: внутри неё блокирующая запись в порт или сокет, а этот же монитор
     * берёт stop() с главного потока при засыпании ТВ — держать его на время I/O нельзя.
     */
    private fun drainOutputQueue(now: Long) {
        val ready = ArrayList<TimedFrame>(2)
        synchronized(mOutputQueue) {
            while (mOutputQueue.isNotEmpty()) {
                val oldestFrame = mOutputQueue.first
                if (now - oldestFrame.timestamp >= mOutputDelayMs) {
                    ready.add(mOutputQueue.removeFirst())
                } else {
                    break
                }
            }
        }
        for (frame in ready) {
            sendToDevice(frame.colors)
        }
    }

    private fun sendToDevice(colors: Array<ColorRgb>) {
        mLastSendMs = System.currentTimeMillis()
        mDataSender?.sendLedData(colors)
    }

    // start/stop синхронизированы: start() зовут и поток отправки кадров, и поток
    // переподключения WLED — без блокировки два одновременных вызова создали бы по
    // HandlerThread, и первый из них остался бы жить навсегда (stop() видит только
    // последний mHandler).
    @Synchronized
    fun start() {
        if (mRunning) return

        mGeneration++
        // Avoid SCHED_SP_BACKGROUND 40ms TimerSlackHigh so smoothing ticks hit target frequency.
        val thread = HandlerThread("ColorSmoothing", Process.THREAD_PRIORITY_DISPLAY)
        mHandlerThread = thread
        thread.start()
        val handler = Handler(thread.looper)
        mHandler = handler

        mRunning = true
        val intervalMs = 1000L / mUpdateFrequencyHz
        handler.postDelayed(mUpdateRunnable, intervalMs)
    }

    @Synchronized
    fun stop() {
        mRunning = false
        mGeneration++
        mHandler?.removeCallbacksAndMessages(null)
        mHandler = null
        mHandlerThread?.quitSafely()
        mHandlerThread = null
        synchronized(mOutputQueue) {
            mOutputQueue.clear()
        }
        mPreviousValues = null
        mCurrentFloat = null
        mTargetValues = null
        mLastStepNs = 0L
        mIdleFrameSent = false
    }

    fun setSettlingTime(ms: Int) {
        mSettlingTimeMs = max(0, min(1000, ms))
    }

    fun setOutputDelay(ms: Long) {
        val neededBefore = needsTimer()
        mOutputDelayMs = max(0L, min(1000L, ms))
        // Без задержки очередь больше не разбирается, и застрявшие в ней кадры вспыхнули бы
        // разом при следующем включении задержки
        if (mOutputDelayMs == 0L) synchronized(mOutputQueue) { mOutputQueue.clear() }
        onTimerNeedChanged(neededBefore)
    }

    fun setUpdateFrequency(hz: Int) {
        // Перепощивать runnable отсюда нельзя: auto-throttle Adalight зовёт этот метод из
        // самого цикла отправки, removeCallbacksAndMessages выполняющийся runnable не
        // снимает, и в очереди оказались бы две цепочки тиков — двойная частота навсегда.
        // Цикл сам читает mUpdateFrequencyHz на каждом тике и подхватит новое значение.
        mUpdateFrequencyHz = max(1, min(60, hz))
    }

    fun setEnabled(enabled: Boolean) {
        val neededBefore = needsTimer()
        mEnabled = enabled
        onTimerNeedChanged(neededBefore)
    }

    /**
     * Цикл с таймером нужен не только сглаживанию: задержка вывода держит кадры в очереди,
     * и без цикла выключенное сглаживание отправляло бы их сразу, молча игнорируя задержку.
     * Без интерполяции цикл просто отдаёт цель на первом же тике.
     */
    private fun needsTimer(): Boolean = mEnabled || mOutputDelayMs > 0

    private fun onTimerNeedChanged(neededBefore: Boolean) {
        val needed = needsTimer()
        if (neededBefore && !needed && mRunning) {
            stop()
        } else if (needed && !neededBefore && mTargetValues != null && !mRunning) {
            start()
        }
    }

    fun isEnabled(): Boolean {
        return mEnabled
    }

    /**
     * Применяет пресет сглаживания
     * @param preset «off», «responsive», «balanced» или «smooth»
     */
    fun applyPreset(preset: String) {
        when (preset.lowercase()) {
            "off" -> {
                mEnabled = false
                mSettlingTimeMs = 50
                mOutputDelayMs = 0L
                mUpdateFrequencyHz = 60
            }

            "responsive" -> {
                mEnabled = true
                mSettlingTimeMs = 50
                mOutputDelayMs = 0L
                mUpdateFrequencyHz = 60
            }

            "balanced" -> {
                mEnabled = true
                mSettlingTimeMs = 200
                mOutputDelayMs = 80L // ~2 кадра при 25 FPS
                mUpdateFrequencyHz = 25
            }

            "smooth" -> {
                mEnabled = true
                mSettlingTimeMs = 500
                mOutputDelayMs = 200L // ~5 кадров при 25 FPS
                mUpdateFrequencyHz = 20
            }

            else -> {
                // По умолчанию "balanced"
                mEnabled = true
                mSettlingTimeMs = 200
                mOutputDelayMs = 80L // ~2 кадра при 25 FPS
                mUpdateFrequencyHz = 25
            }
        }
        // Выключенный пресет должен погасить и цикл: иначе mRunning остаётся true, и
        // последующий setEnabled(true) не смог бы его перезапустить.
        if (!needsTimer() && mRunning) stop()
        // Новый интервал цикл подхватит сам на следующем тике (см. setUpdateFrequency).
    }
}

package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.network.HyperionThread
import com.vasmarfas.UniversalAmbientLight.common.util.AppOptions
import com.vasmarfas.UniversalAmbientLight.common.util.BorderProcessor
import com.vasmarfas.UniversalAmbientLight.common.util.ColorProcessor
import com.vasmarfas.UniversalAmbientLight.common.util.FrameFader
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Аппаратный захват экрана MediaTek: кадры снимаются прямо с конвейера дисплея (видео и
 * экранное меню) движком DIP, процессор почти не нагружается.
 *
 * Поколение прошивки определяется при проверке доступности ([MtkFirmwareVariant]):
 *   - [MtkFirmwareVariant.LEGACY_HIDL] — libthal_capture.so (HIDL capture@1.0), бинарник
 *     mtk_thal_capture_server: снимает 1920x1080 в DMA-буфер, уменьшает программно; нужен
 *     /dev/dma_heap/mtk_dip_capture_uncached с правом записи;
 *   - [MtkFirmwareVariant.AIDL] — libthal_display.so (AIDL ICapture, платформа merak),
 *     бинарник mtk_aidl_capture_server: уменьшает сам DIP, кадр приходит уже маленьким.
 *     Защищённый источник (HDCP и т.п.) не обходится: бинарник присылает статус, лента
 *     плавно гаснет и загорается снова, когда захват вернётся.
 *
 * Бинарник запускается от root через su, подгружает библиотеку вендора и пишет записи в
 * stdout в формате [MtkCaptureStreamReader]. Если su нет, вариант AIDL запускается от
 * имени shell через собственный ADB телевизора ([MtkAdbCaptureProcess]): на части прошивок
 * merak (TCL C7K, Android 14) политика SELinux разрешает shell вызывать ICapture.
 */
class MtkThalCaptureEncoder(
    private val mContext: Context,
    private val mListener: HyperionThread.HyperionThreadListener,
    private val mScreenWidth: Int,
    private val mScreenHeight: Int,
    private val mOptions: AppOptions,
    private val mAdbPort: Int,
    private val onFatalError: ((String) -> Unit)? = null,
) : CaptureBackend {
    @Volatile
    private var mRunning = false
    @Volatile
    private var mCapturing = false

    @Volatile
    private var mThread: HandlerThread? = null
    private var mHandler: Handler? = null

    @Volatile
    private var mProcess: java.lang.Process? = null

    private val mMainHandler = Handler(Looper.getMainLooper())
    private val mStartupTimeout = Runnable {
        synchronized(this) {
            if (mRunning && !mCapturing) {
                fail(mContext.getString(R.string.adb_action_timeout))
                mThread?.interrupt()
                mProcess?.destroy()
            }
        }
    }

    private var mCaptureWidth = 0
    private var mCaptureHeight = 0
    private var mVariant = MtkFirmwareVariant.NONE

    private val mBorderCropper = BorderProcessor()

    // Угасание при защищённом источнике. Кадры из трубы и тики таймера идут из разных
    // потоков, поэтому всё, что трогает mFader и отправку кадров, — под mFadeLock.
    private val mFadeLock = Any()
    private val mFader = FrameFader()
    private var mFadeThread: HandlerThread? = null
    private var mFadeHandler: Handler? = null
    private val mFadeTick = object : Runnable {
        override fun run() = fadeTick(this)
    }

    init {
        // Медленную работу (распаковку APK, запуск su) уводим в рабочий поток, чтобы
        // конструктор, вызываемый из ScreenGrabberService на главном потоке, возвращался сразу.
        val thread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        mThread = thread
        val handler = Handler(thread.looper)
        mHandler = handler
        mRunning = true
        mCapturing = false
        handler.post { startCaptureOnWorker() }
    }

    private fun calculateCaptureDimensions() {
        val (width, height) =
            computeCaptureSize(mVariant, mScreenWidth, mScreenHeight, mOptions.captureQuality)
        mCaptureWidth = width
        mCaptureHeight = height
        Log.i(TAG, "Capture dimensions: ${mCaptureWidth}x${mCaptureHeight} ($mVariant)")
    }

    private fun binaryName(): String =
        if (mVariant == MtkFirmwareVariant.AIDL) AIDL_BINARY_NAME else BINARY_NAME

    private fun extractBinary(): File? {
        val binaryName = binaryName()
        val destFile = File(mContext.filesDir, binaryName)

        // Распаковываем заново, если APK новее сохранённого бинарника (то есть после обновления)
        val apkLastModified = File(mContext.applicationInfo.sourceDir).lastModified()
        if (destFile.exists() && destFile.canExecute() && destFile.lastModified() >= apkLastModified) {
            return destFile
        }

        // Сначала пробуем nativeLibraryDir на диске
        val nativeLibDir = mContext.applicationInfo.nativeLibraryDir
        val diskFile = File(nativeLibDir, "lib${binaryName}.so")
        if (diskFile.exists()) {
            try {
                diskFile.inputStream().use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
                destFile.setExecutable(true, false)
                Log.i(TAG, "Extracted binary from disk: ${diskFile.absolutePath}")
                return destFile
            } catch (e: IOException) {
                Log.w(TAG, "Failed to copy from disk, trying APK", e)
            }
        }

        // Достаём из zip-архива APK
        try {
            val apkPath = mContext.applicationInfo.sourceDir
            val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "armeabi-v7a"
            val entryName = "lib/$abi/lib${binaryName}.so"
            Log.i(TAG, "Extracting from APK: $apkPath!$entryName")

            java.util.zip.ZipFile(apkPath).use { zip ->
                val entry = zip.getEntry(entryName)
                if (entry == null) {
                    Log.e(TAG, "Entry $entryName not found in APK")
                    return null
                }
                zip.getInputStream(entry).use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            destFile.setExecutable(true, false)
            Log.i(TAG, "Extracted binary from APK to ${destFile.absolutePath}")
            return destFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract binary from APK", e)
            return null
        }
    }

    @Synchronized
    private fun fail(message: String) {
        if (!mRunning) return
        mMainHandler.removeCallbacks(mStartupTimeout)
        mRunning = false
        mCapturing = false
        resetFade()
        mListener.sendStatus(false)
        onFatalError?.invoke(message)
    }

    private fun startCaptureOnWorker() {
        val worker = Thread.currentThread()
        val firmware = firmwareVariantBlocking()
        if (!mRunning || worker !== mThread) return
        mVariant = firmware.variant
        if (mVariant == MtkFirmwareVariant.NONE) {
            fail(mContext.getString(R.string.error_screen_recording_not_available))
            return
        }
        calculateCaptureDimensions()

        val binary = extractBinary()
        if (!mRunning || worker !== mThread) return
        if (binary == null) {
            fail(mContext.getString(R.string.error_mtk_capture_stopped, binaryName()))
            return
        }

        if (mVariant == MtkFirmwareVariant.LEGACY_HIDL) grantDmaHeapAccess()

        val fps = max(1, mOptions.frameRate)
        val overAdb = firmware.overAdb
        if (overAdb) synchronized(this) {
            if (!mRunning || worker !== mThread) return
            mMainHandler.postDelayed(mStartupTimeout, STARTUP_TIMEOUT_MS)
        }
        val process = try {
            if (overAdb) {
                MtkAdbCaptureProcess.start(
                    mContext, mAdbPort, binary, mCaptureWidth, mCaptureHeight, fps
                )
            } else {
                Runtime.getRuntime().exec(
                    arrayOf(
                        "su", "-c",
                        "LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                                "${binary.absolutePath} $mCaptureWidth $mCaptureHeight $fps"
                    )
                )
            }
        } catch (e: Exception) {
            // Отказ su, ошибка транспорта или копирования через ADB.
            if (mRunning && worker === mThread) {
                Log.e(TAG, "Failed to start capture process", e)
                val message = if (overAdb) R.string.error_mtk_adb_capture else R.string.error_mtk_capture_stopped
                fail(mContext.getString(message, e.message ?: e.javaClass.simpleName))
            }
            return
        }

        synchronized(this) {
            if (!mRunning || worker !== mThread) {
                process.destroy()
                return
            }
            mProcess = process
        }
        Log.i(TAG, "Starting capture at $fps fps, ADB=$overAdb")
        readFrameLoop()
    }

    private fun grantDmaHeapAccess() {
        try {
            val chmod = Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 666 $DMA_HEAP_PATH"))
            if (!chmod.waitFor(CHMOD_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                try {
                    chmod.destroyForcibly()
                } catch (_: Exception) {
                    // Процесс мог завершиться сам между таймаутом и попыткой его убить.
                }
                Log.w(TAG, "chmod dma_heap timed out")
            }
        } catch (e: Exception) {
            Log.w(TAG, "chmod dma_heap failed", e)
        }
    }

    private fun restartCaptureOnWorker() {
        if (mProcess != null) return
        startCaptureOnWorker()
    }

    companion object {
        private const val TAG = "MtkThalCaptureEncoder"
        private const val CLEAR_FRAMES = 5
        private const val CLEAR_DELAY_MS = 100L
        private const val BINARY_NAME = "mtk_thal_capture_server"
        private const val AIDL_BINARY_NAME = "mtk_aidl_capture_server"
        private const val DMA_HEAP_PATH = "/dev/dma_heap/mtk_dip_capture_uncached"
        private const val THAL_LIB_PATH = "/vendor/lib/libthal_capture.so"
        private const val THAL_DISPLAY_LIB_PATH = "/vendor/lib/libthal_display.so"
        private const val LEGACY_CAPTURE_WIDTH = 426
        private const val DEFAULT_QUALITY = 128
        // AIDL принимает только чётные размеры в пределах 16x9..640x360.
        internal const val MAX_OUTPUT_WIDTH = 512
        private const val MIN_OUTPUT_WIDTH = 16
        private const val MIN_OUTPUT_HEIGHT = 10
        private const val MAX_OUTPUT_HEIGHT = 360
        private const val FADE_TICK_MS = 33L
        private const val AVAILABILITY_CHECK_TIMEOUT_SEC = 3L
        private const val CHMOD_TIMEOUT_SEC = 2L
        private const val STARTUP_TIMEOUT_MS = 35_000L

        internal fun confirmsCapture(record: MtkCaptureStreamReader.Record): Boolean =
            record is MtkCaptureStreamReader.Record.Frame ||
                record is MtkCaptureStreamReader.Record.Status && record.code == MtkCaptureStreamReader.STATUS_SECURE

        private const val PROBE_LEGACY = "LEGACY"
        private const val PROBE_AIDL = "AIDL"

        // Одна команда su печатает маркер каждого найденного варианта
        private const val PROBE_COMMAND =
            "test -f $THAL_LIB_PATH && test -e $DMA_HEAP_PATH && echo $PROBE_LEGACY; " +
                "test -f $THAL_DISPLAY_LIB_PATH && echo $PROBE_AIDL; true"

        internal fun computeCaptureSize(
            variant: MtkFirmwareVariant,
            screenWidth: Int,
            screenHeight: Int,
            captureQuality: Int,
        ): Pair<Int, Int> {
            // Нулевые метрики (часть прошивок на старте) заменяем на 16:9.
            val aspectRatio = if (screenWidth > 0 && screenHeight > 0) {
                screenWidth.toFloat() / screenHeight.toFloat()
            } else {
                16f / 9f
            }
            fun even(value: Int) = (value + 1) and 0x7FFFFFFE
            if (variant != MtkFirmwareVariant.AIDL) {
                return even(LEGACY_CAPTURE_WIDTH) to
                    even((LEGACY_CAPTURE_WIDTH / aspectRatio).roundToInt())
            }
            val quality = if (captureQuality > 0) captureQuality else DEFAULT_QUALITY
            val width = quality.coerceIn(MIN_OUTPUT_WIDTH, MAX_OUTPUT_WIDTH)
            val height = (width / aspectRatio).roundToInt()
                .coerceIn(MIN_OUTPUT_HEIGHT, MAX_OUTPUT_HEIGHT)
            return even(width) to even(height)
        }

        private data class Firmware(val variant: MtkFirmwareVariant, val overAdb: Boolean = false)

        @Volatile
        private var sFirmware: Firmware? = null
        private val sCheckInProgress = AtomicBoolean(false)

        /**
         * Никогда не блокирует вызывающий поток. Первый вызов запускает проверку `su` в
         * фоновом потоке и возвращает false; последующие отдают уже готовый результат.
         */
        fun isAvailable(): Boolean {
            sFirmware?.let { return it.variant != MtkFirmwareVariant.NONE }
            // Первый вызывающий запускает фоновую проверку, остальные до её конца видят false.
            if (sCheckInProgress.compareAndSet(false, true)) {
                Thread {
                    try {
                        firmwareVariantBlocking()
                    } finally {
                        sCheckInProgress.set(false)
                    }
                }.apply {
                    isDaemon = true
                    name = "MtkThalAvailCheck"
                }.start()
            }
            return false
        }

        fun isAvailable(context: Context): Boolean = isAvailable()

        // Сервис и экран настроек могут одновременно запросить проверку su.
        @Synchronized
        private fun firmwareVariantBlocking(): Firmware {
            sFirmware?.let { return it }
            val variant = probeWithSu()
            val firmware = if (variant == MtkFirmwareVariant.NONE && File(THAL_DISPLAY_LIB_PATH).exists()) {
                // Наличие библиотеки не гарантирует, что прошивка разрешит shell вызвать ICapture.
                Firmware(MtkFirmwareVariant.AIDL, overAdb = true)
            } else {
                Firmware(variant)
            }
            sFirmware = firmware
            return firmware
        }

        private fun probeWithSu(): MtkFirmwareVariant {
            return try {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", PROBE_COMMAND))
                val completed = process.waitFor(AVAILABILITY_CHECK_TIMEOUT_SEC, TimeUnit.SECONDS)
                if (!completed) {
                    try {
                        process.destroy()
                    } catch (_: Exception) {
                        // Проверка доступности не удалась по таймауту; процесс мог
                        // завершиться сам, пока мы его убивали.
                    }
                    Log.w(
                        TAG,
                        "Availability probe timed out after ${AVAILABILITY_CHECK_TIMEOUT_SEC}s"
                    )
                    return MtkFirmwareVariant.NONE
                }
                val variant = MtkFirmwareVariant.parse(process.inputStream.bufferedReader().readText())
                Log.i(TAG, "Firmware variant: $variant")
                variant
            } catch (e: Exception) {
                MtkFirmwareVariant.NONE
            }
        }
    }

    private fun readFrameLoop() {
        val process = mProcess ?: return
        val reader = MtkCaptureStreamReader(process.inputStream)
        var detail = ""

        // stderr вычитываем параллельно: разговорчивый бинарник иначе забил бы буфер
        // трубы (64 КБ) и завис на записи — захват встал бы без единой строки в логе
        Thread({
            try {
                process.errorStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) Log.w(TAG, "[capture] $line")
                }
            } catch (_: Exception) {
                // Труба закрывается вместе с процессом — это штатный конец чтения.
            }
        }, "mtk-thal-stderr").apply { isDaemon = true }.start()

        try {
            loop@ while (mRunning) {
                val record = reader.next()
                if (!mRunning || mProcess !== process) break
                if (!mCapturing && confirmsCapture(record)) {
                    synchronized(this) {
                        if (mRunning && mProcess === process) {
                            mMainHandler.removeCallbacks(mStartupTimeout)
                            mCapturing = true
                            mListener.sendStatus(true)
                        }
                    }
                }
                when (record) {
                    is MtkCaptureStreamReader.Record.Header -> onHeader(record.flags)
                    is MtkCaptureStreamReader.Record.Status -> onStatus(record.code)
                    is MtkCaptureStreamReader.Record.Invalid -> {
                        detail = "RGB ${record.width}x${record.height}"
                        Log.e(TAG, "Invalid frame dimensions: ${record.width}x${record.height}")
                        break@loop
                    }
                    is MtkCaptureStreamReader.Record.Frame -> {
                        if (!mRunning) break@loop
                        onFrame(record.rgb, record.width, record.height)
                    }
                }
            }
        } catch (e: Exception) {
            // Включает ошибки чтения из dadb и обработки кадра в рабочем потоке.
            if (mRunning && mProcess === process) {
                Log.e(TAG, "Capture stream ended", e)
                detail = e.message.orEmpty()
            }
        } finally {
            process.destroy()
        }

        if (mProcess !== process) return
        mProcess = null
        if (!mRunning) return
        if (mCapturing) {
            val power = mContext.getSystemService(PowerManager::class.java)
            if (power?.isInteractive == false) {
                // Во сне HAL может прекратить выдачу кадров. Сервис возобновит
                // захват по SCREEN_ON, если он ещё не пришёл за время остановки.
                resetFade()
                mRunning = false
                mCapturing = false
                val worker = Thread.currentThread()
                mMainHandler.post {
                    if (worker === mThread && power.isInteractive) resumeRecording()
                }
                return
            }
        }
        val message = if (!mCapturing && process is MtkAdbCaptureProcess) {
            R.string.error_mtk_adb_capture
        } else {
            R.string.error_mtk_capture_stopped
        }
        fail(mContext.getString(message, detail).trim())
    }

    private fun onHeader(flags: Int) {
        // Бит 0 — патч HDMI старого бинарника; AIDL-бинарник HDMI снимает без патча
        if (mVariant != MtkFirmwareVariant.LEGACY_HIDL || (flags and 1) != 0) return
        Log.w(TAG, "HDMI patch pattern not found on this firmware")
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(
                mContext,
                "MTK Capture: HDMI input capture unavailable on this firmware",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun onStatus(code: Int) {
        if (code != MtkCaptureStreamReader.STATUS_SECURE) {
            Log.w(TAG, "Unknown capture status $code, ignored")
            return
        }
        synchronized(mFadeLock) {
            if (mFader.isFadingOrDark()) return
            Log.i(TAG, "Source is secure, fading out")
            mFader.fadeOut(SystemClock.uptimeMillis())
            startFadeTimerLocked()
        }
    }

    private fun onFrame(rgb: ByteArray, width: Int, height: Int) {
        ColorProcessor.processRgbData(rgb, mOptions)
        val cropped = mBorderCropper.applyForEncoder(rgb, width, height, mOptions)
        synchronized(mFadeLock) {
            val now = SystemClock.uptimeMillis()
            if (mFader.isFadingOrDark()) {
                Log.i(TAG, "Capture is back, fading in")
                stopFadeTimerLocked()
                mFader.fadeIn(now)
            }
            val out = mFader.apply(cropped.rgb, cropped.width, cropped.height, now)
            mListener.sendFrame(out, cropped.width, cropped.height)
        }
    }

    /** Тик таймера угасания: гасит последний кадр, на нуле очищает ленту и останавливается. */
    private fun fadeTick(tick: Runnable) {
        synchronized(mFadeLock) {
            if (mFadeHandler == null) return
            val now = SystemClock.uptimeMillis()
            val faded = mFader.fadedLast(now)
            if (faded == null || mFader.isDark(now)) {
                mListener.clear()
                stopFadeTimerLocked()
                return
            }
            mListener.sendFrame(faded.rgb, faded.width, faded.height)
            mFadeHandler?.postDelayed(tick, FADE_TICK_MS)
        }
    }

    private fun startFadeTimerLocked() {
        if (mFadeHandler != null) return
        val thread = HandlerThread("$TAG-fade", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        mFadeThread = thread
        mFadeHandler = Handler(thread.looper).also { it.post(mFadeTick) }
    }

    private fun stopFadeTimerLocked() {
        mFadeHandler?.removeCallbacksAndMessages(null)
        mFadeHandler = null
        mFadeThread?.quitSafely()
        mFadeThread = null
    }

    /** Прерывает угасание и забывает его состояние — для остановки и паузы. */
    private fun resetFade() {
        synchronized(mFadeLock) {
            stopFadeTimerLocked()
            mFader.reset()
        }
    }

    override fun isCapturing(): Boolean = mCapturing

    override fun sendStatus() {
        mListener.sendStatus(mCapturing)
    }

    override fun clearLights() {
        resetFade()
        Thread({
            repeat(CLEAR_FRAMES) {
                Thread.sleep(CLEAR_DELAY_MS)
                mListener.clear()
            }
        }, "mtk-thal-clear").start()
    }

    override fun stopRecording() {
        stopInternal(disconnect = true)
    }

    override fun resumeRecording() {
        if (mRunning) return
        var handler = mHandler
        if (handler == null) {
            val thread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
            mThread = thread
            handler = Handler(thread.looper)
            mHandler = handler
        }
        mRunning = true
        mCapturing = false
        handler.post { restartCaptureOnWorker() }
    }

    @Suppress("UNUSED_PARAMETER")
    override fun setOrientation(orientation: Int) {
        // Аппаратный захват сам разбирается с ориентацией на уровне конвейера
    }

    @Synchronized
    private fun stopInternal(disconnect: Boolean) {
        mMainHandler.removeCallbacks(mStartupTimeout)
        mRunning = false
        if (mProcess == null && sFirmware?.overAdb == true) mThread?.interrupt()
        mCapturing = false
        resetFade()

        mProcess?.let { proc ->
            // Остановка: root-процесс мог уже умереть сам, закрываем и убиваем best-effort.
            try {
                proc.outputStream.close()
            } catch (_: Exception) {
            }
            try {
                proc.destroy()
            } catch (_: Exception) {
            }
        }
        mProcess = null

        mHandler?.removeCallbacksAndMessages(null)
        mThread?.quitSafely()
        mThread = null
        mHandler = null

        if (disconnect) {
            Thread({
                repeat(CLEAR_FRAMES) {
                    Thread.sleep(CLEAR_DELAY_MS)
                    mListener.clear()
                }
                mListener.disconnect()
            }, "mtk-thal-stop").start()
        } else {
            clearLights()
        }
    }
}

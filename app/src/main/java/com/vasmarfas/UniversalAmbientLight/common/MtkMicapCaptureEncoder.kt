package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.vasmarfas.UniversalAmbientLight.BuildConfig
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.network.HyperionThread
import com.vasmarfas.UniversalAmbientLight.common.util.AdbSetup
import com.vasmarfas.UniversalAmbientLight.common.util.AppOptions
import com.vasmarfas.UniversalAmbientLight.common.util.BorderProcessor
import com.vasmarfas.UniversalAmbientLight.common.util.ColorProcessor
import com.vasmarfas.UniversalAmbientLight.common.util.FrameFader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "MtkMicapCaptureEncoder"
private const val STDERR_LINES = 20
private const val ERROR_LINES = 4
private const val STDERR_DRAIN_MS = 500L

/** Printed by the shell guard when the server would not run as root. */
private const val ROOT_REQUIRED = "MICAP_ROOT_REQUIRED"
private const val PROBE_OK = "MICAP_OK"

/**
 * Neither su nor the ADB connection could start a root server. [suDiagnostics] holds what
 * the su attempt left behind: when the server ran as root there and stopped, its reason
 * is in it.
 */
private class NoRootChannel(
    message: String,
    cause: Throwable?,
    val suDiagnostics: String,
) : IOException(message, cause)

/**
 * A running capture server: the stop byte goes to [stdin], frames come from [stdout].
 * Both ways of starting a root process are hidden behind it.
 */
private abstract class Channel : Closeable {
    /** null when the channel has no way to write to the server's stdin. */
    abstract val stdin: OutputStream?
    abstract val stdout: InputStream
    /** "su" or "adb", for logs. */
    abstract val name: String

    /** False once the server has exited. */
    abstract fun isAlive(): Boolean

    /** Waits for the server to exit; true when it did within the time. */
    abstract fun awaitExit(timeoutMs: Long): Boolean

    /** What the server wrote to stderr; empty when nothing. */
    abstract fun diagnostics(): String

    private val mClosed = AtomicBoolean(false)

    // Idempotent: the reading thread and the stopping thread may both get here.
    override fun close() {
        if (mClosed.compareAndSet(false, true)) closeOnce()
    }

    protected abstract fun closeOnce()
}

private fun closeQuietly(stream: Closeable?) {
    try {
        stream?.close()
    } catch (_: IOException) {
        // The stream may already be closed together with the server.
    }
}

/** The lines of a diagnostics text, without blank ones. */
private fun nonBlankLines(text: String?): List<String> =
    text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }

/** `su -c`: stdout and stderr are separate pipes, so stderr is read live. */
private class SuChannel(private val process: java.lang.Process) : Channel() {
    private val mErrors = ConcurrentLinkedQueue<String>()
    private val mStderrDrained = CountDownLatch(1)

    override val stdin: OutputStream? get() = process.outputStream
    override val stdout: InputStream get() = process.inputStream
    override val name = "su"

    override fun isAlive() = process.isAlive

    override fun awaitExit(timeoutMs: Long): Boolean = try {
        process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    override fun diagnostics(): String = mErrors.joinToString("\n")

    /** The stderr lines, once the server has stopped writing them. */
    fun finalDiagnostics(): String {
        try {
            mStderrDrained.await(STDERR_DRAIN_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return diagnostics()
    }

    // stderr is drained in parallel: a talkative vendor library would otherwise fill the
    // pipe and block the server on its next print.
    fun drainStderr() {
        Thread({
            try {
                process.errorStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) {
                        Log.w(TAG, "[micap] $line")
                        while (mErrors.size >= STDERR_LINES) mErrors.poll()
                        mErrors.add(line)
                    }
                }
            } catch (_: IOException) {
                // The pipe closes together with the server: the normal end of reading.
            } finally {
                mStderrDrained.countDown()
            }
        }, "mtk-micap-stderr").apply { isDaemon = true }.start()
    }

    override fun closeOnce() {
        closeQuietly(process.outputStream)
        closeQuietly(process.inputStream)
        closeQuietly(process.errorStream)
        process.destroy()
        try {
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

/**
 * The app's own ADB connection to the device: one merged stream, no exit status. With
 * [socket] the server sends its frames to a port of the app and only its diagnostics come
 * through ADB.
 */
private class AdbChannel(
    private val shell: AdbSetup.Shell,
    private val logFile: File,
    socket: Socket?,
) : Channel() {
    private val mEnded = AtomicBoolean(false)
    private val mSocket = socket
    private val mStream: InputStream = socket?.getInputStream() ?: shell.input

    override val stdin: OutputStream? get() = shell.output
    override val stdout: InputStream get() = mStream
    override val name = "adb"

    override fun isAlive() = !mEnded.get()

    // The ADB shell has no exit status: the reading thread reports the end of the stream.
    override fun awaitExit(timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!mEnded.get() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(20)
        return mEnded.get()
    }

    // stderr was redirected to a file: the ADB shell merges it into stdout
    override fun diagnostics(): String = try {
        if (logFile.isFile) logFile.readText() else ""
    } catch (_: IOException) {
        ""
    }

    fun markEnded() {
        mEnded.set(true)
    }

    override fun closeOnce() {
        // The socket goes first: a reader blocked on it is released at once.
        closeQuietly(mSocket)
        closeQuietly(shell)
    }
}

/**
 * Hardware screen capture for MediaTek/MStar TVs whose display output is captured through
 * the MI_CAP module (/dev/mik!cap, /vendor/lib/libmi3.so): the path the stock root
 * `screencap` takes. Frames are taken after the video plane is composed, so HDMI inputs
 * and the tuner are captured where MediaProjection shows them black.
 *
 * The driver admits root only, so the server [BINARY] runs outside the app: through `su`
 * when the app may use it, otherwise through the app's own ADB connection to the device,
 * which then needs an adbd running as root. Either way the server starts only for uid 0.
 * It writes frames in the format of [MtkCaptureStreamReader]: to stdout, which the app
 * reads directly with su, or through ADB to a loopback port of the app (see
 * [openAdbChannel]); its diagnostics go to logcat (tag `MiCapCapture`) and stderr, which
 * never shares the frame stream.
 *
 * When the server reports that no frames can be captured (a protected source, a display
 * in standby) the strip fades out and lights up again as soon as frames return.
 */
class MtkMicapCaptureEncoder(
    private val mContext: Context,
    private val mListener: HyperionThread.HyperionThreadListener,
    private val mScreenWidth: Int,
    private val mScreenHeight: Int,
    private val mOptions: AppOptions,
    private val onFatalError: ((String) -> Unit)? = null,
) : CaptureBackend {
    @Volatile
    private var mRunning = false
    @Volatile
    private var mCapturing = false
    @Volatile
    private var mChannel: Channel? = null

    private var mThread: HandlerThread? = null
    private var mHandler: Handler? = null

    private val mBorderCropper = BorderProcessor()

    // Fade-out while no frames arrive. Frames from the server and timer ticks come from
    // different threads, so everything touching mFader and frame sending is under mFadeLock.
    private val mFadeLock = Any()
    private val mFader = FrameFader()
    private var mFadeThread: HandlerThread? = null
    private var mFadeHandler: Handler? = null
    private val mFadeTick = object : Runnable {
        override fun run() = fadeTick(this)
    }

    init {
        // Unpacking the APK, su and the ADB connection are slow: they run on a worker
        // thread so that the constructor, called from ScreenGrabberService on the main
        // thread, returns at once.
        val thread = HandlerThread(TAG, Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        mThread = thread
        val handler = Handler(thread.looper)
        mHandler = handler
        mRunning = true
        handler.post { startCaptureOnWorker() }
    }

    internal data class Geometry(val sourceWidth: Int, val sourceHeight: Int,
                                 val outputWidth: Int, val outputHeight: Int)

    // The capture region is the whole composed picture with the aspect ratio of the screen
    // that the LED layout is calculated for: the layout is given in fractions of the frame,
    // not in pixels. A region given in Android screen coordinates makes the capture engine
    // of such a TV deliver only the top-left quarter of the screen.
    //
    // The output size follows "Capture Quality". The capture engine is asked for a frame of
    // that size, so the hardware does all the scaling and the server only converts pixels:
    // at 128x72 the engine delivers the mean colour of each 15x15 block of the screen, while
    // a wider frame leaves the server single-pixel samples. A small frame is also quick to
    // capture: 33 ms at the screen size (1920x1080), 18 ms at 480x270 and at 128x72.
    //
    // The engine frame differs from the output only where it must, and the server reduces it
    // to the output size in those cases: it is never narrower than 128 pixels, the narrowest
    // frame the engine delivered correctly on the m7332 TV, and its width is a multiple of
    // four, because the capture rounds the width up on its own while the server reads the
    // frame with the width it is given.
    private fun captureGeometry(): Geometry =
        computeGeometry(mScreenWidth, mScreenHeight, mOptions.captureQuality)

    // The unpacked file is compared with the APK: an unchanged binary is not rewritten.
    private fun extractBinary(): File {
        val destination = File(mContext.filesDir, BINARY)
        val zipPath = mContext.applicationInfo.sourceDir
        java.util.zip.ZipFile(zipPath).use { zip ->
            val entry = zip.getEntry("lib/$ABI/lib$BINARY.so")
                ?: throw IOException("MI_CAP server missing in APK")
            fun currentBinaryMatches(): Boolean {
                if (!destination.isFile || destination.length() != entry.size) return false
                val crc = java.util.zip.CRC32()
                destination.inputStream().use { stream ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val length = stream.read(buffer)
                        if (length < 0) break
                        crc.update(buffer, 0, length)
                    }
                }
                return crc.value == entry.crc
            }
            if (!currentBinaryMatches()) {
                val temporary = File(mContext.filesDir, "$BINARY.new")
                try {
                    zip.getInputStream(entry).use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (!temporary.renameTo(destination))
                        throw IOException("Cannot update the MI_CAP server")
                } finally {
                    temporary.delete()
                }
            }
        }
        if (!destination.setExecutable(true, false))
            throw IOException("Cannot make the MI_CAP server executable")
        return destination
    }

    private fun serverCommand(binary: File, geometry: Geometry, logFile: File?, streamPort: Int = 0): String =
        serverCommand(binary.path, geometry, mOptions.frameRate, logFile?.path, streamPort)

    // su may be missing, refused to the app or waiting for the user's approval. The
    // stream header proves that a root process opened the capture; an exited process or
    // a silent wait means it did not.
    private fun awaitHeader(channel: SuChannel): Boolean {
        val deadline = SystemClock.uptimeMillis() + START_TIMEOUT_MS
        while (mRunning && SystemClock.uptimeMillis() < deadline) {
            try {
                if (channel.stdout.available() >= HEADER_BYTES) return true
                if (!channel.isAlive()) return false
            } catch (_: IOException) {
                return false
            }
            SystemClock.sleep(20)
        }
        return false
    }

    // su comes first: it needs no ADB. When it does not start the server, the app's own
    // ADB connection to the device is used. What the su attempt left behind is kept for
    // the error report: the server may have run as root there and stopped for a reason
    // of its own, which the fallback would otherwise hide.
    private fun openChannel(binary: File, geometry: Geometry, logFile: File): Channel {
        var suDiagnostics = ""
        try {
            val channel = SuChannel(
                Runtime.getRuntime().exec(arrayOf("su", "-c", serverCommand(binary, geometry, null)))
            )
            channel.drainStderr()
            if (awaitHeader(channel)) return channel
            // An exited server has written its last lines; a silent one is stopped first.
            if (channel.isAlive()) channel.close()
            suDiagnostics = channel.finalDiagnostics()
            Log.w(TAG, "su did not start the capture server: ${suDiagnostics.take(300)}")
            channel.close()
        } catch (e: IOException) {
            suDiagnostics = e.message.orEmpty()
            Log.w(TAG, "su is not available to the app: ${e.message}")
        }
        if (!mRunning) throw IOException("Capture stopped before the server started")
        return try {
            openAdbChannel(binary, geometry, logFile)
        } catch (e: Exception) {
            throw NoRootChannel("ADB connection failed: ${e.message}", e, suDiagnostics)
        }
    }

    // Through ADB every frame is relayed by the TV's adbd, which costs about as much
    // processor time as the app spends on the frames. So the app listens on a loopback
    // port before the server starts and the server sends its frames there, straight into
    // the app. One connection is accepted and the port is closed right after it, so nothing
    // else can use it. When the app cannot listen or the server does not connect in time,
    // its frames come through ADB as before.
    private fun openAdbChannel(binary: File, geometry: Geometry, logFile: File): Channel {
        val listener = try {
            ServerSocket().apply { bind(InetSocketAddress(LOOPBACK, 0), 1) }
        } catch (e: IOException) {
            Log.w(TAG, "Cannot listen on loopback for the capture frames: ${e.message}")
            null
        }
        try {
            val port = listener?.localPort ?: 0
            val shell = AdbSetup.openShell(mContext, serverCommand(binary, geometry, logFile, port))
            val socket = if (listener == null) null else try {
                listener.soTimeout = DIRECT_CONNECT_TIMEOUT_MS
                listener.accept()
            } catch (e: IOException) {
                // Mostly the timeout: the server then writes its frames to stdout
                Log.i(TAG, "Capture server does not connect to port $port: ${e.message}")
                null
            }
            if (socket != null) Log.i(TAG, "Capture server sends its frames to port $port")
            return AdbChannel(shell, logFile, socket)
        } finally {
            listener?.close()
        }
    }

    private fun startCaptureOnWorker() {
        if (!mRunning) return
        var channel: Channel? = null
        try {
            val geometry = captureGeometry()
            val binary = extractBinary()
            val opened = openChannel(binary, geometry, File(mContext.filesDir, LOG_FILE))
            channel = opened
            mChannel = opened
            Log.i(TAG, "Capture server running via ${opened.name}: " +
                "${geometry.sourceWidth}x${geometry.sourceHeight} -> " +
                "${geometry.outputWidth}x${geometry.outputHeight} at ${mOptions.frameRate} fps")
            readFrameLoop(opened, MtkCaptureStreamReader(opened.stdout))
        } catch (e: Exception) {
            fail(e, channel)
        }
    }

    private fun readFrameLoop(channel: Channel, reader: MtkCaptureStreamReader) {
        var failure: Throwable? = null
        try {
            loop@ while (mRunning) {
                when (val record = reader.next()) {
                    is MtkCaptureStreamReader.Record.Header -> Unit
                    is MtkCaptureStreamReader.Record.Status -> onStatus(record.code)
                    is MtkCaptureStreamReader.Record.Invalid ->
                        throw IOException("Corrupt frame record ${record.width}x${record.height}")
                    is MtkCaptureStreamReader.Record.Frame -> {
                        if (!mRunning) break@loop
                        onFrame(record.rgb, record.width, record.height)
                    }
                }
            }
        } catch (e: IOException) {
            // The end of the stream: the server exited, its reason is in the diagnostics.
            failure = e
        } catch (e: Exception) {
            failure = e
        } finally {
            if (channel is AdbChannel) channel.markEnded()
        }
        fail(failure, channel)
    }

    // The stream is over: either stopRecording was called or the server is gone. Only
    // the second case is an error.
    private fun fail(e: Throwable?, channel: Channel?) {
        if (mChannel === channel) mChannel = null
        channel?.close()
        resetFade()
        mCapturing = false
        mListener.sendStatus(false)
        if (!mRunning) return
        mRunning = false
        Log.e(TAG, "Capture stream ended", e)
        onFatalError?.invoke(describeFailure(e, channel))
    }

    private fun describeFailure(e: Throwable?, channel: Channel?): String {
        val serverDiagnostics = channel?.diagnostics()
        val details = failureDetails(e?.message, (e as? NoRootChannel)?.suDiagnostics, serverDiagnostics)
        return if (nonBlankLines(serverDiagnostics).any { ROOT_REQUIRED in it } || e is NoRootChannel) {
            mContext.getString(R.string.error_micap_root_required, details)
        } else {
            mContext.getString(R.string.error_mstar_capture_stopped, details)
        }
    }

    private fun onStatus(code: Int) {
        if (code != MtkCaptureStreamReader.STATUS_SECURE) {
            Log.w(TAG, "Unknown capture status $code, ignored")
            return
        }
        Log.i(TAG, "No frames can be captured, fading out")
        synchronized(mFadeLock) {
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
                Log.i(TAG, "Frames are back, fading in")
                stopFadeTimerLocked()
                mFader.fadeIn(now)
            }
            val out = mFader.apply(cropped.rgb, cropped.width, cropped.height, now)
            mListener.sendFrame(out, cropped.width, cropped.height)
        }
        // The service learns about the capture from its first delivered frame.
        if (!mCapturing) {
            mCapturing = true
            mListener.sendStatus(true)
        }
    }

    /** Fade timer tick: dims the last frame, clears the strip at zero and stops. */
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

    /** Interrupts a fade and forgets its state: for stopping and pausing. */
    private fun resetFade() {
        synchronized(mFadeLock) {
            stopFadeTimerLocked()
            mFader.reset()
        }
    }

    // The server ends the capture session itself when it sees the stop byte or the end of
    // its stdin, so it is given time to exit before anything is torn down.
    private fun closeChannel(channel: Channel) {
        try {
            channel.stdin?.let { it.write(STOP.toInt()); it.flush() }
        } catch (_: IOException) {
            // The server may be gone already.
        }
        if (!channel.awaitExit(STOP_TIMEOUT_MS)) {
            closeQuietly(channel.stdin)
            channel.awaitExit(STOP_TIMEOUT_MS)
        }
        channel.close()
    }

    override fun isCapturing(): Boolean = mCapturing

    override fun sendStatus() {
        mListener.sendStatus(mCapturing)
    }

    override fun clearLights() {
        resetFade()
        mListener.clear()
    }

    override fun stopRecording() {
        mRunning = false
        mCapturing = false
        resetFade()

        val handler = mHandler
        val thread = mThread
        mHandler = null
        mThread = null
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        val channel = mChannel
        mChannel = null

        // Closing the server and the controller takes time: neither waits on the caller.
        Thread({
            if (channel != null) closeChannel(channel)
            repeat(CLEAR_FRAMES) {
                Thread.sleep(CLEAR_DELAY_MS)
                mListener.clear()
            }
            mListener.disconnect()
        }, "mtk-micap-stop").apply { isDaemon = true }.start()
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
        handler.post {
            if (mChannel == null) startCaptureOnWorker()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    override fun setOrientation(orientation: Int) {
        // The hardware capture follows the screen orientation by itself.
    }

    companion object {
        private const val BINARY = "mtk_micap_capture_server"
        private const val LOG_FILE = "mtk_micap_capture.log"
        private const val ABI = "armeabi-v7a" // vendor libraries on this platform are 32-bit
        private const val VENDOR_LIB_PATH = "/vendor/lib:/system/lib"
        private const val VENDOR_LIBRARY = "/vendor/lib/libmi3.so"
        /** Widest output frame. The quality entries above it are frame heights of the
         * MediaProjection method, not selectable for MI_CAP; a stored one is limited. */
        private const val MAX_OUTPUT_WIDTH = 512
        /** Narrowest frame asked from the capture engine; the server reduces it further. */
        private const val MIN_ENGINE_WIDTH = 128

        /**
         * The lines of an error report: the message, then what the su attempt wrote and
         * what the server wrote last. [suDiagnostics] is set when the ADB fallback failed
         * after su: the server may have run as root there and stopped for a reason of its
         * own, which must not be lost behind the failure of the fallback.
         */
        internal fun failureDetails(
            message: String?,
            suDiagnostics: String?,
            serverDiagnostics: String?,
        ): String = (listOfNotNull(message?.takeIf { it.isNotBlank() }) +
            nonBlankLines(suDiagnostics).map { "su: $it" }.takeLast(ERROR_LINES) +
            nonBlankLines(serverDiagnostics).takeLast(ERROR_LINES))
            .joinToString(": ").ifEmpty { "no diagnostics" }
        private const val HEADER_BYTES = 8
        private const val START_TIMEOUT_MS = 8000L
        /** Longer than the server's own attempts to reach the port of the app. */
        private const val DIRECT_CONNECT_TIMEOUT_MS = 2500
        private const val LOOPBACK = "127.0.0.1"
        private const val STOP_TIMEOUT_MS = 3000L
        private const val PROBE_TIMEOUT_MS = 4000L
        private const val CLEAR_FRAMES = 5
        private const val CLEAR_DELAY_MS = 100L
        private const val FADE_TICK_MS = 33L
        private const val STOP: Byte = 1

        // Engine size and output size of the frames; the rules are given with
        // [captureGeometry] of the class.
        internal fun computeGeometry(screenWidth: Int, screenHeight: Int,
                                     captureQuality: Int): Geometry {
            val width = screenWidth.coerceAtLeast(1)
            val height = screenHeight.coerceAtLeast(1)
            val outputWidth = (captureQuality.coerceAtLeast(2)
                .coerceAtMost(MAX_OUTPUT_WIDTH).coerceAtMost(width) + 1) and 0x7FFFFFFE
            val outputHeight = ((height.toLong() * outputWidth / width).toInt()
                .coerceAtLeast(2) + 1) and 0x7FFFFFFE
            // The engine width is rounded up to a multiple of four.
            val engineWidth = ((outputWidth.coerceAtLeast(MIN_ENGINE_WIDTH) + 3) and 0x7FFFFFFC)
                .coerceAtMost(width)
            val engineHeight = if (engineWidth == outputWidth) outputHeight
                else (height.toLong() * engineWidth / width).toInt().coerceAtLeast(2)
            return Geometry(engineWidth, engineHeight, outputWidth, outputHeight)
        }

        // One shell line for the root server. The uid check runs on the very path that
        // will start the server, so a shell without root stops before touching the driver.
        // With su, stderr stays a pipe read by the app; through ADB it is redirected to
        // [logPath], because the ADB shell merges it into stdout, where the frames are.
        // With a [streamPort] the server sends its frames to that port of the app instead.
        // No `exec` before the assignment: the shell of such TVs (mksh R56) runs
        // `exec VAR=value binary` as a command named "VAR=value" and stops with "not found".
        // The assignment stands directly before the binary, as for the THAL server.
        internal fun serverCommand(
            binaryPath: String,
            geometry: Geometry,
            frameRate: Int,
            logPath: String?,
            streamPort: Int = 0,
        ): String {
            fun quote(path: String) = "'" + path.replace("'", "'\\''") + "'"
            return "[ \"\$(id -u)\" = 0 ] || { echo \"$ROOT_REQUIRED uid=\$(id -u)\" >&2; exit 100; }; " +
                "LD_LIBRARY_PATH=$VENDOR_LIB_PATH ${quote(binaryPath)} " +
                (if (streamPort > 0) "--to $streamPort " else "") +
                "${geometry.sourceWidth} ${geometry.sourceHeight} ${geometry.outputWidth} " +
                "${geometry.outputHeight} ${frameRate.coerceAtLeast(1)}" +
                (if (logPath == null) "" else " 2>${quote(logPath)}")
        }

        // One shell line for both root paths: the vendor library with the capture entry
        // points, and root on the very path that will start the server.
        private const val PROBE_COMMAND = "test -f $VENDOR_LIBRARY && " +
            "grep -aq MI_CAP_CaptureOne $VENDOR_LIBRARY && " +
            "grep -aq MI_OS_Pa2NonCachedVa $VENDOR_LIBRARY && " +
            "[ \"\$(id -u)\" = 0 ] && echo $PROBE_OK; true"

        @Volatile
        private var sCachedAvailable: Boolean? = null
        private val sCheckStarted = AtomicBoolean(false)

        /**
         * Never blocks: the first call starts a check in a background thread and returns
         * false; later calls return the finished result. Needs [context] for the app's
         * own ADB key, used when su is not available to the app.
         */
        fun isAvailable(context: Context): Boolean {
            // Full flavor only: the Google Play build ships no server binary, so no root
            // probe is run for it either.
            if (!BuildConfig.HAS_MICAP_CAPTURE) return false
            sCachedAvailable?.let { return it }
            if (!Build.SUPPORTED_32_BIT_ABIS.contains(ABI) || !vendorLibraryMaybePresent()) return false
            if (sCheckStarted.compareAndSet(false, true)) {
                val appContext = context.applicationContext
                Thread({
                    sCachedAvailable = try {
                        probeThroughSu() || probeThroughAdb(appContext)
                    } catch (e: Exception) {
                        Log.w(TAG, "Availability check failed", e)
                        false
                    }
                }, "MtkMicapAvailability").apply { isDaemon = true }.start()
            }
            return false
        }

        // A missing library is settled without a shell. If the app cannot even see the
        // directory, the answer is left to the root probe.
        private fun vendorLibraryMaybePresent(): Boolean = try {
            Os.stat(VENDOR_LIBRARY)
            true
        } catch (e: ErrnoException) {
            e.errno != OsConstants.ENOENT && e.errno != OsConstants.ENOTDIR
        }

        private fun probeThroughSu(): Boolean {
            return try {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", PROBE_COMMAND))
                val completed = process.waitFor(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (!completed) {
                    process.destroy()
                    false
                } else {
                    process.inputStream.bufferedReader().readText().contains(PROBE_OK)
                }
            } catch (e: IOException) {
                false
            }
        }

        private fun probeThroughAdb(context: Context): Boolean = try {
            AdbSetup.shell(context, PROBE_COMMAND).contains(PROBE_OK)
        } catch (e: Exception) {
            false
        }
    }
}

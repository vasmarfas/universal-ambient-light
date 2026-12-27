package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import android.util.Log
import dadb.AdbStream
import dadb.Dadb
import dadb.orThrow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * На TCL C7K при воспроизведении 4K60 кадры 512x288 через ADB приходят с частотой
 * 11 к/с, через loopback около 22. Запускаем через exec: без преобразований терминала,
 * чтобы при отказе сокета тот же двоичный поток можно было читать из stdout.
 */
internal class MtkAdbCaptureProcess private constructor(
    private val mDadb: Dadb,
    private val mStream: AdbStream,
    private val mSocket: Socket?,
) : java.lang.Process() {
    private val mClosed = AtomicBoolean(false)
    private val mInput = mSocket?.getInputStream() ?: mStream.source.inputStream()

    override fun getInputStream(): InputStream = mInput

    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

    // Причины сбоя сервер пишет и в logcat (MtkAidlCapSrv), в потоке ADB они испортили бы кадры
    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun waitFor(): Int = throw UnsupportedOperationException("exec: has no exit status")

    override fun exitValue(): Int = throw UnsupportedOperationException("exec: has no exit status")

    override fun destroy() {
        if (!mClosed.compareAndSet(false, true)) return
        // Остановка приходит и с главного потока, где запись в сокет запрещена
        Thread({ closeQuietly(mSocket, mStream, mDadb) }, "mtk-adb-close").start()
    }

    companion object {
        private const val TAG = "MtkAdbCaptureProcess"

        // Из каталога приложения shell запускать бинарник не может
        private const val REMOTE_PATH = "/data/local/tmp/ual_mtk_aidl_capture_server"

        private const val LOOPBACK = "127.0.0.1"
        private const val DIRECT_CONNECT_TIMEOUT_MS = 3000
        private const val IO_TIMEOUT_MS = 15_000
        // Небольшой буфер, чтобы в нём не копились устаревшие кадры
        private const val DIRECT_BUFFER_BYTES = 64 * 1024

        internal fun serverCommand(width: Int, height: Int, fps: Int, streamPort: Int = 0): String =
            "chmod 700 $REMOTE_PATH && LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                "$REMOTE_PATH " + (if (streamPort > 0) "--to $streamPort " else "") +
                "$width $height $fps 2>/dev/null"

        fun start(
            context: Context,
            adbPort: Int,
            binary: File,
            width: Int,
            height: Int,
            fps: Int,
        ): MtkAdbCaptureProcess {
            val dadb = AlternativeCapture.openAdb(context, adbPort, IO_TIMEOUT_MS)
            try {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                // Файл ещё работающего сервера можно удалить, но нельзя перезаписать.
                val remove = dadb.shell("rm -f $REMOTE_PATH")
                if (remove.exitCode != 0) {
                    throw IOException("rm (${remove.exitCode}): ${remove.allOutput.trim()}")
                }
                dadb.push(binary, REMOTE_PATH).orThrow()
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                return openServer(dadb, width, height, fps)
            } catch (e: Exception) {
                // Ошибки транспорта и sync в dadb имеют разные базовые классы.
                closeQuietly(dadb)
                throw e
            }
        }

        private fun openServer(dadb: Dadb, width: Int, height: Int, fps: Int): MtkAdbCaptureProcess {
            val listener = try {
                ServerSocket().apply {
                    receiveBufferSize = DIRECT_BUFFER_BYTES
                    bind(InetSocketAddress(LOOPBACK, 0), 1)
                    soTimeout = DIRECT_CONNECT_TIMEOUT_MS
                }
            } catch (e: IOException) {
                Log.w(TAG, "Cannot listen on loopback, frames come through ADB: ${e.message}")
                null
            }
            return listener.use {
                val port = listener?.localPort ?: 0
                val stream = dadb.open("exec:" + serverCommand(width, height, fps, port))
                val socket = try {
                    listener?.accept()
                } catch (e: IOException) {
                    Log.w(TAG, "No connection to port $port, frames come through ADB: ${e.message}")
                    null
                }
                try {
                    socket?.soTimeout = IO_TIMEOUT_MS
                    if (socket != null) Log.i(TAG, "Frames come to port $port")
                    MtkAdbCaptureProcess(dadb, stream, socket)
                } catch (e: IOException) {
                    closeQuietly(socket, stream)
                    throw e
                }
            }
        }

        private fun closeQuietly(vararg closeables: AutoCloseable?) {
            for (c in closeables) {
                try {
                    c?.close()
                } catch (e: Exception) {
                    // Сокет и потоки dadb закрываются независимо друг от друга.
                    Log.d(TAG, "Close failed: ${e.message}")
                }
            }
        }
    }
}

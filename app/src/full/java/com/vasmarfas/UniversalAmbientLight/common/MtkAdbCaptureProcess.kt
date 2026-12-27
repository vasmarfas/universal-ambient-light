package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import android.util.Log
import dadb.AdbStream
import dadb.Dadb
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
 * mtk_aidl_capture_server, запущенный от имени shell через собственный ADB телевизора, без
 * root. Обёртка в виде [java.lang.Process], чтобы энкодер работал с ней как с процессом su.
 *
 * Служба `exec:` вместо `shell:`: она отдаёт двоичный поток без изменений, а `shell:` может
 * идти через терминал, который преобразует переводы строк.
 * Сами кадры идут мимо ADB, в локальный порт приложения: adbd и для `exec:` заводит
 * терминал, и большие кадры через него не успевают: на TCL C7K во время 4K60 захват
 * 512x288 давал около 11 к/с, напрямую — около 22. Если порт не сработал, сервер пишет в поток ADB.
 * Сервер завершается сам, когда поток закрыт (следит за своим stdin).
 */
internal class MtkAdbCaptureProcess private constructor(
    private val mDadb: Dadb,
    private val mStream: AdbStream,
    private val mSocket: Socket?,
) : java.lang.Process() {
    private val mClosed = AtomicBoolean(false)
    private val mInput = mSocket?.getInputStream() ?: mStream.source.inputStream()

    override fun getInputStream(): InputStream = mInput

    // Серверу ничего не пишем; закрывает его [destroy]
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
        // Небольшой буфер, чтобы в нём не копились устаревшие кадры
        private const val DIRECT_BUFFER_BYTES = 64 * 1024

        /** С [streamPort] кадры уходят в этот порт приложения, иначе — в поток ADB. */
        internal fun serverCommand(width: Int, height: Int, fps: Int, streamPort: Int = 0): String =
            "chmod 700 $REMOTE_PATH && LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                "$REMOTE_PATH " + (if (streamPort > 0) "--to $streamPort " else "") +
                "$width $height $fps 2>/dev/null"

        /** Блокирует: подключается к ADB, копирует [binary] и запускает его. */
        fun start(
            context: Context,
            adbPort: Int,
            binary: File,
            width: Int,
            height: Int,
            fps: Int,
        ): MtkAdbCaptureProcess {
            val dadb = AlternativeCapture.openAdb(context, adbPort)
            try {
                // Прежний сервер может ещё завершаться: запущенный файл перезаписать нельзя,
                // а удалить можно
                dadb.shell("rm -f $REMOTE_PATH")
                dadb.push(binary, REMOTE_PATH)
                return openServer(dadb, width, height, fps)
            } catch (e: Exception) {
                closeQuietly(dadb)
                throw if (e is IOException) e else IOException(e.message, e)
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
            // Принимается одно соединение, после него порт закрывается
            return listener.use {
                val port = listener?.localPort ?: 0
                val stream = dadb.open("exec:" + serverCommand(width, height, fps, port))
                val socket = try {
                    listener?.accept()
                } catch (e: IOException) {
                    Log.w(TAG, "No connection to port $port, frames come through ADB: ${e.message}")
                    null
                }
                if (socket != null) Log.i(TAG, "Frames come to port $port")
                MtkAdbCaptureProcess(dadb, stream, socket)
            }
        }

        private fun closeQuietly(vararg closeables: AutoCloseable?) {
            for (c in closeables) {
                try {
                    c?.close()
                } catch (e: Exception) {
                    Log.d(TAG, "Close failed: ${e.message}")
                }
            }
        }
    }
}

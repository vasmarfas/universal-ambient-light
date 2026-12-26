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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * mtk_aidl_capture_server, запущенный от имени shell через собственный ADB телевизора, без
 * root. Обёртка в виде [java.lang.Process], чтобы энкодер работал с ней как с процессом su.
 *
 * Служба `exec:` вместо `shell:`: она отдаёт двоичный поток без изменений, а `shell:` может
 * идти через терминал, который преобразует переводы строк.
 * Сервер завершается сам, когда поток закрыт (следит за своим stdin).
 */
internal class MtkAdbCaptureProcess private constructor(
    private val mDadb: Dadb,
    private val mStream: AdbStream,
) : java.lang.Process() {
    private val mClosed = AtomicBoolean(false)
    private val mInput = mStream.source.inputStream()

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
        Thread({ closeQuietly(mStream, mDadb) }, "mtk-adb-close").start()
    }

    companion object {
        private const val TAG = "MtkAdbCaptureProcess"

        // Из каталога приложения shell запускать бинарник не может
        private const val REMOTE_PATH = "/data/local/tmp/ual_mtk_aidl_capture_server"

        internal fun serverCommand(width: Int, height: Int, fps: Int): String =
            "chmod 700 $REMOTE_PATH && LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                "$REMOTE_PATH $width $height $fps 2>/dev/null"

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
                return MtkAdbCaptureProcess(dadb, dadb.open("exec:" + serverCommand(width, height, fps)))
            } catch (e: Exception) {
                closeQuietly(dadb)
                throw if (e is IOException) e else IOException(e.message, e)
            }
        }

        private fun closeQuietly(vararg closeables: AutoCloseable) {
            for (c in closeables) {
                try {
                    c.close()
                } catch (e: Exception) {
                    Log.d(TAG, "Close failed: ${e.message}")
                }
            }
        }
    }
}

package com.vasmarfas.UniversalAmbientLight.common

import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * «Подсветка» из настроек изображения ТВ TCL (0..100).
 *
 * Значение отдаёт системная служба TCL `tcl_tv_display`, вызов 101. Яркость Android
 * (`screen_brightness`) на этих ТВ подсветку не отражает. Политика SELinux разрешает
 * обычным приложениям находить эту службу, root не нужен. `ServiceManager` — скрытый
 * API; если система его не пустит, остаётся консольная `service call`.
 *
 * Проверено на TCL 65C6K (Android 14): значение меняется вживую при смене подсветки в
 * меню. Датчик освещённости и локальное затемнение сюда не попадают — это значение
 * настройки, а не текущая яркость панели.
 */
object TclBacklight {
    private const val TAG = "TclBacklight"
    private const val SERVICE = "tcl_tv_display"
    private const val DESCRIPTOR = "com.tcl.tv.display.ITvDisplayManagerService"
    private const val TX_GET_BACKLIGHT = 101
    private const val SHELL_TIMEOUT_SEC = 3L

    // Ответ `service call`: "Result: Parcel(00000000 00000064   '....d...')"
    private val SHELL_REPLY = Regex("""Parcel\(\s*00000000 ([0-9a-f]{8})""")

    @Volatile
    private var sAvailable: Boolean? = null
    private val sCheckInProgress = AtomicBoolean(false)

    /**
     * Есть ли на устройстве служба подсветки TCL. Никогда не блокирует вызывающий поток:
     * первый вызов запускает проверку в фоновом потоке и возвращает false, последующие
     * отдают готовый результат.
     */
    fun isAvailable(): Boolean {
        sAvailable?.let { return it }
        if (sCheckInProgress.compareAndSet(false, true)) {
            Thread {
                try {
                    isAvailableBlocking()
                } finally {
                    sCheckInProgress.set(false)
                }
            }.apply {
                isDaemon = true
                name = "TclBacklightCheck"
            }.start()
        }
        return false
    }

    /**
     * То же, но при пустом кэше проверяет на месте, поэтому только не с главного потока.
     * Результат кэшируется на процесс. Обычно это один быстрый запрос к servicemanager;
     * консольный путь — только если скрытый API недоступен.
     */
    fun isAvailableBlocking(): Boolean = sAvailable
        ?: (if (serviceManagerReachable()) binder() != null else readViaShell() != null)
            .also { sAvailable = it }

    private fun serviceManagerReachable(): Boolean = try {
        Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java)
        true
    } catch (e: Exception) {
        false
    }

    /** Подсветка 0..100 или null, если прочитать не удалось. Вызывать не с главного потока. */
    fun read(): Int? = binder()?.let(::readViaBinder) ?: readViaShell()

    private fun binder(): IBinder? = try {
        Class.forName("android.os.ServiceManager")
            .getMethod("checkService", String::class.java)
            .invoke(null, SERVICE) as? IBinder
    } catch (e: Exception) {
        null
    }

    private fun readViaBinder(binder: IBinder): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (!binder.transact(TX_GET_BACKLIGHT, data, reply, 0)) return null
            reply.readException()
            reply.readInt().takeIf { it in 0..100 }
        } catch (e: Exception) {
            Log.w(TAG, "Backlight read via binder failed: ${e.message}")
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun readViaShell(): Int? = try {
        val process = ProcessBuilder("service", "call", SERVICE, "$TX_GET_BACKLIGHT")
            .redirectErrorStream(true)
            .start()
        // Сначала ждём с таймаутом, потом читаем: чтение до конца вывода само ждало бы
        // зависший процесс без ограничения. Ответ — одна строка, буфер трубы она не забьёт
        if (process.waitFor(SHELL_TIMEOUT_SEC, TimeUnit.SECONDS)) {
            val out = process.inputStream.bufferedReader().use { it.readText() }
            SHELL_REPLY.find(out)?.groupValues?.get(1)?.toInt(16)?.takeIf { it in 0..100 }
        } else {
            process.destroy()
            Log.w(TAG, "service call timed out after ${SHELL_TIMEOUT_SEC}s")
            null
        }
    } catch (e: Exception) {
        null
    }
}

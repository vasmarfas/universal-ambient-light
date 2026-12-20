package com.vasmarfas.UniversalAmbientLight.common

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Разбирает трубу root-бинарников аппаратного захвата MediaTek (mtk_thal_capture_server и
 * mtk_aidl_capture_server) на записи. Все числа — 4 байта LE:
 *
 *   заголовок (один раз в начале): 0x4D544B53 ("MTKS"), флаги
 *   кадр:                          ширина, высота (обе > 0), ширина * высота * 3 байта RGB
 *   статус:                        0, код
 *
 * Старый mtk_thal_capture_server без заголовка начинает сразу с кадра — такой поток тоже
 * читается. Ошибки ввода-вывода (в том числе конец трубы) уходят вызывающему как IOException.
 *
 * Массив кадра не новый: два буфера чередуются от кадра к кадру, поэтому массив кадра
 * остаётся нетронутым, пока не прочитан кадр через один. Вызвавший либо копирует кадр
 * (кольца HyperionThread так и делают), либо заканчивает с ним до следующего чтения.
 */
class MtkCaptureStreamReader(input: InputStream) {

    sealed interface Record {
        /** Заголовок состояния; для mtk_thal_capture_server бит 0 флагов — доступен патч HDMI. */
        data class Header(val flags: Int) : Record

        class Frame(val rgb: ByteArray, val width: Int, val height: Int) : Record

        /** Статус без кадра; код [STATUS_SECURE] — источник защищён, захват недоступен. */
        data class Status(val code: Int) : Record

        /** Недопустимые размеры кадра: поток рассинхронизирован, дальше читать нельзя. */
        data class Invalid(val width: Int, val height: Int) : Record
    }

    private val mInput = DataInputStream(input)

    // Пара целых читается и разбирается на месте: буфер на каждую запись был вторым по
    // величине постоянным мусором пути захвата после самих кадров
    private val mPair = ByteBuffer.wrap(ByteArray(8)).order(ByteOrder.LITTLE_ENDIAN)
    private val mFrameBuffers = arrayOfNulls<ByteArray>(2)
    private var mFrameBufferIndex = 0
    private var mFirst = true

    /** Следующая запись. После [Record.Invalid] вызывать снова нельзя. */
    fun next(): Record {
        val pair = mPair
        mInput.readFully(pair.array())
        val a = pair.getInt(0)
        val b = pair.getInt(4)

        if (mFirst) {
            mFirst = false
            if (a == STATUS_MAGIC) return Record.Header(b)
        }
        if (a == 0) return Record.Status(b)
        if (a !in 1..MAX_SIDE || b !in 1..MAX_SIDE) return Record.Invalid(a, b)

        val rgb = frameBuffer(a * b * 3)
        mInput.readFully(rgb)
        return Record.Frame(rgb, a, b)
    }

    private fun frameBuffer(size: Int): ByteArray {
        mFrameBufferIndex = 1 - mFrameBufferIndex
        var buffer = mFrameBuffers[mFrameBufferIndex]
        if (buffer == null || buffer.size != size) {
            buffer = ByteArray(size)
            mFrameBuffers[mFrameBufferIndex] = buffer
        }
        return buffer
    }

    companion object {
        const val STATUS_MAGIC = 0x4D544B53 // "MTKS"
        const val STATUS_SECURE = 1
        private const val MAX_SIDE = 1920
    }
}

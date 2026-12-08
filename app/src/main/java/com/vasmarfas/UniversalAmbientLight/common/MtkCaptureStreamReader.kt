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
    private val mPair = ByteArray(8)
    private var mFirst = true

    /** Следующая запись. После [Record.Invalid] вызывать снова нельзя. */
    fun next(): Record {
        mInput.readFully(mPair)
        val bb = ByteBuffer.wrap(mPair).order(ByteOrder.LITTLE_ENDIAN)
        val a = bb.getInt()
        val b = bb.getInt()

        if (mFirst) {
            mFirst = false
            if (a == STATUS_MAGIC) return Record.Header(b)
        }
        if (a == 0) return Record.Status(b)
        if (a !in 1..MAX_SIDE || b !in 1..MAX_SIDE) return Record.Invalid(a, b)

        val rgb = ByteArray(a * b * 3)
        mInput.readFully(rgb)
        return Record.Frame(rgb, a, b)
    }

    companion object {
        const val STATUS_MAGIC = 0x4D544B53 // "MTKS"
        const val STATUS_SECURE = 1
        private const val MAX_SIDE = 1920
    }
}

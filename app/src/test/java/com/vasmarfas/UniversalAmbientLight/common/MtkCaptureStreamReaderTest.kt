package com.vasmarfas.UniversalAmbientLight.common

import com.vasmarfas.UniversalAmbientLight.common.MtkCaptureStreamReader.Record
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MtkCaptureStreamReaderTest {

    private class Stream {
        private val out = ByteArrayOutputStream()

        fun pair(a: Int, b: Int) = apply {
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(a).putInt(b).array())
        }

        fun header(flags: Int = 0) = pair(MtkCaptureStreamReader.STATUS_MAGIC, flags)

        fun frame(w: Int, h: Int, fill: Int) = apply {
            pair(w, h)
            out.write(ByteArray(w * h * 3) { fill.toByte() })
        }

        fun status(code: Int) = pair(0, code)

        fun reader() = MtkCaptureStreamReader(ByteArrayInputStream(out.toByteArray()))
    }

    @Test
    fun `header and frame are read in order`() {
        val reader = Stream().header(flags = 1).frame(4, 2, fill = 7).reader()

        assertEquals(Record.Header(1), reader.next())
        val frame = reader.next() as Record.Frame
        assertEquals(4, frame.width)
        assertEquals(2, frame.height)
        assertArrayEquals(ByteArray(4 * 2 * 3) { 7 }, frame.rgb)
    }

    @Test
    fun `a status between frames keeps the order`() {
        val reader = Stream().header().frame(2, 2, fill = 1).status(1).frame(2, 2, fill = 2).reader()

        reader.next()
        assertEquals(1.toByte(), (reader.next() as Record.Frame).rgb[0])
        assertEquals(Record.Status(MtkCaptureStreamReader.STATUS_SECURE), reader.next())
        assertEquals(2.toByte(), (reader.next() as Record.Frame).rgb[0])
    }

    @Test
    fun `an unknown status code is passed through for the caller to skip`() {
        val reader = Stream().header().status(7).frame(2, 2, fill = 3).reader()

        reader.next()
        assertEquals(Record.Status(7), reader.next())
        assertTrue(reader.next() is Record.Frame)
    }

    @Test
    fun `frames larger than 1920 are reported as invalid`() {
        val reader = Stream().header().pair(4000, 10).reader()

        reader.next()
        assertEquals(Record.Invalid(4000, 10), reader.next())
    }

    @Test
    fun `negative sizes are reported as invalid`() {
        val reader = Stream().header().pair(-5, 10).reader()

        reader.next()
        assertEquals(Record.Invalid(-5, 10), reader.next())
    }

    @Test
    fun `a legacy stream without header starts with a frame`() {
        // Старый mtk_thal_capture_server не писал заголовок состояния
        val reader = Stream().frame(3, 2, fill = 9).frame(3, 2, fill = 8).reader()

        assertEquals(9.toByte(), (reader.next() as Record.Frame).rgb[0])
        assertEquals(8.toByte(), (reader.next() as Record.Frame).rgb[0])
    }

    @Test
    fun `the magic later in the stream is not a header`() {
        // Сигнатура вне начала — это недопустимый размер, а не второй заголовок
        val reader = Stream().header().header().reader()

        reader.next()
        assertTrue(reader.next() is Record.Invalid)
    }

    @Test
    fun `frame arrays alternate between two buffers`() {
        // Массив кадра остаётся целым, пока не прочитан кадр через один
        val reader = Stream().header().frame(2, 2, fill = 1).frame(2, 2, fill = 2).frame(2, 2, fill = 3).reader()

        reader.next()
        val first = reader.next() as Record.Frame
        val second = reader.next() as Record.Frame
        assertNotSame(first.rgb, second.rgb)

        val third = reader.next() as Record.Frame
        assertSame(first.rgb, third.rgb)
        assertEquals(3, third.rgb[0].toInt())
        assertEquals(2, second.rgb[0].toInt())
    }

    @Test(expected = EOFException::class)
    fun `a truncated frame ends with eof`() {
        val reader = Stream().header().pair(4, 4).reader()

        reader.next()
        reader.next()
    }
}

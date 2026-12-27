package com.vasmarfas.UniversalAmbientLight.common

import com.vasmarfas.UniversalAmbientLight.common.MtkCaptureStreamReader.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MtkAdbCaptureProcessTest {

    @Test
    fun `a header alone does not confirm capture`() {
        assertFalse(MtkThalCaptureEncoder.confirmsCapture(Record.Header(0)))
    }

    @Test
    fun `invalid dimensions do not confirm capture`() {
        assertFalse(MtkThalCaptureEncoder.confirmsCapture(Record.Invalid(-1, 0)))
    }

    @Test
    fun `unknown status does not confirm capture`() {
        assertFalse(MtkThalCaptureEncoder.confirmsCapture(Record.Status(42)))
    }

    @Test
    fun `a secure source confirms that the capture service responded`() {
        val status = Record.Status(MtkCaptureStreamReader.STATUS_SECURE)
        assertTrue(MtkThalCaptureEncoder.confirmsCapture(status))
    }

    @Test
    fun `a frame confirms capture even on a server with no header`() {
        assertTrue(MtkThalCaptureEncoder.confirmsCapture(Record.Frame(ByteArray(6), 2, 1)))
    }

    @Test
    fun `the server gets the size and the frame rate from the settings`() {
        for (fps in listOf(10, 30, 60)) {
            assertEquals(
                "chmod 700 /data/local/tmp/ual_mtk_aidl_capture_server && " +
                    "LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                    "/data/local/tmp/ual_mtk_aidl_capture_server 128 72 $fps 2>/dev/null",
                MtkAdbCaptureProcess.serverCommand(128, 72, fps)
            )
        }
    }

    @Test
    fun `with a port the frames go to the app past ADB`() {
        assertEquals(
            "chmod 700 /data/local/tmp/ual_mtk_aidl_capture_server && " +
                "LD_LIBRARY_PATH=/vendor/lib:/system/lib " +
                "/data/local/tmp/ual_mtk_aidl_capture_server --to 40123 256 144 30 2>/dev/null",
            MtkAdbCaptureProcess.serverCommand(256, 144, 30, 40123)
        )
    }
}

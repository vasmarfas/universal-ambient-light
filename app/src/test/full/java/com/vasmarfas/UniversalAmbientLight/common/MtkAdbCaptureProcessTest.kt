package com.vasmarfas.UniversalAmbientLight.common

import org.junit.Assert.assertEquals
import org.junit.Test

class MtkAdbCaptureProcessTest {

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
}

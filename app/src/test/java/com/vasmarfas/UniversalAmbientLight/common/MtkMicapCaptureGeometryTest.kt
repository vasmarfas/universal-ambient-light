package com.vasmarfas.UniversalAmbientLight.common

import com.vasmarfas.UniversalAmbientLight.common.MtkMicapCaptureEncoder.Geometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MtkMicapCaptureGeometryTest {

    private fun geometry(captureQuality: Int) = MtkMicapCaptureEncoder.computeGeometry(
        screenWidth = 1920, screenHeight = 1080, captureQuality = captureQuality)

    @Test
    fun `the engine delivers the output size itself`() {
        // Nothing is left for the server to reduce
        assertEquals(Geometry(128, 72, 128, 72), geometry(128))
        assertEquals(Geometry(256, 144, 256, 144), geometry(256))
        assertEquals(Geometry(512, 288, 512, 288), geometry(512))
        assertEquals(Geometry(1920, 1080, 1920, 1080), geometry(2160))
    }

    @Test
    fun `the engine frame is never narrower than 128 pixels`() {
        // Below the narrowest frame the engine delivered, the server reduces
        assertEquals(Geometry(128, 72, 64, 36), geometry(64))
    }

    @Test
    fun `the engine width is a multiple of four`() {
        // The capture rounds the width up on its own, so the server is told that width
        assertEquals(Geometry(132, 74, 130, 74), geometry(130))
    }

    @Test
    fun `an output height rounded to an even number comes from the engine`() {
        // 1080 * 720 / 1920 is 405, which the output rounds up to 406
        assertEquals(Geometry(720, 406, 720, 406), geometry(720))
        assertEquals(Geometry(1080, 608, 1080, 608), geometry(1080))
    }

    private val binary = "/data/user/0/app/files/mtk_micap_capture_server"
    private val geometry = Geometry(128, 72, 128, 72)

    @Test
    fun `the server command carries the sizes, the frame rate and the log file`() {
        val command = MtkMicapCaptureEncoder.serverCommand(
            binaryPath = binary, geometry = geometry, frameRate = 60,
            logPath = "/data/user/0/files/capture.log")
        assertEquals(
            "[ \"\$(id -u)\" = 0 ] || { echo \"MICAP_ROOT_REQUIRED uid=\$(id -u)\" >&2; exit 100; }; " +
                "LD_LIBRARY_PATH=/vendor/lib:/system/lib '$binary' " +
                "128 72 128 72 60 2>'/data/user/0/files/capture.log'",
            command)
    }

    @Test
    fun `the server sends its frames to a port of the app when one is given`() {
        // The port option comes first, so that the server reads it before the sizes
        val command = MtkMicapCaptureEncoder.serverCommand(
            binaryPath = binary, geometry = geometry, frameRate = 60, logPath = null, streamPort = 43120)
        assertTrue(command, command.contains("'$binary' --to 43120 128 72 128 72 60"))
        assertTrue(command, !command.contains("2>"))
    }

    @Test
    fun `a path with a quote cannot end the quoted path of the binary`() {
        val command = MtkMicapCaptureEncoder.serverCommand(
            binaryPath = "/data/a'b", geometry = geometry, frameRate = 0, logPath = null)
        assertTrue(command, command.contains("'/data/a'\\''b' 128 72 128 72 1"))
    }
}

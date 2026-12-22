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
    }

    @Test
    fun `a stored capture quality above 512 is limited to 512`() {
        // The entries above 512 are frame heights of the MediaProjection method; for
        // MI_CAP they are greyed out, and a value stored earlier is not used at its size
        assertEquals(Geometry(512, 288, 512, 288), geometry(720))
        assertEquals(Geometry(512, 288, 512, 288), geometry(2160))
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
        // 1080 * 432 / 1920 is 243, which the output rounds up to 244
        assertEquals(Geometry(432, 244, 432, 244), geometry(432))
        assertEquals(Geometry(436, 246, 436, 246), geometry(436))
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

    @Test
    fun `the error of the su attempt survives the failed ADB fallback`() {
        // The server ran as root under su and stopped; ADB could not start it either.
        // Only the last four lines of the attempt are reported.
        assertEquals(
            "ADB connection failed: not paired" +
                ": su: MI_CAP_Init ret=0: su: MI_CAP_Open ret=2" +
                ": su: MI_DISP_Init ret=0: su: No free capture slot",
            MtkMicapCaptureEncoder.failureDetails(
                message = "ADB connection failed: not paired",
                suDiagnostics = "MI_SYS_Init ret=0\nMI_CAP_Init ret=0\nMI_CAP_Open ret=2\n" +
                    "  \nMI_DISP_Init ret=0\nNo free capture slot\n",
                serverDiagnostics = null))
    }

    @Test
    fun `the last lines of a stopped server follow the message`() {
        assertEquals(
            "Capture stream ended: MI_CAP_Open ret=0: MI_CAP_CaptureOne ret=-2",
            MtkMicapCaptureEncoder.failureDetails(
                message = "Capture stream ended", suDiagnostics = null,
                serverDiagnostics = "MI_CAP_Open ret=0\nMI_CAP_CaptureOne ret=-2\n"))
    }

    @Test
    fun `an error report without any detail says so`() {
        assertEquals("no diagnostics", MtkMicapCaptureEncoder.failureDetails(null, " \n", null))
    }
}

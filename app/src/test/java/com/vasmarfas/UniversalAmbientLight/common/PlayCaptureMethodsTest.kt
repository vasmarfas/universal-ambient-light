package com.vasmarfas.UniversalAmbientLight.common

import com.vasmarfas.UniversalAmbientLight.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayCaptureMethodsTest {
    @Test
    fun `standard capture and the three adb methods are available in both builds`() {
        val methods = listOf("media_projection", "scrcpy", "adb_stream", "adb_local")
        assertEquals(methods, methods.filter(AlternativeCapture::available))
    }

    @Test
    fun `restoring a backup cannot enable full capture methods in playstore`() {
        val fullOnly = listOf("screencap_shell", "screencap_root", "accessibility")
        val stored = if (BuildConfig.FLAVOR == "full") fullOnly else fullOnly + listOf(
            "mtk_thal_capture", "mstar_vss_capture", "mtk_micap_capture", "unknown",
        )
        val expected = if (BuildConfig.FLAVOR == "full") fullOnly else emptyList()
        assertEquals(expected, stored.filter(AlternativeCapture::available))
    }
}

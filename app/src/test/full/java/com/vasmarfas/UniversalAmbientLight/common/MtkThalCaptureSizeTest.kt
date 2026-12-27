package com.vasmarfas.UniversalAmbientLight.common

import org.junit.Assert.assertEquals
import org.junit.Test

class MtkThalCaptureSizeTest {

    private fun aidl(quality: Int, width: Int = 3840, height: Int = 2160) =
        MtkThalCaptureEncoder.computeCaptureSize(MtkFirmwareVariant.AIDL, width, height, quality)

    @Test
    fun `the capture quality is the frame width`() {
        assertEquals(64 to 36, aidl(64))
        assertEquals(128 to 72, aidl(128))
        assertEquals(256 to 144, aidl(256))
        assertEquals(512 to 288, aidl(512))
    }

    @Test
    fun `a stored capture quality above 512 is limited to 512`() {
        // These entries are greyed out for this method, but may have been stored earlier
        assertEquals(512 to 288, aidl(720))
        assertEquals(512 to 288, aidl(2160))
    }

    @Test
    fun `missing quality or screen metrics fall back to 128 and 16 by 9`() {
        assertEquals(128 to 72, aidl(0))
        assertEquals(256 to 144, aidl(256, width = 0, height = 0))
    }

    @Test
    fun `sizes are even and stay within the limits on other aspect ratios`() {
        assertEquals(128 to 54, aidl(128, width = 2560, height = 1080))
        assertEquals(512 to 360, aidl(512, width = 1080, height = 1920))
    }

    @Test
    fun `the legacy variant keeps its fixed size`() {
        for (quality in listOf(64, 512, 2160)) {
            assertEquals(
                426 to 240,
                MtkThalCaptureEncoder.computeCaptureSize(
                    MtkFirmwareVariant.LEGACY_HIDL, 1920, 1080, quality)
            )
        }
    }
}

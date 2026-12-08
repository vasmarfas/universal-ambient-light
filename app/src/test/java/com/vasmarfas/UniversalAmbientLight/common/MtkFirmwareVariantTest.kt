package com.vasmarfas.UniversalAmbientLight.common

import org.junit.Assert.assertEquals
import org.junit.Test

class MtkFirmwareVariantTest {

    private fun parse(output: String) = MtkThalCaptureEncoder.parseFirmwareVariant(output)

    @Test
    fun `only libthal_display means the aidl variant`() {
        assertEquals(MtkFirmwareVariant.AIDL, parse("AIDL\n"))
    }

    @Test
    fun `libthal_capture with dma heap means the legacy variant`() {
        assertEquals(MtkFirmwareVariant.LEGACY_HIDL, parse("LEGACY\n"))
    }

    @Test
    fun `legacy wins when both are present`() {
        // Старый путь проверен на своих прошивках — его поведение не меняем
        assertEquals(MtkFirmwareVariant.LEGACY_HIDL, parse("LEGACY\nAIDL\n"))
    }

    @Test
    fun `no markers means no hardware capture`() {
        assertEquals(MtkFirmwareVariant.NONE, parse(""))
    }

    @Test
    fun `su noise around the markers is ignored`() {
        assertEquals(MtkFirmwareVariant.AIDL, parse("  AIDL  \r\nsome warning\n"))
    }

    @Test
    fun `a marker inside another word does not count`() {
        assertEquals(MtkFirmwareVariant.NONE, parse("NOT_AIDL\n"))
    }
}

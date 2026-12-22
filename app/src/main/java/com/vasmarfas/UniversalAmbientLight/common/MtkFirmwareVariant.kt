package com.vasmarfas.UniversalAmbientLight.common

/** Поколение аппаратного захвата MediaTek в прошивке, HIDL или AIDL. */
enum class MtkFirmwareVariant {
    /** libthal_capture.so (HIDL capture@1.0) и DMA heap mtk_dip_capture_uncached. */
    LEGACY_HIDL,

    /** libthal_display.so (AIDL vendor.mediatek.hardware.capture.ICapture), платформа merak. */
    AIDL,

    /** Аппаратного захвата MediaTek нет (или нет root). */
    NONE;

    companion object {
        internal fun parse(probeOutput: String): MtkFirmwareVariant {
            val markers = probeOutput.lines().map { it.trim() }.toSet()
            return when {
                "LEGACY" in markers -> MtkFirmwareVariant.LEGACY_HIDL
                "AIDL" in markers -> MtkFirmwareVariant.AIDL
                else -> MtkFirmwareVariant.NONE
            }
        }
    }
}

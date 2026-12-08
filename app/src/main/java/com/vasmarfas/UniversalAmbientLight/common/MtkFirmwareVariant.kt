package com.vasmarfas.UniversalAmbientLight.common

/** Поколение аппаратного захвата MediaTek в прошивке, см. [MtkThalCaptureEncoder]. */
enum class MtkFirmwareVariant {
    /** libthal_capture.so (HIDL capture@1.0) и DMA heap mtk_dip_capture_uncached. */
    LEGACY_HIDL,

    /** libthal_display.so (AIDL vendor.mediatek.hardware.capture.ICapture), платформа merak. */
    AIDL,

    /** Аппаратного захвата MediaTek нет (или нет root). */
    NONE,
}

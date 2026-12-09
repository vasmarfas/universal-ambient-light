package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraChoiceTest {

    private val front = CameraChoice.Entry("1", FRONT)
    private val back = CameraChoice.Entry("0", BACK)
    private val wide = CameraChoice.Entry("2", BACK)
    private val grabber = CameraChoice.Entry("5", EXTERNAL)
    private val unknown = CameraChoice.Entry("9", -1)

    @Test
    fun `auto prefers an external camera over the back one`() {
        assertEquals(grabber, CameraChoice.pick(listOf(back, front, grabber), CameraChoice.AUTO))
    }

    @Test
    fun `auto falls back to the first back camera`() {
        assertEquals(back, CameraChoice.pick(listOf(front, back, wide), CameraChoice.AUTO))
    }

    @Test
    fun `auto falls back to a front camera when no external or back camera exists`() {
        assertEquals(front, CameraChoice.pick(listOf(front), CameraChoice.AUTO))
    }

    @Test
    fun `auto falls back to a camera with unknown facing`() {
        assertEquals(unknown, CameraChoice.pick(listOf(unknown), CameraChoice.AUTO))
    }

    @Test
    fun `saved camera wins when it is connected`() {
        assertEquals(wide, CameraChoice.pick(listOf(back, wide, grabber), "2"))
    }

    @Test
    fun `missing saved camera falls back to auto`() {
        // Граббер с id 5 отключили, остались встроенные
        assertEquals(back, CameraChoice.pick(listOf(back, wide), "5"))
    }

    @Test
    fun `calibration prefers the back camera`() {
        assertEquals(
            back,
            CameraChoice.pick(listOf(grabber, front, back), CameraChoice.AUTO, CameraChoice.Order.CALIBRATION)
        )
    }

    @Test
    fun `selectable list orders external, back, front and unknown cameras`() {
        assertEquals(
            listOf(grabber, back, wide, front, unknown),
            CameraChoice.selectable(listOf(unknown, back, front, wide, grabber))
        )
    }

    @Test
    fun `field of view comes from sensor width and focal length`() {
        // Сенсор 6.4 мм и объектив 4.3 мм: типичная основная камера телефона
        assertEquals(73, CameraChoice.fovDegrees(sensorWidthMm = 6.4f, focalLengthMm = 4.3f))
    }

    @Test
    fun `unknown optics give no field of view`() {
        assertNull(CameraChoice.fovDegrees(sensorWidthMm = 0f, focalLengthMm = 4.3f))
    }

    private companion object {
        // Значения CameraMetadata.LENS_FACING_*
        const val FRONT = 0
        const val BACK = 1
        const val EXTERNAL = 2
    }
}

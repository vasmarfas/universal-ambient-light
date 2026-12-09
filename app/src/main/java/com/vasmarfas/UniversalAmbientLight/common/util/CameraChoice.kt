package com.vasmarfas.UniversalAmbientLight.common.util

import android.hardware.camera2.CameraMetadata
import kotlin.math.atan
import kotlin.math.roundToInt

/**
 * Выбор камеры для захвата по настройке и направлению объектива, без обращения к камере.
 *
 * Внешняя камера идёт первой: на приставках так виден USB HDMI-граббер, а задней камеры у
 * них нет вовсе или она эмулированная. Фронтальная идёт последней: при наличии внешней или
 * задней автовыбор её не тронет, но выбрать её вручную (или поймать USB-камеру, которую
 * прошивка приставки объявила фронтальной) можно.
 */
object CameraChoice {

    const val AUTO = "auto"

    /**
     * Камера из списка Camera2: id и LENS_FACING. По горизонтальному углу обзора
     * [fovDegrees] отличают широкоугольную камеру от основной.
     */
    data class Entry(val id: String, val facing: Int, val fovDegrees: Int? = null) {
        val isExternal: Boolean get() = facing == CameraMetadata.LENS_FACING_EXTERNAL
        val isFront: Boolean get() = facing == CameraMetadata.LENS_FACING_FRONT
    }

    /** Порядок автовыбора по направлению объектива. */
    enum class Order(vararg val facings: Int) {
        /** Захват: граббер или камера, которую специально подключили, важнее встроенной. */
        CAPTURE(
            CameraMetadata.LENS_FACING_EXTERNAL,
            CameraMetadata.LENS_FACING_BACK,
            CameraMetadata.LENS_FACING_FRONT,
        ),

        /** Автоподбор задержки снимает экран и свет ленты на стене, граббер этого не видит. */
        CALIBRATION(
            CameraMetadata.LENS_FACING_BACK,
            CameraMetadata.LENS_FACING_EXTERNAL,
            CameraMetadata.LENS_FACING_FRONT,
        ),
    }

    /** Камера по сохранённому id, а если её нет (граббер отключили) или выбрано авто, по [order]. */
    fun pick(cameras: List<Entry>, preferredId: String, order: Order = Order.CAPTURE): Entry? {
        if (preferredId != AUTO) cameras.firstOrNull { it.id == preferredId }?.let { return it }
        for (facing in order.facings) {
            cameras.firstOrNull { it.facing == facing }?.let { return it }
        }
        return cameras.firstOrNull()
    }

    /** Камеры для списка в настройках: сначала внешние, потом задние, фронтальные и прочие. */
    fun selectable(cameras: List<Entry>): List<Entry> {
        val known = Order.CAPTURE.facings.flatMap { facing -> cameras.filter { it.facing == facing } }
        val other = cameras.filter { it.facing !in Order.CAPTURE.facings }
        return known + other
    }

    /** Горизонтальный угол обзора по ширине сенсора и фокусному расстоянию, мм. */
    fun fovDegrees(sensorWidthMm: Float, focalLengthMm: Float): Int? {
        if (sensorWidthMm <= 0f || focalLengthMm <= 0f) return null
        return Math.toDegrees(2.0 * atan(sensorWidthMm / (2.0 * focalLengthMm))).roundToInt()
    }
}

package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.util.CameraChoice
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences

/**
 * Камеры устройства: список для настроек по Camera2 и селектор CameraX по выбранной камере.
 * Сервис, экран настройки и фон главного экрана берут селектор отсюда, иначе превью и
 * захват смотрели бы в разные камеры.
 */
object CameraCatalog {
    private const val TAG = "CameraCatalog"

    fun preferredId(prefs: Preferences): String =
        prefs.getString(R.string.pref_key_camera_id, CameraChoice.AUTO) ?: CameraChoice.AUTO

    /** Камеры, которые система отдаёт приложениям. Разрешение на камеру для списка не нужно. */
    fun list(context: Context): List<CameraChoice.Entry> {
        val manager = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        return try {
            manager.cameraIdList.mapNotNull { id ->
                val chars = manager.getCameraCharacteristics(id)
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                // Без BACKWARD_COMPATIBLE это датчик глубины или ИК-камера, CameraX её не откроет
                if (caps != null && CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in caps) {
                    return@mapNotNull null
                }
                CameraChoice.Entry(id, chars.get(CameraCharacteristics.LENS_FACING) ?: -1, fov(chars))
            }
        } catch (e: Exception) {
            // Камерная служба на части прошивок ТВ бросает не только CameraAccessException,
            // а настройки без списка камер всё равно должны открыться
            Log.w(TAG, "Camera list failed", e)
            emptyList()
        }
    }

    /** Селектор CameraX: камера с [preferredId], если она подключена, иначе автовыбор по [order]. */
    fun selector(preferredId: String, order: CameraChoice.Order = CameraChoice.Order.CAPTURE): CameraSelector =
        CameraSelector.Builder()
            .addCameraFilter { infos ->
                val entries = infos.map(::describe)
                val chosen = CameraChoice.pick(entries, preferredId, order)
                infos.filterIndexed { index, _ -> entries[index].id == chosen?.id }
            }
            .build()

    /** id и направление камеры, которую открыла CameraX. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun describe(info: CameraInfo): CameraChoice.Entry {
        val camera2 = Camera2CameraInfo.from(info)
        return CameraChoice.Entry(
            camera2.cameraId,
            camera2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ?: -1
        )
    }

    private fun fov(chars: CameraCharacteristics): Int? {
        val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            ?: return null
        return CameraChoice.fovDegrees(sensor.width, focal)
    }
}

package com.vasmarfas.UniversalAmbientLight.ui.camera

import android.content.Context
import android.hardware.camera2.CameraMetadata
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.util.CameraChoice

/** Пункт выбора камеры: значение настройки и подпись. */
internal class CameraOption(val id: String, val label: String)

/** Тип камеры, угол обзора у встроенных и id: у телефона бывает несколько камер. */
internal fun cameraLabel(context: Context, entry: CameraChoice.Entry): String {
    val type = context.getString(
        when (entry.facing) {
            CameraMetadata.LENS_FACING_EXTERNAL -> R.string.camera_facing_external
            CameraMetadata.LENS_FACING_BACK -> R.string.camera_facing_back
            CameraMetadata.LENS_FACING_FRONT -> R.string.camera_facing_front
            else -> R.string.camera_facing_unknown
        }
    )
    val fov = entry.fovDegrees
    // Угол обзора внешней камеры прошивка обычно выдумывает, у граббера его нет вовсе
    val builtIn = entry.facing == CameraMetadata.LENS_FACING_BACK ||
        entry.facing == CameraMetadata.LENS_FACING_FRONT
    return if (fov != null && builtIn) {
        context.getString(R.string.camera_entry_fov, type, fov, entry.id)
    } else {
        context.getString(R.string.camera_entry, type, entry.id)
    }
}

/**
 * Авто с камерой, которую оно выберет сейчас, затем камеры устройства. Сохранённая камера,
 * которой сейчас нет (граббер отключён), остаётся в списке, иначе выбор молча сбросился бы.
 */
internal fun cameraOptions(
    context: Context,
    cameras: List<CameraChoice.Entry>,
    savedId: String,
): List<CameraOption> {
    val auto = CameraChoice.pick(cameras, CameraChoice.AUTO)
    val options = mutableListOf(
        CameraOption(
            CameraChoice.AUTO,
            if (auto != null) {
                context.getString(R.string.camera_choice_auto_now, cameraLabel(context, auto))
            } else {
                context.getString(R.string.camera_choice_auto_none)
            }
        )
    )
    cameras.mapTo(options) { CameraOption(it.id, cameraLabel(context, it)) }
    if (savedId != CameraChoice.AUTO && cameras.none { it.id == savedId }) {
        options += CameraOption(savedId, context.getString(R.string.camera_entry_missing, savedId))
    }
    return options
}

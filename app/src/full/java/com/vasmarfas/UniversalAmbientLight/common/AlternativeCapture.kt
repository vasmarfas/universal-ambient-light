package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.network.HyperionThread
import com.vasmarfas.UniversalAmbientLight.common.util.AdbKeyHelper
import com.vasmarfas.UniversalAmbientLight.common.util.AdbPortResolver
import com.vasmarfas.UniversalAmbientLight.common.util.AdbGrants
import com.vasmarfas.UniversalAmbientLight.common.util.AppOptions
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import dadb.Dadb

internal object AlternativeCapture {
    fun openAdb(context: Context, savedPort: Int, timeoutMs: Int = 0): Dadb {
        val key = AdbKeyHelper.getKeyPair(context)
        val port = AdbPortResolver.resolveForDadb(context, savedPort)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        return Dadb.create("127.0.0.1", port, key, connectTimeout = timeoutMs, socketTimeout = timeoutMs)
            .also { AdbGrants.grantTclAutoStart(context, it) }
    }

    fun create(
        context: Context,
        method: String,
        listener: HyperionThread.HyperionThreadListener,
        width: Int,
        height: Int,
        options: AppOptions,
        onError: (String) -> Unit,
    ): CaptureBackend? {
        val port = Preferences(context).getInt(R.string.pref_key_adb_port, 5555)
        return when (method) {
            "accessibility" -> AccessibilityCaptureService.getInstance()?.let {
                AccessibilityEncoder(it, listener, width, height, options)
            }
            "adb_local" -> AdbEncoder(context, listener, width, height, options, port)
            "adb_stream" -> ScreenrecordEncoder(context, listener, width, height, options, port, onError)
            "scrcpy" -> ScrcpyEncoder(context, listener, width, height, options, port, onError)
            "mstar_vss_capture" -> MStarVssCaptureEncoder(context, listener, options, onError)
            "mtk_micap_capture" -> MtkMicapCaptureEncoder(context, listener, width, height, options, onError)
            "mtk_thal_capture" -> MtkThalCaptureEncoder(context, listener, width, height, options, port, onError)
            "screencap_shell", "screencap_root" ->
                ScreencapEncoder(context, listener, width, height, options, method == "screencap_root", onError)
            else -> null
        }
    }

    val adbMethods = setOf("adb_local", "adb_stream", "scrcpy", "screencap_shell", "mtk_thal_capture", "mtk_micap_capture")
    val hardwareChecks = mapOf<String, (Context, Boolean) -> Boolean>(
        "mtk_micap_capture" to MtkMicapCaptureEncoder::isAvailable,
        "mstar_vss_capture" to { _, _ -> MStarVssCaptureEncoder.isAvailable() },
        "mtk_thal_capture" to { _, _ -> MtkThalCaptureEncoder.isAvailable() },
    )
    val qualityLimits = mapOf(
        "mtk_micap_capture" to MtkMicapCaptureEncoder.MAX_OUTPUT_WIDTH,
        "mtk_thal_capture" to MtkThalCaptureEncoder.MAX_OUTPUT_WIDTH,
    )

    fun available(method: String): Boolean = method !in hardwareChecks
}

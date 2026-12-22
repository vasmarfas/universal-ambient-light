package com.vasmarfas.UniversalAmbientLight.common

import android.content.Context
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.network.HyperionThread
import com.vasmarfas.UniversalAmbientLight.common.util.AdbKeyHelper
import com.vasmarfas.UniversalAmbientLight.common.util.AdbPortResolver
import com.vasmarfas.UniversalAmbientLight.common.util.AppOptions
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import dadb.Dadb

internal object AlternativeCapture {
    fun openScrcpyAdb(context: Context, savedPort: Int): Dadb {
        val port = AdbPortResolver.resolveForDadb(context, savedPort)
        return Dadb.create("127.0.0.1", port, AdbKeyHelper.getKeyPair(context))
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
            "adb_local" -> AdbEncoder(context, listener, width, height, options, port)
            "adb_stream" -> ScreenrecordEncoder(context, listener, width, height, options, port, onError)
            "scrcpy" -> ScrcpyEncoder(context, listener, width, height, options, port, onError)
            else -> null
        }
    }

    val hardwareChecks = emptyMap<String, (Context, Boolean) -> Boolean>()
    val qualityLimits = emptyMap<String, Int>()

    fun available(method: String): Boolean = when (method) {
        "media_projection", "scrcpy", "adb_stream", "adb_local" -> true
        else -> false
    }
}

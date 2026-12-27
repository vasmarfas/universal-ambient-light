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
    fun openAdb(context: Context, savedPort: Int, timeoutMs: Int = 0): Dadb {
        val key = AdbKeyHelper.getKeyPair(context)
        val port = AdbPortResolver.resolveForDadb(context, savedPort)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        return Dadb.create("127.0.0.1", port, key, connectTimeout = timeoutMs, socketTimeout = timeoutMs)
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

    val adbMethods = setOf("adb_local", "adb_stream", "scrcpy")
    val hardwareChecks = emptyMap<String, (Context, Boolean) -> Boolean>()
    val qualityLimits = emptyMap<String, Int>()

    fun available(method: String): Boolean = when (method) {
        "media_projection", "scrcpy", "adb_stream", "adb_local" -> true
        else -> false
    }
}

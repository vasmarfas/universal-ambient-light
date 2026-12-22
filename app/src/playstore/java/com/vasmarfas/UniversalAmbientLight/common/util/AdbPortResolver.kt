package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context

internal object AdbPortResolver {
    @Suppress("UNUSED_PARAMETER")
    fun resolveForDadb(context: Context, savedPort: Int): Int {
        require(savedPort in 1..65535) { "Invalid ADB port" }
        return savedPort
    }
}

package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context

@Suppress("UNUSED_PARAMETER")
object UsbRootPermissionHelper {
    fun warmUpAsync() = Unit
    fun isRootAvailableCached(): Boolean? = false
    fun isRootAvailable() = false
    fun grantPermissionViaRootAsync(context: Context, callback: (Boolean) -> Unit) = callback(false)
}

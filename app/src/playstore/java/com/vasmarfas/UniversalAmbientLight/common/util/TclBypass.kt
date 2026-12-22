package com.vasmarfas.UniversalAmbientLight.common.util

import android.app.Activity
import android.content.Context

@Suppress("UNUSED_PARAMETER")
object TclBypass {
    fun isTclDevice() = false
    fun isRestrictedManufacturer() = false
    fun tryShellBypass(context: Context) = Unit
    fun tryGrantProjectMediaViaShell(context: Context) = Unit
    fun showTclHelpDialog(activity: Activity, onRetry: Runnable?) = PermissionHelper.openAppSettings(activity)
    fun showFullPermissionDialog(activity: Activity, onRetry: Runnable?) = PermissionHelper.openAppSettings(activity)
}

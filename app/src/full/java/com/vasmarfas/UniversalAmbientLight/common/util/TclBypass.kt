package com.vasmarfas.UniversalAmbientLight.common.util

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object TclBypass {
    private const val TAG = "TclBypass"
    private const val SHELL_CMD_TIMEOUT_SEC = 2L
    private val sBypassInFlight = AtomicBoolean(false)

    fun isTclDevice(): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        val device = Build.DEVICE.lowercase()
        val model = Build.MODEL.lowercase()

        return manufacturer.contains("tcl") ||
                brand.contains("tcl") ||
                device.startsWith("g10") ||
                model.contains("tcl") ||
                model.contains("smart tv")
    }

    fun isRestrictedManufacturer(): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        return manufacturer.contains("tcl") ||
                manufacturer.contains("xiaomi") ||
                manufacturer.contains("huawei") ||
                manufacturer.contains("oppo") ||
                manufacturer.contains("vivo") ||
                manufacturer.contains("realme") ||
                manufacturer.contains("samsung") ||
                manufacturer.contains("yandex") ||
                manufacturer.contains("droidlogic")
    }

    fun openTclAutoStartSettings(context: Context): Boolean {
        val intents = arrayOf(
            // Интенты, специфичные для TCL
            Intent().setComponent(
                ComponentName(
                    "com.tcl.guard",
                    "com.tcl.guard.activity.AutostartActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.tcl.guard",
                    "com.tcl.guard.activity.AppAutoStartManagerActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.android.settings",
                    "com.tcl.settings.TclAutoStartSettingsActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.tcl.tvweishi",
                    "com.tcl.tvweishi.settings.AutoBootManageActivity"
                )
            ),
            // Настройки телевизоров TCL
            Intent().setComponent(
                ComponentName(
                    "com.android.tv.settings",
                    "com.android.tv.settings.MainSettings"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.android.tv.settings",
                    "com.android.tv.settings.device.apps.AppsActivity"
                )
            ),
            // Общие интенты автозапуска
            Intent("android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:" + context.packageName))
        )

        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (isIntentAvailable(context, intent)) {
                    context.startActivity(intent)
                    Log.d(TAG, "Opened: " + intent.component)
                    return true
                }
            } catch (e: Exception) {
                Log.d(TAG, "Failed to open: $intent", e)
            }
        }
        return false
    }

    fun openSpecialAppAccess(context: Context): Boolean {
        val intents = arrayOf(
            // Особый доступ для приложений
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:" + context.packageName)),
            Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION")
                .setData(Uri.parse("package:" + context.packageName)),
            // Раздел приложений в настройках ТВ
            Intent().setComponent(
                ComponentName(
                    "com.android.tv.settings",
                    "com.android.tv.settings.device.apps.AppManagementActivity"
                )
            )
                .putExtra("packageName", context.packageName)
        )

        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (isIntentAvailable(context, intent)) {
                    context.startActivity(intent)
                    return true
                }
            } catch (e: Exception) {
                Log.d(TAG, "Failed: $intent", e)
            }
        }
        return false
    }

    fun tryShellBypass(context: Context) {
        // Защита от дублей: на устройствах TCL повторные запуски сервиса плодили параллельные
        // потоки shell-обхода, каждый из которых порождал по 15 процессов sh.
        if (!sBypassInFlight.compareAndSet(false, true)) return

        Thread {
            try {
                val pkg = context.packageName
                val commands = arrayOf(
                    "appops set $pkg PROJECT_MEDIA allow",
                    "appops set $pkg android:project_media allow",
                    "appops set $pkg SYSTEM_ALERT_WINDOW allow",
                    "settings put global auto_start_$pkg 1",
                    "settings put secure auto_start_$pkg 1",
                    "am broadcast -a com.tcl.action.ALLOW_AUTO_START -e package $pkg",
                    "am broadcast -a com.tcl.appboot.action.SET_ALLOW -e package $pkg",
                    "settings put global tcl_app_boot_$pkg allow",
                    "settings put secure tcl_app_boot_$pkg allow",
                    "cmd deviceidle whitelist +$pkg",
                    "dumpsys deviceidle whitelist +$pkg",
                    "appops set $pkg RUN_IN_BACKGROUND allow",
                    "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
                    "appops set $pkg START_FOREGROUND allow",
                    "appops set $pkg INSTANT_APP_START_FOREGROUND allow"
                )

                for (cmd in commands) {
                    var process: Process? = null
                    try {
                        process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
                        if (!process.waitFor(SHELL_CMD_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                            try {
                                process.destroyForcibly()
                            } catch (_: Exception) {
                                // Процесс мог завершиться сам между таймаутом и попыткой убить.
                            }
                            continue
                        }
                        if (process.exitValue() == 0) Log.d(TAG, "Success: $cmd")
                    } catch (_: Exception) {
                        try {
                            process?.destroyForcibly()
                        } catch (_: Exception) {
                            // Команда и так не выполнилась; убираем процесс best-effort.
                        }
                    }
                }
            } finally {
                sBypassInFlight.set(false)
            }
        }.apply { isDaemon = true; name = "TclShellBypass" }.start()
    }

    fun showTclHelpDialog(activity: Activity, onRetry: Runnable?) {
        val pkg = activity.packageName

        val message = "Your TV is blocking the screen recording service.\n\n" +
                "USE ADB TO FIX (from computer):\n\n" +
                "adb shell appops set $pkg PROJECT_MEDIA allow\n\n" +
                "adb shell appops set $pkg START_FOREGROUND allow\n\n" +
                "Or reinstall with permissions:\n" +
                "adb install -g -r hyperion.apk"

        AlertDialog.Builder(activity)
            .setTitle("TCL Blocked")
            .setMessage(message)
            .setPositiveButton("Retry") { d, w ->
                tryShellBypass(activity)
                if (onRetry != null) {
                    activity.window.decorView.postDelayed({ onRetry.run() }, 1000)
                }
            }
            .setNegativeButton("Close", null)
            .setCancelable(true)
            .show()
    }

    private fun isIntentAvailable(context: Context, intent: Intent): Boolean {
        val pm = context.packageManager
        val list = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return list != null && !list.isEmpty()
    }

    private val sShellGrantInFlight = AtomicBoolean(false)

    fun tryGrantProjectMediaViaShell(context: Context) {
        if (!sShellGrantInFlight.compareAndSet(false, true)) return

        Thread {
            try {
                val pkg = context.packageName
                val commands = arrayOf(
                    "appops set $pkg PROJECT_MEDIA allow",
                    "appops set $pkg android:project_media allow",
                    "appops set $pkg SYSTEM_ALERT_WINDOW allow",
                    "pm grant $pkg android.permission.SYSTEM_ALERT_WINDOW"
                )

                for (cmd in commands) {
                    var process: java.lang.Process? = null
                    try {
                        process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
                        if (!process.waitFor(SHELL_CMD_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                            try {
                                process.destroyForcibly()
                            } catch (_: Exception) {
                                // Процесс мог завершиться сам между таймаутом и попыткой убить.
                            }
                            continue
                        }
                        Log.d(TAG, "Executed: $cmd (exit: ${process.exitValue()})")
                    } catch (e: Exception) {
                        try {
                            process?.destroyForcibly()
                        } catch (_: Exception) {
                            // Команда и так не выполнилась; убираем процесс best-effort.
                        }
                        Log.w(TAG, "Command failed: $cmd")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Shell commands failed", e)
            } finally {
                sShellGrantInFlight.set(false)
            }
        }.apply { isDaemon = true; name = "ShellGrantAsync" }.start()
    }

    fun showFullPermissionDialog(activity: Activity, onRetry: Runnable?) {
        val deviceInfo = "Device: " + Build.MANUFACTURER + " " + Build.MODEL

        val message = """
            Screen recording permission could not be obtained.

            Your TV may be blocking the permission dialog.

            SOLUTIONS:

            1. OVERLAY PERMISSION:
               Settings > Apps > Special access > Display over other apps

            2. APP PERMISSIONS:
               Settings > Apps > Universal Ambient Light > Permissions

            3. AUTO-START (TCL/Smart TVs):
               Settings > Privacy > Special app access > Auto-start
               OR Settings > Apps > App management

            4. BATTERY OPTIMIZATION:
               Settings > Apps > Special access > Battery optimization

            5. ADB COMMAND (requires computer):
               adb shell appops set ${activity.packageName} PROJECT_MEDIA allow

            $deviceInfo
            """.trimIndent()

        AlertDialog.Builder(activity)
            .setTitle("Permission Required")
            .setMessage(message)
            .setPositiveButton("Open App Settings") { _, _ -> PermissionHelper.openAppSettings(activity) }
            .setNeutralButton("Try Overlay") { _, _ ->
                PermissionHelper.requestOverlayPermission(activity, 999)
            }
            .setNegativeButton("Retry") { _, _ ->
                tryGrantProjectMediaViaShell(activity)
                if (onRetry != null) {
                    activity.window.decorView.postDelayed({
                        onRetry.run()
                    }, 1000)
                }
            }
            .setCancelable(true)
            .show()
    }
}

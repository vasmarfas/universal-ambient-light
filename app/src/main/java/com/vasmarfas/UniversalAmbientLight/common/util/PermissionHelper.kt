package com.vasmarfas.UniversalAmbientLight.common.util

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.vasmarfas.UniversalAmbientLight.BuildConfig

object PermissionHelper {
    private const val TAG = "PermissionHelper"

    fun canDrawOverlays(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.canDrawOverlays(context)) return true

            // На части телевизоров (например, Яндекс ТВ) Settings.canDrawOverlays возвращает false,
            // даже когда разрешение выдано через ADB или AppOps, поэтому спрашиваем AppOps напрямую.
            try {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = appOps.checkOpNoThrow(
                    "android:system_alert_window", // AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW
                    Process.myUid(),
                    context.packageName
                )
                if (mode == AppOpsManager.MODE_ALLOWED) return true
            } catch (e: Exception) {
                Log.w(TAG, "AppOps check failed for SYSTEM_ALERT_WINDOW", e)
            }
            return false
        }
        return true
    }

    fun requestOverlayPermission(activity: Activity, requestCode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + activity.packageName)
                )
                activity.startActivityForResult(intent, requestCode)
            } catch (e: Exception) {
                Log.e(TAG, "Cannot request overlay permission", e)
                openAppSettings(activity)
            }
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            return pm != null && pm.isIgnoringBatteryOptimizations(context.packageName)
        }
        return true
    }

    fun requestIgnoreBatteryOptimizations(activity: Activity) {
        if (BuildConfig.FLAVOR == "full") {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                intent.data = Uri.parse("package:" + activity.packageName)
                activity.startActivity(intent)
                return
            } catch (e: Exception) {
                // На некоторых ТВ доступен только общий список исключений.
                Log.w(TAG, "Cannot request battery optimization exemption", e)
            }
        }
        try {
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            // На прошивках без списка исключений остаётся карточка приложения.
            Log.w(TAG, "Battery optimization settings unavailable", e)
            openAppSettings(activity)
        }
    }

    /**
     * Запрос записи экрана. Android 14+ по умолчанию предлагает показать одно приложение, и
     * подсветка тогда видит только его окно, а не весь экран. Конфигурация основного дисплея
     * оставляет в системном диалоге только весь экран.
     */
    fun screenCaptureIntent(manager: MediaProjectionManager): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                return manager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            } catch (e: LinkageError) {
                // Прошивка выдаёт себя за Android 14 (в Crashlytics это «Pixel 8 Pro»), а
                // MediaProjectionConfig во framework нет: запрос без конфигурации
                Log.w(TAG, "MediaProjectionConfig unavailable on SDK ${Build.VERSION.SDK_INT}", e)
            }
        }
        return manager.createScreenCaptureIntent()
    }

    fun hasProjectMediaPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = appOps.checkOpNoThrow(
                    "android:project_media",
                    Process.myUid(), context.packageName
                )
                return mode == AppOpsManager.MODE_ALLOWED
            } catch (e: Exception) {
                Log.w(TAG, "Cannot check PROJECT_MEDIA permission", e)
            }
        }
        return true
    }

    fun openAppSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            intent.data = Uri.parse("package:" + context.packageName)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open app settings", e)
            Toast.makeText(
                context,
                "Please open Settings > Apps > Universal Ambient Light manually",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import android.os.Build
import android.util.Log
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.util.AdbSetup.Outcome
import dadb.Dadb
import io.github.muntashirakon.adb.AdbPairingRequiredException

internal object AdbGrants {
    private const val TAG = "AdbGrants"

    /**
     * Выдаёт приложению через ADB то, что сам пользователь с пульта выдать обычно не может:
     * запись экрана без диалога подтверждения, запуск окон поверх других приложений (без него
     * Android 10+ не показывает окно подтверждения при автозапуске) и работу в фоне без
     * ограничений энергосбережения. Именно это держит автозапуск после сна и включения ТВ.
     */
    fun grantPermissions(context: Context): Outcome {
        val pkg = context.packageName
        val commands = buildList {
            add("appops set $pkg PROJECT_MEDIA allow")
            add("appops set $pkg SYSTEM_ALERT_WINDOW allow")
            add("appops set $pkg RUN_ANY_IN_BACKGROUND allow")
            // Статистика использования нужна только задержке по приложениям - в проверку
            // успеха ниже не входит
            add("appops set $pkg GET_USAGE_STATS allow")
            // Запрет выхода в foreground на TCL и похожих прошивках снимается этой операцией,
            // без неё там не работают ни подсветка, ни пульт. На остальных она и так разрешена
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add("appops set $pkg START_FOREGROUND allow")
            }
            if (TclBypass.isTclDevice()) add(tclAutoStartCommand(pkg))
            add("cmd deviceidle whitelist +$pkg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add("pm grant $pkg android.permission.POST_NOTIFICATIONS")
            }
        }
        var lastError: Throwable? = null
        for (command in commands) {
            try {
                val output = AdbSetup.shell(context, command).trim()
                if (output.isNotEmpty()) Log.i(TAG, "$command -> $output")
            } catch (e: AdbPairingRequiredException) {
                return Outcome(false, context.getString(R.string.error_adb_pairing_required))
            } catch (e: Throwable) {
                // Команды независимы: без deviceidle на урезанной прошивке остальные всё
                // равно нужны. Что в итоге выдано, решает проверка ниже, а не вывод команд
                Log.w(TAG, "$command failed: ${e.message}")
                lastError = e
            }
        }
        val missing = buildList {
            if (!PermissionHelper.hasProjectMediaPermission(context)) add("PROJECT_MEDIA")
            if (!PermissionHelper.canDrawOverlays(context)) add("SYSTEM_ALERT_WINDOW")
            if (!PermissionHelper.isIgnoringBatteryOptimizations(context)) add("deviceidle")
        }
        val error = lastError
        return when {
            missing.isEmpty() -> Outcome(true, context.getString(R.string.adb_grant_success))
            // Не выдано ничего и была ошибка, дело в самом ADB, а не в прошивке
            missing.size == 3 && error != null ->
                Outcome(false, context.getString(R.string.adb_grant_failed, error.message ?: "?"))

            else -> Outcome(false, context.getString(R.string.adb_grant_partial, missing.joinToString()))
        }
    }

    /**
     * Своя операция TCL: при AUTO_START=ignore прошивка не доставляет приложению
     * BOOT_COMPLETED, и после перезагрузки подсветка сама не поднимается (Smart TV Pro,
     * Android 14). Энкодеры на ADB выдают её себе на каждом подключении, чтобы не ждать
     * кнопки "Выдать через ADB". В AOSP такой операции нет. Блокирует.
     */
    fun grantTclAutoStart(context: Context, dadb: Dadb) {
        if (!TclBypass.isTclDevice()) return
        try {
            val response = dadb.shell(tclAutoStartCommand(context.packageName))
            if (response.exitCode != 0) Log.w(TAG, "AUTO_START grant -> ${response.allOutput.trim()}")
        } catch (e: Exception) {
            Log.w(TAG, "AUTO_START grant failed: ${e.message}")
        }
    }

    private fun tclAutoStartCommand(pkg: String) = "appops set $pkg AUTO_START allow"
}

package com.vasmarfas.UniversalAmbientLight.common.remote

import android.content.Context
import com.vasmarfas.UniversalAmbientLight.BuildConfig
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.AccessibilityCaptureService
import com.vasmarfas.UniversalAmbientLight.common.util.AdbAutoPair
import com.vasmarfas.UniversalAmbientLight.common.util.AdbGrants
import com.vasmarfas.UniversalAmbientLight.common.util.AdbSetup
import com.vasmarfas.UniversalAmbientLight.common.util.DevOptionsHelper
import com.vasmarfas.UniversalAmbientLight.common.util.Preferences
import org.json.JSONObject

internal class RemoteAdb(
    private val mContext: Context,
    private val onMain: (() -> Boolean) -> Boolean,
) {
    fun handle(request: JSONObject): JSONObject {
        val port = Preferences(mContext).getString(R.string.pref_key_adb_port, "5555")
            ?.toIntOrNull() ?: 5555
        val outcome: AdbSetup.Outcome = when (val action = request.optString("action")) {
            RemoteProtocol.ADB_STATUS -> {
                val status = AdbSetup.status(mContext)
                return JSONObject()
                    .put("dev", status.developerOptions)
                    .put("adb", status.adbEnabled)
                    .put("sdk", status.sdkInt)
                    .put("autopair", BuildConfig.HAS_ACCESSIBILITY)
                    .put("grants", BuildConfig.FLAVOR == "full")
                    .put("accessibilityOn", AccessibilityCaptureService.isAvailable())
            }

            RemoteProtocol.ADB_TEST -> AdbSetup.testConnection(mContext, port)
            RemoteProtocol.ADB_LEGACY -> AdbSetup.legacyConnect(mContext, port)
            RemoteProtocol.ADB_PAIR -> {
                val code = request.optString("code").filter { it.isDigit() }
                if (code.length != 6) {
                    throw RemoteCommandException(RemoteProtocol.ERR_BAD_REQUEST, "Bad pairing code")
                }
                AdbSetup.pair(mContext, request.optInt("port", -1).takeIf { it > 0 }, code)
            }

            RemoteProtocol.ADB_AUTOPAIR, RemoteProtocol.ADB_GRANT -> {
                if (BuildConfig.FLAVOR != "full") {
                    throw RemoteCommandException(RemoteProtocol.ERR_BAD_REQUEST, "Unsupported ADB action")
                }
                if (action == RemoteProtocol.ADB_GRANT) {
                    AdbGrants.grantPermissions(mContext)
                } else {
                    autoPair()
                }
            }
            RemoteProtocol.ADB_OPEN_DEV -> opened {
                DevOptionsHelper.openDeveloperOptions(mContext)
            }

            RemoteProtocol.ADB_OPEN_WIRELESS -> opened {
                DevOptionsHelper.openWirelessDebugging(mContext)
            }

            RemoteProtocol.ADB_OPEN_ABOUT -> opened {
                DevOptionsHelper.openAboutDeviceForBuildNumber(mContext)
            }

            else -> throw RemoteCommandException(RemoteProtocol.ERR_BAD_REQUEST, "Unknown action")
        }
        return JSONObject().put("success", outcome.success).put("msg", outcome.message)
    }

    private fun autoPair(): AdbSetup.Outcome {
        onMain { DevOptionsHelper.openWirelessDebugging(mContext) }
        return when (val result = AdbAutoPair.run(mContext)) {
            is AdbAutoPair.Result.Paired ->
                AdbSetup.Outcome(true, mContext.getString(R.string.adb_pair_success))

            is AdbAutoPair.Result.NeedsAccessibility ->
                AdbSetup.Outcome(false, mContext.getString(R.string.remote_adb_need_accessibility))

            is AdbAutoPair.Result.Timeout ->
                AdbSetup.Outcome(false, mContext.getString(R.string.adb_autopair_timeout))

            is AdbAutoPair.Result.Failed ->
                AdbSetup.Outcome(false, mContext.getString(R.string.adb_pair_failed, result.message))
        }
    }

    /** Открывает экран настроек на ТВ; активити стартуют только с главного потока. */
    private fun opened(open: () -> Boolean): AdbSetup.Outcome {
        val success = onMain(open)
        val message = if (success) R.string.remote_opened_on_tv else R.string.remote_error_activity_blocked
        return AdbSetup.Outcome(success, mContext.getString(message))
    }
}

package com.vasmarfas.UniversalAmbientLight

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import com.vasmarfas.UniversalAmbientLight.common.util.ReleaseVersion
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal object GitHubUpdate {
    private const val TAG = "GitHubUpdate"
    private const val REPO = "vasmarfas/universal-ambient-light"
    private const val APK = "app-full-release.apk"
    private const val MAX_BYTES = 128L * 1024 * 1024

    enum class State { IDLE, CHECKING, AVAILABLE, PERMISSION, DOWNLOADING, INSTALLING, FAILED }

    private data class Release(val version: String, val url: String, val size: Long, val sha256: String)

    private val mMain = Handler(Looper.getMainLooper())
    private var mRelease: Release? = null
    var state by mutableStateOf(State.IDLE)
    var confirmation by mutableStateOf<Intent?>(null)
    var progress by mutableIntStateOf(0)
        private set
    val version: String get() = mRelease?.version.orEmpty()

    fun dismiss() {
        confirmation = null
        mRelease = null
        state = State.IDLE
    }

    fun fail(error: Throwable) {
        Log.w(TAG, "Update failed", error)
        state = if (mRelease != null) State.FAILED else State.IDLE
    }

    fun check() {
        if (state != State.IDLE || confirmation != null) return
        state = State.CHECKING
        Thread({
            val release = try {
                latest()
            } catch (e: Exception) {
                // Проверка при запуске не должна мешать работе без сети или при ошибке API.
                Log.w(TAG, "Release check failed", e)
                null
            }
            mMain.post {
                mRelease = release
                state = if (release == null) State.IDLE else State.AVAILABLE
            }
        }, "github-release").start()
    }

    private fun latest(): Release? {
        val json = request("https://api.github.com/repos/$REPO/releases/latest") { connection ->
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        }
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.getString("tag_name")
        val version = ReleaseVersion.newer(tag, BuildConfig.VERSION_NAME) ?: return null
        val assets = json.getJSONArray("assets")
        val url = "https://github.com/$REPO/releases/download/$tag/$APK"
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.optString("name") != APK || asset.optString("browser_download_url") != url) continue
            val size = asset.optLong("size")
            val digest = asset.optString("digest")
            if (size in 1..MAX_BYTES && digest.matches(Regex("sha256:[a-f0-9]{64}"))) {
                return Release(version, url, size, digest.removePrefix("sha256:"))
            }
        }
        return null
    }

    private fun <T> request(url: String, read: (HttpsURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent", "UniversalAmbientLight/" + BuildConfig.VERSION_NAME)
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP " + connection.responseCode)
            }
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    fun download(context: Context) {
        val release = mRelease ?: return
        if (state != State.AVAILABLE && state != State.PERMISSION && state != State.FAILED) return
        state = State.DOWNLOADING
        progress = 0
        Thread({
            val file = File(context.cacheDir, APK)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                var last = 0
                request(release.url) { connection ->
                    connection.inputStream.use { input ->
                        file.outputStream().use { output ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > release.size) throw IOException("Unexpected APK length")
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                val percent = (total * 100 / release.size).toInt()
                                if (percent != last) {
                                    last = percent
                                    mMain.post { progress = percent }
                                }
                            }
                        }
                    }
                }
                check(total == release.size && digest.digest().toHexString() == release.sha256) {
                    "APK checksum mismatch"
                }
                verify(context, file, release.version)
                mMain.post { state = State.INSTALLING }
                install(context, file)
            } catch (e: Exception) {
                // Ошибки сети, чтения APK и установщика обрабатываем на границе фоновой задачи.
                mMain.post { fail(e) }
            } finally {
                if (file.exists() && !file.delete()) Log.w(TAG, "Cannot remove cached APK")
            }
        }, "github-update").start()
    }

    @Suppress("DEPRECATION")
    private fun verify(context: Context, file: File, version: String) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val apk = checkNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "Invalid APK" }
        check(apk.packageName == installed.packageName && apk.versionName == version &&
                PackageInfoCompat.getLongVersionCode(apk) > PackageInfoCompat.getLongVersionCode(installed)) {
            "Unexpected APK package or version"
        }
        fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else info.signatures
        val expected = signers(installed)
        check(!expected.isNullOrEmpty() && expected.toSet() == signers(apk)?.toSet()) {
            "APK signing certificate mismatch"
        }
    }

    private fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // Установщик дописывает статус и Intent подтверждения в явный PendingIntent.
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(context, UpdateReceiver::class.java), flags or PendingIntent.FLAG_UPDATE_CURRENT
                )
                session.commit(result.intentSender)
                committed = true
            }
        } finally {
            if (!committed) installer.abandonSession(id)
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> GitHubUpdate.dismiss()
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirmation != null) GitHubUpdate.confirmation = confirmation
                else GitHubUpdate.fail(IOException("Missing installation confirmation"))
            }
            else -> GitHubUpdate.fail(IOException("PackageInstaller status $status"))
        }
    }
}

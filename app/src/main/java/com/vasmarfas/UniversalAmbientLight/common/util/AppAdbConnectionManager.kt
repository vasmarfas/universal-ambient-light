package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit

/**
 * Беспроводное подключение по ADB для Android 11+ (TLS и сопряжение по коду) на базе
 * libadb-android. Подключается к собственному демону ADB устройства через loopback.
 *
 * На старых устройствах (API < 30) энкодеры продолжают ходить путём dadb/RSA.
 */
class AppAdbConnectionManager private constructor(context: Context) : AbsAdbConnectionManager() {

    private val material = AdbCertHelper.getOrCreate(context)

    init {
        api = Build.VERSION.SDK_INT
        hostAddress = "127.0.0.1"
        setTimeout(15, TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = material.privateKey

    override fun getCertificate(): Certificate = material.certificate

    override fun getDeviceName(): String = "UniversalAmbientLight"

    companion object {
        @Volatile
        private var instance: AppAdbConnectionManager? = null

        @Synchronized
        fun getInstance(context: Context): AppAdbConnectionManager {
            return instance ?: AppAdbConnectionManager(context.applicationContext).also {
                instance = it
            }
        }
    }
}

// libadb 3.1.1 обозначает таймаут mDNS тем же типом исключения, что и отмену.
// Только в первом случае можно продолжить подключение по сохранённому порту.
internal fun discoverAdb(connect: () -> Boolean): Boolean = try {
    connect()
} catch (e: InterruptedException) {
    if (e.message != "Timed out while trying to find a valid host address and port") throw e
    false
}

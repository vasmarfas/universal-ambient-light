package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.vasmarfas.UniversalAmbientLight.common.util.AdbMdns.TLS_CONNECT
import com.vasmarfas.UniversalAmbientLight.common.util.AdbMdns.TLS_PAIRING
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Находит через mDNS порты беспроводной отладки самого устройства, чтобы пользователю не
 * приходилось переписывать случайный порт из меню разработчика руками.
 *
 *  - [TLS_CONNECT] — порт подключения после сопряжения (Android 11+)
 *  - [TLS_PAIRING] — порт сопряжения с экрана «Подключение с помощью кода»
 *
 * Блокирующий вызов, из главного потока не запускать.
 */
object AdbMdns {
    private const val TAG = "AdbMdns"

    const val TLS_CONNECT = "_adb-tls-connect._tcp"
    const val TLS_PAIRING = "_adb-tls-pairing._tcp"

    data class Service(val host: InetAddress, val port: Int)

    /**
     * Находит первый экземпляр [serviceType], объявленный в локальной сети, и возвращает
     * его хост и порт либо null по таймауту.
     */
    fun discover(context: Context, serviceType: String, timeoutMs: Long = 5000): Service? {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val result = AtomicReference<Service?>(null)
        val latch = CountDownLatch(1)

        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "resolve failed for ${serviceInfo.serviceName}: $errorCode")
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = serviceInfo.host
                val port = serviceInfo.port
                if (host == null || port !in 1..65535) return
                // В одной сети код сопряжения могут одновременно показывать несколько ТВ.
                if (serviceType == TLS_PAIRING) {
                    try {
                        if (NetworkInterface.getByInetAddress(host) == null) return
                    } catch (e: SocketException) {
                        Log.w(TAG, "Cannot verify local pairing address", e)
                        return
                    }
                }
                if (result.compareAndSet(null, Service(host, port))) {
                    latch.countDown()
                }
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "start discovery failed: $errorCode")
                latch.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                // resolveService помечен устаревшим с API 34, но работает начиная с API 26;
                // разрешать по одному запросу за раз здесь достаточно — нужен только первый ответ.
                try {
                    nsd.resolveService(serviceInfo, resolveListener)
                } catch (e: Exception) {
                    Log.w(TAG, "resolveService threw: ${e.message}")
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
        }

        return try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            result.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (e: Exception) {
            Log.w(TAG, "discover error: ${e.message}")
            null
        } finally {
            try {
                nsd.stopServiceDiscovery(discoveryListener)
            } catch (_: Exception) {
                // Поиск мог завершиться сам (в том числе с ошибкой) — тогда останавливать нечего.
            }
        }
    }
}

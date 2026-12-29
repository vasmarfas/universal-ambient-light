package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

object AdbCertHelper {
    private const val KEY_FILE = "adb_tls_private.key"
    private const val CERT_FILE = "adb_tls_cert.der"

    data class Material(val privateKey: PrivateKey, val certificate: Certificate)

    @Synchronized
    fun getOrCreate(context: Context): Material {
        val keyFile = File(context.filesDir, KEY_FILE)
        val certFile = File(context.filesDir, CERT_FILE)

        tryRead(keyFile, certFile)?.let { return it }

        val material = generate()
        keyFile.writeBytes(material.privateKey.encoded)
        certFile.writeBytes(material.certificate.encoded)
        return material
    }

    private fun tryRead(keyFile: File, certFile: File): Material? {
        if (!keyFile.exists() || !certFile.exists()) return null
        return try {
            val privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val certificate = certFile.inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
            Material(privateKey, certificate)
        } catch (e: Exception) {
            null
        }
    }

    private fun generate(): Material {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom.getInstance("SHA1PRNG"))
        }.generateKeyPair()
        return Material(keyPair.private, AdbCertificate.create(keyPair, Date()))
    }
}

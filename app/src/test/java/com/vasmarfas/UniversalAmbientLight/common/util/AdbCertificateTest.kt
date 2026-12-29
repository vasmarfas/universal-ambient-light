package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

class AdbCertificateTest {
    @Test
    fun `ADB certificate is self signed and valid for 30 years`() {
        val pair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom.getInstance("SHA1PRNG").apply { setSeed(42L) })
        }.generateKeyPair()
        val start = Date(1_800_000_000_000L)
        val der = AdbCertificate.create(pair, start).encoded
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        cert.verify(pair.public)
        assertEquals(3, cert.version)
        assertEquals(pair.public, cert.publicKey)
        assertEquals(X500Principal("CN=UniversalAmbientLight"), cert.subjectX500Principal)
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertEquals(start, cert.notBefore)
        assertEquals(Date(start.time + 30L * 365 * 86_400_000), cert.notAfter)
    }
}

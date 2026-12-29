package com.vasmarfas.UniversalAmbientLight.common.util

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERGeneralizedTime
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERTaggedObject
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import java.math.BigInteger
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

internal object AdbCertificate {
    private const val VALIDITY_MS = 30L * 365 * 24 * 60 * 60 * 1000

    // На части прошивок конструкторы bcpkix загружают несовместимый EdECObjectIdentifiers.
    fun create(pair: KeyPair, now: Date): X509Certificate {
        val end = Date(now.time + VALIDITY_MS)
        val name = ASN1Primitive.fromByteArray(X500Principal("CN=UniversalAmbientLight").encoded)
        val key = SubjectPublicKeyInfo.getInstance(pair.public.encoded)
        val algorithm = DERSequence(arrayOf(ASN1ObjectIdentifier("1.2.840.113549.1.1.13"), DERNull.INSTANCE))
        val identifier = MessageDigest.getInstance("SHA-1").digest(key.publicKeyData.bytes)
        val serial = BigInteger(1, identifier.copyOf(16)).add(BigInteger.ONE)
        val usage = DERSequence(arrayOf(
            DERTaggedObject(false, 0, DERGeneralizedTime(now)),
            DERTaggedObject(false, 1, DERGeneralizedTime(end))
        ))
        val extensions = DERSequence(arrayOf(
            DERSequence(arrayOf(ASN1ObjectIdentifier("2.5.29.14"), DEROctetString(DEROctetString(identifier)))),
            DERSequence(arrayOf(ASN1ObjectIdentifier("2.5.29.16"), DEROctetString(usage)))
        ))
        val body = DERSequence(arrayOf(
            DERTaggedObject(true, 0, ASN1Integer(2L)),
            ASN1Integer(serial),
            algorithm,
            name,
            DERSequence(arrayOf(Time(now), Time(end))),
            name,
            key,
            DERTaggedObject(true, 3, extensions)
        ))
        val signature = Signature.getInstance("SHA512withRSA").run {
            initSign(pair.private)
            update(body.encoded)
            sign()
        }
        val der = DERSequence(arrayOf(body, algorithm, DERBitString(signature))).encoded
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }
}

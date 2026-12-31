package com.nuvio.app.connect.receiver

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Process-scoped until the desktop credential store can protect a persistent private key. */
internal object DesktopLanConnectIdentity {
    val value: Identity by lazy { create() }

    class Identity(val tls: SSLContext, val publicKeyPin: String, val publicKey: ECPublicKey, val privateKey: PrivateKey, val certificatePem: String)

    fun create(address: InetAddress? = null): Identity {
        val random = SecureRandom()
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), random)
        }.generateKeyPair()
        val name = X500Name("CN=RoosterTV Connect")
        val now = Instant.now()
        val builder = JcaX509v3CertificateBuilder(
                name, BigInteger(159, random).setBit(158),
                Date.from(now.minus(1, ChronoUnit.DAYS)), Date.from(now.plus(365, ChronoUnit.DAYS)),
                name, keys.public
        )
        if (address != null) builder.addExtension(
            Extension.subjectAlternativeName, false,
            GeneralNames(GeneralName(GeneralName.iPAddress, address.hostAddress))
        )
        val cert = JcaX509CertificateConverter().getCertificate(
            builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private))
        )
        val password = Base64.getEncoder().encodeToString(ByteArray(32).also(random::nextBytes)).toCharArray()
        val tls = try {
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null)
                setKeyEntry("connect", keys.private, password, arrayOf(cert))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(store, password)
            }
            SSLContext.getInstance("TLSv1.3").apply { init(managers.keyManagers, null, random) }
        } finally {
            password.fill('\u0000')
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(keys.public.encoded)
        val pem = Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(cert.encoded)
        return Identity(tls, Base64.getUrlEncoder().withoutPadding().encodeToString(hash), keys.public as ECPublicKey,
            keys.private, "-----BEGIN CERTIFICATE-----\n$pem\n-----END CERTIFICATE-----\n")
    }
}

package com.nuvio.app.connect

import com.nuvio.app.connect.receiver.DesktopLanConnectIdentity
import com.nuvio.app.connect.receiver.DesktopLanConnectPairing
import com.nuvio.app.connect.receiver.listenForDesktopLanConnect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.atomic.AtomicBoolean
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DesktopLanConnectTransportTest {
    @Test
    fun pairsOnceAndAuthenticatesOnlyWithThePinnedReceiver() = runBlocking {
        val address = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
            ?: return@runBlocking
        val identity = DesktopLanConnectIdentity.value
        val pairings = DesktopLanConnectPairing()
        val ready = CompletableDeferred<Int>()
        val receiver = launch {
            listenForDesktopLanConnect(
                address, identity.tls, { ready.complete(it) }, pairings::authenticate, pairings::isAuthorized,
                { _, _ -> buildJsonObject { put("status", "applied") } }, {}, port = 0
            )
        }
        try {
            val port = withTimeout(5_000) { ready.await() }
            val payload = pairings.issue(address, identity.publicKeyPin)
            val guestCode = readGuestPairingCode(compactDesktopGuestCode(payload))
            assertEquals(readGuestPairingCode(payload), guestCode)
            assertEquals(identity.publicKeyPin, guestCode.pin)
            val pair = buildJsonObject { put("secret", guestCode.secret) }
            withContext(Dispatchers.IO) {
                assertFailsWith<javax.net.ssl.SSLHandshakeException> {
                    DesktopLanConnectClient.connect(address, port, "A".repeat(43)).close()
                }
                val credentials = DesktopLanConnectClient.connect(address, port, identity.publicKeyPin).use {
                    it.exchange("pair", pair)
                }
                assertFailsWith<java.io.IOException> {
                    DesktopLanConnectClient.connect(address, port, identity.publicKeyPin).use { it.exchange("pair", pair) }
                }
                DesktopLanConnectClient.connect(address, port, identity.publicKeyPin).use { client ->
                    client.exchange("authenticate", credentials)
                    assertEquals("applied", client.exchange("state", buildJsonObject {}).getValue("status").jsonPrimitive.content)
                    pairings.revokeAll()
                    assertFailsWith<java.io.IOException> { client.exchange("state", buildJsonObject {}) }
                }
            }
        } finally {
            receiver.cancelAndJoin()
        }
    }

    @Test
    fun acceptsSameAccountProofAndRejectsOtherAccountsAndStaleChallenges(): Unit = runBlocking {
        val address = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().first { it.isSiteLocalAddress }
        val receiverIdentity = DesktopLanConnectIdentity.create(address)
        val issuer = accountKeyPair()
        val phone = accountKeyPair()
        val phoneKey = phone.public as ECPublicKey
        val issuerKey = issuer.public as ECPublicKey
        val owner = DesktopLanAccount.encode(ByteArray(32) { 1 })
        val outsider = DesktopLanAccount.encode(ByteArray(32) { 2 })
        val receiverToken = accountToken(issuer, receiverIdentity.publicKey, owner)
        val receiverAccount = DesktopLanAccount.Identity(
            receiverToken, DesktopLanAccount.verify(receiverToken, issuerKey), "fixture-owner"
        )
        val current = AtomicBoolean(true)
        val ready = CompletableDeferred<Int>()
        val server = launch {
            listenForDesktopLanConnect(
                address, receiverIdentity.tls, { ready.complete(it) }, { _, _ -> null }, { false },
                { _, _ -> buildJsonObject { put("status", "applied") } }, {}, port = 0,
                accountIdentity = { receiverAccount },
                isAccountCurrent = { current.get() },
                verifyAccountCredential = { DesktopLanAccount.verify(it, issuerKey) },
            )
        }
        try {
            val port = withTimeout(5_000) { ready.await() }
            withContext(Dispatchers.IO) {
                fun connect() = DesktopLanConnectClient.connect(address, port, receiverIdentity.publicKeyPin)
                fun hello(client: DesktopLanConnectClient): ByteArray {
                    val reply = client.exchange("accountIdentity", buildJsonObject {})
                    val credential = DesktopLanAccount.verify(reply.getValue("credential").jsonPrimitive.content, issuerKey)
                    assertEquals(owner, credential.subject)
                    val nonce = DesktopLanAccount.decode(reply.getValue("nonce").jsonPrimitive.content)
                    return DesktopLanAccount.transcript(nonce, credential.key)
                }
                fun proof(subject: String, transcript: ByteArray) = buildJsonObject {
                    put("credential", accountToken(issuer, phoneKey, subject))
                    put("proof", accountSignature(phone, transcript))
                }
                val stale = connect().use { hello(it) }
                connect().use { client ->
                    val transcript = hello(client)
                    assertFailsWith<java.io.IOException> {
                        client.exchange("authenticateAccount", proof(outsider, transcript))
                    }
                }
                connect().use { client ->
                    hello(client)
                    assertFailsWith<java.io.IOException> {
                        client.exchange("authenticateAccount", proof(owner, stale))
                    }
                }
                connect().use { client ->
                    val transcript = hello(client)
                    val auth = client.exchange("authenticateAccount", proof(owner, transcript))
                    assertEquals("true", auth.getValue("accountAuthenticated").jsonPrimitive.content)
                    assertEquals("applied", client.exchange("state", buildJsonObject {}).getValue("status").jsonPrimitive.content)
                    current.set(false)
                    assertFailsWith<java.io.IOException> { client.exchange("state", buildJsonObject {}) }
                }
            }
        } finally {
            server.cancelAndJoin()
        }
    }

    private fun accountKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun accountToken(issuer: KeyPair, key: ECPublicKey, subject: String): String {
        val now = DesktopLanAccount.now()
        val header = buildJsonObject {
            put("alg", "ES256")
            put("typ", "roostertv-device+jwt")
        }
        val claims = buildJsonObject {
            put("iss", "https://api.roostertv.app")
            put("aud", "roostertv-local-device")
            put("sub", subject)
            put("iat", now)
            put("exp", now + 120)
            putJsonObject("cnf") {
                putJsonObject("jwk") {
                    put("kty", "EC")
                    put("crv", "P-256")
                    fun coordinate(bytes: ByteArray) =
                        DesktopLanAccount.encode((ByteArray(32) + bytes).takeLast(32).toByteArray())
                    put("x", coordinate(key.w.affineX.toByteArray()))
                    put("y", coordinate(key.w.affineY.toByteArray()))
                }
            }
        }
        val input = DesktopLanAccount.encode(header.toString().encodeToByteArray()) + "." +
            DesktopLanAccount.encode(claims.toString().encodeToByteArray())
        return input + "." + accountSignature(issuer, input.encodeToByteArray())
    }

    private fun accountSignature(key: KeyPair, message: ByteArray): String =
        DesktopLanAccount.encode(Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initSign(key.private)
            update(message)
            sign()
        })

}

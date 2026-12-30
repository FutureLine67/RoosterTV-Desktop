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
}

package com.nuvio.app.connect

import com.nuvio.app.connect.receiver.DesktopLanConnectIdentity
import com.nuvio.app.connect.receiver.DesktopLanConnectPairing
import com.nuvio.app.connect.receiver.DesktopLanReplacementApproval
import com.nuvio.app.connect.receiver.listenForDesktopLanConnect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLanConnectTransportTest {
    @Test
    fun replacementRequiresAnExplicitLocalDecision() = runBlocking {
        val denied = async(start = CoroutineStart.UNDISPATCHED) { DesktopLanReplacementApproval.ask("First title") }
        assertFalse(denied.isCompleted)
        assertFalse(DesktopLanReplacementApproval.ask("Second title"))
        checkNotNull(DesktopLanReplacementApproval.request.value).answer.complete(false)
        assertFalse(denied.await())
        assertNull(DesktopLanReplacementApproval.request.value)

        val approved = async(start = CoroutineStart.UNDISPATCHED) { DesktopLanReplacementApproval.ask("Another title") }
        checkNotNull(DesktopLanReplacementApproval.request.value).answer.complete(true)
        assertTrue(approved.await())
        assertNull(DesktopLanReplacementApproval.request.value)
    }

    @Test
    fun autoplayConnectionSurvivesEpisodeChangesAndEndsWhenTvSwitchesSessions() = runBlocking {
        val address = desktopLanAddresses().firstOrNull() ?: return@runBlocking
        val identity = DesktopLanConnectIdentity.value
        val pairing = DesktopLanConnectPairing()
        val port = CompletableDeferred<Int>()
        val requested = CompletableDeferred<Unit>()
        val session = AtomicReference("first-session")
        val receiver = launch {
            listenForDesktopLanConnect(address, identity.tls, { port.complete(it) }, pairing::authenticate, pairing::isAuthorized,
                { _, _ ->
                    val current = session.get()
                    requested.complete(Unit)
                    buildJsonObject {
                        put("current", buildJsonObject {
                            put("sessionId", current)
                            put("itemId", "second-episode")
                            put("state", "playing")
                        })
                    }
                }, {}, port = 0)
        }
        try {
            val endpointPort = withTimeout(5_000) { port.await() }
            val secret = Json.parseToJsonElement(pairing.issue(address, identity.publicKeyPin))
                .jsonObject.getValue("secret").jsonPrimitive.content
            val client = withContext(Dispatchers.IO) {
                DesktopLanConnectClient.connect(address, endpointPort, identity.publicKeyPin).also {
                    it.exchange("pair", buildJsonObject { put("secret", secret) })
                }
            }
            try {
                assertTrue(DesktopLanAutoplay.keep(client, "fixture-controller", session.get()))
                withTimeout(7_000) { requested.await() }
                assertTrue(DesktopLanAutoplay.armed.value)
                session.set("replacement")
                withTimeout(7_000) { DesktopLanAutoplay.armed.first { !it } }
            } finally {
                DesktopLanAutoplay.stop()
                runCatching { client.close() }
            }
        } finally {
            receiver.cancelAndJoin()
        }
    }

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
            val secret = Json.parseToJsonElement(pairings.issue(address, identity.publicKeyPin))
                .jsonObject.getValue("secret").jsonPrimitive.content
            val pair = buildJsonObject { put("secret", secret) }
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

package com.nuvio.app.connect.receiver

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/** Local controller endpoint for devices that can initiate HTTPS but cannot host TLS. */
internal class DesktopRokuLanEndpoint(
    private val address: InetAddress,
    port: Int = 47653,
    private val accountIsCurrent: (() -> Boolean)? = null,
) : Closeable {
    private val identity = DesktopLanConnectIdentity.create(address)
    private val pairing = DesktopLanConnectPairing()
    private val executor = Executors.newSingleThreadExecutor()
    private val server: HttpsServer
    private var pending: Pending? = null
    private var nextSequence = 0L
    private var controller: String? = null
    private var receivedAt = 0L
    private var lastResult: JsonObject? = null
    private var accountVerifier: ((JsonObject) -> Boolean)? = null

    private class Pending(val command: JsonObject, val sequence: Long, val expires: Long, var delivered: Boolean = false)

    init {
        require(address.isSiteLocalAddress || address.isLinkLocalAddress)
        server = HttpsServer.create(InetSocketAddress(address, port), 4)
        server.httpsConfigurator = HttpsConfigurator(identity.tls)
        server.executor = executor
        server.createContext("/lan-connect/", ::handle)
        server.start()
    }

    val certificatePem get() = identity.certificatePem
    val port get() = server.address.port

    fun expectPairing(secret: String) = pairing.expect(secret)

    @Synchronized
    fun expectAccountPairing(verify: (JsonObject) -> Boolean) {
        accountVerifier = verify
    }

    @Synchronized
    fun isConnected(): Boolean =
        accountIsCurrent?.invoke() != false && controller != null && System.nanoTime() - receivedAt < 15_000_000_000L

    @Synchronized
    fun enqueue(command: JsonObject): Boolean {
        if (!isConnected() ||
            command.toString().toByteArray().size > 12_000
        ) return false
        if (pending?.let { System.nanoTime() < it.expires } == true) return false
        pending = Pending(command, ++nextSequence, System.nanoTime() + 15_000_000_000L)
        lastResult = null
        return true
    }

    @Synchronized
    fun takeResult(): JsonObject? = lastResult.also { lastResult = null }

    private fun handle(exchange: HttpExchange) = exchange.use {
        val result = try {
            if (exchange.requestMethod != "POST") null else {
                val bytes = exchange.requestBody.readNBytes(16_385)
                if (bytes.size > 16_384) null else {
                    val body = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
                    body?.let { dispatch(exchange.requestURI.path, it) }
                }
            }
        } catch (_: Exception) { null }
        val payload = (result ?: buildJsonObject { put("ok", false) }).toString().toByteArray()
        exchange.responseHeaders.set("Content-Type", "application/json")
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(if (result == null) 403 else 200, payload.size.toLong())
        exchange.responseBody.write(payload)
    }

    @Synchronized
    private fun dispatch(path: String, body: JsonObject): JsonObject? {
        if (accountIsCurrent?.invoke() == false) return null
        if (path == "/lan-connect/pair" || path == "/lan-connect/pair-account") {
            if (controller != null) return null
            val credential = if (path == "/lan-connect/pair-account") {
                if (accountVerifier?.invoke(body) != true) return null
                accountVerifier = null
                pairing.issueVerified()
            } else {
                pairing.authenticate("pair", body)
            }
            return credential?.also {
                controller = it.getValue("controllerId").jsonPrimitive.content
                receivedAt = System.nanoTime()
            }
        }
        val auth = pairing.authenticate("authenticate", body) ?: return null
        if (auth.getValue("controllerId").jsonPrimitive.content != controller) return null
        receivedAt = System.nanoTime()
        val current = pending?.takeIf { System.nanoTime() < it.expires }
        if (current == null) pending = null
        return when (path) {
            "/lan-connect/poll" -> buildJsonObject {
                val available = current?.takeUnless { it.delivered }
                put("command", available?.command ?: JsonNull)
                available?.let { put("seq", it.sequence); it.delivered = true }
            }
            "/lan-connect/reply" -> {
                if (current == null || !current.delivered || body["seq"]?.jsonPrimitive?.content?.toLongOrNull() != current.sequence) return null
                val result = body["result"] as? JsonObject ?: return null
                lastResult = result
                pending = null
                buildJsonObject { put("ok", true) }
            }
            else -> null
        }
    }

    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        server.stop(0)
        executor.shutdownNow()
        pairing.revokeAll()
    }
}

package com.nuvio.app.connect.receiver

import com.nuvio.app.connect.DesktopLanReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal suspend fun pairDesktopWithRoku(receiver: DesktopLanReceiver, code: String): DesktopRokuLanEndpoint {
    require(receiver.transport == "roku-https-poll" && receiver.endpoint.port == 47654)
    val address = withContext(Dispatchers.IO) {
        DatagramSocket().use { socket ->
            socket.connect(receiver.endpoint)
            socket.localAddress
        }
    }
    require(address.isSiteLocalAddress || address.isLinkLocalAddress)
    val endpoint = withContext(Dispatchers.IO) { DesktopRokuLanEndpoint(address) }
    var accepted = false
    try {
        val nonce = ByteArray(32).also(SecureRandom()::nextBytes)
        val (proof, secret) = rokuGuestHandshake(code, address, endpoint.certificatePem, nonce)
        endpoint.expectPairing(secret)
        withContext(Dispatchers.IO) {
            val host = receiver.endpoint.address.hostAddress
            val connection = URI("http://$host:47654/lan-connect/guest")
                .toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 3000
                connection.readTimeout = 3000
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                val bytes = proof.toString().encodeToByteArray()
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                check(connection.responseCode == 200)
            } finally {
                connection.disconnect()
            }
        }
        withTimeout(10_000) {
            while (!endpoint.isConnected()) delay(150)
        }
        accepted = true
        return endpoint
    } finally {
        if (!accepted) endpoint.close()
    }
}

internal fun rokuGuestHandshake(code: String, address: InetAddress, certificate: String, nonce: ByteArray): Pair<JsonObject, String> {
    val text = code.trim()
    require(text.startsWith("RR1-", ignoreCase = true) && nonce.size == 32)
    val keyText = text.drop(4).filterNot { it == '-' || it.isWhitespace() }.lowercase()
    require(keyText.matches(Regex("[a-f0-9]{12}4[a-f0-9]{3}[89ab][a-f0-9]{15}")))
    val key = SecretKeySpec(HexFormat.of().parseHex(keyText), "HmacSHA256")
    val encoder = Base64.getUrlEncoder().withoutPadding()
    val ticket = Base64.getEncoder().encodeToString(buildJsonObject {
        put("v", 1)
        put("host", address.hostAddress)
        put("port", 47653)
        put("certificate", certificate)
        put("nonce", encoder.encodeToString(nonce))
    }.toString().encodeToByteArray())
    fun mac(domain: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(key)
        doFinal("$domain.$ticket".encodeToByteArray())
    }
    val request = buildJsonObject {
        put("ticket", ticket)
        put("proof", HexFormat.of().formatHex(mac("roostertv-roku-guest-v1")))
    }
    return request to encoder.encodeToString(mac("roostertv-roku-poll-v1"))
}

internal suspend fun requestDesktopRokuCommand(endpoint: DesktopRokuLanEndpoint, type: String, body: JsonObject): JsonObject {
    check(endpoint.enqueue(buildJsonObject { put("type", type); put("body", body) }))
    return withTimeout(10_000) {
        while (true) {
            endpoint.takeResult()?.let { return@withTimeout it }
            delay(100)
        }
        error("Roku command timed out")
    }
}

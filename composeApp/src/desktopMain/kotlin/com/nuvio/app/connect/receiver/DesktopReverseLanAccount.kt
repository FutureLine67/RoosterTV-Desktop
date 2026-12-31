package com.nuvio.app.connect.receiver

import com.nuvio.app.connect.DesktopLanAccount
import com.nuvio.app.connect.DesktopLanReceiver
import com.nuvio.app.connect.desktopLanIPv4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal fun identifyDesktopReverseReceiver(address: String): DesktopLanReceiver {
    val endpoint = InetSocketAddress(desktopLanIPv4(address.trim()), 47654)
    val reply = reverseRequest(endpoint, "identity")
    require(reply["v"]?.jsonPrimitive?.content == "1" && reply["transport"]?.jsonPrimitive?.content == "roku-https-poll")
    val name = reply.getValue("name").jsonPrimitive.content
    require(name.isNotBlank() && name.encodeToByteArray().size <= 80 && name.none(Char::isISOControl))
    val account = reply["account"]?.jsonPrimitive?.content
    return DesktopLanReceiver(name, endpoint, null, "roku-https-poll", account == "reverse-v1", account == "roku-proof-v1")
}

internal fun verifyDesktopReverseAccount(device: DesktopLanReceiver, local: DesktopLanAccount.Identity): Boolean {
    val offer = reverseOffer(device, local, reverseNonce())
    return offer.verify(reverseRequest(device.endpoint, "account-probe", offer.body))
}

internal fun verifyDesktopRokuAccount(device: DesktopLanReceiver, local: DesktopLanAccount.RokuIdentity): Boolean {
    val offer = rokuOffer(device, local, reverseNonce())
    val response = reverseRequest(device.endpoint, "roku-account-probe", offer.body)
    val proof = response.getValue("proof").jsonPrimitive.content
    return MessageDigest.isEqual(proof.encodeToByteArray(), offer.receiverProof.encodeToByteArray())
}

internal suspend fun pairDesktopReverseAccount(
    device: DesktopLanReceiver, local: DesktopLanAccount.Identity? = null, roku: DesktopLanAccount.RokuIdentity? = null,
): DesktopRokuLanEndpoint = withContext(Dispatchers.IO) {
    val address = DatagramSocket().use { socket ->
        socket.connect(device.endpoint)
        socket.localAddress
    }
    require(address is Inet4Address && (address.isSiteLocalAddress || address.isLinkLocalAddress))
    val endpoint = DesktopRokuLanEndpoint(address, accountIsCurrent = {
        roku?.isCurrent() ?: (local?.isCurrent() == true)
    })
    var accepted = false
    try {
        val clientNonce = reverseNonce()
        val ticket = Base64.getEncoder().encodeToString(buildJsonObject {
            put("v", 1)
            put("host", address.hostAddress)
            put("port", endpoint.port)
            put("nonce", clientNonce)
            put("certificate", endpoint.certificatePem)
        }.toString().encodeToByteArray())
        if (device.supportsRokuAccount) {
            val offer = rokuOffer(device, requireNotNull(roku), clientNonce, ticket)
            endpoint.expectPairing(offer.pairProof)
            reverseRequest(device.endpoint, "roku-account-open", offer.body)
        } else {
            val offer = reverseOffer(device, requireNotNull(local), clientNonce, ticket)
            endpoint.expectAccountPairing(offer.verify)
            reverseRequest(device.endpoint, "account-open", offer.body)
        }
        withTimeout(10_000) {
            while (!endpoint.isConnected()) delay(150)
        }
        accepted = true
        endpoint
    } finally {
        if (!accepted) endpoint.close()
    }
}

private data class ReverseOffer(val body: JsonObject, val verify: (JsonObject) -> Boolean)
private data class RokuOffer(val body: JsonObject, val receiverProof: String, val pairProof: String)

private fun reverseNonce() = DesktopLanAccount.encode(ByteArray(32).also(SecureRandom()::nextBytes))

private fun rokuOffer(
    device: DesktopLanReceiver, local: DesktopLanAccount.RokuIdentity, clientNonce: String, ticket: String = "",
): RokuOffer {
    val challenge = reverseRequest(device.endpoint, "roku-account-challenge")
    val nonce = challenge.getValue("nonce").jsonPrimitive.content
    val epoch = challenge.getValue("epoch").jsonPrimitive.long
    val entry = local.keys.first { it.epoch == epoch && it.expiry > DesktopLanAccount.now() }
    require(nonce.matches(Regex("[a-f0-9]{12}4[a-f0-9]{3}[89ab][a-f0-9]{15}")) && local.isCurrent())
    val host = requireNotNull(device.endpoint.address.hostAddress)
    fun mac(role: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(entry.key, "HmacSHA256"))
        doFinal("roku-lan-account-v1.$role.$host.$epoch.$nonce.$clientNonce.$ticket".encodeToByteArray())
    }
    val body = buildJsonObject {
        put("epoch", epoch)
        put("nonce", nonce)
        put("clientNonce", clientNonce)
        put("ticket", ticket)
        put("proof", HexFormat.of().formatHex(mac("controller")))
    }
    return RokuOffer(body, HexFormat.of().formatHex(mac("receiver")), DesktopLanAccount.encode(mac("pair")))
}

private fun reverseOffer(
    device: DesktopLanReceiver, local: DesktopLanAccount.Identity, clientNonce: String, ticket: String? = null,
): ReverseOffer {
    val nonce = reverseRequest(device.endpoint, "account-challenge").getValue("nonce").jsonPrimitive.content
    require(DesktopLanAccount.decode(nonce).size == 32 && local.isCurrent())
    val host = requireNotNull(device.endpoint.address.hostAddress)
    fun fingerprint(text: String) = DesktopLanAccount.encode(
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
    )
    fun transcript(role: String, token: String): ByteArray {
        val fields = listOf("roostertv-reverse-account-v1", role, host, nonce, clientNonce, fingerprint(token))
        return (if (ticket == null) fields else fields + fingerprint(ticket)).joinToString(".").encodeToByteArray()
    }
    val proof = Signature.getInstance("SHA256withECDSA").run {
        initSign(DesktopLanConnectIdentity.value.privateKey)
        update(transcript("controller", local.token))
        sign()
    }
    val payload = buildJsonObject {
        put("nonce", nonce)
        put("clientNonce", clientNonce)
        put("credential", local.token)
        put("proof", DesktopLanAccount.encode(proof))
        if (ticket != null) put("ticket", ticket)
    }
    return ReverseOffer(payload) { reply ->
        val token = reply.getValue("credential").jsonPrimitive.content
        val remote = DesktopLanAccount.verify(token)
        val text = reply.getValue("proof").jsonPrimitive.content
        text.length <= 100 && remote.subject == local.credential.subject && local.isCurrent() &&
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(remote.key)
                update(transcript("receiver", token))
                verify(DesktopLanAccount.decode(text))
            }
    }
}

private fun reverseRequest(endpoint: InetSocketAddress, path: String, body: JsonObject? = null): JsonObject {
    val host = endpoint.address
    require(endpoint.port == 47654)
    require(host is Inet4Address && (host.isSiteLocalAddress || host.isLinkLocalAddress))
    val connection = URI("http://${host.hostAddress}:47654/lan-connect/$path")
        .toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
    try {
        connection.connectTimeout = 3_000
        connection.readTimeout = 3_000
        connection.instanceFollowRedirects = false
        if (body != null) {
            val bytes = body.toString().encodeToByteArray()
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        require(connection.responseCode == 200)
        val length = connection.contentLength
        require(length in 1..4096)
        val bytes = connection.inputStream.use { it.readNBytes(length) }
        require(bytes.size == length)
        return Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as JsonObject
    } finally {
        connection.disconnect()
    }
}

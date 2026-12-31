package com.nuvio.app.connect.receiver

import com.nuvio.app.connect.DesktopLanAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** Receives one authenticated controller at a time on the chosen local interface. */
internal suspend fun listenForDesktopLanConnect(
    localAddress: InetAddress,
    identity: SSLContext,
    listening: suspend (Int) -> Unit,
    authenticate: (type: String, body: JsonObject) -> JsonObject?,
    isAuthorized: (controllerId: String) -> Boolean,
    command: suspend (type: String, body: JsonObject) -> JsonObject,
    disconnected: suspend (controllerId: String) -> Unit,
    port: Int = 47652,
    accountIdentity: suspend () -> DesktopLanAccount.Identity? = { null },
    isAccountCurrent: (DesktopLanAccount.Identity) -> Boolean = DesktopLanAccount.Identity::isCurrent,
    verifyAccountCredential: (String) -> DesktopLanAccount.Credential = DesktopLanAccount::verify,
) = withContext(Dispatchers.IO) {
    val random = SecureRandom()
    require(localAddress.isSiteLocalAddress || localAddress.isLinkLocalAddress)
    (identity.serverSocketFactory.createServerSocket() as SSLServerSocket).use { server ->
        server.enabledProtocols = arrayOf("TLSv1.3")
        server.reuseAddress = true
        server.soTimeout = 500
        server.bind(InetSocketAddress(localAddress, port), 4)
        listening(server.localPort)
        while (true) {
            val socket = try {
                runInterruptible { server.accept() as SSLSocket }
            } catch (_: SocketTimeoutException) {
                continue
            }
            socket.use {
                var controller: String? = null
                try {
                    socket.soTimeout = 5000
                    socket.startHandshake()
                    val input = DataInputStream(socket.inputStream)
                    val output = DataOutputStream(socket.outputStream)
                    val hello = runInterruptible { readDesktopLanFrame(input) }
                    val type = hello["type"]?.jsonPrimitive?.content
                    val request = desktopLanRequestId(hello, 1L) ?: continue
                    var sequence = 1L
                    val authorized: () -> Boolean
                    if (type == "accountIdentity") {
                        val identity = accountIdentity()?.takeIf(isAccountCurrent) ?: continue
                        val nonce = ByteArray(32).also(random::nextBytes)
                        writeDesktopLanReply(output, request, 1, "result", buildJsonObject {
                            put("credential", identity.token)
                            put("nonce", DesktopLanAccount.encode(nonce))
                        })
                        val frame = runInterruptible { readDesktopLanFrame(input) }
                        val proofRequest = desktopLanRequestId(frame, 2L) ?: continue
                        if (frame["type"]?.jsonPrimitive?.content != "authenticateAccount") continue
                        val proof = frame["body"] as? JsonObject ?: continue
                        val token = proof["credential"]?.jsonPrimitive?.content ?: continue
                        val peer = verifyAccountCredential(token)
                        val signature = proof["proof"]?.jsonPrimitive?.content ?: continue
                        if (peer.subject != identity.credential.subject ||
                            !DesktopLanAccount.verifySignature(peer.key, DesktopLanAccount.decode(signature),
                                DesktopLanAccount.transcript(nonce, identity.credential.key))) continue
                        authorized = { isAccountCurrent(identity) && peer.expiry > DesktopLanAccount.now() }
                        if (!authorized()) continue
                        controller = peer.subject
                        sequence = 2L
                        writeDesktopLanReply(output, proofRequest, sequence, "result", buildJsonObject {
                            put("accountAuthenticated", true)
                        })
                    } else {
                        if (type != "pair" && type != "authenticate") continue
                        val auth = authenticate(type, hello["body"] as? JsonObject ?: continue) ?: continue
                        val id = auth["controllerId"]?.jsonPrimitive?.content ?: continue
                        authorized = { isAuthorized(id) }
                        if (!authorized()) continue
                        controller = id
                        writeDesktopLanReply(output, request, sequence, "authenticated", auth)
                    }
                    socket.soTimeout = 15_000
                    while (true) {
                        val frame = runInterruptible { readDesktopLanFrame(input) }
                        val next = sequence + 1
                        val requestId = desktopLanRequestId(frame, next) ?: break
                        val action = frame["type"]?.jsonPrimitive?.content ?: break
                        val body = frame["body"] as? JsonObject ?: break
                        if (!authorized()) break
                        val result = if (action == "ping") buildJsonObject {} else command(action, body)
                        writeDesktopLanReply(output, requestId, next, "result", result)
                        sequence = next
                    }
                } catch (_: IOException) {
                    // An invalid or disconnected peer cannot stop the receiver.
                } catch (_: GeneralSecurityException) {
                    // An invalid account key or proof closes only its connection.
                } catch (_: IllegalArgumentException) {
                    // Malformed JSON and invalid fields close this connection.
                } finally {
                    controller?.let { withContext(NonCancellable) { disconnected(it) } }
                }
            }
        }
    }
}

private fun desktopLanRequestId(frame: JsonObject, sequence: Long): String? {
    if (frame["v"]?.jsonPrimitive?.intOrNull != 1 || frame["seq"]?.jsonPrimitive?.longOrNull != sequence) return null
    return frame["requestId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it.length <= 128 }
}

private fun readDesktopLanFrame(input: DataInputStream): JsonObject {
    val length = input.readInt()
    if (length !in 1..65_536) throw IOException("Invalid Connect LAN frame length")
    val bytes = ByteArray(length).also(input::readFully)
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    return Json.parseToJsonElement(text) as? JsonObject ?: throw IOException("Invalid Connect LAN message")
}

private fun writeDesktopLanReply(output: DataOutputStream, requestId: String, seq: Long, type: String, body: JsonObject) {
    val bytes = buildJsonObject {
        put("v", 1)
        put("requestId", requestId)
        put("seq", seq)
        put("type", type)
        put("body", body)
    }.toString().toByteArray()
    if (bytes.size > 65_536) throw IOException("Connect LAN reply is too large")
    output.writeInt(bytes.size)
    output.write(bytes)
    output.flush()
}

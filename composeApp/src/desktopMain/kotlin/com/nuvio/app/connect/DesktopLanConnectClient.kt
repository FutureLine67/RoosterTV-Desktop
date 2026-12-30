package com.nuvio.app.connect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal class DesktopLanConnectClient private constructor(private val socket: SSLSocket) : Closeable {
    private val input = DataInputStream(socket.inputStream)
    private val output = DataOutputStream(socket.outputStream)
    private var sequence = 0L

    @Synchronized
    fun exchange(type: String, body: JsonObject): JsonObject {
        val id = UUID.randomUUID().toString()
        val next = sequence + 1
        val bytes = buildJsonObject {
            put("v", 1)
            put("type", type)
            put("requestId", id)
            put("seq", next)
            put("body", body)
        }.toString().toByteArray()
        require(bytes.size <= MAX_FRAME_BYTES)
        try {
            socket.soTimeout = if (type == "openItem") 20_000 else 5_000
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
            val size = input.readInt()
            if (size !in 1..MAX_FRAME_BYTES) throw IOException("Invalid Connect LAN frame length")
            val response = ByteArray(size).also(input::readFully)
            val message = Json.parseToJsonElement(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(response)).toString()) as JsonObject
            val expectedType = if (type == "pair" || type == "authenticate") "authenticated" else "result"
            if (message["v"]?.jsonPrimitive?.intOrNull != 1 ||
                message["seq"]?.jsonPrimitive?.longOrNull != next ||
                message["requestId"]?.jsonPrimitive?.content != id ||
                message["type"]?.jsonPrimitive?.content != expectedType
            ) throw IOException("Invalid Connect LAN reply")
            return (message["body"] as JsonObject).also { sequence = next }
        } catch (error: Exception) {
            runCatching { close() }
            throw error
        }
    }

    override fun close() = socket.close()

    companion object {
        private const val MAX_FRAME_BYTES = 64 * 1024

        fun connect(address: InetAddress, port: Int, publicKeyPin: String): DesktopLanConnectClient {
            require(address.isSiteLocalAddress || address.isLinkLocalAddress)
            require(port in 1..65535)
            val pin = Base64.getUrlDecoder().decode(publicKeyPin)
            require(pin.size == 32)
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    throw CertificateException("Unexpected Connect client certificate")
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val cert = chain?.firstOrNull() ?: throw CertificateException("Missing Connect receiver certificate")
                    cert.checkValidity()
                    val actual = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
                    if (!MessageDigest.isEqual(pin, actual)) throw CertificateException("Connect receiver identity changed")
                }
            }
            val tls = SSLContext.getInstance("TLSv1.3").apply { init(null, arrayOf(trust), null) }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), 5000)
                val secure = tls.socketFactory.createSocket(socket, address.hostAddress, port, true) as SSLSocket
                secure.enabledProtocols = arrayOf("TLSv1.3")
                secure.soTimeout = 5000
                secure.startHandshake()
                return DesktopLanConnectClient(secure)
            } catch (error: Exception) {
                runCatching { socket.close() }
                throw error
            }
        }
    }
}

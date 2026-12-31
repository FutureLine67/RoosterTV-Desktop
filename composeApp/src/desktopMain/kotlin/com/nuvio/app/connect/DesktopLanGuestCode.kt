package com.nuvio.app.connect

import kotlinx.serialization.json.*
import java.net.InetAddress
import java.util.Base64

internal data class DesktopGuestCode(val address: InetAddress, val port: Int, val pin: String, val secret: String)

internal fun readGuestPairingCode(input: String): DesktopGuestCode {
    val code = input.trim()
    if (code.startsWith("RT1-")) {
        val encoded = code.drop(4).filterNot(Char::isWhitespace)
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val bytes = Base64.getUrlDecoder().decode(encoded)
        require(bytes.size == 70 && encoder.encodeToString(bytes) == encoded)
        val address = InetAddress.getByAddress(bytes.copyOfRange(0, 4))
        val port = (bytes[4].toInt() and 255) * 256 + (bytes[5].toInt() and 255)
        return DesktopGuestCode(address, port, encoder.encodeToString(bytes.copyOfRange(6, 38)),
            encoder.encodeToString(bytes.copyOfRange(38, 70)))
    }
    val data = Json.parseToJsonElement(code).jsonObject
    require(data.getValue("v").jsonPrimitive.int == 1)
    val address = desktopLanIPv4(data.getValue("host").jsonPrimitive.content)
    val port = data.getValue("port").jsonPrimitive.int
    val pin = data.getValue("pin").jsonPrimitive.content
    val secret = data.getValue("secret").jsonPrimitive.content
    require(secret.length == 43)
    return DesktopGuestCode(address, port, pin, secret)
}

internal fun desktopLanIPv4(host: String): InetAddress {
    val octets = host.split('.')
    require(octets.size == 4)
    return InetAddress.getByAddress(octets.map {
        require(it.length in 1..3 && it.all { c -> c in '0'..'9' })
        it.toInt().also { n -> require(n in 0..255) }.toByte()
    }.toByteArray())
}

internal fun compactDesktopGuestCode(payload: String): String {
    val (address, port, pin, secret) = readGuestPairingCode(payload)
    val decoder = Base64.getUrlDecoder()
    val endpoint = address.address + byteArrayOf((port ushr 8).toByte(), port.toByte())
    return "RT1-" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        endpoint + decoder.decode(pin) + decoder.decode(secret),
    )
}

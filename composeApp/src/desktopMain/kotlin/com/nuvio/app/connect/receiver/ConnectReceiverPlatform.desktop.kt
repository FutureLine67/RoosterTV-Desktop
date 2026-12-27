package com.nuvio.app.connect.receiver

import com.nuvio.app.core.build.AppVersionConfig
import java.security.MessageDigest
import java.security.SecureRandom

actual object ConnectReceiverPlatform {
    private val random = SecureRandom()
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    actual fun deviceName(): String {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val base = when {
            os.contains("win") -> "Windows PC"
            os.contains("mac") -> "Mac"
            os.contains("linux") -> "Linux PC"
            else -> "Desktop"
        }
        val host = runCatching { java.net.InetAddress.getLocalHost().hostName.orEmpty() }.getOrDefault("")
            .filter { it.isLetterOrDigit() || it == ' ' || it == '-' }
            .trim()
        val name = if (host.isNotBlank() && !host.equals("localhost", ignoreCase = true)) "$base - $host" else base
        return name.take(48)
    }

    actual fun secureToken(prefix: String, length: Int): String {
        val builder = StringBuilder()
        if (prefix.isNotEmpty()) builder.append(prefix).append('_')
        repeat(length) { builder.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return builder.toString()
    }

    actual fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    actual fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L

    actual fun appVersionName(): String =
        AppVersionConfig.DESKTOP_VERSION_NAME.ifBlank { AppVersionConfig.VERSION_NAME }.ifBlank { "desktop" }
}

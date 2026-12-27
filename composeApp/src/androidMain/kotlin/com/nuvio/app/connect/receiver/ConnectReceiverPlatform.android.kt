package com.nuvio.app.connect.receiver

import android.os.Build
import android.os.SystemClock
import com.nuvio.app.core.build.AppVersionConfig
import java.security.MessageDigest
import java.security.SecureRandom

actual object ConnectReceiverPlatform {
    private val random = SecureRandom()
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    actual fun deviceName(): String {
        val model = Build.MODEL.orEmpty().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim()
        return model.ifBlank { "Android TV" }.take(48)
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

    actual fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    actual fun appVersionName(): String =
        AppVersionConfig.VERSION_NAME.ifBlank { "android" }
}

package com.nuvio.app.connect.receiver

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.features.profiles.ProfilePinCrypto

actual object ConnectReceiverPlatform {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    actual fun deviceName(): String = "Apple device"

    actual fun secureToken(prefix: String, length: Int): String {
        val builder = StringBuilder()
        if (prefix.isNotEmpty()) builder.append(prefix).append('_')
        repeat(length) { builder.append(ALPHABET.random()) }
        return builder.toString()
    }

    actual fun sha256Hex(value: String): String = ProfilePinCrypto.sha256Hex(value)

    actual fun elapsedRealtimeMs(): Long = connectReceiverNowMs()

    actual fun appVersionName(): String =
        AppVersionConfig.VERSION_NAME.ifBlank { AppVersionConfig.DESKTOP_VERSION_NAME }.ifBlank { "ios" }
}

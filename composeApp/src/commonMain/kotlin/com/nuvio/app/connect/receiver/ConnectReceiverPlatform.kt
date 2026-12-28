package com.nuvio.app.connect.receiver

/**
 * Small platform bridge for the Connect receiver: device display name, secure random tokens,
 * SHA-256 and monotonic time. No media or credentials pass through here.
 */
expect object ConnectReceiverPlatform {
    fun deviceName(): String
    fun secureToken(prefix: String, length: Int): String
    fun sha256Hex(value: String): String
    fun elapsedRealtimeMs(): Long
    fun appVersionName(): String
}

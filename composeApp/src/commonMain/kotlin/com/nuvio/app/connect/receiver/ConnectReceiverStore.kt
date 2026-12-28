package com.nuvio.app.connect.receiver

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ConnectReceiverPersistedState(
    val installationId: String? = null,
    val installationSecret: String? = null,
    val receiverId: String? = null,
    val generation: String? = null,
    val receiverToken: String? = null,
    val tokenExpiresAtMs: Long = 0L,
    val ownerId: String? = null,
    val guestGate: Boolean = false,
    val cursor: Int = 0,
    val eventSeqs: Map<String, Int> = emptyMap(),
)

/** Private receiver identity and short-lived credentials. Never stores media URLs or guest tokens. */
class ConnectReceiverStore {
    private val lock = SynchronizedObject()
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }
    private var state: ConnectReceiverPersistedState? = null

    private fun read(): ConnectReceiverPersistedState {
        state?.let { return it }
        val loaded = runCatching {
            ConnectReceiverStorage.loadPayload()?.takeIf { it.isNotBlank() }?.let {
                json.decodeFromString(ConnectReceiverPersistedState.serializer(), it)
            }
        }.getOrNull() ?: ConnectReceiverPersistedState()
        state = loaded
        return loaded
    }

    private fun write(updated: ConnectReceiverPersistedState) {
        state = updated
        runCatching { ConnectReceiverStorage.savePayload(json.encodeToString(ConnectReceiverPersistedState.serializer(), updated)) }
    }

    fun ensureInstallation(): Pair<String, String> {
        return synchronized(lock) {
            val current = read()
            if (!current.installationId.isNullOrBlank() && !current.installationSecret.isNullOrBlank()) {
                return@synchronized current.installationId!! to current.installationSecret!!
            }
            val installationId = current.installationId ?: ConnectReceiverPolicy.secureId("install", 24)
            val secret = current.installationSecret ?: ConnectReceiverPolicy.secureId("secret", 40)
            write(current.copy(installationId = installationId, installationSecret = secret))
            installationId to secret
        }
    }

    fun loadRegistration(): ConnectReceiverRegistration? {
        return synchronized(lock) {
            val current = read()
            val receiverId = current.receiverId
            val generation = current.generation
            val token = current.receiverToken
            if (receiverId == null || generation == null || token == null) {
                null
            } else {
                ConnectReceiverRegistration(
                    receiverId = receiverId,
                    generation = generation,
                    receiverToken = token,
                    expiresAtMs = current.tokenExpiresAtMs,
                    guestGate = current.guestGate,
                    ownerId = current.ownerId,
                )
            }
        }
    }

    fun saveRegistration(registration: ConnectReceiverRegistration) = synchronized(lock) {
        val current = read()
        write(
            current.copy(
                receiverId = registration.receiverId,
                generation = registration.generation,
                receiverToken = registration.receiverToken,
                tokenExpiresAtMs = registration.expiresAtMs,
                guestGate = registration.guestGate,
                ownerId = registration.ownerId,
                cursor = if (current.generation != null && current.generation != registration.generation) 0 else current.cursor,
            ),
        )
    }

    fun clearRegistration() = synchronized(lock) {
        write(read().copy(receiverId = null, generation = null, receiverToken = null, tokenExpiresAtMs = 0L, cursor = 0))
    }

    fun saveGuestGate(guestGate: Boolean) = synchronized(lock) {
        write(read().copy(guestGate = guestGate))
    }

    fun loadGuestGate(): Boolean = synchronized(lock) { read().guestGate }

    fun loadCursor(): Int = synchronized(lock) { read().cursor }

    fun saveCursor(cursor: Int) = synchronized(lock) {
        write(read().copy(cursor = cursor.coerceAtLeast(0)))
    }

    private fun eventSeqKey(sessionId: String, itemId: String): String =
        ConnectReceiverPolicy.sha256Hex("$sessionId:$itemId").take(24)

    fun loadEventSeq(sessionId: String, itemId: String): Int = synchronized(lock) {
        read().eventSeqs[eventSeqKey(sessionId, itemId)] ?: 0
    }

    fun saveEventSeq(sessionId: String, itemId: String, seq: Int) = synchronized(lock) {
        val current = read()
        write(current.copy(eventSeqs = current.eventSeqs + (eventSeqKey(sessionId, itemId) to seq.coerceAtLeast(0))))
    }
}

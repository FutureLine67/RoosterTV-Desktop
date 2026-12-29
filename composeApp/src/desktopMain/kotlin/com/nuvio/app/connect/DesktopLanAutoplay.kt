package com.nuvio.app.connect

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object DesktopLanAutoplay {
    private data class Active(val client: DesktopLanConnectClient, val controllerId: String)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = Mutex()
    private val active = MutableStateFlow<Active?>(null)
    private val _armed = MutableStateFlow(false)
    val armed = _armed.asStateFlow()
    private var heartbeat: Job? = null

    suspend fun stop() = withContext(Dispatchers.Main.immediate) {
        heartbeat?.cancelAndJoin()
    }

    suspend fun keep(client: DesktopLanConnectClient, controllerId: String, sessionId: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            if (heartbeat != null) return@withContext false
            active.value = Active(client, controllerId)
            _armed.value = true
            heartbeat = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        while (true) {
                            delay(5_000)
                            val state = io.withLock { client.exchange("state", JsonObject(emptyMap()))["current"] as? JsonObject }
                            if (state?.get("sessionId")?.jsonPrimitive?.content != sessionId ||
                                state["state"]?.jsonPrimitive?.content == "error"
                            ) break
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The receiver disarms autoplay when its controller disconnects.
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        io.withLock {
                            active.value = null
                            runCatching { client.close() }
                        }
                    }
                    _armed.value = false
                    heartbeat = null
                }
            }
            true
        }

    fun owns(client: DesktopLanConnectClient): Boolean = active.value?.client === client

    suspend fun <T : Any> withClient(controllerId: String, action: (DesktopLanConnectClient) -> T): T? =
        withContext(Dispatchers.IO) {
            io.withLock { active.value?.takeIf { it.controllerId == controllerId }?.client?.let(action) }
        }
}

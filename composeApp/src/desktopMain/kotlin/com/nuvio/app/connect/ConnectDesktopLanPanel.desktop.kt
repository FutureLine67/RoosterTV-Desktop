package com.nuvio.app.connect

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

private class DesktopPairing(
    address: InetAddress,
    port: Int,
    val pin: String,
    val id: String,
    val token: String
) {
    private var endpoint = InetSocketAddress(address, port)

    fun connect(): DesktopLanConnectClient {
        fun authenticate(candidate: InetSocketAddress): DesktopLanConnectClient? {
            val client = try {
                DesktopLanConnectClient.connect(candidate.address, candidate.port, pin)
            } catch (_: IOException) {
                return null
            }
            return try {
                val auth = client.exchange("authenticate", buildJsonObject {
                    put("controllerId", id)
                    put("token", token)
                })
                require(auth.getValue("controllerId").jsonPrimitive.content == id)
                endpoint = candidate
                client
            } catch (_: Exception) {
                client.close()
                null
            }
        }
        authenticate(endpoint)?.let { return it }
        for (candidate in discoverDesktopLanReceivers()) {
            if (candidate != endpoint) authenticate(candidate)?.let { return it }
        }
        throw IOException("Paired TV is unavailable on this network.")
    }
}

@Composable
internal actual fun ConnectDesktopLanPanel(controller: ConnectController) {
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(false) }
    var payload by remember { mutableStateOf("") }
    var pairing by remember { mutableStateOf<DesktopPairing?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val autoplayArmed by DesktopLanAutoplay.armed.collectAsState()
    TextButton(onClick = { show = !show; payload = "" }) { Text("Local pairing preview") }
    if (!show) return
    com.nuvio.app.connect.receiver.DesktopLanReceiverPreview(controller)
    OutlinedTextField(payload, { if (it.length <= 1024) payload = it },
        label = { Text("TV pairing QR contents") }, visualTransformation = PasswordVisualTransformation())
    TextButton(enabled = payload.isNotBlank() && !busy, onClick = {
        val qr = payload
        payload = ""
        busy = true
        scope.launch {
            try {
                DesktopLanAutoplay.stop()
                pairing = withContext(Dispatchers.IO) {
                    val data = Json.parseToJsonElement(qr).jsonObject
                    require(data.getValue("v").jsonPrimitive.int == 1)
                    val octets = data.getValue("host").jsonPrimitive.content.split('.')
                    require(octets.size == 4)
                    val address = InetAddress.getByAddress(octets.map {
                        require(it.length in 1..3 && it.all { c -> c in '0'..'9' })
                        it.toInt().also { n -> require(n in 0..255) }.toByte()
                    }.toByteArray())
                    val port = data.getValue("port").jsonPrimitive.int
                    val pin = data.getValue("pin").jsonPrimitive.content
                    val secret = data.getValue("secret").jsonPrimitive.content
                    require(secret.length == 43)
                    DesktopLanConnectClient.connect(address, port, pin).use { client ->
                        val reply = client.exchange("pair", buildJsonObject { put("secret", secret) })
                        DesktopPairing(address, port, pin, reply.getValue("controllerId").jsonPrimitive.content,
                            reply.getValue("token").jsonPrimitive.content)
                    }
                }
                status = "TV paired for this Connect window."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "Could not pair with the TV on this network."
            } finally {
                busy = false
            }
        }
    }) { Text("Pair TV") }
    fun sendToTv(togglePlayback: Boolean) {
        val saved = pairing ?: return
        busy = true
        scope.launch {
            try {
                status = withContext(Dispatchers.IO) {
                    fun control(client: DesktopLanConnectClient): String {
                        val current = client.exchange("state", buildJsonObject {}).get("current") as? JsonObject
                        if (togglePlayback && current != null) {
                            val paused = when (current.getValue("state").jsonPrimitive.content) {
                                "playing" -> true
                                "paused" -> false
                                else -> return "Playback is not ready to pause or resume."
                            }
                            val reply = client.exchange("setPaused", buildJsonObject {
                                put("sessionId", current.getValue("sessionId"))
                                put("itemId", current.getValue("itemId"))
                                put("paused", paused)
                            })
                            return if (reply["status"]?.jsonPrimitive?.content == "applied") {
                                if (paused) "Pause sent to the TV." else "Resume sent to the TV."
                            } else "The TV declined the playback command."
                        }
                        return current?.get("state")?.jsonPrimitive?.content?.let { "TV playback is $it." }
                            ?: "TV connected. No local playback is active."
                    }
                    DesktopLanAutoplay.withClient(saved.id, ::control) ?: saved.connect().use(::control)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "The paired TV is unavailable on this network."
            } finally {
                busy = false
            }
        }
    }
    TextButton(enabled = pairing != null && !busy, onClick = { sendToTv(false) }) { Text("Check paired TV") }
    TextButton(enabled = pairing != null && !busy, onClick = { sendToTv(true) }) { Text("Play or pause TV") }
    fun sendHandoff(autoplay: Boolean) {
        val saved = pairing ?: return
        busy = true
        scope.launch {
            try {
                DesktopLanAutoplay.stop()
                var armed = false
                controller.handoffCurrentStreamLocally { playback, source ->
                    armed = withContext(Dispatchers.IO) { sendDesktopLanHandoff(saved, playback, source, autoplay) }
                }
                status = when {
                    armed -> "The TV confirmed playback and autoplay."
                    autoplay -> "The TV confirmed playback. Autoplay is unavailable for this handoff."
                    else -> "The TV confirmed playback."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "The TV could not confirm this local handoff."
            } finally {
                busy = false
            }
        }
    }
    TextButton(enabled = pairing != null && !busy, onClick = { sendHandoff(false) }) {
        Text("Send current stream locally")
    }
    TextButton(enabled = pairing != null && !busy, onClick = { sendHandoff(true) }) {
        Text("Send episode with autoplay")
    }
    if (autoplayArmed) {
        TextButton(enabled = !busy, onClick = { scope.launch { DesktopLanAutoplay.stop() } }) {
            Text("Cancel TV autoplay")
        }
    }
    status?.let { Text(it) }
}

private suspend fun sendDesktopLanHandoff(
    saved: DesktopPairing,
    playback: ConnectLocalPlayback,
    source: ConnectMediaSource,
    autoplay: Boolean
): Boolean {
    require(source.headers.isEmpty())
    val content = requireNotNull(playback.content)
    val type = when (content.kind) {
        "movie" -> "movie"
        "episode" -> "series"
        "live" -> "live"
        else -> error("Unsupported local handoff content")
    }
    val client = saved.connect()
    try {
        val opened = client.exchange("openItem", buildJsonObject {
            put("title", playback.title ?: "RoosterTV")
            put("contentType", type)
            put("contentId", requireNotNull(if (type == "live") content.stationId else content.catalogId))
            put("streamUrl", source.url)
            put("positionMs", if (type == "live") 0L else playback.positionMs.coerceAtLeast(0))
            content.videoId?.let { put("videoId", it) }
            content.season?.let { put("season", it) }
            content.episode?.let { put("episode", it) }
        })
        check(opened["status"]?.jsonPrimitive?.content == "opening")
        val session = opened.getValue("sessionId").jsonPrimitive.content
        val item = opened.getValue("itemId").jsonPrimitive.content
        repeat(40) {
            kotlinx.coroutines.delay(250)
            val current = client.exchange("state", buildJsonObject {})["current"] as? JsonObject ?: return@repeat
            if (current["sessionId"]?.jsonPrimitive?.content == session && current["itemId"]?.jsonPrimitive?.content == item) {
                check(current["state"]?.jsonPrimitive?.content != "error")
                if (current["firstFrame"]?.jsonPrimitive?.booleanOrNull == true) {
                    if (!autoplay || type != "series") return false
                    val armed = try {
                        client.exchange("armNext", buildJsonObject {
                            put("sessionId", session)
                            put("itemId", item)
                        })["status"]?.jsonPrimitive?.content == "applied"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    return armed && DesktopLanAutoplay.keep(client, saved.id, session)
                }
            }
        }
        error("The TV did not confirm playback")
    } finally {
        if (!DesktopLanAutoplay.owns(client)) runCatching { client.close() }
    }
}

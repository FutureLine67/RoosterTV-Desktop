package com.nuvio.app.connect.receiver

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.Inet4Address

@Composable
internal fun DesktopRokuLanControllerPanel(addresses: List<Inet4Address>) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf<Inet4Address?>(null) }
    var endpoint by remember { mutableStateOf<DesktopRokuLanEndpoint?>(null) }
    var payload by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(address) {
        val selected = address ?: return@LaunchedEffect
        var current: DesktopRokuLanEndpoint? = null
        try {
            withContext(Dispatchers.IO) { current = DesktopRokuLanEndpoint(selected) }
            val server = checkNotNull(current)
            endpoint = server
            payload = server.newPairing()
            delay(120_000)
            payload = null
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = "Could not start the local Roku controller."
            address = null
        } finally {
            current?.close()
            endpoint = null
            payload = null
        }
    }

    if (address == null) {
        addresses.forEach { candidate ->
            TextButton(onClick = { status = null; address = candidate }) {
                Text("Control Roku on ${candidate.hostAddress}")
            }
        }
    } else {
        TextButton(onClick = { address = null }) { Text("Disconnect Roku controller") }
    }
    payload?.let {
        OutlinedTextField(it, {}, readOnly = true, maxLines = 3, label = { Text("Pairing payload for Roku") })
    }

    fun control(toggle: Boolean) {
        val server = endpoint ?: return
        busy = true
        scope.launch {
            try {
                val reply = requestRokuLanAction(server, buildJsonObject { put("type", "state") })
                val current = reply["current"] as? JsonObject
                val playback = current?.get("state")?.jsonPrimitive?.content
                if (current != null && toggle && playback in setOf("playing", "paused")) {
                    val result = requestRokuLanAction(server, buildJsonObject {
                        put("type", "setPaused")
                        put("body", buildJsonObject {
                            put("sessionId", current.getValue("sessionId"))
                            put("itemId", current.getValue("itemId"))
                            put("paused", playback == "playing")
                        })
                    })
                    status = if (result["status"]?.jsonPrimitive?.content == "applied") {
                        "Command sent to Roku."
                    } else "Roku declined the command."
                } else {
                    status = playback?.let { "Roku playback is $it." } ?: "Roku is not playing an item."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "The paired Roku did not respond."
            } finally {
                busy = false
            }
        }
    }
    if (endpoint != null) {
        TextButton(enabled = !busy, onClick = { control(false) }) { Text("Check Roku playback") }
        TextButton(enabled = !busy, onClick = { control(true) }) { Text("Play or pause Roku") }
    }
    status?.let { Text(it) }
}

private suspend fun requestRokuLanAction(server: DesktopRokuLanEndpoint, command: JsonObject): JsonObject {
    check(server.enqueue(command))
    repeat(40) {
        delay(200)
        server.takeResult()?.let { return it }
    }
    error("Roku did not reply")
}

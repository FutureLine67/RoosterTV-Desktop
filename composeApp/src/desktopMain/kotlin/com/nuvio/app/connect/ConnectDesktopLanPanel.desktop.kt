package com.nuvio.app.connect

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.nuvio.app.connect.receiver.DesktopLanConnectIdentity
import com.nuvio.app.connect.receiver.DesktopRokuLanEndpoint
import com.nuvio.app.connect.receiver.identifyDesktopReverseReceiver
import com.nuvio.app.connect.receiver.pairDesktopWithRoku
import com.nuvio.app.connect.receiver.pairDesktopReverseAccount
import com.nuvio.app.connect.receiver.requestDesktopRokuCommand
import com.nuvio.app.connect.receiver.verifyDesktopReverseAccount
import com.nuvio.app.connect.receiver.verifyDesktopRokuAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.security.MessageDigest
import java.security.Signature

private class DesktopPairing(
    val address: InetAddress,
    val port: Int,
    val pin: String,
    val id: String? = null,
    val token: String? = null
)

@Composable
internal actual fun ConnectDesktopLanPanel(controller: ConnectController) {
    val scope = rememberCoroutineScope()
    var payload by remember { mutableStateOf("") }
    var receivers by remember { mutableStateOf(emptyList<DesktopLanReceiver>()) }
    var accountDevices by remember { mutableStateOf(emptySet<DesktopLanReceiver>()) }
    var selected by remember { mutableStateOf<DesktopLanReceiver?>(null) }
    var searching by remember { mutableStateOf(false) }
    var roku by remember { mutableStateOf<DesktopRokuLanEndpoint?>(null) }
    var reverseAccount by remember { mutableStateOf<Pair<DesktopLanReceiver, String>?>(null) }
    var pairing by remember { mutableStateOf<DesktopPairing?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var findAddress by remember { mutableStateOf<String?>(null) }
    var autoplaySession by remember(pairing, reverseAccount ?: roku) { mutableStateOf<String?>(null) }
    DisposableEffect(roku) {
        val endpoint = roku
        onDispose { endpoint?.close() }
    }
    suspend fun authenticateDevice(
        device: DesktopLanReceiver, issued: DesktopLanAccount.Identity? = null,
        rokuProof: DesktopLanAccount.RokuIdentity? = null,
    ): Pair<DesktopPairing?, DesktopRokuLanEndpoint?> = withContext(Dispatchers.IO) {
        if (device.supportsRokuAccount) {
            val account = rokuProof ?: requireNotNull(DesktopLanAccount.rokuIdentity())
            return@withContext null to pairDesktopReverseAccount(device, roku = account)
        }
        if (device.supportsReverseAccount) {
            val account = issued ?: requireNotNull(DesktopLanAccount.issue(DesktopLanConnectIdentity.value.publicKey))
            return@withContext null to pairDesktopReverseAccount(device, account)
        }
        val candidate = DesktopPairing(device.endpoint.address, device.endpoint.port, requireNotNull(device.pin))
        DesktopLanConnectClient.connect(candidate.address, candidate.port, candidate.pin).use { client ->
            authenticateDesktopReceiver(client, candidate, issued)
        }
        candidate to null
    }

    suspend fun currentReverseEndpoint(): DesktopRokuLanEndpoint? {
        val current = roku ?: return null
        val account = reverseAccount
        if (account != null) check(DesktopLanAccount.signedInUserId() == account.second)
        if (current.isConnected()) return current
        val (device, userId) = checkNotNull(account) { "Enter the TV's guest code again to reconnect." }
        current.close()
        val replacement = checkNotNull(authenticateDevice(device).second)
        if (DesktopLanAccount.signedInUserId() != userId) {
            replacement.close()
            error("The signed-in account changed.")
        }
        roku = replacement
        return replacement
    }

    fun refresh() {
        if (searching || busy) return
        searching = true
        val accountUserId = DesktopLanAccount.signedInUserId()
        if (reverseAccount?.second?.let { it != accountUserId } == true ||
            (reverseAccount == null && roku?.isConnected() == false)
        ) {
            roku?.close()
            roku = null
            reverseAccount = null
        }
        val tryAutomaticConnection = pairing == null && roku == null && accountUserId != null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val identity = DesktopLanConnectIdentity.value
                    val devices = discoverDesktopLanReceivers().filterNot { it.pin == identity.publicKeyPin }
                    val local = if (devices.any { it.pin != null || it.supportsReverseAccount }) {
                        runCatching { DesktopLanAccount.issue(identity.publicKey) }.getOrNull()
                    } else null
                    val rokuProof = if (devices.any { it.supportsRokuAccount }) {
                        runCatching { DesktopLanAccount.rokuIdentity() }.getOrNull()
                    } else null
                    val own = devices.filter { device ->
                        runCatching {
                            if (device.supportsRokuAccount) {
                                require(verifyDesktopRokuAccount(device, requireNotNull(rokuProof)))
                            } else if (device.supportsReverseAccount) {
                                require(verifyDesktopReverseAccount(device, requireNotNull(local)))
                            } else {
                                val pin = requireNotNull(device.pin)
                                DesktopLanConnectClient.connect(device.endpoint.address, device.endpoint.port, pin).use { client ->
                                    checkDesktopAccountReceiver(client, pin, requireNotNull(local))
                                }
                            }
                        }.isSuccess
                    }.toSet()
                    val automatic = if (!tryAutomaticConnection) null else own.firstNotNullOfOrNull { device ->
                        try {
                            device to authenticateDevice(device, local, rokuProof)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    Triple(devices, own, automatic)
                }
                receivers = result.first
                accountDevices = result.second
                result.third?.let { (device, connection) ->
                    val (direct, reverse) = connection
                    if (!busy && pairing == null && roku == null &&
                        accountUserId != null && DesktopLanAccount.signedInUserId() == accountUserId
                    ) {
                        reverseAccount = reverse?.let { device to accountUserId }
                        pairing = direct
                        roku = reverse
                    } else {
                        reverse?.close()
                    }
                }
            } finally {
                searching = false
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    Text("TVs on your local network")
    if (searching) Text("Looking for RoosterTV devices…")
    else if (receivers.isEmpty()) Text("No nearby RoosterTV receivers found.")
    if (accountDevices.isNotEmpty()) {
        Text("On your account")
        accountDevices.forEach { device ->
            TextButton(onClick = {
                busy = true
                scope.launch {
                    try {
                        if (device.supportsReverseAccount || device.supportsRokuAccount) {
                            roku?.close()
                            roku = null
                        }
                        val userId = checkNotNull(DesktopLanAccount.signedInUserId())
                        val (direct, reverse) = authenticateDevice(device)
                        if (DesktopLanAccount.signedInUserId() != userId) {
                            reverse?.close()
                            error("The signed-in account changed.")
                        }
                        reverseAccount = reverse?.let { device to userId }
                        roku = reverse
                        pairing = direct
                        status = device.name
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        status = "Could not connect to ${device.name} on this network."
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy && !searching) { Text(device.name) }
        }
    }
    val otherDevices = receivers.filterNot { it in accountDevices }
    if (otherDevices.isNotEmpty()) {
        Text("Other devices")
        otherDevices.forEach { device ->
            TextButton(onClick = { selected = device; payload = "" }, enabled = !busy) { Text(device.name) }
        }
    }
    TextButton(onClick = { refresh() }, enabled = !searching) { Text("Refresh") }
    if (!searching && receivers.isEmpty()) {
        TextButton(onClick = { findAddress = "" }, enabled = !busy) { Text("Find by local address") }
    }
    findAddress?.let { address ->
        AlertDialog(
            onDismissRequest = { findAddress = null },
            title = { Text("Find TV by local address") },
            text = {
                OutlinedTextField(address, { if (it.length <= 15) findAddress = it },
                    label = { Text("TV local IP address") }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = address.isNotBlank() && !busy, onClick = {
                    findAddress = null
                    busy = true
                    scope.launch {
                        try {
                            val (device, onAccount) = withContext(Dispatchers.IO) {
                                val target = identifyDesktopReverseReceiver(address)
                                val verified = when {
                                    target.supportsRokuAccount -> DesktopLanAccount.rokuIdentity()
                                        ?.let { runCatching { verifyDesktopRokuAccount(target, it) }.getOrDefault(false) } ?: false
                                    target.supportsReverseAccount -> DesktopLanAccount.issue(DesktopLanConnectIdentity.value.publicKey)
                                        ?.let { runCatching { verifyDesktopReverseAccount(target, it) }.getOrDefault(false) } ?: false
                                    else -> false
                                }
                                target to verified
                            }
                            receivers = receivers.filterNot { it.endpoint == device.endpoint } + device
                            accountDevices = accountDevices.filterNot { it.endpoint == device.endpoint }.toSet()
                            if (onAccount) {
                                accountDevices = accountDevices + device
                                roku?.close()
                                roku = null
                                val userId = checkNotNull(DesktopLanAccount.signedInUserId())
                                val (direct, reverse) = authenticateDevice(device)
                                if (DesktopLanAccount.signedInUserId() != userId) {
                                    reverse?.close()
                                    error("The signed-in account changed.")
                                }
                                reverseAccount = reverse?.let { device to userId }
                                pairing = direct
                                roku = reverse
                                status = device.name
                            } else {
                                selected = device
                                payload = ""
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "Could not connect to RoosterTV at that local address."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Find TV") }
            },
            dismissButton = { TextButton(onClick = { findAddress = null }) { Text("Cancel") } },
        )
    }
    com.nuvio.app.connect.receiver.DesktopLanReceiverPreview()
    fun pairTv(target: DesktopLanReceiver?) {
        val qr = payload
        payload = ""
        busy = true
        scope.launch {
            try {
                if (target?.transport == "roku-https-poll") {
                    roku?.close()
                    roku = null
                    roku = pairDesktopWithRoku(target, qr)
                    pairing = null
                } else {
                    pairing = withContext(Dispatchers.IO) {
                        val (address, port, pin, secret) = readGuestPairingCode(qr)
                        if (target != null) {
                            require(target.endpoint.address == address && target.endpoint.port == port)
                            require(target.pin == null || target.pin == pin)
                        }
                        DesktopLanConnectClient.connect(address, port, pin).use { client ->
                            val reply = client.exchange("pair", buildJsonObject { put("secret", secret) })
                            DesktopPairing(address, port, pin, reply.getValue("controllerId").jsonPrimitive.content,
                                reply.getValue("token").jsonPrimitive.content)
                        }
                    }
                    roku = null
                }
                reverseAccount = null
                selected = null
                status = "TV paired for this Connect window."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "Could not pair with the TV on this network."
            } finally {
                busy = false
            }
        }
    }
    selected?.let { device ->
        AlertDialog(
            onDismissRequest = { if (!busy) selected = null },
            title = { Text("Pair with ${device.name}") },
            text = {
                OutlinedTextField(payload, { if (it.length <= 1024) payload = it },
                    label = { Text("Code shown on the TV") }, visualTransformation = PasswordVisualTransformation())
            },
            confirmButton = {
                TextButton(enabled = payload.isNotBlank() && !busy, onClick = { pairTv(device) }) { Text("Connect") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { selected = null }) { Text("Cancel") }
            },
        )
    }
    if (selected == null) {
        OutlinedTextField(payload, { if (it.length <= 1024) payload = it },
            label = { Text("Guest TV code") }, visualTransformation = PasswordVisualTransformation())
        TextButton(enabled = payload.isNotBlank() && !busy, onClick = { pairTv(null) }) { Text("Connect with code") }
    }
    fun sendToTv(togglePlayback: Boolean = false, seekOffsetMs: Long = 0, stopPlayback: Boolean = false) {
        val saved = pairing
        if (saved == null && roku == null) return
        busy = true
        scope.launch {
            try {
                val pairedRoku = currentReverseEndpoint()
                status = withContext(Dispatchers.IO) {
                    withDesktopRemote(saved, pairedRoku) { command ->
                        val current = command("state", buildJsonObject {}).get("current") as? JsonObject
                        if (current == null) return@withDesktopRemote "TV connected. No local playback is active."
                        if (stopPlayback) {
                            val reply = command("stop", buildJsonObject {
                                put("sessionId", current.getValue("sessionId"))
                                put("itemId", current.getValue("itemId"))
                            })
                            return@withDesktopRemote if (reply["status"]?.jsonPrimitive?.content == "applied") {
                                "Stop sent to the TV."
                            } else "The TV declined the stop command."
                        }
                        if (seekOffsetMs != 0L) {
                            val position = current["positionMs"]?.jsonPrimitive?.content?.toLongOrNull()
                            val duration = current["durationMs"]?.jsonPrimitive?.content?.toLongOrNull()
                            if (current["live"]?.jsonPrimitive?.content == "true" ||
                                position == null || duration == null || position !in 0L..duration
                            ) return@withDesktopRemote "This playback cannot be skipped."
                            val reply = command("seekTo", buildJsonObject {
                                put("sessionId", current.getValue("sessionId"))
                                put("itemId", current.getValue("itemId"))
                                put("positionMs", position + seekOffsetMs.coerceIn(-position, duration - position))
                            })
                            return@withDesktopRemote if (reply["status"]?.jsonPrimitive?.content == "applied") {
                                "Seek sent to the TV."
                            } else "The TV declined the seek command."
                        }
                        if (togglePlayback) {
                            val paused = when (current.getValue("state").jsonPrimitive.content) {
                                "playing" -> true
                                "paused" -> false
                                else -> return@withDesktopRemote "Playback is not ready to pause or resume."
                            }
                            val reply = command("setPaused", buildJsonObject {
                                put("sessionId", current.getValue("sessionId"))
                                put("itemId", current.getValue("itemId"))
                                put("paused", paused)
                            })
                            return@withDesktopRemote if (reply["status"]?.jsonPrimitive?.content == "applied") {
                                if (paused) "Pause sent to the TV." else "Resume sent to the TV."
                            } else "The TV declined the playback command."
                        }
                        current["state"]?.jsonPrimitive?.content?.let { "TV playback is $it." }
                            ?: "TV connected."
                    }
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
    val canSend = (pairing != null || roku != null) && !busy
    TextButton(enabled = canSend, onClick = { sendToTv() }) { Text("Check paired TV") }
    TextButton(enabled = canSend, onClick = { sendToTv(togglePlayback = true) }) { Text("Play or pause TV") }
    TextButton(enabled = canSend, onClick = { sendToTv(seekOffsetMs = -10_000L) }) { Text("Back 10 seconds") }
    TextButton(enabled = canSend, onClick = { sendToTv(seekOffsetMs = 10_000L) }) { Text("Forward 10 seconds") }
    TextButton(enabled = canSend, onClick = { sendToTv(stopPlayback = true) }) { Text("Stop TV playback") }
    fun sendStream(autoplay: Boolean) {
        val saved = pairing
        busy = true
        scope.launch {
            try {
                val pairedRoku = currentReverseEndpoint()
                var armed: String? = null
                controller.handoffCurrentStreamLocally { playback, source ->
                    armed = withContext(Dispatchers.IO) {
                        sendDesktopLanHandoff(saved, pairedRoku, playback, source, autoplay)
                    }
                }
                autoplaySession = armed
                status = when {
                    armed != null -> "The TV confirmed playback and autoplay."
                    autoplay -> "The TV confirmed playback. Autoplay was unavailable for this handoff."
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
    TextButton(enabled = canSend, onClick = { sendStream(false) }) { Text("Send current stream locally") }
    TextButton(enabled = canSend, onClick = { sendStream(true) }) { Text("Send episode with autoplay") }
    autoplaySession?.let { armed ->
        TextButton(enabled = canSend, onClick = {
            val saved = pairing
            busy = true
            scope.launch {
                try {
                    val pairedRoku = currentReverseEndpoint()
                    val reply = withContext(Dispatchers.IO) {
                        withDesktopRemote(saved, pairedRoku) { command ->
                            val current = command("state", buildJsonObject {})["current"] as? JsonObject
                            if (current?.get("sessionId")?.jsonPrimitive?.content != armed) {
                                return@withDesktopRemote null
                            }
                            command("cancelNext", buildJsonObject {
                                put("sessionId", armed)
                                put("itemId", current.getValue("itemId"))
                            })
                        }
                    }
                    if (reply == null || reply["status"]?.jsonPrimitive?.content == "applied") {
                        autoplaySession = null
                    }
                    status = when {
                        reply == null -> "This handoff is no longer playing."
                        autoplaySession == null -> "TV autoplay canceled."
                        else -> "The TV declined the autoplay change."
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "The paired TV is unavailable on this network."
                } finally {
                    busy = false
                }
            }
        }) { Text("Cancel TV autoplay") }
    }
    status?.let { Text(it) }
}

private fun checkDesktopAccountReceiver(
    client: DesktopLanConnectClient, pin: String, account: DesktopLanAccount.Identity
): ByteArray {
    val identity = client.exchange("accountIdentity", buildJsonObject {})
    val receiver = DesktopLanAccount.verify(identity.getValue("credential").jsonPrimitive.content)
    val receiverPin = DesktopLanAccount.encode(MessageDigest.getInstance("SHA-256").digest(receiver.key.encoded))
    require(receiverPin == pin && receiver.subject == account.credential.subject && account.isCurrent())
    val nonce = DesktopLanAccount.decode(identity.getValue("nonce").jsonPrimitive.content)
    require(nonce.size == 32)
    return DesktopLanAccount.transcript(nonce, receiver.key)
}

private suspend fun authenticateDesktopReceiver(
    client: DesktopLanConnectClient,
    saved: DesktopPairing,
    issuedAccount: DesktopLanAccount.Identity? = null,
) {
    if (saved.id != null && saved.token != null) {
        val auth = client.exchange("authenticate", buildJsonObject {
            put("controllerId", saved.id)
            put("token", saved.token)
        })
        require(auth.getValue("controllerId").jsonPrimitive.content == saved.id)
        return
    }
    val identity = DesktopLanConnectIdentity.value
    val account = issuedAccount ?: requireNotNull(DesktopLanAccount.issue(identity.publicKey))
    val transcript = checkDesktopAccountReceiver(client, saved.pin, account)
    val proof = Signature.getInstance("SHA256withECDSAinP1363Format").run {
        initSign(identity.privateKey)
        update(transcript)
        sign()
    }
    val reply = client.exchange("authenticateAccount", buildJsonObject {
        put("credential", account.token)
        put("proof", DesktopLanAccount.encode(proof))
    })
    require(reply["accountAuthenticated"]?.jsonPrimitive?.booleanOrNull == true)
}

private suspend fun <T> withDesktopRemote(
    saved: DesktopPairing?, roku: DesktopRokuLanEndpoint?,
    use: suspend (suspend (String, JsonObject) -> JsonObject) -> T,
): T {
    if (roku != null) return use { type, body -> requestDesktopRokuCommand(roku, type, body) }
    requireNotNull(saved)
    return DesktopLanConnectClient.connect(saved.address, saved.port, saved.pin).use { client ->
        authenticateDesktopReceiver(client, saved)
        use { type, body -> client.exchange(type, body) }
    }
}

private suspend fun sendDesktopLanHandoff(
    saved: DesktopPairing?,
    roku: DesktopRokuLanEndpoint?,
    playback: ConnectLocalPlayback,
    source: ConnectMediaSource,
    autoplay: Boolean,
): String? {
    require(source.headers.isEmpty())
    val content = requireNotNull(playback.content)
    val type = when (content.kind) {
        "movie" -> "movie"
        "episode" -> "series"
        "live" -> "live"
        else -> error("Unsupported local handoff content")
    }
    return withDesktopRemote(saved, roku) { command ->
        val opened = command("openItem", buildJsonObject {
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
            val current = command("state", buildJsonObject {})["current"] as? JsonObject ?: return@repeat
            if (current["sessionId"]?.jsonPrimitive?.content == session && current["itemId"]?.jsonPrimitive?.content == item) {
                check(current["state"]?.jsonPrimitive?.content != "error")
                if (current["firstFrame"]?.jsonPrimitive?.booleanOrNull == true) {
                    if (!autoplay || type != "series") return@withDesktopRemote null
                    val armed = try {
                        command("armNext", buildJsonObject {
                            put("sessionId", session)
                            put("itemId", item)
                        })["status"]?.jsonPrimitive?.content == "applied"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    return@withDesktopRemote session.takeIf { armed }
                }
            }
        }
        error("The TV did not confirm playback")
    }
}

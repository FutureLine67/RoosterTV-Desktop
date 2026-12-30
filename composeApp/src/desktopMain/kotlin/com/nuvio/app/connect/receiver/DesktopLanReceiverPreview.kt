package com.nuvio.app.connect.receiver

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.connect.ConnectPlaybackBridge
import com.nuvio.app.connect.DesktopLanAccount
import com.nuvio.app.connect.advertiseDesktopLanReceiver
import com.nuvio.app.connect.desktopLanAddresses
import com.nuvio.app.connect.compactDesktopGuestCode
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import java.net.Inet4Address

@Composable
internal fun DesktopLanReceiverPreview() {
    var addresses by remember { mutableStateOf(emptyList<Inet4Address>()) }
    LaunchedEffect(Unit) {
        addresses = withContext(Dispatchers.IO) { desktopLanAddresses() }
    }
    if (!DesktopLanPreviewRuntime.running) {
        addresses.forEach { address ->
            TextButton(onClick = { DesktopLanPreviewRuntime.start(address) }) { Text("Receive on ${address.hostAddress}") }
        }
    } else {
        TextButton(onClick = DesktopLanPreviewRuntime::newGuestCode, enabled = DesktopLanPreviewRuntime.canPair) {
            Text(if (DesktopLanPreviewRuntime.payload == null) "Show guest code" else "New guest code")
        }
        TextButton(onClick = DesktopLanPreviewRuntime::stop) { Text("Stop local receiver") }
    }
    DesktopLanPreviewRuntime.payload?.let { code ->
        val compact = remember(code) { compactDesktopGuestCode(code) }
        Text("Guest TV code")
        Text(compact)
        val bitmap = remember(code) { connectPairingQrBitmap(code) }
        if (bitmap != null) Image(bitmap, "Local Connect pairing QR", Modifier.size(160.dp))
    }
    DesktopLanPreviewRuntime.error?.let { Text(it) }
}

internal object DesktopLanPreviewRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences by lazy { DesktopStorage.store("local_connect_receiver") }
    private var listener: Job? = null
    private var codeExpiry: Job? = null
    private var issueGuestCode by mutableStateOf<(() -> String)?>(null)
    val canPair get() = issueGuestCode != null
    var running by mutableStateOf(false)
        private set
    var payload by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun startIfEnabled() {
        val address = withContext(Dispatchers.IO) {
            if (preferences.getBoolean("enabled") == false) null
            else desktopLanAddresses().firstOrNull()
        }
        address?.let(::startListener)
    }

    fun stop() {
        preferences.putBoolean("enabled", false)
        shutdown()
    }

    fun shutdown() { listener?.cancel() }

    fun newGuestCode() {
        val issue = issueGuestCode ?: return
        codeExpiry?.cancel()
        payload = issue()
        codeExpiry = scope.launch {
            delay(120_000)
            payload = null
        }
    }

    fun start(address: Inet4Address) {
        preferences.putBoolean("enabled", true)
        startListener(address)
    }

    private fun startListener(address: Inet4Address) {
        if (running) return
        running = true
        error = null
        listener = scope.launch { receive(address) }
    }

    private suspend fun receive(address: Inet4Address) = kotlinx.coroutines.coroutineScope {
        val pairing = DesktopLanConnectPairing()
        var advertisement: Job? = null
        var accountIdentity: DesktopLanAccount.Identity? = null
        try {
            val identity = withContext(Dispatchers.IO) { DesktopLanConnectIdentity.value }
            listenForDesktopLanConnect(address, identity.tls, { port ->
                advertisement = launch(Dispatchers.IO) {
                    try {
                        advertiseDesktopLanReceiver(address, port, identity.publicKeyPin)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: java.io.IOException) {
                        withContext(Dispatchers.Main.immediate) {
                            error = "Local discovery is unavailable. Pair using the code."
                        }
                    }
                }
                withContext(Dispatchers.Main.immediate) {
                    issueGuestCode = { pairing.issue(address, identity.publicKeyPin) }
                }
            }, pairing::authenticate, pairing::isAuthorized, { type, body ->
                withContext(Dispatchers.Main.immediate) {
                    val controls = ConnectReceiverPlaybackBridge.localLanControls
                    val playback = ConnectPlaybackBridge.snapshot()
                    if (type == "state") buildJsonObject {
                        put("current", if (playback.content == null || controls == null) JsonNull else buildJsonObject {
                            put("sessionId", controls.sessionId)
                            put("itemId", controls.itemId)
                            put("state", if (playback.playing) "playing" else "paused")
                            put("positionMs", playback.positionMs)
                            put("durationMs", controls.localLanDurationMs())
                            put("live", playback.content.kind == "live")
                            put("firstFrame", controls.localLanPlaybackStarted())
                        })
                    } else if (type == "openItem" && !ConnectReceiverRuntime.state.value.guestGate &&
                        ConnectReceiverRuntime.state.value.activeSession == null
                    ) {
                        openDesktopLanItem(body)
                    } else buildJsonObject {
                        val status = when {
                            controls == null || body["sessionId"]?.jsonPrimitive?.content != controls.sessionId ||
                                body["itemId"]?.jsonPrimitive?.content != controls.itemId -> "stale_item"
                            type == "setPaused" -> {
                                val paused = body["paused"]?.jsonPrimitive?.booleanOrNull
                                if (paused != null && controls.setPaused(paused)) "applied" else "rejected"
                            }
                            type == "seekTo" -> {
                                val target = body["positionMs"]?.jsonPrimitive?.longOrNull
                                if (playback.content?.kind != "live" && target != null && target >= 0 && controls.seekTo(target)) "applied" else "rejected"
                            }
                            type == "stop" -> if (controls.stop()) "applied" else "rejected"
                            type == "armNext" || type == "cancelNext" -> {
                                if (controls.setLocalLanAutoplay(type == "armNext")) "applied" else "unsupported_command"
                            }
                            else -> "unsupported_command"
                        }
                        put("status", status)
                    }
                }
            }, {}, accountIdentity = {
                accountIdentity?.takeIf { it.isCurrent() } ?: DesktopLanAccount.issue(identity.publicKey).also {
                    accountIdentity = it
                }
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "The local Desktop receiver could not start."
        } finally {
            advertisement?.cancel()
            codeExpiry?.cancel()
            codeExpiry = null
            issueGuestCode = null
            pairing.revokeAll()
            payload = null
            running = false
        }
    }
}

private fun openDesktopLanItem(body: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
    val url = body["streamUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val uri = runCatching { java.net.URI(url) }.getOrNull()
    val type = body["contentType"]?.jsonPrimitive?.contentOrNull
    val content = body["contentId"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val title = body["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val position = body["positionMs"]?.jsonPrimitive?.longOrNull ?: -1
    val video = body["videoId"]?.jsonPrimitive?.contentOrNull
    val season = body["season"]?.jsonPrimitive?.intOrNull
    val episode = body["episode"]?.jsonPrimitive?.intOrNull
    if (uri?.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null ||
        type !in setOf("movie", "series", "live") || content.length !in 1..256 || title.length !in 1..256 ||
        position < 0 || (type == "live" && position != 0L) ||
        (type == "series" && (video.isNullOrBlank() || season == null || season < 0 || episode == null || episode < 1))
    ) return buildJsonObject { put("status", "unsupported_media") }

    val session = ConnectReceiverPolicy.newRequestId("lan")
    val item = ConnectReceiverPolicy.newRequestId("item")
    val accepted = ConnectReceiverPlaybackBridge.requestOpen(ConnectLaunchSpec(
        sessionId = session, itemId = item, title = title, streamUrl = url, headers = emptyMap(),
        contentType = type, contentId = content, videoId = video, season = season, episode = episode,
        startPositionMs = position, loadSavedProgress = false, isGuest = false, isLocal = true,
        profileId = null, nextRef = null, nextContentJson = null, useLocalControl = true
    ))
    return buildJsonObject {
        put("status", if (accepted) "opening" else "receiver_busy")
        put("sessionId", session)
        put("itemId", item)
    }
}

package com.nuvio.app.connect.receiver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.connect.ConnectLocalPairing
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Desktop entry for the Rooster TV Connect receiver. The status button sits on the app chrome;
 * the dialog shows receiver state, guest pairing code, connected devices and the active session.
 * A global approval prompt and the neutral guest gate are mounted separately.
 */
@Composable
fun ConnectReceiverHost(
    modifier: Modifier = Modifier,
    showButton: Boolean = true,
) {
    val state by ConnectReceiverRuntime.state.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var panelVisible by remember { mutableStateOf(false) }

    val incoming by ConnectLocalPairing.incomingRequest.collectAsStateWithLifecycle()
    LaunchedEffect(incoming) {
        if (incoming) panelVisible = true
    }
    LaunchedEffect(state.connectedDevices) {
        if (state.connectedDevices.any { it.platform == "guest" }) ConnectLocalPairing.clearIncomingRequest()
    }
    LaunchedEffect(Unit) {
        ConnectReceiverRuntime.setForeground(true)
    }
    DisposableEffect(Unit) {
        onDispose { ConnectReceiverRuntime.setForeground(false) }
    }

    if (showButton) {
        Box(modifier = modifier.padding(top = 6.dp, end = 74.dp)) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = "Rooster TV Connect receiver",
                    modifier = Modifier.size(18.dp),
                    tint = when (state.presence) {
                        ConnectPresence.READY -> Color(0xFF4CC76A)
                        ConnectPresence.CONNECTING -> Color(0xFFFFC24B)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                TextButton(onClick = { panelVisible = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                    Text(
                        text = "TV: ${connectPresenceLabel(state.presence)}",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (panelVisible) {
        Dialog(onDismissRequest = { panelVisible = false }) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Rooster TV Connect receiver", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "${state.receiverName} \u00b7 ${connectPresenceLabel(state.presence)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        TextButton(onClick = { panelVisible = false }) { Text("Close") }
                    }

                    if (incoming && state.challenge != null) {
                        Text(
                            "A remote wants to connect. Enter this code on the remote to finish connecting.",
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (state.updateRequired) {
                        Text("Update Rooster TV to use this TV.")
                    }
                    state.lastError?.let { message ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                            TextButton(onClick = { ConnectReceiverRuntime.retry() }) { Text("Retry") }
                            TextButton(onClick = { ConnectReceiverRuntime.dismissMessage() }) { Text("Dismiss") }
                        }
                    }

                    if (state.guestGate) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Guest", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Choose a profile on this TV to return to household viewing.")
                                OutlinedButton(onClick = { scope.launch { chooseLocalProfile() } }) { Text("Choose profile") }
                            }
                        }
                    }

                    state.activeSession?.let { session ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Now on this PC", style = MaterialTheme.typography.labelMedium)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    ConnectSessionArtwork(session)
                                    Column {
                                        Text(session.title, fontWeight = FontWeight.Medium)
                                        Text(
                                            "${session.state.replaceFirstChar { it.uppercase() }} \u00b7 ${formatConnectTime(session.positionMs)}",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                                if (session.isGuest) {
                                    Text("Guest: ${state.guestName ?: "Guest"}", style = MaterialTheme.typography.bodySmall)
                                    OutlinedButton(onClick = { ConnectReceiverRuntime.endGuestSession() }) { Text("End guest session") }
                                } else if (state.guestName != null) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Guest: ${state.guestName}", modifier = Modifier.weight(1f))
                                        OutlinedButton(onClick = { ConnectReceiverRuntime.endGuestSession() }) { Text("End guest session") }
                                    }
                                }
                                OutlinedButton(onClick = {
                                    ConnectReceiverRuntime.coordinator.endPlayback(
                                        sessionId = session.sessionId,
                                        itemId = session.itemId,
                                        reason = "stopped",
                                        positionMs = session.positionMs,
                                        durationMs = session.durationMs,
                                        state = "paused",
                                    )
                                }) { Text("Stop playback") }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (state.accountConnected) "Signed in \u00b7 this PC appears on account phones"
                                else "Guest access only \u00b7 sign in on this PC to appear on account phones",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            ReceiverChallengeSection(state)
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Connected devices", fontWeight = FontWeight.Medium)
                            if (state.connectedDevices.isEmpty()) {
                                Text(
                                    "Phones on the same account appear here automatically. Guests use the code above.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                state.connectedDevices.forEach { device ->
                                    Text("${device.name} \u00b7 ${device.platform} \u00b7 ${device.status}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiverChallengeSection(state: ConnectUiState) {
    val challenge = state.challenge
    if (challenge == null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Pair a guest", fontWeight = FontWeight.Medium)
            Text(
                "A guest enters this code on their phone. Their own account stays on the phone.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { ConnectReceiverRuntime.requestPairingCode() }) { Text("Pair a guest") }
        }
        return
    }
    var nowTick by remember { mutableLongStateOf(ConnectReceiverPlatform.elapsedRealtimeMs()) }
    LaunchedEffect(challenge.challengeId) {
        while (true) {
            delay(250)
            nowTick = ConnectReceiverPlatform.elapsedRealtimeMs()
        }
    }
    val remaining = if (challenge.localExpiresAtElapsedMs > 0L) {
        (challenge.localExpiresAtElapsedMs - nowTick).coerceAtLeast(0L)
    } else {
        ConnectReceiverPolicy.remainingMs(challenge.expiresAtMs, challenge.issuedAtServerMs)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Pair a guest", fontWeight = FontWeight.Medium)
        if (remaining <= 0L) {
            Text("This code expired. Make a fresh code.", style = MaterialTheme.typography.bodySmall)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                challenge.codeGroups.forEach { group ->
                    Box(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = group,
                            style = MaterialTheme.typography.headlineSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Text("Expires in ${formatHintCountdown(remaining)}", style = MaterialTheme.typography.bodyMedium)
            }
            Text("Enter this 8-digit code on the phone or remote: Rooster TV Connect \u2192 Connect with code.", style = MaterialTheme.typography.bodySmall)
            val qr = remember(challenge.qrPayload) {
                challenge.qrPayload?.let(::connectPairingQrBitmap)
            }
            qr?.let { bitmap ->
                Text("Or scan with the Rooster TV phone app", style = MaterialTheme.typography.bodySmall)
                Image(
                    bitmap = bitmap,
                    contentDescription = "Pair this TV with Rooster TV Connect",
                    modifier = Modifier.size(180.dp)
                        .background(Color.White, RoundedCornerShape(8.dp))
                        .padding(6.dp),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { ConnectReceiverRuntime.requestPairingCode() }) { Text("New code") }
            OutlinedButton(onClick = { ConnectReceiverRuntime.cancelPairingCode() }) { Text("Cancel") }
        }
    }
}

/** Global local-consent prompt. Remote keys never approve; only a local click does. */
@Composable
fun ConnectReceiverPromptHost() {
    val state by ConnectReceiverRuntime.state.collectAsStateWithLifecycle()
    val prompt = state.prompt ?: return
    Dialog(onDismissRequest = {}) {
        Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 4.dp, modifier = Modifier.width(480.dp)) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(prompt.purposeLabel, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                prompt.title?.let { Text(it) }
                prompt.requesterLabel?.let { label ->
                    Text(
                        "From: $label" + if (prompt.hasCurrentPlayback) " \u00b7 current program keeps playing" else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (prompt.purpose == "hostSource") {
                    Text(
                        "Access is for this item only. Viewing history stays with the guest.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    prompt.scope?.let { Text("Scope: ${if (it == "tv_source") "TV source" else "Stream"}", style = MaterialTheme.typography.bodySmall) }
                }
                if (prompt.purpose == "profileUnlock") {
                    Text(
                        "Enter this profile's PIN on the PC profile screen to approve. PIN digits are never sent to the phone.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!state.promptArmed) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Preparing local confirmation\u2026", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { ConnectReceiverRuntime.decline(prompt, localInputFresh = true) },
                        enabled = state.promptArmed,
                    ) { Text(if (prompt.purpose == "replacePlayback") "Keep watching" else "Decline") }
                    if (prompt.purpose != "profileUnlock") {
                        Button(
                            onClick = { ConnectReceiverRuntime.approve(prompt, localInputFresh = true) },
                            enabled = state.promptArmed,
                        ) { Text(if (prompt.purpose == "hostSource") "Allow for this item" else "Allow") }
                    }
                }
            }
        }
    }
}

/**
 * Compact receiver controls shown inside the Rooster TV Connect sheet, next to the remote.
 * The same PC can be controlled by its own remote or by another phone with this code.
 */
@Composable
fun ConnectReceiverInlineSection() {
    NativeReceiverPanel()
    val state by ConnectReceiverRuntime.state.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("This PC as receiver", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${state.receiverName} \u00b7 ${connectPresenceLabel(state.presence)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (state.lastError != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.lastError.orEmpty(), color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { ConnectReceiverRuntime.retry() }) { Text("Retry") }
                }
            }
            if (state.activeSession != null) {
                val session = state.activeSession!!
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConnectSessionArtwork(session)
                    Column {
                        Text(session.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("${session.state} \u00b7 ${formatConnectTime(session.positionMs)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        ConnectReceiverRuntime.coordinator.endPlayback(
                            sessionId = session.sessionId,
                            itemId = session.itemId,
                            reason = "stopped",
                            positionMs = session.positionMs,
                            durationMs = session.durationMs,
                            state = "paused",
                        )
                    }) { Text("Stop playback") }
                    if (session.isGuest) {
                        OutlinedButton(onClick = { ConnectReceiverRuntime.endGuestSession() }) { Text("End guest session") }
                    }
                }
            }
            if (state.guestGate) {
                Text("Guest mode: choose a profile to return to household viewing.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { scope.launch { chooseLocalProfile() } }) { Text("Choose profile") }
            }
            Text(
                if (state.accountConnected) "Signed in \u00b7 this PC appears on account phones"
                else "Guest access only \u00b7 sign in on this PC to appear on account phones",
                style = MaterialTheme.typography.bodySmall,
            )
            ReceiverChallengeSection(state)
            if (state.connectedDevices.isNotEmpty()) {
                Text(
                    "Connected: " + state.connectedDevices.joinToString(", ") { "${it.name} (${it.platform})" },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/**
 * Neutral guest gate shown after guest playback ends. It stays until a person deliberately picks
 * a local profile on this PC.
 */
@Composable
fun ConnectReceiverGuestGate(onPlayerRoute: Boolean) {
    val state by ConnectReceiverRuntime.state.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val activeSession = state.activeSession
    val show = ConnectNextRules.shouldShowGuestGate(
        guestGate = state.guestGate,
        guestSessionActive = activeSession?.isGuest == true,
        onConnectPlayerRoute = onPlayerRoute,
    )
    if (!show) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 2.dp, modifier = Modifier.width(460.dp)) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Guest", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                state.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text(
                    "Choose a profile on this PC to return to household viewing.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = {
                    scope.launch {
                        chooseLocalProfile()
                        ConnectReceiverRuntime.chooseProfile()
                    }
                }) { Text("Choose profile") }
                if (state.challenge == null) {
                    OutlinedButton(onClick = { ConnectReceiverRuntime.requestPairingCode() }) { Text("Pair a guest") }
                } else {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        ReceiverChallengeSection(state)
                    }
                }
            }
        }
    }
}

private suspend fun chooseLocalProfile() {
    val profiles = ProfileRepository.state.value.profiles
    val target = profiles.firstOrNull { !it.pinEnabled } ?: profiles.firstOrNull()
    if (target != null) {
        try {
            ProfileRepository.switchToProfile(target.profileIndex)
        } catch (_: Throwable) {
        }
    }
}

private fun connectPresenceLabel(presence: ConnectPresence): String = when (presence) {
    ConnectPresence.READY -> "Ready"
    ConnectPresence.CONNECTING -> "Connecting\u2026"
    ConnectPresence.STALE -> "Stale"
    ConnectPresence.OFFLINE -> "Offline"
    ConnectPresence.BACKGROUND -> "Standby"
    ConnectPresence.ERROR -> "Error"
}

private fun formatHintCountdown(remainingMs: Long): String {
    val totalSeconds = (remainingMs / 1000L).coerceAtLeast(0L)
    return "${totalSeconds / 60L}:${(totalSeconds % 60L).toString().padStart(2, '0')}"
}

@Composable
private fun ConnectSessionArtwork(session: ConnectActiveSession) {
    Box(
        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color(0xFFFF7A18))
        session.artworkUrl?.let { url ->
            NuvioAsyncImage(
                model = url,
                contentDescription = session.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

private fun formatConnectTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    else "$minutes:${seconds.toString().padStart(2, '0')}"
}

package com.nuvio.app.features.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio

/** The Live TV settings page: sources, playback format, guides and hidden items. */
@Composable
internal fun IptvSettingsOverlay(state: IptvUiState, onClose: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClose)) {
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.8f)
                .fillMaxHeight(0.88f)
                .pointerInput(Unit) { detectTapGestures { } },
            color = tokens.colors.surface,
            shape = RoundedCornerShape(22.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Live TV settings",
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(18.dp).height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = tokens.colors.textMuted)
                    }
                }
                Text(
                    text = "Signed-in changes sync with RoosterTV. Guest sources stay on this device.",
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textMuted,
                )
                if (!state.status.isNullOrBlank() || !state.error.isNullOrBlank()) {
                    IptvMessageBar(
                        status = state.status,
                        error = state.error,
                        onDismiss = IptvRepository::clearError,
                    )
                }
                if (state.refreshing && state.channels.isEmpty() && state.vodItems.isEmpty()) {
                    Column(
                        Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    ) {
                        Text("Importing IPTV", style = MaterialTheme.typography.headlineSmall)
                        Text("You can close settings while your playlists load.")
                    }
                    return@Column
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp, vertical = 4.dp),
                ) {
                    SettingsSourcesSection(state)
                    Spacer(Modifier.height(22.dp))
                    PlaybackSection(state)
                    Spacer(Modifier.height(22.dp))
                    AddXtreamSection()
                    Spacer(Modifier.height(22.dp))
                    AddM3uSection()
                    Spacer(Modifier.height(22.dp))
                    GuideSection(state)
                    Spacer(Modifier.height(22.dp))
                    HiddenSection(state)
                    Spacer(Modifier.height(22.dp))
                    Spacer(Modifier.height(28.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsSourcesSection(state: IptvUiState) {
    val tokens = MaterialTheme.nuvio
    var pendingRemoval by remember { mutableStateOf<IptvPlaylist?>(null) }
    var editing by remember { mutableStateOf<IptvPlaylist?>(null) }
    SettingsHeading("Sources")
    if (state.playlists.isEmpty()) {
        Text(
            text = "No sources yet.",
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textMuted,
        )
        return
    }
    state.playlists.forEach { playlist ->
        val channelCount = state.channels.count { it.playlistId == playlist.id }
        val movieCount = state.vodItems.count { it.playlistId == playlist.id && it.kind == IptvVodKind.MOVIE }
        val seriesCount = state.vodItems.count { it.playlistId == playlist.id && it.kind == IptvVodKind.SERIES }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            color = tokens.colors.surfaceCard,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textPrimary,
                    )
                    val detail = buildString {
                        append(if (playlist.isXtream) "Xtream" else "M3U")
                        append(" • $channelCount channels")
                        if (movieCount > 0) append(" • $movieCount movies")
                        if (seriesCount > 0) append(" • $seriesCount series")
                        if (playlist.isXtream && playlist.maxConnections > 0) {
                            append(" • ${playlist.activeConnections}/${playlist.maxConnections} connections")
                        }
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.textMuted,
                    )
                    val address = runCatching {
                        io.ktor.http.Url(if (playlist.isXtream) playlist.server else playlist.m3uUrl)
                    }.getOrNull()
                    val origin = address?.let { "${it.protocol.name}://${it.host}:${it.port}" }.orEmpty()
                    val sourceStatus = when {
                        !playlist.enabled -> "Disabled"
                        state.sourceErrors.containsKey(playlist.id) -> state.sourceErrors.getValue(playlist.id)
                        channelCount + movieCount + seriesCount > 0 -> "Client connected"
                        state.refreshing -> "Checking sources…"
                        else -> "Awaiting client refresh"
                    }
                    Text(listOf(origin, sourceStatus).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted)
                    if (playlist.isXtream && playlist.expiryMs > 0L) {
                        Text(
                            text = if (playlist.expiryMs > iptvNowMs()) {
                                "Expires ${IptvTime.day(playlist.expiryMs)}"
                            } else {
                                "Expired ${IptvTime.day(playlist.expiryMs)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (playlist.expiryMs > iptvNowMs()) {
                                tokens.colors.textMuted
                            } else {
                                tokens.colors.danger
                            },
                        )
                    }
                }
                TextButton(onClick = { editing = playlist }, enabled = !state.refreshing && state.status == null) {
                    Text("Edit")
                }
                IconButton(onClick = { pendingRemoval = playlist }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Remove source", tint = tokens.colors.textMuted)
                }
            }
        }
    }
    if (state.lastUpdatedMs > 0L) {
        Text(
            text = "Last refreshed ${IptvTime.day(state.lastUpdatedMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textDisabled,
        )
        Spacer(Modifier.height(6.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = { IptvRepository.refreshAll() }, enabled = !state.refreshing) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Refresh now")
        }
    }
    pendingRemoval?.let { target ->
        IptvConfirmRemoval(
            title = "Remove source?",
            message = "This removes ${target.name} and its saved login from this PC and your signed-in RoosterTV account.",
            onConfirm = {
                IptvRepository.removePlaylist(target.id)
                pendingRemoval = null
            },
            onDismiss = { pendingRemoval = null },
        )
    }
    editing?.let { source ->
        EditIptvSourceDialog(source, onClose = { editing = null }, onSave = {
            editing = null
            IptvRepository.editPlaylist(it)
        })
    }
}

@Composable
private fun EditIptvSourceDialog(source: IptvPlaylist, onClose: () -> Unit, onSave: (IptvPlaylist) -> Unit) {
    var name by remember(source.id) { mutableStateOf(source.name) }
    var url by remember(source.id) { mutableStateOf(if (source.isXtream) source.server else "") }
    var user by remember(source.id) { mutableStateOf(source.username) }
    var password by remember(source.id) { mutableStateOf("") }
    var enabled by remember(source.id) { mutableStateOf(source.enabled) }
    var live by remember(source.id) { mutableStateOf(source.importLive) }
    var vod by remember(source.id) { mutableStateOf(source.importVod) }
    val address = if (source.isXtream) IptvLinks.cleanServer(url) else url.trim().ifBlank { source.m3uUrl }
    val validAddress = runCatching { io.ktor.http.Url(address) }.getOrNull()
        ?.let { it.host.isNotBlank() && it.protocol.name in setOf("http", "https") } == true
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Edit IPTV source") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text(if (source.isXtream) "Provider address" else "New playlist URL (optional)") },
                    singleLine = true, visualTransformation = if (source.isXtream) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation())
                if (source.isXtream) {
                    OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true)
                    OutlinedTextField(password, { password = it }, label = { Text("New password (optional)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(enabled, { enabled = it }); Text("Enabled") }
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(live, { live = it }); Text("Live TV") }
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(vod, { vod = it }); Text("On Demand") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(source.copy(
                    name = name.trim(), enabled = enabled, importLive = live, importVod = vod,
                    server = if (source.isXtream) address else source.server,
                    m3uUrl = if (source.isXtream) source.m3uUrl else address,
                    username = user.trim(), password = password.ifBlank { source.password },
                    expiryMs = 0L, maxConnections = 0, activeConnections = 0,
                ))
            }, enabled = name.isNotBlank() && validAddress && (!source.isXtream || user.isNotBlank())) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun PlaybackSection(state: IptvUiState) {
    val tokens = MaterialTheme.nuvio
    if (com.nuvio.app.isDesktop) {
        SettingsHeading("Playback buffer")
        Text("Target for new streams. Larger buffers use more memory.",
            style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (seconds in listOf(4, 30, 60, 90, 150)) {
                IptvModeButton("${seconds}s", selected = state.bufferSeconds == seconds) {
                    IptvRepository.setBufferSeconds(seconds)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        SettingsHeading("Live TV in Search")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IptvModeButton("Preview first", selected = state.searchPreview) { IptvRepository.setSearchPreview(true) }
            IptvModeButton("Watch immediately", selected = !state.searchPreview) { IptvRepository.setSearchPreview(false) }
        }
        Spacer(Modifier.height(16.dp))
    }
    SettingsHeading("Live stream format")
    Text(
        text = "Some panels only serve live channels as HLS, others only as TS. Use HLS if a channel does not play.",
        style = MaterialTheme.typography.labelSmall,
        color = tokens.colors.textMuted,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IptvModeButton("Auto", selected = state.streamFormat == IptvStreamFormat.AUTO) {
            IptvRepository.setStreamFormat(IptvStreamFormat.AUTO)
        }
        IptvModeButton("TS", selected = state.streamFormat == IptvStreamFormat.TRANSPORT_STREAM) {
            IptvRepository.setStreamFormat(IptvStreamFormat.TRANSPORT_STREAM)
        }
        IptvModeButton("HLS", selected = state.streamFormat == IptvStreamFormat.HLS) {
            IptvRepository.setStreamFormat(IptvStreamFormat.HLS)
        }
    }
}

@Composable
private fun AddXtreamSection() {
    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var importLive by remember { mutableStateOf(true) }
    var importVod by remember { mutableStateOf(true) }
    val tokens = MaterialTheme.nuvio

    SettingsHeading("Add an Xtream login")
    Text(
        text = "Paste the panel address or a full get.php link that includes the username and password.",
        style = MaterialTheme.typography.labelSmall,
        color = tokens.colors.textMuted,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = server,
        onValueChange = { server = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Server or link") },
        placeholder = { Text("http://panel.example.com:8080") },
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text("Username") },
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(),
        )
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Name (optional)") },
    )
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = importLive, onCheckedChange = { importLive = it })
        Spacer(Modifier.width(8.dp))
        Text("Import live channels", color = tokens.colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(20.dp))
        Switch(checked = importVod, onCheckedChange = { importVod = it })
        Spacer(Modifier.width(8.dp))
        Text("Import movies & series", color = tokens.colors.textSecondary, style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = {
                if (username.isBlank() || password.isBlank()) {
                    IptvRepository.addXtreamLink(server, importLive = importLive, importVod = importVod)
                } else {
                    IptvRepository.addXtream(
                        server = server,
                        username = username,
                        password = password,
                        name = name,
                        importLive = importLive,
                        importVod = importVod,
                    )
                }
                server = ""
                username = ""
                password = ""
                name = ""
            },
            enabled = server.isNotBlank(),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Add Xtream login")
        }
    }
}

@Composable
private fun AddM3uSection() {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var userAgent by remember { mutableStateOf("") }

    SettingsHeading("Add an M3U playlist")
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Name (optional)") },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("M3U link") },
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = userAgent,
        onValueChange = { userAgent = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("User agent (optional)") },
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            IptvRepository.addM3u(name = name, url = url, userAgent = userAgent)
            name = ""
            url = ""
            userAgent = ""
        },
        enabled = url.isNotBlank(),
    ) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Add M3U playlist")
    }
}

@Composable
private fun GuideSection(state: IptvUiState) {
    val tokens = MaterialTheme.nuvio
    var pendingRemoval by remember { mutableStateOf<IptvEpgSource?>(null) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    SettingsHeading("XMLTV guides")
    Text(
        text = "Xtream logins load their own guide automatically. Add extra XMLTV links here.",
        style = MaterialTheme.typography.labelSmall,
        color = tokens.colors.textMuted,
    )
    state.epgSources.forEach { source ->
        Surface(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            color = tokens.colors.surfaceCard,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(source.name, color = tokens.colors.textPrimary, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = source.url,
                        color = tokens.colors.textMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { pendingRemoval = source }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Remove guide", tint = tokens.colors.textMuted)
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.weight(0.4f),
            singleLine = true,
            label = { Text("Name") },
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.weight(0.6f),
            singleLine = true,
            label = { Text("XMLTV link") },
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = {
                IptvRepository.addEpg(name = name, url = url)
                name = ""
                url = ""
            },
            enabled = url.isNotBlank(),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Add guide")
        }
        OutlinedButton(onClick = { IptvRepository.refreshGuides(force = true) }) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Reload guides")
        }
    }
    pendingRemoval?.let { target ->
        IptvConfirmRemoval(
            title = "Remove guide?",
            message = "This removes ${target.name} and its programmes from this PC and your signed-in RoosterTV account.",
            onConfirm = {
                IptvRepository.removeEpg(target.id)
                pendingRemoval = null
            },
            onDismiss = { pendingRemoval = null },
        )
    }
}

@Composable
private fun HiddenSection(state: IptvUiState) {
    if (state.hiddenGroups.isEmpty() && state.hiddenChannels.isEmpty()) return
    SettingsHeading("Hidden")
    Text(
        text = "Hidden groups and channels stay out of the lists until you restore them.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.nuvio.colors.textMuted,
    )
    Spacer(Modifier.height(6.dp))
    state.hiddenGroups.forEach { groupId ->
        val name = state.channels.firstOrNull { it.groupId == groupId }?.groupName ?: groupId
        HiddenRow(label = name) { IptvRepository.unhideGroup(groupId) }
    }
    state.hiddenChannels.forEach { key ->
        val name = state.channels.firstOrNull { it.key == key }?.name ?: key
        HiddenRow(label = name) { IptvRepository.unhideChannel(key) }
    }
}

@Composable
private fun HiddenRow(label: String, onRestore: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(12.dp),
        color = tokens.colors.surfaceCard,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onRestore) {
                Text("Restore")
            }
        }
    }
}

@Composable
internal fun IptvBackupSettingsContent(state: IptvUiState) {
    val tokens = MaterialTheme.nuvio
    val clipboard = LocalClipboardManager.current
    var confirmLegacyImport by remember { mutableStateOf(false) }
    val legacySetup = IptvStorage.readLegacy()?.takeIf { it.isNotBlank() }
    SettingsHeading("Backup and restore")
    Text(
        text = "Copy the setup to the clipboard, or restore a saved setup from it. The setup includes your sources, favorites and hidden items.",
        style = MaterialTheme.typography.labelSmall,
        color = tokens.colors.textMuted,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = {
                IptvStorage.read()?.let { payload -> clipboard.setText(AnnotatedString(payload)) }
            },
            enabled = state.playlists.isNotEmpty(),
        ) {
            Text("Copy setup")
        }
        OutlinedButton(
            onClick = {
                val payload = clipboard.getText()?.text.orEmpty()
                if (payload.isNotBlank()) IptvRepository.importSetup(payload)
            },
        ) {
            Text("Restore from clipboard")
        }
    }
    if (legacySetup != null && state.playlists.isEmpty() && state.epgSources.isEmpty()) {
        Spacer(Modifier.height(10.dp))
        Text(
            "An older local Live TV setup was found. Its file does not identify an account or profile.",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textMuted,
        )
        OutlinedButton(onClick = { confirmLegacyImport = true }) {
            Text("Import older local setup")
        }
        if (confirmLegacyImport) {
            AlertDialog(
                onDismissRequest = { confirmLegacyImport = false },
                title = { Text("Import older Live TV setup?") },
                text = { Text("Choose this only if the older sources and favorites belong to the current profile. The original file will be kept for recovery.") },
                confirmButton = {
                    TextButton(onClick = {
                        IptvRepository.importSetup(legacySetup)
                        confirmLegacyImport = false
                    }) { Text("Import") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmLegacyImport = false }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun SettingsHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.nuvio.colors.textPrimary,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}



@Composable
private fun IptvConfirmRemoval(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Remove") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

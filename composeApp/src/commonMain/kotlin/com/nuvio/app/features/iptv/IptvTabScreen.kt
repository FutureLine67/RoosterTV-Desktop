package com.nuvio.app.features.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.coroutines.delay

private enum class IptvMode { LIVE, MOVIES, SERIES }

/**
 * The desktop Live TV tab: the user's IPTV sources (Xtream logins, M3U playlists and
 * XMLTV guides) with live channels, group browsing, a programme guide, recently played
 * channels and the provider's movies and series. All content comes from the user's own
 * providers; the app only stores their connection details.
 */
@Composable
internal fun IptvTabScreen(
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    onPlay: (PlayerLaunch) -> Unit,
    startInVod: Boolean = false,
    guideActive: Boolean = false,
    onOpenCatalog: ((com.nuvio.app.features.home.MetaPreview) -> Unit)? = null,
    onDownloads: () -> Unit = {},
) {
    val state by IptvRepository.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { IptvRepository.ensureLoaded() }

    var mode by remember(startInVod) {
        mutableStateOf(if (startInVod) IptvMode.MOVIES else IptvMode.LIVE)
    }
    var grid by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var guideOpen by remember { mutableStateOf(false) }
    var guideGridOpen by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var nowMs by remember { mutableStateOf(iptvNowMs()) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = iptvNowMs()
            delay(20_000L)
        }
    }

    val hasMovies = state.vodItems.any { it.kind == IptvVodKind.MOVIE }
    val hasSeries = state.vodItems.any { it.kind == IptvVodKind.SERIES }
    LaunchedEffect(hasMovies, hasSeries, state.channels.isEmpty(), startInVod) {
        if (startInVod) {
            // Keep On Demand on a VOD list even while the provider is loading or empty.
            if (mode == IptvMode.MOVIES && !hasMovies && hasSeries) mode = IptvMode.SERIES
            if (mode == IptvMode.SERIES && !hasSeries && hasMovies) mode = IptvMode.MOVIES
            return@LaunchedEffect
        }
        if (mode == IptvMode.MOVIES && !hasMovies) mode = IptvMode.LIVE
        if (mode == IptvMode.SERIES && !hasSeries) mode = IptvMode.LIVE
        // A provider with no live channels still has movies/series worth opening.
        if (mode == IptvMode.LIVE && state.channels.isEmpty()) {
            if (hasMovies) mode = IptvMode.MOVIES else if (hasSeries) mode = IptvMode.SERIES
        }
    }

    val selectedChannel = state.channels.firstOrNull { channel ->
        channel.key == state.selectedChannelKey &&
            channel.key !in state.hiddenChannels &&
            channel.groupId !in state.hiddenGroups
    }

    val liveGuide = mode == IptvMode.LIVE && state.channels.isNotEmpty()
    var showNotice by remember(state.status, state.error, liveGuide) { mutableStateOf(true) }
    LaunchedEffect(state.status, state.error, liveGuide) {
        if (liveGuide || startInVod) {
            delay(7000)
            showNotice = false
        }
    }
    val backdrop = if (liveGuide) Modifier.background(
        Brush.horizontalGradient(listOf(Color(0xFF222222), Color(0xFF484848)))
    ) else Modifier.background(MaterialTheme.nuvio.colors.background)
    val browser = startInVod && !grid
    com.nuvio.app.core.ui.PlatformBackHandler(enabled = grid && state.vodDetails == null && !settingsOpen) { grid = false }
    Box(modifier.fillMaxSize().then(backdrop)) {
        if (browser) {
            TvVodBrowser(
                state, if (mode == IptvMode.MOVIES) IptvVodKind.MOVIE else IptvVodKind.SERIES,
                onKind = { mode = if (it == IptvVodKind.MOVIE) IptvMode.MOVIES else IptvMode.SERIES },
                onDownloads = onDownloads, onSettings = { settingsOpen = true }, onGrid = { grid = true },
            )
        } else Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topChromePadding ?: 4.dp)
                .padding(start = if (liveGuide) 56.dp else 24.dp, end = if (liveGuide) 36.dp else 24.dp,
                    top = if (liveGuide) 24.dp else 12.dp, bottom = 12.dp),
        ) {
            if (mode != IptvMode.LIVE || state.channels.isEmpty()) IptvHeader(
                onShelves = { grid = false }, onDownloads = onDownloads,
                mode = mode,
                hasMovies = hasMovies,
                hasSeries = hasSeries,
                onDemand = startInVod,
                refreshing = state.refreshing,
                onModeChange = { mode = it },
                onRefresh = { IptvRepository.refreshAll() },
                onSettings = { settingsOpen = true },
                onGuideGrid = { guideGridOpen = true },
            )
            if (!liveGuide && (!state.status.isNullOrBlank() || !state.error.isNullOrBlank())) {
                Spacer(Modifier.height(10.dp))
                IptvMessageBar(
                    status = state.status,
                    error = state.error,
                    onDismiss = IptvRepository::clearError,
                )
            }
            if (mode != IptvMode.LIVE) Spacer(Modifier.height(8.dp))
            if (state.playlists.isEmpty() && state.vodstackSources.isEmpty() && state.vodItems.isEmpty()) {
                IptvEmptyState(onSettings = { settingsOpen = true })
            } else {
                when (mode) {
                    IptvMode.LIVE -> IptvLiveGuidePane(
                        state = state,
                        nowMs = nowMs,
                        onPlay = onPlay,
                        onGuideGrid = { guideGridOpen = true },
                        previewAvailable = guideActive && !settingsOpen && !guideGridOpen && !guideOpen && state.vodDetails == null,
                        onSettings = { settingsOpen = true },
                    )
                    IptvMode.MOVIES -> VodPane(
                        state = state,
                        kind = IptvVodKind.MOVIE,
                        search = search,
                        onSearch = { search = it },
                    )
                    IptvMode.SERIES -> VodPane(
                        state = state,
                        kind = IptvVodKind.SERIES,
                        search = search,
                        onSearch = { search = it },
                    )
                }
            }
        }

        if ((liveGuide || browser) && showNotice && (!state.status.isNullOrBlank() || !state.error.isNullOrBlank())) {
            Box(Modifier.align(Alignment.BottomCenter).padding(24.dp).background(Color(0xFF191919), RoundedCornerShape(14.dp))) {
                IptvMessageBar(state.status, state.error) {
                    showNotice = false
                    IptvRepository.clearError()
                }
            }
        }
        if (settingsOpen) {
            IptvSettingsOverlay(
                state = state,
                onClose = { settingsOpen = false },
            )
        }
        if (guideGridOpen) {
            GuideGridOverlay(
                state = state,
                nowMs = nowMs,
                onClose = { guideGridOpen = false },
            )
        }
        if (guideOpen && selectedChannel != null) {
            GuideOverlay(
                channel = selectedChannel,
                programmes = state.programmesFor(selectedChannel),
                nowMs = nowMs,
                onClose = { guideOpen = false },
            )
        }
        if (com.nuvio.app.core.ui.LocalScreenActive.current) state.vodDetails?.let { details ->
            com.nuvio.app.core.ui.PlatformBackHandler(enabled = !settingsOpen, onBack = IptvRepository::closeVodDetails)
            VodDetailsOverlay(
                details = details,
                loading = state.loadingVodDetails,
                onClose = IptvRepository::closeVodDetails,
                onOpenCatalog = onOpenCatalog,
                onPlay = onPlay,
            )
        }
    }
}

// ----- header ------------------------------------------------------------------------

@Composable
private fun IptvHeader(
    onShelves: () -> Unit,
    onDownloads: () -> Unit,
    mode: IptvMode,
    hasMovies: Boolean,
    hasSeries: Boolean,
    onDemand: Boolean,
    refreshing: Boolean,
    onModeChange: (IptvMode) -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onGuideGrid: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            if (onDemand) IptvModeButton("Back to shelves", false, onShelves)
            if (!onDemand) IptvModeButton("Live TV", mode == IptvMode.LIVE) { onModeChange(IptvMode.LIVE) }
            if (onDemand || hasMovies) IptvModeButton("Movies", mode == IptvMode.MOVIES) { onModeChange(IptvMode.MOVIES) }
            if (onDemand || hasSeries) IptvModeButton("Series", mode == IptvMode.SERIES) { onModeChange(IptvMode.SERIES) }
            if (onDemand) IptvModeButton("Downloads", false, onDownloads)
        }
        if (!onDemand) {
            IconButton(onClick = onGuideGrid) {
                Icon(Icons.Filled.DateRange, contentDescription = "Guide grid", tint = tokens.colors.textMuted)
            }
        }
        IconButton(onClick = onRefresh, enabled = !refreshing) {
            if (refreshing) {
                CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh playlists", tint = tokens.colors.textMuted)
            }
        }
        IconButton(onClick = onSettings) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = if (onDemand) "On Demand settings" else "Live TV settings",
                tint = tokens.colors.textMuted,
            )
        }
    }
}

@Composable
internal fun IptvModeButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) tokens.colors.accent else tokens.colors.surfaceCard,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            color = if (selected) tokens.colors.onAccent else tokens.colors.textSecondary,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
internal fun IptvMessageBar(status: String?, error: String?, onDismiss: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (error.isNullOrBlank()) tokens.colors.surfaceCard else tokens.colors.danger.copy(alpha = 0.18f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = error ?: status.orEmpty(),
                modifier = Modifier.weight(1f),
                color = if (error.isNullOrBlank()) tokens.colors.textSecondary else tokens.colors.danger,
                style = MaterialTheme.typography.bodySmall,
            )
            if (!error.isNullOrBlank()) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = tokens.colors.danger)
                }
            }
        }
    }
}

@Composable
private fun IptvEmptyState(onSettings: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.LiveTv,
            contentDescription = null,
            tint = tokens.colors.textMuted,
            modifier = Modifier.width(52.dp).height(52.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "No IPTV sources yet",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Add your Xtream login, an M3U playlist, or an XMLTV guide to start watching.",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
        )
        Spacer(Modifier.height(18.dp))
        Button(onClick = onSettings) { Text("Add a source") }
    }
}

// ----- live TV -----------------------------------------------------------------------

@Composable
private fun LiveTvPane(
    state: IptvUiState,
    selectedChannel: IptvChannel?,
    search: String,
    nowMs: Long,
    onSearch: (String) -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    onGuide: () -> Unit,
) {
    Row(Modifier.fillMaxSize()) {
        GroupsPane(
            state = state,
            modifier = Modifier.width(230.dp).fillMaxHeight(),
        )
        Spacer(Modifier.width(16.dp))
        ChannelsPane(
            state = state,
            search = search,
            nowMs = nowMs,
            onSearch = onSearch,
            onPlay = onPlay,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
        if (selectedChannel != null) {
            Spacer(Modifier.width(16.dp))
            NowPlayingPane(
                state = state,
                channel = selectedChannel,
                nowMs = nowMs,
                onGuide = onGuide,
                onPlay = onPlay,
                modifier = Modifier.width(310.dp).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun GroupsPane(state: IptvUiState, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var groupMenuId by remember { mutableStateOf<String?>(null) }
    val selectedPlaylist = state.playlists.firstOrNull { it.id == state.selectedPlaylistId }

    Column(modifier) {
        Text(
            text = "Sources",
            style = MaterialTheme.typography.labelMedium,
            color = tokens.colors.textMuted,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
        Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
            TextButton(onClick = { sourceMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = selectedPlaylist?.name ?: "All sources",
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                )
                Text("▾", color = tokens.colors.textMuted)
            }
            DropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("All sources") },
                    onClick = {
                        IptvRepository.selectPlaylistFilter(null)
                        sourceMenuOpen = false
                    },
                )
                state.playlists.forEach { playlist ->
                    DropdownMenuItem(
                        text = { Text(playlist.name) },
                        onClick = {
                            IptvRepository.selectPlaylistFilter(playlist.id)
                            sourceMenuOpen = false
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Groups",
            style = MaterialTheme.typography.labelMedium,
            color = tokens.colors.textMuted,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
        // Count once per source change instead of walking the channel list for every row.
        val shortcutList = remember(
            state.channels,
            state.hiddenChannels,
            state.hiddenGroups,
            state.groups,
            state.favorites,
            state.recent,
            state.selectedPlaylistId,
        ) {
            val scoped = (if (state.selectedPlaylistId.isNullOrBlank()) {
                state.channels
            } else {
                state.channels.filter { it.playlistId == state.selectedPlaylistId }
            }).filterNot { it.key in state.hiddenChannels || it.groupId in state.hiddenGroups }
            val counts = scoped.groupingBy { it.groupId }.eachCount()
            buildList {
                add(IptvGroupShortcut(IptvGroup.ALL, "All channels", scoped.size))
                val favoriteCount = scoped.count { it.key in state.favorites }
                if (favoriteCount > 0) add(IptvGroupShortcut(IptvGroup.FAVORITES, "Favorites", favoriteCount))
                val recentCount = scoped.count { it.key in state.recent }
                if (recentCount > 0) add(IptvGroupShortcut(IptvGroup.RECENT, "Recently played", recentCount))
                state.groups.forEach { group ->
                    val count = counts[group.id] ?: 0
                    if (count > 0) {
                        add(IptvGroupShortcut(id = group.id, name = group.name, count = count))
                    }
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(items = shortcutList, key = { it.id }) { group ->
                val selected = state.selectedGroupId == group.id
                Surface(
                    onClick = { IptvRepository.selectGroup(group.id) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) tokens.colors.overlaySelected else Color.Transparent,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = group.name,
                            modifier = Modifier.weight(1f),
                            color = if (selected) tokens.colors.textPrimary else tokens.colors.textSecondary,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = group.count.toString(),
                            color = tokens.colors.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (
                            group.id != IptvGroup.ALL &&
                            group.id != IptvGroup.FAVORITES &&
                            group.id != IptvGroup.RECENT
                        ) {
                            Box {
                                IconButton(onClick = { groupMenuId = group.id }) {
                                    Icon(
                                        imageVector = Icons.Filled.MoreVert,
                                        contentDescription = "Group options",
                                        tint = tokens.colors.textDisabled,
                                    )
                                }
                                DropdownMenu(
                                    expanded = groupMenuId == group.id,
                                    onDismissRequest = { groupMenuId = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Hide group") },
                                        onClick = {
                                            groupMenuId = null
                                            IptvRepository.hideGroup(group.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class IptvGroupShortcut(val id: String, val name: String, val count: Int)

@Composable
private fun ChannelsPane(
    state: IptvUiState,
    search: String,
    nowMs: Long,
    onSearch: (String) -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtered = remember(
        state.channels,
        state.hiddenChannels,
        state.hiddenGroups,
        state.selectedGroupId,
        state.selectedGroupPlaylistId,
        state.selectedPlaylistId,
    ) {
        state.channelsIn(state.selectedGroupId, state.selectedPlaylistId)
    }
    val visible = remember(filtered, search) {
        val query = search.trim()
        if (query.isEmpty()) {
            filtered
        } else {
            filtered.filter { channel -> channel.name.contains(query, ignoreCase = true) }
        }
    }

    Column(modifier) {
        OutlinedTextField(
            value = search,
            onValueChange = onSearch,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search channels") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        )
        Spacer(Modifier.height(10.dp))
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (state.refreshing) "Loading channels…" else "No channels in this group.",
                    color = MaterialTheme.nuvio.colors.textMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(items = visible, key = { it.key }) { channel ->
                    IptvChannelRow(
                        state = state,
                        channel = channel,
                        selected = state.selectedChannelKey == channel.key,
                        favorite = channel.key in state.favorites,
                        nowMs = nowMs,
                        onPlay = onPlay,
                    )
                }
            }
        }
    }
}

@Composable
private fun IptvChannelRow(
    state: IptvUiState,
    channel: IptvChannel,
    selected: Boolean,
    favorite: Boolean,
    nowMs: Long,
    onPlay: (PlayerLaunch) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val (current, _) = state.nowAndNext(channel, nowMs)
    var menuOpen by remember { mutableStateOf(false) }
    val launch = remember(channel, state.streamFormat) { IptvRepository.channelLaunch(channel) }

    fun watch() {
        IptvRepository.markRecent(channel)
        launch?.let(onPlay)
    }

    Surface(
        onClick = { IptvRepository.selectChannel(channel) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) tokens.colors.overlaySelected else tokens.colors.surfaceCard,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelLogo(channel = channel, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = channel.name,
                    color = tokens.colors.textPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = current?.title ?: channel.groupName,
                    color = tokens.colors.textMuted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { IptvRepository.toggleFavorite(channel) }) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = if (favorite) "Remove from favorites" else "Add to favorites",
                    tint = if (favorite) tokens.colors.accent else tokens.colors.textDisabled,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Channel options", tint = tokens.colors.textMuted)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Hide channel") },
                        onClick = {
                            menuOpen = false
                            IptvRepository.hideChannel(channel)
                        },
                    )
                }
            }
            IconButton(onClick = { watch() }, enabled = launch != null) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = tokens.colors.accent)
            }
        }
    }
}

@Composable
private fun ChannelLogo(channel: IptvChannel, size: Dp) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.width(size).height(size),
        shape = RoundedCornerShape(10.dp),
        color = tokens.colors.surfaceElevated,
    ) {
        if (!channel.logo.isNullOrBlank()) {
            NuvioAsyncImage(
                model = channel.logo,
                contentDescription = channel.name,
                modifier = Modifier.fillMaxSize().padding(4.dp),
                contentScale = ContentScale.Fit,
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = channel.name.take(1).uppercase(),
                    color = tokens.colors.textMuted,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun NowPlayingPane(
    state: IptvUiState,
    channel: IptvChannel,
    nowMs: Long,
    onGuide: () -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val (current, _) = state.nowAndNext(channel, nowMs)
    val upcoming = state.programmesFor(channel).filter { it.startMs > nowMs }.take(4)
    val launch = remember(channel, state.streamFormat) { IptvRepository.channelLaunch(channel) }

    fun watch() {
        IptvRepository.markRecent(channel)
        launch?.let(onPlay)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = tokens.colors.surfaceCard,
    ) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            ChannelLogo(channel = channel, size = 64.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = channel.name,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = channel.groupName,
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.textMuted,
            )
            if (channel.number > 0) {
                Text(
                    text = "Channel ${channel.number}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textDisabled,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { watch() }, enabled = launch != null) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Watch")
                }
                OutlinedButton(onClick = onGuide) {
                    Icon(
                        imageVector = Icons.Filled.DateRange,
                        contentDescription = null,
                        modifier = Modifier.width(16.dp).height(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Guide")
                }
            }
            Spacer(Modifier.height(16.dp))
            if (current != null) {
                Text(
                    text = "Now",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.colors.accent,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = current.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { current.progress(nowMs) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${IptvTime.clock(current.startMs)} – ${IptvTime.clock(current.stopMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textMuted,
                )
                Spacer(Modifier.height(16.dp))
            }
            if (upcoming.isNotEmpty()) {
                Text(
                    text = "Next",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                upcoming.forEach { programme ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = IptvTime.clock(programme.startMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.accent,
                            modifier = Modifier.width(56.dp),
                        )
                        Text(
                            text = programme.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else if (state.programmesFor(channel).isEmpty()) {
                Text(
                    text = "No guide data for this channel yet. Add an XMLTV guide in settings or refresh.",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun GuideOverlay(
    channel: IptvChannel,
    programmes: List<IptvProgramme>,
    nowMs: Long,
    onClose: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClose)) {
        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(560.dp)
                .pointerInput(Unit) { detectTapGestures { } },
            color = tokens.colors.surface,
            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
        ) {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelLogo(channel = channel, size = 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = channel.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = tokens.colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Programme guide",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.textMuted,
                        )
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = tokens.colors.textMuted)
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (programmes.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "No programmes for this channel yet.",
                            color = tokens.colors.textMuted,
                        )
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(items = programmes, key = { it.startMs }) { programme ->
                            val live = programme.isLive(nowMs)
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = IptvTime.clock(programme.startMs),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (live) tokens.colors.accent else tokens.colors.textMuted,
                                        modifier = Modifier.width(64.dp),
                                    )
                                    Text(
                                        text = programme.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (live) tokens.colors.textPrimary else tokens.colors.textSecondary,
                                        fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (live) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "ON AIR",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tokens.colors.accent,
                                        )
                                    }
                                }
                                if (!programme.description.isNullOrBlank()) {
                                    Text(
                                        text = programme.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.colors.textMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 64.dp, top = 2.dp),
                                    )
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
private fun GuideGridOverlay(
    state: IptvUiState,
    nowMs: Long,
    onClose: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val scroll = rememberScrollState()
    val channels = remember(
        state.channels,
        state.hiddenChannels,
        state.hiddenGroups,
        state.selectedGroupId,
        state.selectedGroupPlaylistId,
        state.selectedPlaylistId,
    ) {
        state.channelsIn(state.selectedGroupId, state.selectedPlaylistId).take(80)
    }
    val windowStart = remember(nowMs) { (nowMs / 1_800_000L - 1L) * 1_800_000L }
    val windowEnd = windowStart + 12L * 3_600_000L
    val nameWidth = 170.dp

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(onClick = onClose)) {
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.9f)
                .pointerInput(Unit) { detectTapGestures { } },
            color = tokens.colors.surface,
            shape = RoundedCornerShape(22.dp),
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Guide",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Now and the next 12 hours",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.textMuted,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = tokens.colors.textMuted)
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (channels.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "No channels to show. Pick a group with channels or add a source.",
                            color = tokens.colors.textMuted,
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(24.dp)) {
                        Spacer(Modifier.width(nameWidth))
                        Row(Modifier.horizontalScroll(scroll)) {
                            repeat(12) { hour ->
                                Box(Modifier.width(60.dp)) {
                                    Text(
                                        text = IptvTime.clock(windowStart + hour * 3_600_000L),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.colors.textMuted,
                                    )
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.borderSubtle))
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(items = channels, key = { it.key }) { channel ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(44.dp).padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = channel.name,
                                    modifier = Modifier.width(nameWidth).padding(end = 8.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(Modifier.horizontalScroll(scroll)) {
                                    var cursor = windowStart
                                    state.programmesFor(channel).forEach { programme ->
                                        if (programme.stopMs <= windowStart) return@forEach
                                        if (programme.startMs >= windowEnd) return@forEach
                                        val start = maxOf(programme.startMs, windowStart)
                                        val stop = minOf(programme.stopMs, windowEnd)
                                        val gapMinutes = ((start - cursor).toFloat() / 60_000f).coerceAtLeast(0f)
                                        if (gapMinutes > 0f) {
                                            Spacer(Modifier.width(gapMinutes.dp))
                                        }
                                        val widthMinutes = ((stop - start).toFloat() / 60_000f).coerceAtLeast(1f)
                                        Surface(
                                            modifier = Modifier.width(widthMinutes.dp).height(34.dp),
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (programme.isLive(nowMs)) {
                                                tokens.colors.accent.copy(alpha = 0.22f)
                                            } else {
                                                tokens.colors.surfaceCard
                                            },
                                        ) {
                                            Text(
                                                text = programme.title,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = tokens.colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        cursor = stop
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ----- movies and series -------------------------------------------------------------


package com.nuvio.app.features.iptv

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import com.nuvio.app.core.ui.PlatformBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.DpOffset
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import com.nuvio.app.core.ui.secondaryClickAt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioDesktopVerticalScrollbar
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.PlayerEngineController

private const val GUIDE_WINDOW_MINUTES = 120
private const val GUIDE_SLOT_MS = 30L * 60L * 1000L

private object GuideColors {
    val deep = Color(0xFF111112)
    val panel = Color(0xFF202022)
    val elevated = Color(0xFF303033)
    val text = Color(0xFFF7F7F7)
    val muted = Color(0xFFB7B7BA)
    val line = Color.White.copy(alpha = 0.13f)
    val focus = Color(0xFFF7F7F7)
    val selection = Color.White.copy(alpha = 0.17f)
}

/** A programme the user picked in the grid. It is kept with its channel so a channel
 * change cannot show the wrong show in the hero. */
private data class GuideFocus(
    val channelKey: String,
    val programme: IptvProgramme,
)

/**
 * The desktop guide from the Live TV screenshot: a channel column on the left and a
 * two-hour programme grid on the right, with the selected channel and its current show
 * in a header card. It uses the same [IptvRepository] sources and XMLTV guide as before.
 */
@Composable
internal fun IptvLiveGuidePane(
    state: IptvUiState,
    nowMs: Long,
    onPlay: (PlayerLaunch) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    previewAvailable: Boolean = false,
    onGuideGrid: () -> Unit = {},
) {
    var search by remember { mutableStateOf("") }
    var categoriesOpen by rememberSaveable { mutableStateOf(true) }
    var categoryFraction by rememberSaveable { mutableStateOf(0.22f) }
    var playDirectly by remember { mutableStateOf(false) }
    var timelineOffset by remember { mutableStateOf(0L) }
    var focused by remember { mutableStateOf<GuideFocus?>(null) }
    var enterGrid by remember { mutableStateOf(false) }
    var returnToGroup by remember { mutableStateOf(false) }
    var activation by remember { mutableStateOf(0L) }
    fun showGroups() {
        categoriesOpen = true
        returnToGroup = true
    }
    PlatformBackHandler(enabled = previewAvailable && !categoriesOpen) { showGroups() }
    val colors = GuideColors
    val channels = remember(
        state.channels,
        state.hiddenChannels,
        state.hiddenGroups,
        state.favorites,
        state.recent,
        state.selectedGroupId,
        state.selectedGroupPlaylistId,
        state.selectedPlaylistId,
        search,
    ) {
        state.channelsIn(state.selectedGroupId, state.selectedPlaylistId)
            .filter { channel ->
                search.isBlank() || channel.name.contains(search, ignoreCase = true) ||
                    channel.groupName.contains(search, ignoreCase = true)
            }
    }
    val selected = channels.firstOrNull { it.key == state.selectedChannelKey }
        ?: channels.firstOrNull()
    val focusedProgramme = focused
        ?.takeIf { focus -> focus.channelKey == selected?.key }
        ?.programme
    val windowStart = remember(nowMs, timelineOffset) {
        // Align the ruler to the current half-hour, as the TV guide does on reset.
        nowMs - nowMs.mod(GUIDE_SLOT_MS) + timelineOffset
    }
    val guideDate = remember(windowStart, nowMs) {
        val date = IptvTime.calendar(windowStart).substringBeforeLast(',')
        val today = IptvTime.calendar(nowMs).substringBeforeLast(',')
        if (date == today) "Today" else date
    }
    var toolsOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(state.selectedPlaylistId, state.selectedGroupId, state.selectedGroupPlaylistId, search, channels.isEmpty()) {
        val index = channels.indexOfFirst { it.key == selected?.key }
        listState.scrollToItem(index.coerceAtLeast(0))
    }

    Column(modifier.fillMaxSize()) {
        GuideHero(
            state = state,
            channel = selected,
            focusedProgramme = focusedProgramme,
            nowMs = nowMs,
            onPlay = onPlay,
            previewAvailable = previewAvailable,
            activation = activation,
            playDirectly = playDirectly,
            onTools = { toolsOpen = !toolsOpen },
            onSettings = onSettings,
        )
        if (toolsOpen || search.isNotEmpty()) GuideToolbar(
            state = state,
            search = search,
            onSearch = { search = it },
            onRefresh = { IptvRepository.refreshAll() },
            onGuideGrid = onGuideGrid,
            onSettings = onSettings,
            onSource = {
                IptvRepository.selectPlaylistFilter(it)
                timelineOffset = 0L
                focused = null
            },
            categoriesOpen = categoriesOpen,
            onToggleCategories = { categoriesOpen = !categoriesOpen },
            onTimelineStep = { direction -> timelineOffset += GUIDE_SLOT_MS * direction },
            onNow = { timelineOffset = 0L },
        )
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthPx = constraints.maxWidth.coerceAtLeast(1).toFloat()
            val minFraction = (154.dp / maxWidth).coerceIn(0.13f, 0.28f)
            val fraction = categoryFraction.coerceIn(minFraction, 0.42f)
            Row(Modifier.fillMaxSize()) {
                if (categoriesOpen) {
                    GuideCategoryPanel(
                        state = state,
                        onEnterGrid = { if (channels.isNotEmpty()) { categoriesOpen = false; enterGrid = true } },
                        restoreFocus = returnToGroup,
                        onRestored = { returnToGroup = false },
                        onGroup = { id, provider ->
                            IptvRepository.selectGroup(id, provider)
                            focused = null
                            timelineOffset = 0L
                        },
                        modifier = Modifier.fillMaxWidth(fraction).fillMaxHeight(),
                    )
                    Box(
                        Modifier.width(16.dp).fillMaxHeight()
                            .semantics { contentDescription = "Resize categories" }
                            .draggable(rememberDraggableState { delta ->
                                categoryFraction = (categoryFraction.coerceIn(minFraction, 0.42f) + delta / widthPx)
                                    .coerceIn(minFraction, 0.42f)
                            }, Orientation.Horizontal),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.width(4.dp).height(72.dp).background(colors.muted, RoundedCornerShape(2.dp)))
                    }

                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Left && !categoriesOpen) {
                            cancelFocusChange()
                            showGroups()
                        }
                    }
                }.focusGroup()) {
                    // Pull the timeline in so the whole two-hour window fits the window width.
                    val channelWidth = (maxWidth * (if (categoriesOpen) 0.46f else 0.35f)).coerceAtLeast(130.dp)
                    val availableWidth = (maxWidth - channelWidth - 14.dp).coerceAtLeast(1.dp)
                    val pxPerMinute = availableWidth / GUIDE_WINDOW_MINUTES.toFloat()
                    val cellWidth = pxPerMinute * 30f
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().height(62.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(Modifier.width(channelWidth), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { if (categoriesOpen) categoriesOpen = false else showGroups() }) {
                                    Icon(if (categoriesOpen) Icons.AutoMirrored.Rounded.KeyboardArrowLeft
                                        else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                        if (categoriesOpen) "Hide categories" else "Show categories", tint = colors.text)
                                }
                                Text(guideDate, color = colors.text, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f).padding(start = 10.dp))
                                Text(IptvTime.clock(nowMs), color = colors.text,
                                    modifier = Modifier.padding(end = 10.dp).clip(RoundedCornerShape(20.dp))
                                        .background(colors.panel).clickable { timelineOffset = 0L }
                                        .padding(horizontal = 12.dp, vertical = 6.dp))
                            }
                            repeat(GUIDE_WINDOW_MINUTES / 30) { index ->
                                Text(IptvTime.clock(windowStart + index * GUIDE_SLOT_MS),
                                    modifier = Modifier.width(cellWidth).padding(start = 6.dp),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1,
                                    color = if (index == 0) colors.text else colors.muted)
                            }
                        }
                        if (channels.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (state.refreshing) "Loading the guide…" else "No channels in this group.",
                                    color = colors.muted,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        } else {
                            Box(Modifier.fillMaxSize()) {
                                LazyColumn(Modifier.fillMaxSize().padding(end = 14.dp), state = listState) {
                                    itemsIndexed(channels, key = { _, channel -> channel.key }) { index, channel ->
                                        val firstVisible = index == listState.firstVisibleItemIndex
                                        val requester = remember { FocusRequester() }
                                        LaunchedEffect(enterGrid, firstVisible) {
                                            if (enterGrid && firstVisible) {
                                                requester.requestFocus()
                                                enterGrid = false
                                            }
                                        }
                                        GuideChannelRow(
                                            state = state,
                                            channel = channel,
                                            channelNumber = channel.number.takeIf { it > 0 } ?: (index + 1),
                                            nowMs = nowMs,
                                            windowStart = windowStart,
                                            minuteWidth = pxPerMinute,
                                            nameWidth = channelWidth,
                                            gridWidth = availableWidth,
                                            selected = channel.key == selected?.key,
                                            modifier = Modifier.focusRequester(requester),
                                            onLeft = { if (!categoriesOpen) { showGroups(); true } else false },
                                            onHighlight = {
                                                IptvRepository.selectChannel(channel)
                                                focused = null
                                            },
                                            focusedProgramme = focusedProgramme.takeIf { channel.key == selected?.key },
                                            onSelect = { direct ->
                                                IptvRepository.selectChannel(channel)
                                                focused = null
                                                playDirectly = direct
                                                activation++
                                            },
                                            onFocusProgramme = { programme ->
                                                IptvRepository.selectChannel(channel)
                                                focused = GuideFocus(channel.key, programme)
                                            },
                                        )
                                    }
                                }
                                if (nowMs in windowStart until (windowStart + GUIDE_WINDOW_MINUTES * 60_000L)) {
                                    val elapsed = (nowMs - windowStart) / 60_000f
                                    Box(
                                        Modifier.offset(x = channelWidth + pxPerMinute * elapsed - 4.dp)
                                            .size(10.dp).background(colors.focus, RoundedCornerShape(50)),
                                    )
                                    Box(
                                        Modifier.offset(x = channelWidth + pxPerMinute * elapsed)
                                            .width(2.dp).fillMaxHeight().background(colors.focus.copy(alpha = 0.85f)),
                                    )
                                }
                                NuvioDesktopVerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideToolbar(
    state: IptvUiState,
    search: String,
    onSearch: (String) -> Unit,
    onRefresh: () -> Unit,
    onGuideGrid: () -> Unit,
    onSettings: () -> Unit,
    onSource: (String?) -> Unit,
    categoriesOpen: Boolean,
    onToggleCategories: () -> Unit,
    onTimelineStep: (Int) -> Unit,
    onNow: () -> Unit,
) {
    val colors = GuideColors
    var sourceMenu by remember { mutableStateOf(false) }
    val sourceName = state.playlists.firstOrNull { it.id == state.selectedPlaylistId }?.name ?: "All sources"

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onToggleCategories,
            colors = ButtonDefaults.buttonColors(containerColor = colors.elevated, contentColor = colors.text),
            border = BorderStroke(1.dp, if (categoriesOpen) colors.focus else colors.line),
            shape = RoundedCornerShape(10.dp),
        ) {
            Icon(
                if (categoriesOpen) Icons.AutoMirrored.Rounded.KeyboardArrowLeft
                else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.focus,
            )
            Spacer(Modifier.width(6.dp))
            Text("Categories")
        }
        Box {
            if (sourceMenu) PlatformBackHandler(enabled = true) { sourceMenu = false }
            TextButton(onClick = { sourceMenu = true }) {
                Text(sourceName, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(" ▾", color = colors.muted)
            }
            DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                DropdownMenuItem(
                    text = { Text("All sources") },
                    onClick = {
                        sourceMenu = false
                        onSource(null)
                    },
                )
                state.playlists.filter { it.enabled && it.importLive }.forEach { playlist ->
                    DropdownMenuItem(
                        text = { Text(playlist.name) },
                        onClick = {
                            sourceMenu = false
                            onSource(playlist.id)
                        },
                    )
                }
            }
        }
        OutlinedTextField(
            value = search,
            onValueChange = onSearch,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall,
            placeholder = { Text("Search channels", style = MaterialTheme.typography.bodySmall) },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            },
            colors = guideSearchColors(),
        )
        IconButton(onClick = { onTimelineStep(-1) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Earlier programmes", tint = colors.text)
        }
        TextButton(onClick = onNow) {
            Text("Now", color = colors.focus)
        }
        IconButton(onClick = { onTimelineStep(1) }) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Later programmes", tint = colors.text)
        }
        IconButton(onClick = onRefresh, enabled = !state.refreshing) {
            if (state.refreshing) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = colors.muted)
            }
        }
        IconButton(onClick = onGuideGrid) {
            Icon(Icons.Filled.DateRange, "Guide display", tint = colors.muted)
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = "Live TV settings", tint = colors.muted)
        }
    }
}

@Composable
private fun guideSearchColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = GuideColors.text,
    unfocusedTextColor = GuideColors.text,
    focusedBorderColor = GuideColors.focus,
    unfocusedBorderColor = GuideColors.line,
    focusedContainerColor = GuideColors.panel,
    unfocusedContainerColor = GuideColors.panel,
    focusedPlaceholderColor = GuideColors.muted,
    unfocusedPlaceholderColor = GuideColors.muted,
    focusedLeadingIconColor = GuideColors.focus,
    unfocusedLeadingIconColor = GuideColors.muted,
    cursorColor = GuideColors.focus,
)

internal data class GuideCategoryRow(
    val id: String,
    val label: String,
    val count: Int,
    val provider: String? = null,
    val header: Boolean = false,
) {
    val key get() = "${if (header) "header" else "group"}:${provider?.length ?: 0}:${provider.orEmpty()}:$id"
}

internal fun guideCategoryRows(state: IptvUiState): List<GuideCategoryRow> {
    val visible = state.channelsIn(IptvGroup.ALL, state.selectedPlaylistId)
    val recent = state.recent.toSet()
    val providers = visible.groupBy { it.playlistId }
    return buildList {
        add(GuideCategoryRow(IptvGroup.FAVORITES, "Favorites", visible.count { it.key in state.favorites }))
        add(GuideCategoryRow(IptvGroup.RECENT, "Recently watched", visible.count { it.key in recent }))
        add(GuideCategoryRow(IptvGroup.ALL, "All channels", visible.size))
        for ((id, channels) in providers) {
            val byGroup = channels.groupBy { it.groupId }
            val section = state.selectedPlaylistId == null && (providers.size > 1 ||
                state.playlists.count { it.enabled && it.importLive } > 1 || state.selectedGroupPlaylistId != null)
            if (section) add(GuideCategoryRow(id, channels.first().playlistName, byGroup.size, id, header = true))
            // Stable sort keeps M3U and older cached groups in playlist order.
            val ordered = byGroup.entries.sortedBy { it.value.first().providerGroupOrder ?: Int.MAX_VALUE }
            for ((groupId, members) in ordered) {
                add(GuideCategoryRow(groupId, members.first().groupName, members.size, if (section) id else null))
            }
        }
    }
}

@Composable
private fun GuideCategoryPanel(
    state: IptvUiState,
    onGroup: (String, String?) -> Unit,
    onEnterGrid: () -> Unit,
    restoreFocus: Boolean,
    onRestored: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = GuideColors
    var query by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf(emptySet<String>()) }
    val groups = remember(
        state.channels, state.groups, state.hiddenChannels, state.hiddenGroups,
        state.selectedPlaylistId, state.favorites, state.recent, state.playlists, state.selectedGroupPlaylistId != null,
    ) { guideCategoryRows(state) }
    val filtered = remember(groups, query, collapsed) {
        val term = query.trim()
        groups.filter { row ->
            if (term.isNotEmpty()) row.label.contains(term, ignoreCase = true)
            else row.header || row.provider !in collapsed
        }
    }
    fun isSelected(row: GuideCategoryRow) = !row.header && row.id == state.selectedGroupId &&
        row.provider == state.selectedGroupPlaylistId
    val scrollState = rememberLazyListState()
    LaunchedEffect(query, state.selectedPlaylistId, restoreFocus, collapsed) {
        if (collapsed.isNotEmpty() && !restoreFocus && query.isEmpty()) return@LaunchedEffect
        val index = filtered.indexOfFirst { isSelected(it) }
        if (filtered.isNotEmpty()) {
            val selectedIsShortcut = state.selectedGroupId in listOf(IptvGroup.FAVORITES, IptvGroup.RECENT, IptvGroup.ALL)
            scrollState.scrollToItem(if (selectedIsShortcut) 0 else index.coerceAtLeast(0))
        }
    }

    LaunchedEffect(restoreFocus) {
        if (restoreFocus) {
            collapsed = collapsed - listOfNotNull(state.selectedGroupPlaylistId).toSet()
            query = ""
        }
    }
    Box(modifier) {
        Column {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search categories", maxLines = 1, style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = colors.muted) },
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                colors = guideSearchColors(),
            )
            if (state.selectedPlaylistId != null) {
                val label = state.playlists.firstOrNull { it.id == state.selectedPlaylistId }?.name ?: "Filtered"
                Row(Modifier.fillMaxWidth().height(40.dp)
                    .clickable { IptvRepository.selectPlaylistFilter(null) }
                    .semantics { contentDescription = "Clear provider filter" }
                    .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("All sources  ×", style = MaterialTheme.typography.labelMedium, color = colors.muted)
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier.fillMaxSize().focusProperties {
                        onExit = {
                            if (requestedFocusDirection == FocusDirection.Right) {
                                cancelFocusChange()
                                onEnterGrid()
                            }
                        }
                    }.focusGroup().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.key }) { row ->
                        val (id, name, count, provider) = row
                        if (row.header) {
                            val closed = id in collapsed
                            Row(Modifier.fillMaxWidth().height(42.dp)
                                .clickable {
                                    collapsed = if (closed) collapsed - id else collapsed + id
                                    query = ""
                                }.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(if (closed) "▸  " else "▾  ", color = colors.text)
                                Text(name.uppercase(), Modifier.weight(1f), color = colors.text, maxLines = 1,
                                    fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium)
                                Text(count.toString(), color = colors.muted, style = MaterialTheme.typography.labelSmall)
                            }
                            return@items
                        }
                        val selected = isSelected(row)
                        val shape = RoundedCornerShape(10.dp)
                        val requester = remember { FocusRequester() }
                        LaunchedEffect(selected, restoreFocus) {
                            if (selected && restoreFocus) {
                                requester.requestFocus()
                                onRestored()
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().height(52.dp).clip(shape)
                                .background(if (selected) colors.selection else colors.panel)
                                .border(if (selected) 2.dp else 1.dp, if (selected) colors.focus else Color.Transparent, shape)
                                .focusRequester(requester)
                                .onFocusChanged { if (it.isFocused && !selected) onGroup(id, provider) }
                                .onPreviewKeyEvent {
                                    if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) {
                                        onEnterGrid()
                                        true
                                    } else false
                                }
                                .selectable(selected = selected, role = Role.Tab,
                                    onClick = { if (selected) onEnterGrid() else onGroup(id, provider) })
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(name, Modifier.weight(1f), color = colors.text, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text(count.toString(), color = colors.muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                NuvioDesktopVerticalScrollbar(
                    scrollState,
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    backgroundColor = colors.panel,
                )
            }
        }
    }
}

@Composable
private fun GuideHero(
    state: IptvUiState,
    channel: IptvChannel?,
    focusedProgramme: IptvProgramme?,
    nowMs: Long,
    onPlay: (PlayerLaunch) -> Unit,
    previewAvailable: Boolean,
    activation: Long,
    playDirectly: Boolean,
    onTools: () -> Unit,
    onSettings: () -> Unit,
) {
    val colors = GuideColors
    var lastActivation by remember { mutableStateOf(activation) }
    var previewOpen by remember(channel?.key, previewAvailable) { mutableStateOf(false) }
    var previewController by remember(channel?.key, previewAvailable) {
        mutableStateOf<PlayerEngineController?>(null)
    }
    var previewError by remember(channel?.key, previewAvailable) { mutableStateOf(false) }
    var openingPlayer by remember(channel?.key, previewAvailable) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = colors.deep,
    ) {
        if (channel == null) {
            Box(Modifier.fillMaxWidth().height(196.dp), contentAlignment = Alignment.Center) {
                IconButton(onClick = onTools, modifier = Modifier.align(Alignment.TopEnd)) {
                    Icon(Icons.Filled.Search, "Guide controls", tint = colors.text)
                }
                Text(
                    text = "Pick a channel to see its programme guide.",
                    color = colors.muted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            return@Surface
        }
        val (current, next) = state.nowAndNext(channel, nowMs)
        val shown = focusedProgramme ?: current
        val launch = IptvRepository.channelLaunch(channel)
        val replay = shown?.let { IptvRepository.archiveLaunch(channel, it, nowMs) }
        fun openPlayer(target: PlayerLaunch) {
            val open = {
                previewOpen = false
                previewController = null
                openingPlayer = false
                IptvRepository.markRecent(channel)
                onPlay(target)
            }
            val controller = previewController
            if (previewOpen && controller != null) {
                openingPlayer = true
                controller.releaseBeforeNavigation(open) {
                    previewOpen = false
                    previewController = null
                    openingPlayer = false
                }
            } else open()
        }
        LaunchedEffect(activation) {
            if (activation != lastActivation) {
                lastActivation = activation
                if (previewAvailable && launch != null && !openingPlayer) {
                    if (playDirectly || previewOpen || previewError) openPlayer(launch) else previewOpen = true
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(20.dp)) {
            val previewWidth = maxWidth * 0.27f
            val logoSize = maxWidth * 0.108f
            Row(verticalAlignment = Alignment.CenterVertically) {
                GuideChannelLogo(channel, logoSize)
                Spacer(Modifier.width(22.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GuideChannelLogo(channel, 28.dp)
                        Text("  ${channel.number.takeIf { it > 0 } ?: ""} ${channel.name}  ·  ${channel.playlistName}",
                            Modifier.weight(1f), color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = onTools) {
                            Icon(Icons.Filled.Search, "Search and guide controls", tint = colors.text)
                        }
                        IconButton(onClick = onSettings) {
                            Icon(Icons.Filled.Settings, "Guide settings", tint = colors.text)
                        }
                    }
                    Text(shown?.title ?: channel.name, color = colors.text, fontWeight = FontWeight.Bold,
                        fontSize = 34.sp, lineHeight = 39.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (shown != null) {
                        Text("${IptvTime.clock(shown.startMs)} – ${IptvTime.clock(shown.stopMs)}   ·   ${programmeTimingLabel(shown, nowMs)}",
                            color = colors.text, maxLines = 1)
                        if (shown.isLive(nowMs)) LinearProgressIndicator(
                            progress = { shown.progress(nowMs) }, modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = colors.focus, trackColor = colors.line,
                        )
                    }
                    Text(shown?.description?.takeIf { it.isNotBlank() } ?: next?.let {
                        "Next ${IptvTime.clock(it.startMs)} · ${it.title}"
                    } ?: "No program information", color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (replay != null && shown != null) {
                        TextButton(enabled = !openingPlayer, onClick = { openPlayer(replay) }) {
                            Text(if (shown.isLive(nowMs)) "Start over" else "Watch replay", color = colors.focus)
                        }
                    }
                }
                Spacer(Modifier.width(22.dp))
                Box(
                    modifier = Modifier.width(previewWidth).aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(16.dp)).background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        previewError -> Text("Preview unavailable", color = colors.muted)
                        previewOpen && previewAvailable && launch != null -> key(launch.sourceUrl, launch.sourceHeaders) {
                            PlatformPlayerSurface(
                                sourceUrl = launch.sourceUrl,
                                sourceHeaders = launch.sourceHeaders,
                                modifier = Modifier.fillMaxSize(),
                                playerControlsState = PlayerControlsState(controlsVisible = false, inlinePreview = true),
                                onControllerReady = { previewController = it },
                                onSnapshot = {},
                                onError = { if (it != null) previewError = true },
                            )
                        }
                        previewAvailable && launch != null -> TextButton(onClick = { previewOpen = true }) {
                            Text("Press OK on a channel to preview", color = colors.muted)
                        }
                        else -> Text("Channel preview", color = colors.muted)
                    }
                    if (previewOpen && launch != null) {
                        Row(Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = 0.7f))) {
                            TextButton(enabled = !openingPlayer, onClick = { openPlayer(launch) }) {
                                Text("Watch", color = colors.text)
                            }
                            TextButton(enabled = !openingPlayer, onClick = {
                                previewError = false
                                previewController = null
                                previewOpen = false
                            }) { Text("Stop preview", color = colors.text) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideChannelRow(
    state: IptvUiState,
    channel: IptvChannel,
    channelNumber: Int,
    nowMs: Long,
    windowStart: Long,
    minuteWidth: Dp,
    nameWidth: Dp,
    gridWidth: Dp,
    selected: Boolean,
    focusedProgramme: IptvProgramme?,
    modifier: Modifier,
    onLeft: () -> Boolean,
    onHighlight: () -> Unit,
    onSelect: (Boolean) -> Unit,
    onFocusProgramme: (IptvProgramme) -> Unit,
) {
    val colors = GuideColors
    val favorite = channel.key in state.favorites
    val favoriteLabel = if (favorite) "Remove from favorites" else "Add to favorites"
    var menuAt by remember(channel.key) { mutableStateOf<Offset?>(null) }
    if (menuAt != null) PlatformBackHandler(enabled = true) { menuAt = null }
    val density = LocalDensity.current
    val programmes = state.programmesFor(channel)
    val windowEnd = windowStart + GUIDE_WINDOW_MINUTES * 60_000L
    val visibleProgrammes = programmes.filter { it.stopMs > windowStart && it.startMs < windowEnd }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .onFocusChanged { if (it.isFocused) onHighlight() }
            .onKeyEvent { it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft && onLeft() }
            .secondaryClickAt { position -> menuAt = position }
            .clickable { onSelect(false) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        menuAt?.let { at ->
            DropdownMenu(
                expanded = true, onDismissRequest = { menuAt = null },
                offset = with(density) { DpOffset(at.x.toDp(), at.y.toDp() - 60.dp) },
            ) {
                DropdownMenuItem(text = { Text("Watch live") }, onClick = { menuAt = null; onSelect(true) })
                DropdownMenuItem(text = { Text(favoriteLabel) }, onClick = {
                    menuAt = null
                    IptvRepository.toggleFavorite(channel)
                })
                DropdownMenuItem(text = { Text("Hide channel") }, onClick = {
                    menuAt = null
                    IptvRepository.hideChannel(channel)
                })
            }
        }
        Row(
            modifier = Modifier.width(nameWidth).fillMaxHeight().padding(end = 6.dp)
                .background(if (selected) colors.selection else colors.panel, RoundedCornerShape(8.dp))
                .border(if (selected) 2.dp else 1.dp,
                    if (selected) colors.focus else Color.Transparent,
                    RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = channelNumber.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = colors.muted,
                modifier = Modifier.width(44.dp),
            )
            GuideChannelLogo(channel, 40.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = channel.name,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.text,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = { IptvRepository.toggleFavorite(channel) }, modifier = Modifier.size(38.dp)) {
                Icon(if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                    "$favoriteLabel · ${channel.name}", tint = if (favorite) Color(0xFFFFC345) else colors.muted)
            }
        }
        Box(
            modifier = Modifier.width(gridWidth).fillMaxHeight().clip(RoundedCornerShape(10.dp)).background(colors.panel),
        ) {
            repeat(GUIDE_WINDOW_MINUTES / 30) { index ->
                Box(
                    Modifier
                        .offset(x = minuteWidth * 30f * index)
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.line),
                )
            }
            Box(Modifier.fillMaxSize()) {
                if (visibleProgrammes.isEmpty()) {
                    Text(
                        text = if (programmes.isEmpty()) channel.name else "No listings in this time window",
                        style = MaterialTheme.typography.bodySmall,
                        fontStyle = FontStyle.Italic,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp),
                    )
                }
                visibleProgrammes.forEach { programme ->
                    val start = maxOf(programme.startMs, windowStart)
                    val stop = minOf(programme.stopMs, windowEnd)
                    val offset = minuteWidth * ((start - windowStart) / 60_000f)
                    val width = minuteWidth * ((stop - start) / 60_000f).coerceAtLeast(1f)
                    GuideProgrammeCell(
                        programme = programme,
                        live = programme.isLive(nowMs),
                        selected = focusedProgramme?.let { focused ->
                            focused.startMs == programme.startMs && focused.title == programme.title
                        } == true,
                        width = width,
                        onClick = { onFocusProgramme(programme) },
                        modifier = Modifier.offset(x = offset).padding(vertical = 4.dp, horizontal = 1.dp),
                    )
                }
            }
        }
    }
}

private fun programmeTimingLabel(programme: IptvProgramme, nowMs: Long): String {
    if (programme.isLive(nowMs)) {
        val minutes = ((programme.stopMs - nowMs) / 60_000L).coerceAtLeast(0)
        return if (minutes < 1) "Live · less than a minute left" else "Live · $minutes min left"
    }
    if (nowMs < programme.startMs) {
        val totalMinutes = ((programme.startMs - nowMs) / 60_000L).coerceAtLeast(1)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        val wait = when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes} min"
            hours > 0 -> "${hours}h"
            else -> "$minutes min"
        }
        return "Starts in $wait"
    }
    return "Ended"
}

@Composable
private fun GuideProgrammeCell(
    programme: IptvProgramme,
    live: Boolean,
    selected: Boolean,
    width: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = GuideColors
    Surface(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .onFocusChanged { if (it.isFocused) onClick() }
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) colors.selection else colors.elevated,
        border = when {
            selected -> BorderStroke(2.dp, colors.focus)
            live -> BorderStroke(1.dp, colors.focus.copy(alpha = 0.26f))
            else -> null
        },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 7.dp, vertical = 5.dp)) {
            Text(
                text = programme.title,
                style = MaterialTheme.typography.labelSmall,
                color = colors.text,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (live) "ON NOW · ${IptvTime.clock(programme.startMs)}" else IptvTime.clock(programme.startMs),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = if (live) colors.focus else colors.muted,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun GuideChannelLogo(channel: IptvChannel, size: Dp) {
    val colors = GuideColors
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (!channel.logo.isNullOrBlank()) {
            NuvioAsyncImage(
                model = channel.logo,
                contentDescription = channel.name,
                modifier = Modifier.fillMaxSize().padding(3.dp),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                text = channel.name.take(1).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = colors.muted,
            )
        }
    }
}

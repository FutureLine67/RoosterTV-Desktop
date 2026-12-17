package com.nuvio.app.features.search

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.secondaryClick
import com.nuvio.app.controller.ControllerFocusZone
import com.nuvio.app.controller.controllerFocusable
import com.nuvio.app.features.iptv.*
import com.nuvio.app.features.player.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class LiveResults(val hits: List<LiveSearchHit>, val now: Long)

@Composable
internal fun rememberLiveResults(state: IptvUiState, query: String, enabled: Boolean): LiveResults {
    val q = query.trim()
    if (!enabled || q.length < 2 || state.channels.isEmpty()) return LiveResults(emptyList(), 0)
    return key(q, state.playlists, state.hiddenChannels, state.hiddenGroups) {
        val result by produceState(LiveResults(emptyList(), 0), state.channels, state.programmes) {
            delay(300)
            while (true) {
                val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                value = LiveResults(withContext(Dispatchers.Default) { searchLiveTv(state, q, now) }, now)
                delay(60_000)
            }
        }
        result
    }
}

internal class SearchPreview {
    var channel by mutableStateOf<IptvChannel?>(null)
        private set
    var controller: PlayerEngineController? = null
    var failed by mutableStateOf(false)
    private var opening = false

    fun select(target: IptvChannel?) {
        if (opening) return
        controller = null
        failed = false
        channel = target
    }

    fun watch(target: IptvChannel, play: (PlayerLaunch) -> Unit) {
        if (opening) return
        val launch = IptvRepository.channelLaunch(target) ?: run {
            select(target)
            failed = true
            return
        }
        val start = {
            opening = false
            select(null)
            IptvRepository.markRecent(target)
            play(launch)
        }
        val engine = controller
        if (engine == null) start() else {
            opening = true
            engine.releaseBeforeNavigation(start) { opening = false; failed = true }
        }
    }
}

@Composable
internal fun SearchPreviewBar(preview: SearchPreview, channel: IptvChannel, play: (PlayerLaunch) -> Unit) {
    val launch = remember(channel) { IptvRepository.channelLaunch(channel) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 52.dp).padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (launch != null && !preview.failed) key(launch.sourceUrl, launch.sourceHeaders) {
            PlatformPlayerSurface(
                sourceUrl = launch.sourceUrl, sourceHeaders = launch.sourceHeaders,
                modifier = Modifier.height(126.dp).aspectRatio(16f / 9f).background(Color.Black),
                playerControlsState = PlayerControlsState(controlsVisible = false, inlinePreview = true),
                onControllerReady = { if (channel == preview.channel) preview.controller = it },
                onSnapshot = {},
                onError = { if (it != null && channel == preview.channel) preview.failed = true },
            )
        }
        Column(Modifier.weight(1f)) {
            Text(channel.name, color = Color.White, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (preview.failed || launch == null) "Preview unavailable" else "Select again to watch full screen",
                color = Color.LightGray)
        }
        TextButton(onClick = { preview.watch(channel, play) }, enabled = launch != null) { Text("Watch live") }
        TextButton(onClick = { preview.select(null) }) { Text("Stop preview") }
    }
}

internal fun LazyListScope.liveSearchRows(
    results: LiveResults, view: String, padding: Dp, columns: Int, limit: Int,
    favorites: Set<String>, playing: String?, first: FocusRequester,
    onView: (String) -> Unit, onMore: () -> Unit,
    onSelect: (IptvChannel) -> Unit, onWatch: (IptvChannel) -> Unit,
) {
    if (results.hits.isEmpty()) return
    val posters = view == "posters"
    val count = if (view == "list") 1 else columns
    val changeView = { onView(when (view) { "cards" -> "list"; "list" -> "posters"; else -> "cards" }) }
    item(key = "live-tv-header") {
        Row(Modifier.padding(horizontal = padding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Live TV", color = Color.White, style = MaterialTheme.typography.headlineSmall)
            TextButton(
                modifier = Modifier.controllerFocusable("live_search_view", ControllerFocusZone.Content,
                    groupKey = "live_search_header", onSelect = changeView),
                onClick = changeView,
                colors = ButtonDefaults.textButtonColors(containerColor = Color(0xFF303030)),
            ) { Text("View: ${view.replaceFirstChar { it.uppercase() }}", color = Color.White) }
        }
    }
    val card: @Composable (LiveSearchHit, Modifier) -> Unit = { hit, modifier ->
        LiveResultCard(hit, results.now, hit.channel.key in favorites, playing == hit.channel.key, posters,
            if (hit == results.hits.first()) modifier.focusRequester(first) else modifier,
            row = if (posters) 0 else results.hits.indexOf(hit) / count,
            onSelect = { onSelect(hit.channel) }, onWatch = { onWatch(hit.channel) })
    }
    if (posters) {
        item(key = "live-tv-posters") {
            LazyRow(contentPadding = PaddingValues(horizontal = padding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(results.hits, key = { it.channel.key }) { card(it, Modifier.width(164.dp)) }
            }
        }
    } else {
        val rows = results.hits.take(limit).chunked(count)
        items(rows, key = { "live-tv-${it.first().channel.key}" }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = padding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { hit -> key(hit.channel.key) { card(hit, Modifier.weight(1f)) } }
                repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (results.hits.size > limit) item(key = "live-tv-more") {
            TextButton(onClick = onMore, modifier = Modifier.padding(horizontal = padding)
                .controllerFocusable("live_search_more", ControllerFocusZone.Content,
                    groupKey = "live_search_more", onSelect = onMore)) {
                Text("Show ${minOf(24, results.hits.size - limit)} more", color = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LiveResultCard(
    hit: LiveSearchHit, now: Long, favorite: Boolean, playing: Boolean, poster: Boolean,
    modifier: Modifier, row: Int, onSelect: () -> Unit, onWatch: () -> Unit,
) {
    val channel = hit.channel
    val program = hit.program
    val live = program?.isLive(now) == true
    var menu by remember(channel.key) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember(channel.key) { FocusRequester() }
    val shape = RoundedCornerShape(14.dp)
    val favoriteText = if (favorite) "Remove from favorites" else "Add to favorites"
    val tag = when {
        playing -> "PLAYING"
        live -> "LIVE"
        program != null -> "UPCOMING"
        else -> null
    }
    val info: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(remember(hit) { hit.displayTitle() }, fontWeight = FontWeight.SemiBold,
                color = Color.White, fontSize = if (poster) 15.sp else 18.sp, lineHeight = 22.sp,
                maxLines = if (poster) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (program != null) Text("CH: ${channel.name}", color = Color.LightGray,
                maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(program?.let { IptvTime.clock(it.startMs) + " – " + IptvTime.clock(it.stopMs) },
                channel.playlistName).joinToString(" · "), color = Color(0xFFBBBBBB),
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
        }
    }
    Box(modifier.height(if (poster) 284.dp else 132.dp).onFocusChanged { focused = it.hasFocus }
        .clip(shape).background(if (focused) Color(0xFF353535) else Color(0xFF202020))
        .then(if (focused || playing) Modifier.border(2.dp, if (focused) Color.White else Color(0xFFE82939), shape) else Modifier)
        .focusRequester(requester)
        .controllerFocusable(
            id = "live_search_${channel.key}", zone = ControllerFocusZone.Content,
            groupKey = "live_search_row_$row", hideFocusRing = true,
            onFocused = { requester.requestFocus() }, onSelect = onSelect,
            secondaryActionLabel = "Options", onSecondaryAction = { menu = true },
        )
        .secondaryClick { menu = true }
        .onPreviewKeyEvent {
            if (it.isShiftPressed && it.key == Key.F10) {
                if (it.type == KeyEventType.KeyDown) menu = true
                true
            } else false
        }.combinedClickable(onClick = onSelect, onLongClick = { menu = true })) {
        val logo: @Composable (Modifier) -> Unit = { m ->
            Box(m.background(Color.Black.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                GuideChannelLogo(channel, if (poster) 112.dp else 68.dp)
                if (tag != null) Text(tag, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                        .background(if (live || playing) Color(0xFFCF2031) else Color.Black, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp))
                if (live) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .height(3.dp).background(Color.DarkGray)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(program.progress(now)).background(Color(0xFFE82939)))
                }
            }
        }
        if (poster) Column {
            logo(Modifier.fillMaxWidth().height(188.dp))
            info(Modifier.padding(8.dp))
        } else Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            logo(Modifier.fillMaxHeight().width(92.dp))
            info(Modifier.weight(1f).padding(start = 10.dp, end = 42.dp))
        }
        IconButton(onClick = { IptvRepository.toggleFavorite(channel) },
            modifier = Modifier.align(if (poster) Alignment.TopEnd else Alignment.CenterEnd).size(40.dp)) {
            Icon(if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder, "$favoriteText · ${channel.name}",
                tint = if (favorite) Color(0xFFFFCC40) else Color.White)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Watch live") }, onClick = { menu = false; onWatch() })
            DropdownMenuItem(text = { Text(favoriteText) }, onClick = { menu = false; IptvRepository.toggleFavorite(channel) })
            DropdownMenuItem(text = { Text("Hide channel") }, onClick = { menu = false; IptvRepository.hideChannel(channel) })
        }
    }
}

package com.nuvio.app.features.sports

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.components.tvPreview
import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.player.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private fun clinchColor(mark: String) = if (mark == "e") Color(0xFFFF7676) else Color(0xFF62E6AD)

@Composable
internal fun SportsTablesPane(
    state: SportsUiState,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    onOpenGame: (SportsGame) -> Unit = {},
    onPlay: (PlayerLaunch) -> Unit = {},
    rosterColors: Map<String, Map<String, Long>> = emptyMap(),
    loadTable: suspend (SportsLeague) -> List<SportsStandingGroup> = ::loadSportsStandings,
) {
    val colors = MaterialTheme.nuvio.colors
    val leagues = remember(state.selectedSport, state.hiddenLeagues, state.follows, state.leagueFollows, state.preferences) {
        state.tableLeagues()
    }
    var leagueId by remember { mutableStateOf<String?>(null) }
    val selected = leagues.firstOrNull { it.id == leagueId } ?: leagues.firstOrNull()
    if (selected == null) {
        Text("No standings available for these leagues.", color = colors.textMuted)
        return
    }
    var groups by remember(selected) { mutableStateOf(emptyList<SportsStandingGroup>()) }
    var failure by remember(selected) { mutableStateOf(false) }
    var loading by remember(selected) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var scope by remember(selected) { mutableStateOf(TableScope.Division) }
    var tab by remember(selected) { mutableStateOf<String?>(null) }
    var highlighted by remember(selected, tab, scope) { mutableStateOf<String?>(null) }
    var card by remember(selected) { mutableStateOf<SportsStanding?>(null) }
    val logos by SportsApi.leagueLogos.collectAsState()
    LaunchedEffect(selected, retry) {
        loading = true
        failure = false
        try {
            groups = loadTable(selected)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failure = true
        } finally {
            loading = false
        }
    }
    fun mine(row: SportsStanding) = state.follows.any { it.matches(row.asTeam(), selected.id) }
    val tabs = groups.map { it.tab }.distinct()
    val currentTab = tab ?: groups.firstOrNull { it.teams.any(::mine) }?.tab ?: tabs.firstOrNull()
    val visible = remember(groups, scope, currentTab) { tableGroups(groups, scope, currentTab, selected.name) }
    val rows = visible.flatMap { it.teams }
    val focused = rows.firstOrNull { it.name == highlighted } ?: rows.firstOrNull(::mine) ?: rows.firstOrNull()
    val tableState = rememberLazyListState()
    LaunchedEffect(visible, state.follows) {
        var index = 0
        for (group in visible) {
            val position = group.teams.indexOfFirst(::mine)
            if (position >= 0) {
                tableState.scrollToItem((index + position - 3).coerceAtLeast(0))
                return@LaunchedEffect
            }
            index += group.teams.size + 1
        }
        tableState.scrollToItem(0)
    }
    fun games(row: SportsStanding) = (state.games + state.followedGames).filter { game ->
        sportsTeamFamily(game.league.id) == sportsTeamFamily(selected.id) &&
            game.teams.any { if (row.id.isNotEmpty()) it.id == row.id else it.name == row.name }
    }.distinctBy { it.matchKey }.sortedBy { it.startMs }

    Row(modifier, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Column(Modifier.weight(0.58f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(leagues, key = { it.id }) { league ->
                    TablePill(league.name, league == selected, logos[league.id], outlined = true) { leagueId = league.id }
                }
            }
            if (groups.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (groups.any { it.parent != null }) {
                        TableScope.entries.forEach { view ->
                            TablePill(view.name, scope == view) { scope = view }
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    if (scope != TableScope.League && tabs.size > 1) tabs.forEach { name ->
                        TablePill(tableTab(name), currentTab == name) { tab = name }
                    }
                }
            }
            when {
                loading -> CircularProgressIndicator()
                failure -> {
                    Text("Could not load standings for ${selected.name}.", color = colors.textMuted)
                    TextButton(onClick = { retry++ }) { Text("Retry") }
                }
                groups.isEmpty() -> Text("The feed has no standings for ${selected.name}.", color = colors.textMuted)
                else -> {
                    val columns = sportsStandingColumns(rows).filterNot { (key, _) ->
                        key == "gamesBehind" && scope != TableScope.Division
                    }
                    val scroll = rememberScrollState()
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val width = maxOf(maxWidth, 190.dp + 53.dp * columns.size)
                        Column(Modifier.horizontalScroll(scroll).width(width)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("TEAM", Modifier.weight(1f).padding(start = 72.dp), color = colors.textMuted, style = MaterialTheme.typography.labelSmall)
                                columns.forEach { (_, label) ->
                                    Text(label, Modifier.width(53.dp), color = colors.textMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            LazyColumn(state = tableState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                visible.forEach { group ->
                                    item {
                                        Text(group.divisionName.uppercase(), color = colors.textMuted,
                                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(top = 10.dp, start = 8.dp))
                                    }
                                    items(group.teams.size) { index ->
                                        val row = group.teams[index]
                                        val team = row.asTeam().copy(color = row.color ?: rosterColors[selected.id]?.get(row.id))
                                        val picked = focused == row
                                        Surface(onClick = { highlighted = row.name; card = row },
                                            color = Color(0xFF23232A), shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().tvPreview { highlighted = row.name },
                                            border = if (picked) BorderStroke(2.dp, Color(0xFFFFD476)) else null) {
                                            Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(
                                                listOf(teamColor(team).copy(alpha = 0.65f), Color.Transparent)))
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Text("${row.rank ?: index + 1}", Modifier.width(34.dp), color = Color.White)
                                                TeamLogo(team, 30.dp, tile = false)
                                                Spacer(Modifier.width(8.dp))
                                                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(row.shortName + (if (mine(row)) " ★" else ""),
                                                        Modifier.weight(1f, fill = false), color = Color.White, fontWeight = FontWeight.Bold,
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    row.clinch?.let { mark ->
                                                        Text(" $mark", color = clinchColor(mark), style = MaterialTheme.typography.labelSmall)
                                                    }
                                                }
                                                columns.forEach { (key, _) ->
                                                    val value = row.stats[key].orEmpty()
                                                    Text(value, Modifier.width(53.dp), color = when {
                                                        key == "streak" && value.startsWith("L") -> Color(0xFFFF7676)
                                                        key == "streak" && value.startsWith("W") -> Color(0xFF62E6AD)
                                                        else -> Color.White
                                                    }, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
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
        }
        Column(Modifier.weight(0.42f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val upcoming = focused?.let { row -> games(row).firstOrNull { !it.finished } }
            TablePreview(active, upcoming, onOpenGame, onPlay)
            if (focused != null) {
                val group = visible.first { focused in it.teams }
                val place = standingPlace(focused.rank ?: (group.teams.indexOf(focused) + 1), group)
                Surface(onClick = { card = focused }, color = Color(0xFF282930), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text((focused.name + (if (mine(focused)) " ★" else "") + " · " + place).uppercase(),
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = colors.textMuted)
                        val summary = focused.recordSummary(scope == TableScope.Division)
                        if (summary.isNotEmpty()) Text(summary, color = Color.White)
                        upcoming?.let {
                            val opponent = when (focused.id.takeIf(String::isNotBlank)) {
                                it.away?.id -> it.home?.let { team -> "@ ${team.displayName}" }
                                it.home?.id -> it.away?.let { team -> "vs ${team.displayName}" }
                                else -> null
                            }
                            Text("Next · ${opponent ?: it.shortName} · ${SportsTime.dayLabel(SportsTime.isoOf(it.startMs))} ${SportsTime.clock(it.startMs)}",
                                color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text("Select a team for its card", color = colors.textMuted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            val legend = rows.mapNotNull { row -> row.clinch?.let { mark -> row.clinchText?.let { mark to it } } }.distinct()
            if (legend.isNotEmpty()) Column(Modifier.fillMaxWidth().background(Color(0xFF282930), RoundedCornerShape(16.dp))
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                legend.forEach { (mark, label) ->
                    Row {
                        Text(mark, Modifier.width(28.dp), color = clinchColor(mark), fontWeight = FontWeight.Bold)
                        Text(label, color = colors.textSecondary)
                    }
                }
            }
        }
    }
    card?.let { row ->
        AlertDialog(onDismissRequest = { card = null }, title = { Text(row.name) }, text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(sportsStandingColumns(listOf(row))) { (key, label) -> Text("$label    ${row.stats[key]}") }
                items(games(row)) { game ->
                    TextButton(onClick = { card = null; onOpenGame(game) }) {
                        Text("${SportsTime.dayLabel(SportsTime.isoOf(game.startMs))} · ${game.shortName}")
                    }
                }
            }
        }, confirmButton = {
            TextButton(onClick = { SportsRepository.toggleTeam(selected, row.asTeam()); card = null }) {
                Text(if (mine(row)) "Unfollow" else "Follow")
            }
        }, dismissButton = { TextButton(onClick = { card = null }) { Text("Done") } })
    }
}

@Composable
private fun TablePill(label: String, selected: Boolean, logo: String? = null, outlined: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50),
        color = if (selected && !outlined) Color.White else if (outlined) Color(0xFF23242B) else Color.Transparent,
        border = if (outlined && selected) BorderStroke(2.dp, Color.White) else null) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (logo != null) NuvioAsyncImage(model = logo, contentDescription = null, modifier = Modifier.size(23.dp))
            Text(label, color = if (selected && !outlined) Color.Black else Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun TablePreview(
    active: Boolean,
    game: SportsGame?,
    onOpenGame: (SportsGame) -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    initialChannel: IptvChannel? = null,
    matches: List<SportsChannelHit> = emptyList(),
    onStop: () -> Unit = {},
) {
    var choosing by remember(game?.matchKey) { mutableStateOf(false) }
    var channel by remember(active, initialChannel) { mutableStateOf(initialChannel) }
    val iptv by IptvRepository.uiState.collectAsState()
    val current = channel?.takeIf { active && it.key !in iptv.hiddenChannels && it.groupId !in iptv.hiddenGroups }
    val first = remember(current, iptv.playlists, iptv.streamFormat) { current?.let { IptvRepository.channelLaunch(it) } }
    var replacement by remember(first, game?.matchKey) { mutableStateOf<PlayerLaunch?>(null) }
    val launch = replacement ?: first
    var controller by remember(launch) { mutableStateOf<PlayerEngineController?>(null) }
    var error by remember(launch) { mutableStateOf(false) }
    var opening by remember(launch) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(18.dp)).background(Color.Black),
        contentAlignment = Alignment.Center) {
        if (launch == null || error) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color(0xFF9398A6), modifier = Modifier.size(38.dp))
                Spacer(Modifier.height(8.dp))
                Text(if (error || current != null) "Preview unavailable" else "Pick a game to watch here",
                    color = Color.White, fontWeight = FontWeight.Bold)
                if (game != null) TextButton(onClick = { onOpenGame(game) }) {
                    Text(game.shortName, color = Color.LightGray, maxLines = 1)
                }
                if (initialChannel != null) TextButton(onClick = onStop) { Text("Stop preview", color = Color.White) }
                if (active && iptv.channels.isNotEmpty()) TextButton(onClick = { choosing = true }) {
                    Text("Pick a channel", color = Color.White)
                }
            }
        } else key(launch.sourceUrl, launch.sourceHeaders) {
            val scope = rememberCoroutineScope()
            var started by remember { mutableStateOf(false) }
            fun withBackups() = if (replacement != null) launch else launch.withGameBackups(matches)
            fun failed() {
                if (opening || error) return
                val next = withBackups().nextLiveChannel()
                val player = controller
                if (next == null || player == null) {
                    error = true
                    return
                }
                opening = true
                player.releaseBeforeNavigation({
                    if (scope.isActive) replacement = next
                }) { if (scope.isActive) error = true }
            }
            val latestFailure by rememberUpdatedState(::failed)
            LaunchedEffect(Unit) {
                delay(LIVE_CHANNEL_STARTUP_SECONDS * 1_000L)
                if (!started) latestFailure()
            }
            PlatformPlayerSurface(
                sourceUrl = launch.sourceUrl, sourceHeaders = launch.sourceHeaders, modifier = Modifier.fillMaxSize(),
                playerControlsState = PlayerControlsState(controlsVisible = false, inlinePreview = true),
                onControllerReady = { controller = it },
                onSnapshot = { if (it.isEnded) latestFailure() else if (!it.isLoading) started = true },
                onError = { if (it != null) latestFailure() },
            )
            Row(Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = 0.72f))) {
                TextButton(enabled = !opening && controller != null, onClick = {
                    opening = true
                    controller?.releaseBeforeNavigation({
                        channel = null
                        onStop()
                        onPlay(withBackups())
                    }) { opening = false; error = true }
                }) { Text("Watch", color = Color.White) }
                TextButton(enabled = !opening, onClick = { channel = null; onStop() }) { Text("Stop preview", color = Color.White) }
            }
        }
    }
    if (choosing && active) SportsChannelPicker(game, iptv, onDismiss = { choosing = false }, onPick = {
        error = false
        replacement = null
        channel = it
        choosing = false
    })
}

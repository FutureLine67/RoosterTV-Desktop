package com.nuvio.app.features.sports

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.secondaryClick
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.nuvio.app.features.home.components.tvPreview
import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvUiState
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.coroutines.*

internal fun SportsUiState.listedGames(): List<SportsGame> {
    val enabled = eventLeagueIds
    return games.filter { includesEvent(it, enabled) }.distinctBy { it.matchKey }
}

private val leagueRanks = sportsLeagues.mapIndexed { index, league -> league.id to index }.toMap()

internal fun SportsUiState.leaguesForSport(): List<SportsLeague> {
    val sport = selectedSport ?: return emptyList()
    val active = eventLeagueIds
    val scheduled = games.mapTo(mutableSetOf()) { it.league.id }
    return sportsLeagues.filter { it.sport == sport && it.id in active && !it.guideOnly }
        .sortedByDescending { it.id in scheduled }
}

private val periodClock = Regex("""(\d{1,2}):(\d{2})\s*(?:-\s*)?(\d{1,2})(st|nd|rd|th)""")

internal fun SportsGame.liveClock(): String {
    if (league.guideOnly) return "Started " + SportsTime.clock(startMs)
    val time = periodClock.matchEntire(statusShort)?.groupValues ?: return statusShort.ifBlank { "Live now" }
    return time[3] + time[4] + " · " + time[1] + ":" + time[2]
}

internal fun SportsGame.progress(now: Long): Float {
    val time = periodClock.matchEntire(statusShort)?.groupValues
    val format = when (league.sport) {
        "Hockey" -> 3 to 1200
        "American football" -> 4 to 900
        "Basketball" -> when (league.id) {
            "basketball/nba" -> 4 to 720
            "basketball/mens-college-basketball" -> 2 to 1200
            else -> 4 to 600
        }
        else -> null
    }
    if (time != null && format != null) {
        val (periods, length) = format
        val remaining = (time[1].toInt() * 60 + time[2].toInt()).coerceIn(0, length)
        val period = time[3].toInt().coerceIn(1, periods + 1)
        return ((period * length - remaining).toFloat() / (periods * length)).coerceIn(0f, 1f)
    }
    val duration = endMs?.minus(startMs)?.takeIf { it > 0 } ?: 7200000L
    return ((now - startMs).toFloat() / duration).coerceIn(.02f, .98f)
}

internal fun SportsUiState.eventSections(): List<Pair<String, List<SportsGame>>> {
    val visible = visibleGames.distinctBy { it.matchKey }
    val followed = follows.groupBy { it.leagueId }
    fun mine(game: SportsGame) = game.league.id in leagueFollows ||
        followed[game.league.id]?.any { follow -> game.teams.any { follow.matches(it, game.league.id) } } == true
    return listOf(
        "LIVE NOW" to visible.filter { it.live }.sortedWith(compareByDescending<SportsGame> { mine(it) }
            .thenBy { leagueRanks[it.league.id] ?: Int.MAX_VALUE }.thenBy { it.startMs }),
        "UPCOMING" to visible.filter { !it.live && !it.finished }.sortedBy { it.startMs },
        "FINISHED" to visible.filter { it.finished }.sortedByDescending { it.startMs },
    ).filter { it.second.isNotEmpty() }
}

@Composable
internal fun AllSportsEvents(
    state: SportsUiState, iptv: IptvUiState, active: Boolean, hideScores: Boolean,
    onEdit: () -> Unit, onOpen: (SportsGame) -> Unit, onPlay: (PlayerLaunch) -> Unit,
) {
    val today = SportsTime.todayIso()
    val days = remember(today) { (-1..5).map { SportsTime.shiftIso(today, it) } }
    val sections = remember(state) { state.eventSections() }
    val leagues = remember(state.hiddenLeagues, state.follows, state.leagueFollows) { state.eventLeagueIds }
    val sports = remember(leagues, state.games) {
        val available = state.listedGames().map { it.league.sport }.toSet()
        (sportsLeagues.map { it.sport } + available).distinct().filter { it in available }
    }
    val leagueChoices = remember(state.selectedSport, leagues, state.games) { state.leaguesForSport() }
    var highlighted by rememberSaveable(state.day, state.selectedSport, state.selectedLeagueId) { mutableStateOf<String?>(null) }
    val current = sections.firstNotNullOfOrNull { (_, games) -> games.firstOrNull { it.matchKey == highlighted } }
        ?: sections.firstOrNull()?.second?.firstOrNull()
    var preview by remember(active, current?.matchKey, state.day, com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) { mutableStateOf<IptvChannel?>(null) }
    var watchRequest by remember(active, state.day, state.selectedSport, state.selectedLeagueId) { mutableStateOf<String?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = maxWidth >= 760.dp
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Column(Modifier.weight(if (split) 1.4f else 1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DaySelector(days, today, state.day, SportsRepository::selectDay)
                SportSelector(sports, state.selectedSport, SportsRepository::selectSport)
                if (leagueChoices.isNotEmpty()) LeagueSelector(leagueChoices, state.selectedLeagueId)
                Surface(onClick = onEdit, shape = RoundedCornerShape(12.dp), color = Color.White.copy(.06f),
                    border = BorderStroke(1.dp, Color.White.copy(.1f))) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp)) {
                        Text("Showing ${leagues.size} leagues", Modifier.weight(1f), color = Color.LightGray)
                        Text("Edit League List  ›", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
                if (state.selectedLeagueId != null && leagueChoices.none { it.id == state.selectedLeagueId }) TextButton(onClick = { SportsRepository.selectLeague(null) }) {
                    Text("Show all leagues", color = Color.White)
                }
                if (sections.isEmpty()) {
                    Text(if (state.loading) "Finding games…" else "No games on this day", color = Color.LightGray)
                }
                key(state.day, state.selectedSport, state.selectedLeagueId) {
                    // LazyColumn includes headings. Keep remote navigation in game order and
                    // wait for an off-screen destination to be composed before requesting focus.
                    val list = androidx.compose.foundation.lazy.rememberLazyListState()
                    val order = remember(sections) { sections.flatMap { it.second }.map { it.matchKey } }
                    val slots = remember(sections) {
                        var index = 0
                        buildMap {
                            sections.forEach { (_, group) ->
                                index++
                                group.forEach { put(it.matchKey, index++) }
                            }
                        }
                    }
                    var pending by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(active, order.isEmpty()) {
                        if (active && order.isNotEmpty()) pending = highlighted?.takeIf { it in slots } ?: order.first()
                    }
                    LaunchedEffect(pending, slots) {
                        val slot = slots[pending] ?: return@LaunchedEffect
                        if (list.layoutInfo.visibleItemsInfo.none { it.index == slot }) {
                            list.scrollToItem(if (slot == 1) 0 else slot)
                        }
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        sections.forEach { (heading, games) ->
                            item(key = heading) {
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (heading == "LIVE NOW") Box(Modifier.padding(end = 8.dp).size(10.dp)
                                        .background(Color(0xFFE63936), RoundedCornerShape(50)))
                                    Text(heading, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold)
                                    Text(countLabel(games.size, "game"), color = Color.LightGray)
                                }
                            }
                            items(games, key = { it.matchKey }) { game ->
                                val requester = remember { FocusRequester() }
                                val target = pending == game.matchKey
                                LaunchedEffect(target) {
                                    if (target && requester.requestFocus()) pending = null
                                }
                                EventScore(game, hideScores, false, current?.matchKey == game.matchKey,
                                    { highlighted = game.matchKey }, { onOpen(game) },
                                    modifier = Modifier.focusRequester(requester).onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        val step = when (event.key) {
                                            Key.DirectionDown -> 1
                                            Key.DirectionUp -> -1
                                            else -> return@onPreviewKeyEvent false
                                        }
                                        val destination = order.indexOf(game.matchKey) + step
                                        if (destination < 0) return@onPreviewKeyEvent false
                                        order.getOrNull(destination)?.let { pending = it }
                                        true
                                    },
                                    watch = {
                                        if (split) {
                                            highlighted = game.matchKey
                                            watchRequest = game.matchKey
                                        } else onOpen(game)
                                    })
                            }
                        }
                    }
                }
            }
            if (split && current != null) {
                Column(Modifier.weight(1f).verticalScroll(key(current.matchKey) { rememberScrollState() }),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val hits by key(current.matchKey) { produceState<List<SportsChannelHit>?>(null, current.matchKey, active, state.picks,
                        state.matchVersion, iptv.lastUpdatedMs, iptv.channels.size, iptv.programmes.size, iptv.hiddenGroups, iptv.hiddenChannels) {
                        value = null
                        if (!active || iptv.channels.isEmpty()) return@produceState
                        delay(180)
                        val game = current
                        value = withContext(Dispatchers.Default) { SportsRepository.channelsFor(game) }
                    } }
                    LaunchedEffect(watchRequest, current.matchKey, hits) {
                        if (watchRequest == null) return@LaunchedEffect
                        if (watchRequest == current.matchKey) {
                            if (hits == null && iptv.channels.isNotEmpty()) return@LaunchedEffect
                            val channel = hits?.firstOrNull()?.channel
                            if (channel == null) onOpen(current) else preview = channel
                        }
                        watchRequest = null
                    }
                    if (preview != null) {
                        TablePreview(active, current, onOpen, onPlay, preview, hits.orEmpty()) { preview = null }
                    } else {
                        EventScore(current, hideScores, true, false, {}, { onOpen(current) })
                        val matches = hits
                        if (!matches.isNullOrEmpty()) {
                            TextButton(onClick = { preview = matches.first().channel }) {
                                Text("On ${matches.size} of your channels  ·  Hold Enter to watch here", color = Color.LightGray,
                                    style = MaterialTheme.typography.labelMedium)
                            }
                        } else TextButton(onClick = { onOpen(current) }) {
                            Text(if (matches == null && iptv.channels.isNotEmpty()) "Finding channels…" else "Game info  ›",
                                color = Color.LightGray)
                        }
                    }
                    if (!hideScores && current.league.hasStandings()) SportsFeaturedStandings(current, Modifier.fillMaxWidth(), expanded = true)
                    if (preview == null) hits.orEmpty().take(4).forEach { SportsChannelRow(it, hits.orEmpty(), onPlay) }
                }
            }
        }
    }
}

@Composable
private fun LeagueMark(league: SportsLeague) {
    val color = when (league.id) {
        "hockeytech/ahl" -> Color(0xFF004184)
        "hockeytech/pwhl" -> Color(0xFF371958)
        else -> Color(0xFF303441)
    }
    Box(Modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 7.dp)) {
        Text(league.short.take(5), style = MaterialTheme.typography.labelSmall, color = Color.White,
            maxLines = 1, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LeagueSelector(leagues: List<SportsLeague>, selected: String?) {
    val marks by SportsApi.leagueLogos.collectAsState()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        (listOf(null) + leagues).forEach { league ->
            val chosen = selected == league?.id
            Surface(
                onClick = {
                    SportsRepository.selectLeague(league?.id)
                    if (league != null) SportsRepository.ensureLeagueLoaded(league.id)
                },
                shape = RoundedCornerShape(18.dp),
                color = if (chosen) Color.White else Color(0xFF22232A),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (league != null) {
                        val mark = marks[league.id]
                        if (mark != null) NuvioAsyncImage(mark, null, Modifier.size(20.dp))
                        else if (league.id.startsWith("hockeytech/")) LeagueMark(league)
                    }
                    Text(league?.name ?: "All", color = if (chosen) Color.Black else Color.White,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun EventScore(
    game: SportsGame, hideScores: Boolean, large: Boolean, selected: Boolean,
    highlight: () -> Unit, open: () -> Unit, modifier: Modifier = Modifier, watch: (() -> Unit)? = null,
) {
    val logos by SportsApi.leagueLogos.collectAsState()
    var focused by remember { mutableStateOf(false) }
    val border = if (focused || selected) BorderStroke(2.dp, Color.White) else BorderStroke(1.dp, Color.White.copy(.15f))
    val shape = RoundedCornerShape(18.dp)
    Surface(color = Color(0xFF262831), shape = shape, border = border,
        modifier = modifier.fillMaxWidth().clip(shape).tvPreview(highlight).onFocusChanged { focused = it.hasFocus }
            .combinedClickable(onClick = open, onLongClick = watch, onLongClickLabel = "Watch here")
            .secondaryClick { highlight(); open() }) {
        Row(Modifier.fillMaxWidth().height(if (large) 178.dp else 136.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!large) Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
                val logo = logos[game.league.id]
                if (logo != null) NuvioAsyncImage(logo, game.league.name, Modifier.size(32.dp))
                else LeagueMark(game.league)
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                if (!game.hasTeams) {
                    Text(game.name, Modifier.padding(8.dp), color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                } else game.orderedTeams.forEach { team ->
                    Row(Modifier.fillMaxWidth().weight(1f).background(Brush.horizontalGradient(listOf(
                        teamColor(team).copy(.78f), Color.Transparent))).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        TeamLogo(team, if (large) 46.dp else 37.dp, tile = false)
                        Column(Modifier.weight(1f)) {
                            Text(team.displayName, color = Color.White, fontWeight = FontWeight.Bold,
                                style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val meta = listOfNotNull(team.record.takeIf { it.isNotBlank() },
                                if (!large) null else if (team.home) "Home" else "Away").joinToString(" · ")
                            if (meta.isNotEmpty()) Text(meta, color = Color.LightGray,
                                style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        if (!hideScores && (game.live || game.finished)) Text(team.score, color = Color.White,
                            style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
            Column(Modifier.fillMaxHeight().width(if (large) 172.dp else 146.dp).background(Color.Black.copy(.16f))
                .padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                if (game.live) Text("● LIVE", Modifier.background(Color(0xFFE63936), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White,
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text(when {
                    game.finished -> "FINAL"
                    game.live -> game.liveClock()
                    else -> SportsTime.clock(game.startMs)
                }, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (game.live) {
                    Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(.14f))) {
                        Box(Modifier.fillMaxWidth(game.progress(SportsTime.nowMs())).fillMaxHeight().background(Color(0xFFE63936)))
                    }
                }
                if (!game.live && !game.finished && game.broadcasts.isNotBlank()) Text(game.broadcasts.substringBefore(","),
                    color = Color.LightGray, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

package com.nuvio.app.features.calendar.events

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.tvPreview
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.sports.*
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class CalendarTab(val label: String) {
    UPCOMING("Upcoming"), RECENT("Recently aired"), TODAY("Airing today"), FOLLOWING("Following")
}
private enum class Layout(val label: String) { AGENDA("Agenda"), WEEK("Week"), MONTH("Month") }
private enum class Filter(val label: String) {
    ALL("All"), SHOWS("Shows"), MOVIES("Movies"), SPORTS("Sports"), TV("On my TV"),
    PRIME("Prime time"), STREAMING("Streaming"), FOLLOWED("Following")
}

@Composable
internal fun CalendarTabScreen(
    homeEpisodes: List<com.nuvio.app.features.watchprogress.ContinueWatchingItem>,
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    active: Boolean,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenLiveTv: () -> Unit,
    onOpenRelease: (MetaPreview) -> Unit,
    onOpenEpisodeCalendar: () -> Unit,
) {
    val bells by CalendarBells.snapshot.collectAsStateWithLifecycle()
    val sports by SportsRepository.uiState.collectAsStateWithLifecycle()
    val iptv by IptvRepository.uiState.collectAsStateWithLifecycle()
    val library by LibraryRepository.uiState.collectAsStateWithLifecycle()
    val progress by WatchProgressRepository.uiState.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(SportsTime.nowMs()) }
    val today = SportsTime.isoOf(now)
    var tab by remember { mutableStateOf(CalendarTab.UPCOMING) }
    var layout by remember { mutableStateOf(Layout.AGENDA) }
    var filter by remember(tab) { mutableStateOf(Filter.ALL) }
    var date by remember(layout, today) { mutableStateOf(today) }
    var focused by remember(tab, filter, layout, date) { mutableStateOf<String?>(null) }
    var restoreCard by remember { mutableStateOf<String?>(null) }
    var openGame by remember { mutableStateOf<SportsGame?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        LibraryRepository.ensureLoaded()
        WatchProgressRepository.ensureLoaded()
        IptvRepository.ensureLoaded()
        SportsRepository.ensureLoaded()
        while (true) {
            delay(60_000)
            now = SportsTime.nowMs()
        }
    }
    val fetched by produceState(emptyList<CalendarRelease>(), library.items, progress.continueWatchingEntries, refresh, bells, now / 1800000L) {
        value = CalendarReleasesRepository.load(bells.titles)
    }
    val releases = remember(homeEpisodes, fetched, today) {
        val cutoff = now - 7L * 86_400_000L
        (fetched + homeEpisodes.mapNotNull(CalendarReleasesRepository::homeRelease))
            .filter { it.startMs >= cutoff }.distinctBy { it.key }
    }
    val releaseMap = remember(releases) { releases.associateBy { it.key } }
    val followed = remember(sports.games, sports.follows, sports.followedGames, sports.leagueFollows) {
        (sports.games.filter { g -> g.league.id in sports.leagueFollows || sports.follows.any { f -> g.teams.any { f.matches(it, g.league.id) } } }
            + sports.followedGames).distinctBy { it.matchKey }
    }
    val games = remember(followed, sports.majorGames, sports.games, tab) {
        (followed + sports.majorGames + if (tab == CalendarTab.TODAY) sports.games else emptyList())
            .associateBy { "sports|${it.matchKey}" }
    }
    val entries = remember(games, releases, now) {
        (sportsCalendarEntries(games.values.toList(), now) + releaseCalendarEntries(releases)).sortedBy { it.startMs }
    }
    // Limit guide scans to the selected local day, away from the UI thread.
    val guideDay = if (tab == CalendarTab.TODAY || filter == Filter.TV) {
        if (layout == Layout.AGENDA) today else date
    } else null
    val listings by produceState(emptyList<CalendarEntry>(), guideDay, iptv.channels, iptv.programmes,
        iptv.hiddenGroups, iptv.hiddenChannels, now) {
        if (guideDay == null) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            buildCalendarEntries(guideDay, now, emptyList(), iptv.channels, iptv.programmes,
                iptv.hiddenChannels, iptv.hiddenGroups, SportsTime.isoOf)
        }
    }
    val filtered = remember(entries, listings, tab, filter, today, now, followed, layout, guideDay, releaseMap) {
        val following = followed.map { "sports|${it.matchKey}" }.toSet()
        (entries + if (guideDay == null) emptyList() else listings).filter { entry ->
            val day = SportsTime.isoOf(entry.startMs)
            val isFollowed = entry.key in following || entry.kind == CalendarKind.RELEASE
            val inTab = when (tab) {
                CalendarTab.UPCOMING -> layout != Layout.AGENDA || day >= today || entry.live
                CalendarTab.RECENT -> entry.startMs <= now
                CalendarTab.TODAY -> day == today
                CalendarTab.FOLLOWING -> isFollowed
            }
            inTab && when (filter) {
                Filter.ALL -> true
                Filter.SHOWS -> releaseMap[entry.key]?.type == "series"
                Filter.MOVIES -> releaseMap[entry.key]?.type == "movie"
                Filter.SPORTS -> entry.kind == CalendarKind.SPORTS
                Filter.TV -> entry.channel != null
                Filter.PRIME -> SportsTime.clock(entry.startMs).let {
                    it.endsWith("PM", true) && it.substringBefore(':').toIntOrNull() in 7..10
                }
                Filter.STREAMING -> entry.kind == CalendarKind.RELEASE
                Filter.FOLLOWED -> isFollowed
            }
        }.sortedBy { it.startMs }.let { if (tab == CalendarTab.RECENT) it.asReversed() else it }
    }
    val groups = remember(filtered) { filtered.groupBy { SportsTime.isoOf(it.startMs) } }
    val rows = remember(groups, layout, date) {
        groups.entries.filter { layout == Layout.AGENDA || it.key == date }
    }
    val feature = rows.firstNotNullOfOrNull { row -> row.value.firstOrNull { it.key == focused } }
        ?: rows.firstOrNull()?.value?.firstOrNull()
    val colors = MaterialTheme.nuvio.colors
    val agenda = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val current = openGame
    if (current != null) {
        SportsMatchScreen(game = games["sports|${current.matchKey}"] ?: current, origin = "Calendar",
            state = sports, iptv = iptv, active = active, hideScores = false,
            modifier = modifier.padding(top = topChromePadding ?: 0.dp),
            onBack = { restoreCard = focused; openGame = null }, onPlay = onPlay, onOpenLiveTv = onOpenLiveTv)
        return
    }
    BoxWithConstraints(modifier.fillMaxSize().background(colors.background)
        .padding(top = topChromePadding ?: 0.dp).padding(horizontal = 22.dp)) {
        val banner = if (layout == Layout.MONTH) maxHeight * 0.18f else maxHeight * 0.37f
        val width = (maxWidth * 0.255f).coerceIn(225.dp, 400.dp)
        Column(Modifier.fillMaxSize()) {
            if (layout == Layout.MONTH && this@BoxWithConstraints.maxHeight < 720.dp) {
                Spacer(Modifier.height(4.dp))
            } else if (feature != null) {
                CalendarHero(feature, games[feature.key], releaseMap[feature.key], banner)
            } else if (layout == Layout.AGENDA) {
                Box(Modifier.fillMaxWidth().height(banner), contentAlignment = Alignment.CenterStart) {
                    Text(tab.label, color = Color.White, style = MaterialTheme.typography.headlineLarge)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CalendarTab.entries.forEach { option ->
                        if (layout == Layout.AGENDA || option != CalendarTab.RECENT) {
                            Pill(if (layout != Layout.AGENDA && option == CalendarTab.UPCOMING) "My calendar" else option.label,
                                tab == option) {
                                tab = option
                                if (option != CalendarTab.UPCOMING) layout = Layout.AGENDA
                            }
                        }
                    }
                }
                if (tab == CalendarTab.UPCOMING || tab == CalendarTab.RECENT) {
                    Layout.entries.forEach { option ->
                        Pill(option.label, layout == option, true) {
                            layout = option
                            if (option != Layout.AGENDA) tab = CalendarTab.UPCOMING
                        }
                    }
                }
                IconButton(onClick = onOpenEpisodeCalendar) {
                    Icon(Icons.Filled.CalendarMonth, "Episode calendar", tint = colors.textSecondary)
                }
                IconButton(onClick = {
                    SportsRepository.refresh()
                    CalendarReleasesRepository.clearCache()
                    refresh++
                }) { Icon(Icons.Filled.Refresh, "Refresh", tint = colors.textSecondary) }
            }
            if (tab != CalendarTab.FOLLOWING) {
                val options = if (tab == CalendarTab.TODAY) listOf(Filter.ALL, Filter.PRIME, Filter.STREAMING, Filter.FOLLOWED)
                    else listOf(Filter.ALL, Filter.SHOWS, Filter.MOVIES, Filter.SPORTS, Filter.TV)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEach { option -> Pill(option.label, option == filter, true) { filter = option } }
                }
            }
            if (tab == CalendarTab.FOLLOWING && bells.titles.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 10.dp)) {
                    items(bells.titles) { title ->
                        Surface(onClick = { onOpenRelease(MetaPreview(title.id, title.type, title.name,
                            poster = title.poster, banner = title.background)) },
                            color = Color(0xFF292929), shape = RoundedCornerShape(24.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                                Text(title.name, color = Color.White, maxLines = 1)
                                IconButton(onClick = { CalendarBells.toggle(title, false) }) {
                                    Icon(Icons.Filled.NotificationsActive, "Turn off the bell for ${title.name}", tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
            sports.error?.let { Text(it, color = colors.danger, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (layout != Layout.AGENDA) DateGrid(layout, date, groups) { date = it }
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (sports.loading || sports.schedulesLoading) CircularProgressIndicator()
                    else Text("Nothing scheduled for this selection", color = colors.textMuted)
                }
            } else agenda.SaveableStateProvider("agenda") {
                key(tab, filter, layout, date) {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(15.dp)) {
                        items(rows, key = { it.key }) { (day, entriesForDay) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val label = SportsTime.dayLabel(day).uppercase().split(' ')
                                Column(Modifier.width(78.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(label.first(), color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
                                    Text(day.takeLast(2), style = MaterialTheme.typography.headlineLarge, color = Color.White)
                                    Text(label.last(), color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(entriesForDay, key = { it.key }) { entry ->
                                        val game = games[entry.key]
                                        val release = releaseMap[entry.key]
                                        val requester = remember { FocusRequester() }
                                        LaunchedEffect(active, restoreCard) {
                                            if (active && entry.key == restoreCard) {
                                                requester.requestFocus()
                                                restoreCard = null
                                            }
                                        }
                                        CalendarCard(entry, game, release, feature?.key == entry.key, width, requester,
                                            onHighlight = { focused = entry.key },
                                            onClick = {
                                                focused = entry.key
                                                when {
                                                    game != null -> openGame = game
                                                    release != null -> onOpenRelease(MetaPreview(release.contentId, release.type,
                                                        release.title, poster = release.poster, banner = release.background))
                                                    entry.channel != null -> {
                                                        val channel = entry.channel
                                                        IptvRepository.selectPlaylistFilter(channel.playlistId)
                                                        IptvRepository.selectChannel(channel)
                                                        val launch = IptvRepository.channelLaunch(channel)
                                                        if (entry.live && launch != null) {
                                                            IptvRepository.markRecent(channel)
                                                            onPlay(launch)
                                                        } else onOpenLiveTv()
                                                    }
                                                }
                                            })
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

@Composable
private fun Pill(label: String, selected: Boolean, small: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, color = when {
        selected && !small -> Color.White
        selected -> Color.White.copy(0.22f)
        else -> Color.Transparent
    }, shape = RoundedCornerShape(50)) {
        Text(label, Modifier.padding(horizontal = if (small) 10.dp else 14.dp, vertical = 7.dp),
            color = if (selected && !small) Color.Black else Color.White.copy(if (selected) 1f else 0.76f),
            style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun DateGrid(layout: Layout, date: String, groups: Map<String, List<CalendarEntry>>, onDate: (String) -> Unit) {
    val month = layout == Layout.MONTH
    val first = if (month) date.take(7) + "-01" else date
    // ISO dates here are already local. Calculate the weekday in UTC to avoid DST shifts.
    val offset = (parseIsoUtcMs(first + "T00:00:00Z") / 86_400_000L + 3L).mod(7)
    val days = remember(first, month) {
        (0 until if (month) 42 else 7).map { SportsTime.shiftIso(first, it - offset) }
            .chunked(7).filter { week -> !month || week.any { it.take(7) == first.take(7) } }
    }
    fun shift(direction: Int) {
        val next = SportsTime.shiftIso(first, if (!month) direction * 7 else if (direction < 0) -1 else 32)
        onDate(if (month) next.take(7) + "-01" else next)
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹", false) { shift(-1) }
            Text(SportsTime.dayLabel(date) + " " + date.take(4), color = Color.White)
            Pill("›", false) { shift(1) }
            Pill("Today", false, true) { onDate(SportsTime.todayIso()) }
        }
        days.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { day ->
                    val count = groups[day]?.size ?: 0
                    Surface(onClick = { onDate(day) }, modifier = Modifier.weight(1f).padding(vertical = 1.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = if (day == date) Color.White else Color.White.copy(if (count > 0) 0.16f else 0.05f)) {
                        val label = if (week == days.first()) SportsTime.dayLabel(day).take(3) + " " else ""
                        Text(label + day.takeLast(2) + if (count > 0) "  ·  $count" else "",
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp), maxLines = 1,
                            color = if (day == date) Color.Black else Color.White,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarHero(entry: CalendarEntry, game: SportsGame?, release: CalendarRelease?, height: Dp) {
    val time = SportsTime.dayLabel(SportsTime.isoOf(entry.startMs)) + "   " + SportsTime.clock(entry.startMs)
    if (game == null) {
        val day = SportsTime.isoOf(entry.startMs)
        val days = (0..30).firstOrNull { SportsTime.shiftIso(SportsTime.todayIso(), it) == day }
        val badge = when {
            entry.live -> "LIVE"
            days == 0 -> "TODAY"
            days == 1 -> "TOMORROW"
            days != null -> "IN $days DAYS"
            else -> SportsTime.dayLabel(day).uppercase()
        }
        Box(Modifier.fillMaxWidth().height(height)) {
            val artwork = release?.background ?: entry.poster
            if (artwork != null) NuvioAsyncImage(model = artwork, contentDescription = null,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.72f).fillMaxHeight(), contentScale = ContentScale.Crop)
            val base = MaterialTheme.nuvio.colors.background
            Column(Modifier.fillMaxSize().background(Brush.horizontalGradient(0.29f to base, 0.82f to Color.Transparent))
                .background(Brush.verticalGradient(0.48f to Color.Transparent, 1f to base)).padding(start = 10.dp, top = height * 0.12f),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(badge, color = Color.White.copy(0.8f), style = MaterialTheme.typography.labelMedium)
                Text(entry.title.uppercase(), color = Color.White, style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(entry.subtitle, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(if (release != null) SportsTime.dayLabel(day) + " · Streaming" else time, color = Color.White.copy(0.78f))
                release?.description?.let { Text(it, Modifier.fillMaxWidth(0.64f), color = Color.White.copy(0.75f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        return
    }
    Box(Modifier.fillMaxWidth().height(height).background(Brush.horizontalGradient(
        listOf(Color.Transparent, teamColor(game.away).copy(0.35f), teamColor(game.home).copy(0.52f))))) {
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(0.54f).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (game.live) "LIVE" else if (game.finished) "FINAL" else time.uppercase(),
                style = MaterialTheme.typography.labelLarge, color = Color.White.copy(0.85f))
            val matchup = if (game.hasTeams) {
                if (game.league.homeFirst) "${game.home?.displayName} v ${game.away?.displayName}"
                else "${game.away?.displayName} at ${game.home?.displayName}"
            } else entry.title
            Text(matchup.uppercase(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(game.league.name, game.broadcasts).filter(String::isNotBlank).joinToString("  ·  "),
                color = Color.White.copy(0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.45f),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            game.away?.let { TeamLogo(it, (height * 0.44f).coerceAtMost(122.dp), false) }
            Text(if (game.live || game.finished) "${game.away?.score.orEmpty()} – ${game.home?.score.orEmpty()}"
                else SportsTime.clock(game.startMs), color = Color.White, style = MaterialTheme.typography.titleLarge)
            game.home?.let { TeamLogo(it, (height * 0.44f).coerceAtMost(122.dp), false) }
        }
    }
}

@Composable
private fun CalendarCard(entry: CalendarEntry, game: SportsGame?, release: CalendarRelease?, selected: Boolean, width: Dp, requester: FocusRequester,
    onHighlight: () -> Unit, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.width(width).height(width * 0.56f).focusRequester(requester).tvPreview(onHighlight),
        border = if (selected) BorderStroke(2.dp, Color.White) else null,
        color = Color(0xFF26272C), shape = RoundedCornerShape(11.dp)) {
        if (game != null && game.hasTeams) {
            Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(game.league.name, color = Color.White.copy(0.8f), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                game.teams.sortedBy { it.home }.forEach { team ->
                    Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(teamColor(team).copy(0.65f), Color.Transparent))).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TeamLogo(team, 30.dp, false)
                        Text(team.displayName, Modifier.weight(1f).padding(start = 7.dp), color = Color.White,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (game.finished || game.live) Text(team.score, color = Color.White)
                    }
                }
                Text(listOf(SportsTime.clock(entry.startMs), game.broadcasts).joinToString("    "),
                    color = Color.White.copy(0.8f), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                if (release?.background != null || entry.poster != null) NuvioAsyncImage(model = release?.background ?: entry.poster, contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(0.2f),
                    Color.Black.copy(0.93f)))).padding(12.dp), verticalArrangement = Arrangement.Bottom) {
                    Text(if (entry.live) "LIVE" else if (release != null) "Streaming" else SportsTime.clock(entry.startMs), color = Color.White,
                        style = MaterialTheme.typography.labelMedium)
                    Text(entry.title.uppercase(), color = Color.White, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(0.82f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

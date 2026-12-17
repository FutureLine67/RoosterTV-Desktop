package com.nuvio.app.features.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import com.nuvio.app.features.home.components.tvPreview
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.IptvUiState
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.SportsBasketball
import androidx.compose.material.icons.filled.SportsBaseball
import androidx.compose.material.icons.filled.SportsFootball
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.SportsHockey

/**
 * Sports as a score board: mode pills, a day strip, sport filters, coloured result cards
 * and a game panel with the user's own IPTV channels. The games come from the existing
 * [SportsRepository]; the channels come from the account's IPTV sources.
 */
@Composable
internal fun SportsDashboardScreen(
    active: Boolean = true,
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenLiveTv: () -> Unit,
) {
    val state by SportsRepository.uiState.collectAsStateWithLifecycle()
    val iptvState by IptvRepository.uiState.collectAsStateWithLifecycle()
    val account by com.nuvio.app.core.auth.AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by com.nuvio.app.features.profiles.ProfileRepository.state.collectAsStateWithLifecycle()
    val profile = profiles.activeProfile?.profileIndex ?: com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
    LaunchedEffect(active, profile, account) {
        if (!active) return@LaunchedEffect
        SportsRepository.ensureLoaded()
        IptvRepository.ensureLoaded()
        if (account is com.nuvio.app.core.auth.AuthState.Authenticated) {
            while (true) {
                SportsRepository.pullCloudSetup(profile)
                delay(60_000L)
            }
        }
    }
    LaunchedEffect(active, profile, state.day) {
        if (!active || state.day.isBlank()) return@LaunchedEffect
        while (true) {
            delay(60_000)
            SportsRepository.refreshLiveScores(profile, state.day)
        }
    }
    LaunchedEffect(active, profile, state.day, state.preferences, iptvState.lastUpdatedMs, iptvState.programmes.size,
        iptvState.channels.size, iptvState.hiddenChannels, iptvState.hiddenGroups) {
        if (!active || state.day.isBlank()) return@LaunchedEffect
        while (true) {
            SportsRepository.refreshGuideEvents(IptvRepository.uiState.value, state.day, profile)
            delay(60_000L)
        }
    }
    SportsDashboardBody(
        active = active,
        state = state,
        iptvState = iptvState,
        modifier = modifier,
        topChromePadding = topChromePadding,
        onPlay = onPlay,
        onOpenLiveTv = onOpenLiveTv,
    )
}

@Composable
internal fun SportsDashboardBody(
    active: Boolean = true,
    state: SportsUiState,
    iptvState: IptvUiState,
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenLiveTv: () -> Unit,
) {
    var pickerTarget by remember { mutableStateOf<SportsGame?>(null) }
    var manageFollows by remember { mutableStateOf(false) }
    var editLeagues by remember { mutableStateOf(false) }
    var hideScores by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(SportsTime.nowMs()) }
    var openGame by remember { mutableStateOf<SportsGame?>(null) }
    var highlighted by remember(state.selectedSport) { mutableStateOf<String?>(null) }
    var featureIndex by remember(state.selectedSport, state.mode) { mutableStateOf(0) }
    val dashboard = rememberSaveableStateHolder()
    val rosterColors = remember { androidx.compose.runtime.mutableStateMapOf<String, Map<String, Long>>() }
    val leagues = remember(state.follows, state.leagueFollows) { state.followedLeagues().distinctBy { it.id } }
    LaunchedEffect(active, leagues) {
        if (active) leagues.filter { it.id !in rosterColors }.forEach { league ->
            launch {
                try {
                    rosterColors[league.id] = SportsApi.loadTeamColors(league)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unavailable roster never blocks scores or schedules.
                }
            }
        }
    }
    val mySchedules = remember(state.followedGames, rosterColors.toMap()) {
        state.followedGames.map { game ->
            val palette = rosterColors[game.league.id] ?: return@map game
            fun decorate(team: SportsTeam?) = team?.copy(color = team.color ?: palette[team.id])
            game.copy(home = decorate(game.home), away = decorate(game.away))
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = SportsTime.nowMs()
            delay(30_000L)
        }
    }
    val tokens = MaterialTheme.nuvio

    openGame?.let { game ->
        SportsMatchScreen(
            game = state.selectedGame?.takeIf { it.matchKey == game.matchKey } ?: game,
            origin = when (state.mode) {
                SportsViewMode.MY_SPORTS -> "My Sports"
                SportsViewMode.TABLES -> "Tables"
                else -> "All Events"
            },
            state = state, iptv = iptvState, active = active, hideScores = hideScores,
            modifier = modifier.padding(top = topChromePadding ?: 0.dp),
            onBack = { openGame = null }, onPlay = onPlay, onOpenLiveTv = onOpenLiveTv,
        )
        return
    }
    if (manageFollows) {
        SportsFollowPicker(
            modifier = modifier.padding(top = topChromePadding ?: 0.dp),
            follows = state.follows,
            games = state.games + state.followedGames,
            leagueFollows = state.leagueFollows,
            onToggleLeague = SportsRepository::toggleLeagueFollow,
            onSetLeagues = SportsRepository::setLeagueFollows,
            preferences = state.preferences,
            onPreferences = SportsRepository::updatePreferences,
            onToggle = SportsRepository::toggleTeam,
            onUnfollow = SportsRepository::unfollow,
            onDismiss = { manageFollows = false },
        )
        return
    }

    dashboard.SaveableStateProvider("sports") {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF424245), Color(0xFF252527), Color(0xFF151516))))
                .padding(top = topChromePadding ?: 4.dp)
                .padding(start = 58.dp, end = 38.dp, top = 20.dp, bottom = 12.dp),
        ) {
            SportsTopBar(
                state = state,
                clock = SportsTime.clock(now),
                hideScores = hideScores,
                onToggleScores = { hideScores = !hideScores },
                onManage = { manageFollows = true },
                onEdit = { editLeagues = true },
                onRefresh = SportsRepository::refreshDashboard,
            )
            if (state.savingFollows) {
                Text("Saving My Sports…", color = Color.White)
            } else if (state.deviceOnlyTeams > 0) {
                TextButton(onClick = SportsRepository::syncDeviceTeams) {
                    Text("Save device-only teams to this profile (${state.deviceOnlyTeams})", color = Color.White)
                }
            }
            if (state.syncFailed) {
                TextButton(onClick = SportsRepository::refreshDashboard) {
                    Text("Saved on this device. Retry My Sports sync", color = Color.White)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (!state.error.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = tokens.colors.danger.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = state.error.orEmpty(),
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        color = tokens.colors.danger,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            if (!state.scheduleError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = tokens.colors.danger.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = state.scheduleError.orEmpty(),
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        color = tokens.colors.danger,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            if (state.mode == SportsViewMode.MY_SPORTS) {
                val selectFollowedGame: (String) -> Unit = {
                    SportsRepository.selectGame(it)
                    openGame = state.mySportsGames.firstOrNull { game -> game.matchKey == it || game.id == it }
                }
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val myGames = state.copy(followedGames = mySchedules).mySportsGames
                    val upcoming = myGames.liveAndUpcoming(now)
                    val features = upcoming.filter { it.live || it.startMs >= now - 3600000L }.take(8)
                    val index = featureIndex.coerceIn(0, features.lastIndex.coerceAtLeast(0))
                    val nextGame = features.getOrNull(index) ?: myGames.filter { !it.finished && it.startMs >= now }.minByOrNull { it.startMs }
                    (myGames.firstOrNull { it.matchKey == highlighted } ?: nextGame)?.let { game ->
                        val followed = game.teams.firstOrNull { team -> state.follows.any { it.matches(team, game.league.id) } }
                        val activeIndex = features.indexOfFirst { it.matchKey == game.matchKey }.takeIf { it >= 0 } ?: index
                        val step: (Int) -> Unit = { direction ->
                            if (features.size > 1) {
                                featureIndex = (activeIndex + direction).mod(features.size)
                                highlighted = null
                            }
                        }
                        item {
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                if (!hideScores && maxWidth >= 840.dp && game.league.hasStandings()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                        SportsFeaturedGame(game, hideScores, followed, activeIndex, features.size, step, Modifier.weight(1.35f)) {
                                            selectFollowedGame(game.matchKey)
                                        }
                                        SportsFeaturedStandings(game, Modifier.weight(1f))
                                    }
                                } else {
                                    SportsFeaturedGame(game, hideScores, followed, activeIndex, features.size, step, Modifier.fillMaxWidth()) {
                                        selectFollowedGame(game.matchKey)
                                    }
                                }
                            }
                        }
                    }
                    if (state.follows.isEmpty() && state.leagueFollows.isEmpty() && state.preferences.words.isEmpty()) {
                        item {
                            TextButton(onClick = { manageFollows = true }) { Text("Pick your teams & leagues") }
                            Text(
                                "Choose a league or team to see its games here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.textMuted,
                            )
                        }
                    } else if (nextGame == null && !state.schedulesLoading) {
                        item {
                            Text(
                                "No future games loaded yet. Refresh to update the team schedules.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.textMuted,
                            )
                        }
                    }
                    if (upcoming.isNotEmpty()) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).background(Color(0xFFE63936), RoundedCornerShape(50)))
                                Text("Live & Upcoming", Modifier.weight(1f).padding(start = 9.dp),
                                    style = MaterialTheme.typography.titleLarge, color = tokens.colors.textPrimary,
                                    fontWeight = FontWeight.Bold)
                                Text("Everything you follow, soonest first", color = tokens.colors.textMuted,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            SportsGameShelf(upcoming, state.selectedGame?.id, hideScores, state.follows, selectFollowedGame) { highlighted = it }
                        }
                    }
                    val rows = sportsFollowRows(state.follows, state.leagueFollows, state.preferences).filter { row ->
                        state.selectedSport == null || leagues.any { it.id == (row.league?.id ?: row.team?.leagueId) && it.sport == state.selectedSport }
                    }
                    items(rows, key = { it.key }) { row ->
                        val follow = row.team
                        if (follow == null) {
                            val titles = SportsTitleFilter(listOf(row.name))
                            val games = myGames.filter {
                                if (row.league != null) it.league.id == row.league.id else titles.matches(it.name)
                            }.sortedBy { it.startMs }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                        color = tokens.colors.textPrimary, fontWeight = FontWeight.Bold)
                                    Text(countLabel(games.count { !it.finished }, "game") + " ahead",
                                        style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                                }
                                SportsGameShelf(games, state.selectedGame?.id, hideScores, state.follows, selectFollowedGame) { highlighted = it }
                            }
                            return@items
                        }
                        val teamGames = mySchedules
                            .filter { game -> game.teams.any { follow.matches(it, game.league.id) } }
                            .ifEmpty {
                                state.games.filter { game -> game.teams.any { follow.matches(it, game.league.id) } }
                            }
                        val schedule = listOfNotNull(teamGames.filter { it.finished }.maxByOrNull { it.startMs }) +
                            teamGames.filter { it.live || (!it.finished && it.startMs >= now) }.sortedBy { it.startMs }
                        val team = teamGames.firstNotNullOfOrNull { match ->
                            match.teams.firstOrNull { follow.matches(it, match.league.id) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (team != null) TeamLogo(team, 28.dp, tile = false)
                                Text(team?.displayName ?: follow.name, style = MaterialTheme.typography.titleLarge,
                                    color = tokens.colors.textPrimary, fontWeight = FontWeight.Bold)
                                if (active && follow.teamId.isNotBlank()) FollowPlace(follow, Modifier.weight(1f))
                                else Spacer(Modifier.weight(1f))
                                val ahead = schedule.count { !it.finished }
                                Text(if (ahead == 1) "1 game ahead" else "$ahead games ahead",
                                    style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                            }
                            SportsGameShelf(schedule, state.selectedGame?.id, hideScores, state.follows, selectFollowedGame) { highlighted = it }
                        }
                    }
                }
            } else Row(Modifier.fillMaxSize()) {
                when (state.mode) {
                    SportsViewMode.TABLES -> SportsTablesPane(
                        rosterColors = rosterColors,
                        state = state, active = active, onPlay = onPlay, onOpenGame = { openGame = it },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    SportsViewMode.LEAGUE_NETWORKS -> SportsNetworksPane(
                        state = state,
                        onShowGames = { leagueId ->
                            SportsRepository.selectMode(SportsViewMode.ALL_EVENTS)
                            SportsRepository.selectSport(null)
                            SportsRepository.selectLeague(leagueId)
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    SportsViewMode.ALL_EVENTS -> AllSportsEvents(
                        state, iptvState, active, hideScores,
                        onEdit = { editLeagues = true },
                        onOpen = { game ->
                            SportsRepository.selectGame(game.matchKey)
                            openGame = game
                        },
                        onPlay = onPlay,
                    )
                    SportsViewMode.MY_SPORTS -> Unit
                }
                if (state.mode == SportsViewMode.LEAGUE_NETWORKS) {
                    Spacer(Modifier.width(14.dp))
                    SportsGamePanel(
                        state = state,
                        iptvState = iptvState,
                        hideScores = hideScores,
                        onPlay = onPlay,
                        onOpenLiveTv = onOpenLiveTv,
                        onSetChannel = { pickerTarget = it },
                        modifier = Modifier.width(382.dp).fillMaxHeight(),
                    )
                }
            }
        }

    }

    if (editLeagues) {
        LeagueListDialog(
            hiddenLeagues = sportsLeagues.map { it.id }.toSet() - state.eventLeagueIds,
            pinnedLeagues = state.pinnedLeagues,
            loadedLeagueIds = state.loadedLeagueIds,
            onToggle = SportsRepository::toggleLeagueVisibility,
            onShowAll = SportsRepository::showAllLeagues,
            onDismiss = { editLeagues = false },
        )
    }

    pickerTarget?.let { game ->
        SportsChannelPicker(
            game = game,
            iptvState = iptvState,
            onDismiss = { pickerTarget = null },
            onPick = { channel ->
                SportsRepository.setManualPick(game, channel)
                pickerTarget = null
            },
        )
    }
}

@Composable
private fun SportsTopBar(
    state: SportsUiState,
    clock: String,
    hideScores: Boolean,
    onToggleScores: () -> Unit,
    onManage: () -> Unit,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SportsModePill(
                label = "My Sports",
                icon = Icons.Filled.StarBorder,
                selected = state.mode == SportsViewMode.MY_SPORTS,
                onClick = { SportsRepository.selectMode(SportsViewMode.MY_SPORTS) },
            )
            SportsModePill(
                label = "All Events",
                count = state.listedGames().count { it.live }.takeIf { it > 0 },
                icon = Icons.Filled.CalendarToday,
                selected = state.mode == SportsViewMode.ALL_EVENTS,
                onClick = { SportsRepository.selectMode(SportsViewMode.ALL_EVENTS) },
            )
            SportsModePill(
                label = "Tables",
                icon = Icons.Filled.EmojiEvents,
                selected = state.mode == SportsViewMode.TABLES,
                onClick = { SportsRepository.selectMode(SportsViewMode.TABLES) },
            )
            SportsModePill(
                label = "League Networks",
                icon = Icons.Filled.SettingsInputAntenna,
                selected = state.mode == SportsViewMode.LEAGUE_NETWORKS,
                onClick = { SportsRepository.selectMode(SportsViewMode.LEAGUE_NETWORKS) },
            )
            if (state.mode != SportsViewMode.LEAGUE_NETWORKS) {
                state.followedLeagues().map { it.sport }.distinct().forEach { sport ->
                    val selected = state.mode != SportsViewMode.ALL_EVENTS && state.selectedSport == sport
                    val chooseSport = {
                        if (state.mode == SportsViewMode.ALL_EVENTS) SportsRepository.selectMode(SportsViewMode.MY_SPORTS)
                        SportsRepository.selectSport(if (selected) null else sport)
                    }
                    val icon = when (sport) {
                        "Basketball" -> Icons.Filled.SportsBasketball
                        "Baseball" -> Icons.Filled.SportsBaseball
                        "American football" -> Icons.Filled.SportsFootball
                        "Football", "Soccer" -> Icons.Filled.SportsSoccer
                        "Hockey" -> Icons.Filled.SportsHockey
                        else -> null
                    }
                    if (icon == null) SportChip(sport, selected, chooseSport)
                    else IconButton(
                        onClick = chooseSport,
                        modifier = Modifier.background(if (selected) Color.White else Color(0xFF24252B), RoundedCornerShape(50)),
                    ) {
                        Icon(icon, sport, tint = if (selected) Color.Black else if (sport == "Basketball") Color(0xFFF47328) else Color.White)
                    }
                }
                if (state.mode != SportsViewMode.ALL_EVENTS && state.selectedSport != null) SportChip("All", false) { SportsRepository.selectSport(null) }
            }
        }
        Spacer(Modifier.width(10.dp))
        IconButton(onClick = onToggleScores) {
            Icon(
                imageVector = if (hideScores) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                contentDescription = if (hideScores) "Show scores" else "Hide scores",
                tint = tokens.colors.textMuted,
            )
        }
        IconButton(onClick = onManage) { Icon(Icons.Filled.GridView, "Manage follows", tint = tokens.colors.textSecondary) }
        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit league list", tint = tokens.colors.textSecondary) }
        if (state.loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = tokens.colors.accent,
            )
            Spacer(Modifier.width(6.dp))
        }
        IconButton(onClick = onRefresh, enabled = !state.loading) {
            Icon(Icons.Filled.Refresh, contentDescription = "Refresh scores", tint = tokens.colors.textMuted)
        }
        Text(
            text = clock,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
        )
    }
}

@Composable
private fun SportsModePill(label: String, icon: ImageVector, selected: Boolean, count: Int? = null, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = if (selected) Color(0xFFF3F3F4) else Color(0xFF22232A),
        border = BorderStroke(1.dp, if (selected) Color.White else tokens.colors.borderDefault),
    ) {
        val foreground = if (selected) tokens.colors.textInverse else tokens.colors.textPrimary
        Row(
            Modifier.defaultMinSize(minHeight = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = foreground)
            Text(label, color = foreground, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            if (count != null) Text(count.toString(), color = Color.White, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(Color(0xFFE63936), RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun DaySelector(
    days: List<String>,
    today: String,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        days.forEach { day ->
            val isSelected = day == selected
            Surface(
                onClick = { onSelect(day) },
                shape = RoundedCornerShape(18.dp),
                color = if (isSelected) Color.White else Color.Transparent,
            ) {
                Text(
                    text = relativeDayLabel(day, today, SportsTime.shiftIso),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    color = if (isSelected) Color.Black else tokens.colors.textMuted,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
internal fun SportSelector(
    sports: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SportChip(
            label = "All",
            selected = selected == null,
            onClick = { onSelect(null) },
        )
        sports.forEach { sport ->
            SportChip(
                label = when (sport) {
                    "American football" -> "American Football"
                    else -> sport
                },
                selected = selected == sport,
                onClick = { onSelect(sport) },
            )
        }
    }
}

@Composable
private fun SportChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) Color.White else Color(0xFF22232A),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = when (label) {
                "Basketball" -> Icons.Filled.SportsBasketball
                "Baseball" -> Icons.Filled.SportsBaseball
                "American Football" -> Icons.Filled.SportsFootball
                "Football", "Soccer" -> Icons.Filled.SportsSoccer
                "Hockey" -> Icons.Filled.SportsHockey
                else -> Icons.Filled.GridView
            }
            Icon(icon, null, Modifier.size(18.dp), tint = when (label) {
                "Basketball" -> Color(0xFFF47328)
                "American Football" -> Color(0xFFCD6548)
                else -> if (selected) Color.Black else Color.White
            })
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                color = if (selected) Color.Black else tokens.colors.textSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun SportsFeaturedGame(
    game: SportsGame,
    hideScores: Boolean,
    followed: SportsTeam?,
    index: Int,
    count: Int,
    onStep: (Int) -> Unit,
    modifier: Modifier,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val first = game.orderedTeams.firstOrNull()
    val second = game.orderedTeams.getOrNull(1)
    val showScore = !hideScores && (game.live || game.finished) &&
        !first?.score.isNullOrBlank() && !second?.score.isNullOrBlank()
    val start = SportsTime.dayLabel(SportsTime.isoOf(game.startMs))
    val shape = RoundedCornerShape(20.dp)
    val eventStatus = when {
        game.live -> game.statusShort.ifBlank { "Live" }
        game.finished -> "Final"
        followed != null -> "Next for ${followed.displayName} · $start"
        else -> "Upcoming · $start"
    }
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onSelect,
        modifier = modifier.height(300.dp).onFocusChanged { focused = it.hasFocus }
            .onPreviewKeyEvent { event ->
                if (count < 2 || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> { onStep(-1); true }
                    Key.DirectionRight -> { onStep(1); true }
                    else -> false
                }
            },
        color = Color(0xFF232329),
        shape = shape,
        border = BorderStroke(if (focused) 3.dp else 1.dp, if (focused) Color.White else colors.borderDefault),
    ) {
        Box(Modifier.fillMaxSize()) {
            val left = teamColor(first)
            val right = teamColor(second ?: first)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(
                    0f to left.copy(.98f), .7f to left.copy(.75f), 1f to left.copy(.45f))))
                Box(Modifier.width(2.dp).fillMaxHeight().background(Color.Black.copy(.35f)))
                Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(
                    0f to right.copy(.45f), .3f to right.copy(.75f), 1f to right.copy(.98f))))
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(68.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.55f)))))
            val marks by SportsApi.leagueLogos.collectAsStateWithLifecycle()
            marks[game.league.id]?.let { logo ->
                NuvioAsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.align(Alignment.TopEnd).padding(14.dp).size(42.dp)
                        .background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(8.dp)).padding(6.dp))
            }
            Column(
                Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    eventStatus.uppercase(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 48.dp).background(Color.Black.copy(alpha = 0.38f), RoundedCornerShape(7.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
                if (first != null && second != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        SportsFeaturedTeam(first, false, Modifier.weight(1f))
                        Text(if (showScore) "${first.score} – ${second.score}" else if (game.league.homeFirst) "VS" else "AT",
                            color = Color.White, fontWeight = FontWeight.Bold,
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.38f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp))
                        SportsFeaturedTeam(second, true, Modifier.weight(1f))
                    }
                } else {
                    Text(game.name, color = Color.White, style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOf(game.cardHeading, "$start ${SportsTime.clock(game.startMs)}", game.cardPlace,
                            game.broadcasts.substringBefore(",")).filter(String::isNotBlank).joinToString(" · "),
                        modifier = Modifier.weight(1f), color = Color.White,
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (count > 1) {
                        if (focused) Text("◀ ▶", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        repeat(count) { position ->
                            Box(Modifier.size(20.dp).clickable { onStep(position - index) }, contentAlignment = Alignment.Center) {
                                Box(Modifier.size(if (position == index) 11.dp else 8.dp)
                                    .background(Color.White.copy(if (position == index) 1f else .35f), RoundedCornerShape(50)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SportsFeaturedTeam(team: SportsTeam, right: Boolean, modifier: Modifier) {
    Row(modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!right) TeamLogo(team, 76.dp, tile = false)
        Column(Modifier.weight(1f), horizontalAlignment = if (right) Alignment.End else Alignment.Start) {
            Text(team.displayName, color = Color.White, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (right) TeamLogo(team, 76.dp, tile = false)
    }
}

@Composable
private fun FollowPlace(follow: SportsFollow, modifier: Modifier) {
    var label by remember(follow.identity) { mutableStateOf("") }
    LaunchedEffect(follow.identity) {
        val league = SportsCatalog.league(follow.leagueId) ?: return@LaunchedEffect
        try {
            val group = loadSportsStandings(league).firstOrNull { g -> g.teams.any { it.id == follow.teamId } }
                ?: return@LaunchedEffect
            val position = group.teams.indexOfFirst { it.id == follow.teamId }
            label = "· " + standingPlace(group.teams[position].rank ?: position + 1, group)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Missing standings should never hide the schedule.
        }
    }
    Text(label, modifier, color = MaterialTheme.nuvio.colors.textMuted, style = MaterialTheme.typography.bodyMedium,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

private fun standingWidth(key: String): Dp = when (key) {
    "conf", "winPercent" -> 44.dp
    "wins", "losses" -> 26.dp
    else -> 34.dp
}

@Composable
internal fun SportsFeaturedStandings(game: SportsGame, modifier: Modifier, expanded: Boolean = false, fullTable: Boolean = false) {
    val colors = MaterialTheme.nuvio.colors
    var groups by remember(game.league.id) { mutableStateOf(emptyList<SportsStandingGroup>()) }
    var loading by remember(game.league.id) { mutableStateOf(true) }
    LaunchedEffect(game.league.id) {
        try {
            groups = loadSportsStandings(game.league)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            groups = emptyList()
        } finally {
            loading = false
        }
    }
    fun teamFor(row: SportsStanding): SportsTeam? = game.teams.firstOrNull {
        (row.id.isNotBlank() && row.id == it.id) || row.name.equals(it.name, ignoreCase = true) ||
            row.shortName.equals(it.displayName, ignoreCase = true)
    }
    val visibleGroups = if (fullTable) groups else groups.filter { group -> group.teams.any { teamFor(it) != null } }
        .ifEmpty { groups.take(1) }.take(2)
    val columns = sportsStandingColumns(visibleGroups.flatMap { it.teams })
        .filter { (key, _) -> if (expanded) key != "streak" else key in setOf("conf", "wins", "losses", "winPercent", "points", "gamesBehind") }
    Column(modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("${game.league.name} table", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (visibleGroups.isEmpty()) {
            Text(if (loading) "Loading standings…" else "Standings unavailable", color = colors.textMuted)
        }
        visibleGroups.forEach { group ->
            val matchingRows = group.teams.withIndex().filter { teamFor(it.value) != null }
            val budget = when {
                fullTable -> group.teams.size
                expanded -> if (visibleGroups.size > 1) 3 else 8
                else -> if (visibleGroups.size > 1) 2 else 4
            }
            val indices = standingIndices(group.teams.size, matchingRows.map { it.index }, budget)
            Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                val conference = group.name.substringAfterLast(" · ").removeSuffix(" Conference")
                Text(if (conference == "Southeastern") "SEC" else conference.uppercase(), Modifier.weight(1f), color = colors.textMuted,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                columns.forEach { (key, label) ->
                    Text(label, Modifier.width(standingWidth(key)), color = colors.textMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
            indices.forEach { order ->
                val standing = group.teams[order]
                val team = teamFor(standing)
                val highlight = teamColor(team ?: standing.asTeam()).copy(alpha = if (team == null) .24f else .55f)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(highlight)
                        .then(if (team != null) Modifier.border(2.dp, Color(0xFFFFD476), RoundedCornerShape(8.dp)) else Modifier)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${standing.rank ?: (order + 1)}", Modifier.width(25.dp), color = colors.textPrimary)
                    if (standing.logo.isNotBlank()) NuvioAsyncImage(model = standing.logo,
                        contentDescription = null, modifier = Modifier.size(24.dp).padding(end = 4.dp),
                        contentScale = ContentScale.Fit)
                    Text(standing.shortName, Modifier.weight(1f), color = colors.textPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (team != null) FontWeight.Bold else FontWeight.Normal)
                    columns.forEach { (key, _) ->
                        Text(standing.stats[key].orEmpty(), Modifier.width(standingWidth(key)), color = colors.textSecondary,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SportsGameShelf(
    games: List<SportsGame>, selectedId: String?, hideScores: Boolean, follows: List<SportsFollow>,
    onSelect: (String) -> Unit, onHighlight: (String) -> Unit,
) {
    if (games.isEmpty()) {
        Text("No games yet", color = MaterialTheme.nuvio.colors.textMuted,
            modifier = Modifier.padding(vertical = 8.dp))
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(games, key = { it.matchKey }) { game ->
            val colors = MaterialTheme.nuvio.colors
            var focused by remember { mutableStateOf(false) }
            val selected = game.id == selectedId || game.matchKey == selectedId
            Surface(
                onClick = { onSelect(game.matchKey) },
                modifier = Modifier.width(365.dp).tvPreview { onHighlight(game.matchKey) }.onFocusChanged { focused = it.hasFocus },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF23232A),
                border = BorderStroke(if (selected || focused) 2.dp else 1.dp,
                    if (selected || focused) Color.White else colors.borderDefault),
            ) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    val marks by SportsApi.leagueLogos.collectAsStateWithLifecycle()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        marks[game.league.id]?.let { logo ->
                            NuvioAsyncImage(model = logo, contentDescription = null, modifier = Modifier.size(20.dp),
                                contentScale = ContentScale.Fit)
                        }
                        Text(game.cardHeading, color = colors.textSecondary, style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (game.hasTeams) {
                        game.orderedTeams.forEach { team ->
                            TeamScoreRow(team, !hideScores && (game.live || game.finished), team.winner,
                                followed = follows.any { it.matches(team, game.league.id) })
                        }
                    } else {
                        Text(game.name, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(6.dp))
                    }
                    val schedule = when {
                        game.live -> game.statusShort.ifBlank { "Live" }
                        game.finished -> "Final"
                        else -> "${SportsTime.dayLabel(SportsTime.isoOf(game.startMs))} ${SportsTime.clock(game.startMs)}"
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(schedule, color = colors.textPrimary, style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(game.cardPlace, Modifier.weight(1f), color = colors.textMuted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                        if (game.broadcasts.isNotBlank()) Text(game.broadcasts.substringBefore(",").take(12),
                            modifier = Modifier.background(Color.White.copy(alpha = 0.09f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamScoreRow(
    team: SportsTeam,
    showScore: Boolean,
    winner: Boolean,
    followed: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val color = teamColor(team)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(color.copy(alpha = 0.78f), color.copy(alpha = 0.33f), Color.Transparent),
                ),
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TeamLogo(team = team, size = 25.dp, tile = false)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = team.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textPrimary,
                fontWeight = if (winner) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (team.record.isNotBlank()) {
                Text(
                    text = team.record,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                )
            }
        }
        if (followed) Icon(Icons.Filled.Star, contentDescription = "Following",
            tint = Color(0xFFFFCA42), modifier = Modifier.padding(end = 6.dp).size(16.dp))
        if (showScore) Text(
            text = when {
                team.score.isBlank() -> "-"
                else -> team.score
            },
            style = MaterialTheme.typography.titleMedium,
            color = if (winner) tokens.colors.textPrimary else tokens.colors.textSecondary,
            fontWeight = if (winner) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun SportsGamePanel(
    state: SportsUiState,
    iptvState: IptvUiState,
    hideScores: Boolean,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenLiveTv: () -> Unit,
    onSetChannel: (SportsGame) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val game = state.selectedGame
    Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = tokens.colors.surfaceCard) {
        if (game == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Pick a game to see the score and the channels showing it.",
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textMuted,
                )
            }
            return@Surface
        }
        val hits = remember(
            game.matchKey,
            iptvState.channels,
            iptvState.programmes,
            iptvState.hiddenChannels,
            iptvState.hiddenGroups,
            state.picks,
            state.matchVersion,
        ) { SportsRepository.channelsFor(game) }
        val pick = state.picks[game.matchKey]
        Column(Modifier.fillMaxSize().padding(14.dp)) {
            val topColor = teamColor(game.home ?: game.away)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color.Transparent,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(topColor.copy(alpha = 0.40f), tokens.colors.surfaceElevated),
                            ),
                            RoundedCornerShape(14.dp),
                        )
                        .padding(14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = game.league.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.colors.accent,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (game.live) "LIVE" else SportsTime.clock(game.startMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (game.live) tokens.colors.accent else tokens.colors.textSecondary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = game.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(10.dp))
                    game.teams.sortedByDescending { it.home }.forEach { team ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TeamLogo(team = team, size = 28.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = team.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.textPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (hideScores) "–" else team.score.ifBlank { "-" },
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.colors.textPrimary,
                            )
                            val following = SportsRepository.isFollowing(team, game.league.id)
                            IconButton(
                                onClick = { SportsRepository.toggleFollow(game, team) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    contentDescription = if (following) {
                                        "Unfollow ${team.displayName}"
                                    } else {
                                        "Follow ${team.displayName}"
                                    },
                                    tint = if (following) tokens.colors.accent else tokens.colors.textMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tokens.colors.surfaceElevated,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Text(
                        text = "Latest scoring",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.textMuted,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = latestScoringText(game),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Watching on",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.colors.textSecondary,
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onSetChannel(game) }) {
                    Text("Set channel", style = MaterialTheme.typography.labelSmall)
                }
            }
            val first = hits.firstOrNull()
            if (first == null) {
                Text(
                    text = if (iptvState.channels.isEmpty()) {
                        "Add an IPTV source in Live TV to watch from your own playlists."
                    } else {
                        "No channel in your guide mentions these teams."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenLiveTv) { Text("Open Live TV") }
                    TextButton(onClick = { onSetChannel(game) }) { Text("Pick a channel") }
                }
            } else {
                Text(
                    text = "${first.channel.name} · ${first.channel.playlistName}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (pick != null) {
                    Text(
                        text = "Your pick: ${pick.channelName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.accent,
                    )
                }
                Spacer(Modifier.height(6.dp))
                val launch = IptvRepository.channelLaunch(first.channel)
                Button(
                    onClick = {
                        if (launch != null) {
                            IptvRepository.markRecent(first.channel)
                            onPlay(launch.withGameBackups(hits))
                        }
                    },
                    enabled = launch != null,
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(5.dp))
                    Text("Watch")
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.fillMaxSize()) {
                    items(items = hits.drop(1), key = { it.channel.key }) { hit ->
                        SportsChannelRow(hit, hits, onPlay)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SportsChannelRow(hit: SportsChannelHit, matches: List<SportsChannelHit>, onPlay: (PlayerLaunch) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val launch = IptvRepository.channelLaunch(hit.channel)
    Surface(
        onClick = {
            if (launch != null) {
                IptvRepository.markRecent(hit.channel)
                onPlay(launch.withGameBackups(matches))
            }
        },
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        shape = RoundedCornerShape(9.dp),
        color = tokens.colors.surfaceElevated,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = hit.channel.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${hit.reason} · ${hit.channel.playlistName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Filled.PlayArrow, contentDescription = "Watch", tint = tokens.colors.accent)
        }
    }
}

@Composable
private fun SportsNetworksPane(
    state: SportsUiState,
    onShowGames: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val leagues = state.visibleLeagues
    Column(modifier) {
        Text(
            text = "LEAGUE NETWORKS",
            style = MaterialTheme.typography.labelMedium,
            color = tokens.colors.textMuted,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Leagues with games on this day",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textDisabled,
        )
        Spacer(Modifier.height(8.dp))
        if (leagues.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No leagues on this day.", color = tokens.colors.textMuted)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(leagues, key = { it.id }) { league ->
                    val count = state.games.count { it.league.id == league.id }
                    Surface(
                        onClick = { onShowGames(league.id) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = tokens.colors.surfaceCard,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = league.short,
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.colors.accent,
                                modifier = Modifier.width(72.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = league.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.colors.textPrimary,
                                )
                                Text(
                                    text = league.sport,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.textMuted,
                                )
                            }
                            Text(
                                text = countLabel(count, "game"),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SportsChannelPicker(
    game: SportsGame?,
    iptvState: IptvUiState,
    onDismiss: () -> Unit,
    onPick: (IptvChannel) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    var query by remember { mutableStateOf("") }
    val channels = remember(query, iptvState.channels, iptvState.hiddenChannels, iptvState.hiddenGroups) {
        iptvState.channels.filterNot { channel ->
            channel.key in iptvState.hiddenChannels || channel.groupId in iptvState.hiddenGroups
        }.filter { channel ->
            query.isBlank() ||
                channel.name.contains(query, ignoreCase = true) ||
                channel.groupName.contains(query, ignoreCase = true)
        }.sortedWith(compareBy({ it.groupName.lowercase() }, { it.name.lowercase() })).take(400)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.width(560.dp).heightIn(max = 620.dp),
            shape = RoundedCornerShape(18.dp),
            color = tokens.colors.surface,
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    text = if (game == null) "Pick a channel to preview" else "Pick the channel for this game",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = game?.name.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search channels or groups") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 430.dp)) {
                    items(items = channels, key = { it.key }) { channel ->
                        Surface(
                            onClick = { onPick(channel) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            shape = RoundedCornerShape(9.dp),
                            color = tokens.colors.surfaceCard,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = channel.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${channel.groupName} · ${channel.playlistName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.colors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun LeagueListDialog(
    hiddenLeagues: Set<String>,
    loadedLeagueIds: Set<String>,
    onToggle: (String) -> Unit,
    pinnedLeagues: Set<String>,
    onShowAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    var query by remember { mutableStateOf("") }
    val filtered = sportsLeagues.filter { league ->
        query.isBlank() ||
            league.name.contains(query, ignoreCase = true) ||
            league.short.contains(query, ignoreCase = true) ||
            league.sport.contains(query, ignoreCase = true)
    }
    val shownCount = sportsLeagues.count { it.id !in hiddenLeagues }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = tokens.colors.surfaceElevated,
            modifier = Modifier.width(460.dp).heightIn(max = 640.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Edit League List",
                            style = MaterialTheme.typography.titleMedium,
                            color = tokens.colors.textPrimary,
                        )
                        Text(
                            text = "$shownCount of ${sportsLeagues.size} leagues on · ${loadedLeagueIds.size} loaded",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.colors.textMuted,
                        )
                    }
                    if (hiddenLeagues.isNotEmpty()) {
                        TextButton(onClick = onShowAll) { Text("Show all") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search leagues or sports") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Text(
                        text = "No leagues match this search.",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(items = filtered, key = { it.id }) { league ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = league.id !in pinnedLeagues) { onToggle(league.id) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = league.id !in hiddenLeagues,
                                onCheckedChange = null,
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = league.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = league.sport,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.textMuted,
                                )
                            }
                            if (league.id in pinnedLeagues || league.id !in loadedLeagueIds && league.id in hiddenLeagues) {
                                Text(
                                    text = if (league.id in pinnedLeagues) "Following" else "Add",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.colors.accent,
                                )
                            }
                        }
                    }
                }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            }
        }
    }
}

@Composable
internal fun TeamLogo(team: SportsTeam, size: Dp, tile: Boolean = true) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(5.dp))
            .background(if (tile) tokens.colors.surface else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (team.logo.isNotBlank()) {
            NuvioAsyncImage(
                model = team.logo,
                contentDescription = team.name,
                modifier = Modifier.fillMaxSize().padding(2.dp),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                text = team.abbr.ifBlank { team.displayName.take(3) },
                style = if (tile) MaterialTheme.typography.labelSmall else MaterialTheme.typography.titleLarge,
                color = if (tile) tokens.colors.textMuted else Color.White,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

// Android TV SportsFeeds.clubColor, including the same palette order and name hash.
private val clubColors = longArrayOf(
    0xFFB71C1C, 0xFF0D47A1, 0xFF1B5E20, 0xFF4A148C, 0xFFE65100, 0xFF006064,
    0xFF880E4F, 0xFF263238, 0xFF33691E, 0xFF1A237E, 0xFFBF360C, 0xFF3E2723
)

@Composable
internal fun teamColor(team: SportsTeam?): Color {
    if (team == null) return MaterialTheme.nuvio.colors.accent
    return Color(team.color ?: clubColors[team.name.lowercase().hashCode().mod(clubColors.size)])
}

private data class FollowCandidate(
    val league: SportsLeague,
    val team: SportsTeam,
)

@Composable
internal fun SportsFollowPicker(
    modifier: Modifier = Modifier,
    follows: List<SportsFollow>,
    games: List<SportsGame>,
    leagueFollows: Set<String>,
    onToggleLeague: (String) -> Unit,
    onSetLeagues: (Set<String>, Boolean) -> Unit,
    onToggle: (SportsLeague, SportsTeam) -> Unit,
    onUnfollow: (String, String) -> Unit,
    onDismiss: () -> Unit,
    preferences: SportsRowPreferences = SportsRowPreferences(),
    onPreferences: (String, List<String>) -> Unit = SportsRepository::updatePreferences,
    loadRoster: suspend (SportsLeague) -> List<SportsTeam> = { SportsApi.loadRoster(it) },
) {
    val tokens = MaterialTheme.nuvio
    var query by remember { mutableStateOf("") }
    val sports = remember {
        (listOf("American football", "Basketball", "Baseball", "Hockey", "Football", "Rugby", "Fighting", "Racing", "Golf") +
            sportsLeagues.map { it.sport }).distinct().filter { name -> sportsLeagues.any { it.sport == name } }
    }
    var sport by remember { mutableStateOf(sports.first()) }
    val leagues = remember(sport) { sportsLeagues.filter { it.sport == sport } }
    var league by remember { mutableStateOf(leagues.first()) }
    val logos by SportsApi.leagueLogos.collectAsStateWithLifecycle()
    val rosters = remember { androidx.compose.runtime.mutableStateMapOf<String, List<SportsTeam>>() }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    // A sport shows its full rosters even on off days. Text search spans all leagues
    // and publishes matches in small batches so the picker remains navigable.
    val searching = query.trim().length >= 2
    val visibleLeagues = if (searching) sportsLeagues else leagues
    LaunchedEffect(league, sport, query.trim(), retry) {
        failed = false
        loading = false
        val selected = league
        val priority = leagueFollows + follows.map { it.leagueId }
        val targets = when {
            searching -> sportsLeagues.sortedBy { it.id !in priority }
            else -> listOf(selected)
        }.filter { it.teamSport && it.id !in rosters }
        if (targets.isEmpty()) return@LaunchedEffect
        loading = true
        try {
            if (searching) delay(350)
            for (batch in targets.chunked(3)) {
                batch.map { entry ->
                    async {
                        try {
                            entry.id to loadRoster(entry)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll().forEach { result ->
                    if (result == null) failed = true
                    else rosters[result.first] = result.second
                }
            }
        } finally {
            loading = false
        }
    }
    val candidates = remember(games, rosters.toMap()) {
        (games.flatMap { game -> game.teams.map { team -> FollowCandidate(game.league, team) } } +
            sportsLeagues.flatMap { l -> rosters[l.id].orEmpty().map { FollowCandidate(l, it) } })
            .distinctBy { it.league.id to it.team.id.ifBlank { it.team.key } }
    }
    fun isFollowed(candidate: FollowCandidate): Boolean =
        follows.any { it.matches(candidate.team, candidate.league.id) }
    val filtered = candidates.filter { candidate ->
        (searching || candidate.league == league) &&
            (query.isBlank() || listOf(candidate.team.name, candidate.team.displayName, candidate.team.abbr,
                candidate.league.name, candidate.league.short).any { it.contains(query.trim(), true) })
    }.sortedBy { it.team.name.lowercase() }

    val colors = tokens.colors
    var editor by remember { mutableStateOf<String?>(null) }
    val rows = remember(follows, leagueFollows, preferences) { sportsFollowRows(follows, leagueFollows, preferences) }
    editor?.let { field -> SportsPreferencesDialog(field, rows, preferences, onPreferences) { editor = null } }
    val divisions = remember { sportsLeagues.associateBy { it.id } }
    val badges = remember(follows, leagueFollows) {
        (follows.map { it.leagueId } + leagueFollows).mapNotNull { divisions[it]?.sport }.groupingBy { it }.eachCount()
    }
    val leagueRow = androidx.compose.foundation.lazy.rememberLazyListState()
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(sport, searching) { leagueRow.scrollToItem(0) }
    LaunchedEffect(league, query) { grid.scrollToItem(0) }
    // A partial scoreboard can start at B. Don't anchor the grid there when the full roster arrives.
    LaunchedEffect(rosters[league.id]) {
        if (!searching && grid.firstVisibleItemScrollOffset == 0 && grid.firstVisibleItemIndex < 3) grid.scrollToItem(0)
    }
    com.nuvio.app.core.ui.PlatformBackHandler(enabled = true, onBack = onDismiss)
    Column(modifier.fillMaxSize().background(Color(0xFF0D0D0E))
        .padding(horizontal = 38.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FollowSportChip("‹  Sports", false, onDismiss)
            Column(Modifier.weight(1f)) {
                Text("Follow Teams & Leagues", style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Teams, games and reminders in My Sports and Calendar", color = colors.textMuted,
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                placeholder = { Text("Search teams and leagues", maxLines = 1) },
                leadingIcon = { Icon(Icons.Filled.Search, null) })
            if (rows.isNotEmpty()) FollowSportChip("↕  Arrange", false) { editor = "order" }
            Button(onClick = onDismiss, colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = Color.White, contentColor = Color.Black)) { Text("✓  Done") }
        }
        if (rows.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().background(Color(0xFF191B22), RoundedCornerShape(15.dp))
                .horizontalScroll(rememberScrollState()).padding(9.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("FOLLOWING · ${rows.size}", color = colors.textMuted,
                    style = MaterialTheme.typography.labelSmall)
                follows.forEach { follow ->
                    Surface(onClick = { onUnfollow(follow.teamKey, follow.leagueId) },
                        color = Color(0xFF252732), shape = RoundedCornerShape(24.dp)) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (follow.logo.isNotBlank()) NuvioAsyncImage(model = follow.logo,
                                contentDescription = null, modifier = Modifier.size(26.dp), contentScale = ContentScale.Fit)
                            Text(follow.name, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                preferences.words.forEach { word ->
                    FollowSportChip("$word ×", true) { onPreferences("words", preferences.words - word) }
                }
                sportsLeagues.filter { it.id in leagueFollows }.forEach { pinned ->
                    FollowSportChip("${pinned.name} ×", true) { onToggleLeague(pinned.id) }
                }
            }
            Text("Select a team or league above to stop following it", color = colors.textMuted,
                style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            LazyColumn(Modifier.fillMaxWidth(0.24f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(sports, key = { it }) { name ->
                    val selected = name == sport && !searching
                    fun chooseSport() {
                        query = ""
                        if (sport != name) {
                            sport = name
                            league = sportsLeagues.first { it.sport == name }
                        }
                    }
                    Surface(onClick = { chooseSport() }, modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { if (it.isFocused && !searching) chooseSport() },
                        color = if (selected) Color(0xFF292929) else Color.Transparent,
                        shape = RoundedCornerShape(12.dp),
                        border = if (selected) BorderStroke(2.dp, Color.White) else null) {
                        Row(Modifier.padding(horizontal = 11.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(sportSymbol(name), style = MaterialTheme.typography.titleLarge)
                            Text(name.replace("football", "Football"), color = Color.White, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            badges[name]?.let { count ->
                                Text("$count", modifier = Modifier.background(Color.White, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp), color = Color.Black, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val matches = visibleLeagues.filter { !searching || it.name.contains(query.trim(), true) ||
                    it.short.contains(query.trim(), true) || it.sport.contains(query.trim(), true) }
                if (matches.isNotEmpty()) LazyRow(state = leagueRow, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(matches, key = { it.id }) { entry ->
                        val selected = !searching && entry == league
                        Surface(onClick = { sport = entry.sport; league = entry; query = "" },
                            modifier = Modifier.onFocusChanged { if (it.isFocused && !searching) league = entry },
                            color = Color(0xFF1B1D24), shape = RoundedCornerShape(15.dp),
                            border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Color.White else colors.borderDefault)) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val mark = logos[entry.id]
                                if (mark != null) NuvioAsyncImage(model = mark,
                                    contentDescription = null, modifier = Modifier.size(37.dp), contentScale = ContentScale.Fit)
                                else Text(sportSymbol(entry.sport), style = MaterialTheme.typography.titleLarge)
                                Column {
                                    Text(entry.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text(when {
                                        entry.id in leagueFollows -> "★ Following"
                                        follows.any { it.leagueId == entry.id } -> "${follows.count { it.leagueId == entry.id }} followed"
                                        entry.teamSport -> "Teams"
                                        else -> "Events"
                                    }, color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                if (!searching) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    val ids = leagues.map { it.id }.toSet()
                    val count = ids.count { it in leagueFollows }
                    if (ids.size > 1) {
                        val all = count == ids.size
                        val label = when {
                            all -> "★  Unfollow all ${ids.size} $sport leagues"
                            count == 0 -> "☆  Follow all ${ids.size} $sport leagues"
                            else -> "◐  Following $count of ${ids.size} · Follow the rest"
                        }
                        FollowSportChip(label, all) { onSetLeagues(ids, !all) }
                    }
                    val followed = league.id in leagueFollows
                    FollowSportChip(if (followed) "★  Following ${league.name}" else "☆  Follow ${league.name}", followed) {
                        onToggleLeague(league.id)
                    }
                    if (!league.teamSport || preferences.words.isNotEmpty()) {
                        FollowSportChip("＋  Follow a Name…", false) { editor = "words" }
                    }
                    FollowSportChip("Exclude titles…", false) { editor = "excludedGuideTitles" }
                }
                if (loading) Text(if (searching) "Searching teams…" else "Loading roster…", color = colors.textMuted)
                else if (failed) TextButton(onClick = { retry++ }) { Text("Retry unavailable rosters") }
                else if (filtered.isEmpty()) Text(if (searching) "No matching teams" else "Follow this league to see its events in My Sports.",
                    color = colors.textMuted)
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(208.dp),
                    state = grid, modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    filtered.groupBy { it.team.name.take(1).uppercase() }.forEach { (letter, teams) ->
                        item(key = "letter:$letter", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                            Text(letter, color = colors.textMuted, fontWeight = FontWeight.Bold)
                        }
                        items(teams.size, key = { index ->
                            val c = teams[index]
                            c.league.id + "|" + c.team.id.ifBlank { c.team.key }
                        }) { index ->
                            val candidate = teams[index]
                            val team = candidate.team
                            val following = isFollowed(candidate)
                            val location = team.name.removeSuffix(team.displayName).trim()
                            Surface(onClick = { onToggle(candidate.league, team) },
                                shape = RoundedCornerShape(14.dp), color = Color(0xFF191B23),
                                border = BorderStroke(if (following) 2.dp else 1.dp, if (following) Color.White else colors.borderDefault)) {
                                Row(Modifier.fillMaxWidth().height(94.dp).background(Brush.horizontalGradient(
                                    listOf(teamColor(team).copy(alpha = 0.88f), Color.Transparent))).padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TeamLogo(team, 43.dp, tile = false)
                                    Column(Modifier.weight(1f)) {
                                        Text(team.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            color = Color.White, fontWeight = FontWeight.Bold)
                                        Text(if (searching) candidate.league.name else location.ifBlank { team.record },
                                            color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                    if (following) Icon(Icons.Filled.Star, "Following", tint = Color(0xFFFFCD41), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sportSymbol(name: String) = when (name) {
    "American football" -> "🏈"
    "Basketball" -> "🏀"
    "Baseball" -> "⚾"
    "Hockey" -> "🏒"
    "Football" -> "⚽"
    "Rugby" -> "🏉"
    "Fighting" -> "🥊"
    "Racing" -> "🏁"
    "Golf" -> "⛳"
    "Tennis" -> "🎾"
    "Cricket" -> "🏏"
    "Volleyball" -> "🏐"
    "Wrestling" -> "🤼"
    "Darts" -> "🎯"
    "Snooker" -> "🎱"
    "Lacrosse" -> "🥍"
    else -> "🏆"
}

@Composable
private fun SportsPreferencesDialog(
    field: String,
    rows: List<SportsFollowRow>,
    preferences: SportsRowPreferences,
    onUpdate: (String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val arrange = field == "order"
    val excluded = field == "excludedGuideTitles"
    val entries = when {
        arrange -> rows.map { it.key }
        excluded -> preferences.excludedGuideTitles
        else -> preferences.words
    }
    var input by remember(field) { mutableStateOf("") }
    var editing by remember(field) { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.width(570.dp), shape = RoundedCornerShape(22.dp), color = Color(0xFF191B22)) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        arrange -> "Arrange My Sports"
                        excluded -> "Excluded guide titles"
                        else -> "Follow a Name"
                    }, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Done", color = Color.White) }
                }
                if (!arrange) {
                    Text(if (excluded) "Hide matching TV guide listings in Sports."
                        else "Show guide listings for a driver, fighter or event in My Sports.",
                        color = colors.textSecondary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true,
                            label = { Text(if (excluded) "Title or phrase" else "Name") }, modifier = Modifier.weight(1f))
                        TextButton(enabled = uniqueSportsTitles(listOf(input)).isNotEmpty(), onClick = {
                            val candidate = if (editing == null) entries + input else entries.map { if (it == editing) input else it }
                            onUpdate(field, candidate)
                            input = ""
                            editing = null
                        }) { Text(if (editing == null) "Add" else "Save", color = Color.White) }
                    }
                }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(entries.size, key = { entries[it] }) { index ->
                        val entry = entries[index]
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (arrange) rows[index].name else entry, Modifier.weight(1f), color = Color.White,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (arrange) {
                                fun move(offset: Int) {
                                    val updated = entries.toMutableList()
                                    updated.add(index + offset, updated.removeAt(index))
                                    onUpdate(field, updated)
                                }
                                TextButton(enabled = index > 0, onClick = { move(-1) }) { Text("↑ Up") }
                                TextButton(enabled = index < entries.lastIndex, onClick = { move(1) }) { Text("↓ Down") }
                            } else {
                                TextButton(onClick = { editing = entry; input = entry }) { Text("Edit") }
                                TextButton(onClick = {
                                    onUpdate(field, entries - entry)
                                    if (editing == entry) { editing = null; input = "" }
                                }) { Text("Remove") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowSportChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) Color(0xFF333844) else Color(0xFF191B22),
        border = BorderStroke(1.dp, if (selected) Color.White else Color(0xFF51535C)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

internal fun countLabel(count: Int, noun: String): String =
    if (count == 1) "1 $noun" else "$count ${noun}s"

private fun latestScoringText(game: SportsGame): String {
    if (game.hasTeams) {
        val home = game.home
        val away = game.away
        if (home != null && away != null && (home.score.isNotBlank() || away.score.isNotBlank())) {
            return "${away.displayName} ${away.score.ifBlank { "-" }} – ${home.score.ifBlank { "-" }} ${home.displayName}"
        }
    }
    return when {
        game.statusDetail.isNotBlank() -> game.statusDetail
        game.live -> "Live now"
        game.finished -> "Game finished"
        else -> "No scoring yet"
    }
}

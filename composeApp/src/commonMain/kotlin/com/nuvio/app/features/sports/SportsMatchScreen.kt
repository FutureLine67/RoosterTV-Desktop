package com.nuvio.app.features.sports

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.IptvUiState
import com.nuvio.app.features.player.PlayerLaunch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SportsMatchScreen(
    game: SportsGame,
    origin: String,
    state: SportsUiState,
    iptv: IptvUiState,
    active: Boolean,
    hideScores: Boolean,
    modifier: Modifier,
    onBack: () -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenLiveTv: () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    var alternate by remember(game.matchKey) { mutableStateOf<SportsGame?>(null) }
    val selected = alternate?.let { other -> state.games.find { it.matchKey == other.matchKey } ?: other } ?: game
    var picker by remember { mutableStateOf(false) }
    var alphabetical by remember { mutableStateOf(false) }
    var tab by remember(selected.matchKey) { mutableStateOf("Overview") }
    val schedule = remember(selected.league, state.games, state.followedGames, game) {
        (listOf(game) + state.games + state.followedGames).filter { it.league.id == selected.league.id }
            .distinctBy { it.matchKey }
    }
    PlatformBackHandler(enabled = active && !picker, onBack = onBack)
    val hits by produceState<List<SportsChannelHit>?>(null, selected, iptv.channels, iptv.programmes,
        iptv.hiddenChannels, iptv.hiddenGroups, state.picks, state.matchVersion) {
        value = null
        value = withContext(Dispatchers.Default) { SportsRepository.channelsFor(selected) }
    }
    Column(modifier.fillMaxSize().background(colors.background).padding(horizontal = 22.dp, vertical = 14.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            items(schedule, key = { it.matchKey }) { candidate ->
                Surface(onClick = { alternate = candidate }, shape = RoundedCornerShape(10.dp),
                    color = if (selected.matchKey == candidate.matchKey) colors.surfaceElevated else colors.surfaceCard,
                    border = if (selected.matchKey == candidate.matchKey) BorderStroke(1.dp, Color.White) else null) {
                    Column(Modifier.width(208.dp).padding(10.dp)) {
                        Text(candidate.league.name, color = colors.textMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        Text(candidate.shortName.ifBlank { candidate.name }, color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                        Text(if (candidate.live) "LIVE" else SportsTime.dayLabel(SportsTime.isoOf(candidate.startMs)) +
                            "   " + SportsTime.clock(candidate.startMs), color = colors.textSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹  $origin", color = Color.White) }
            Text(selected.league.name, color = colors.textSecondary)
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1.35f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (!selected.hasTeams) Text(selected.name, color = Color.White, style = MaterialTheme.typography.titleLarge)
                        selected.teams.sortedBy { it.home }.forEach { team ->
                            Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(
                                listOf(teamColor(team).copy(0.62f), colors.surfaceCard)), RoundedCornerShape(12.dp))
                                .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                TeamLogo(team, 48.dp, false)
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(team.displayName, color = Color.White, fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(team.record, if (team.home) "Home" else "Away").filter(String::isNotBlank)
                                        .joinToString(" · "), color = Color.White.copy(0.8f))
                                }
                                if (!hideScores && (selected.live || selected.finished)) {
                                    Text(team.score, color = Color.White, style = MaterialTheme.typography.headlineMedium)
                                }
                            }
                        }
                    }
                    Column(Modifier.width(160.dp).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(SportsTime.dayLabel(SportsTime.isoOf(selected.startMs)).uppercase(), color = colors.textMuted)
                        Text(when {
                            selected.live -> "LIVE"
                            selected.finished -> "Final"
                            else -> SportsTime.clock(selected.startMs)
                        }, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(selected.broadcasts, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    selected.teams.sortedBy { it.home }.forEach { team ->
                        val followed = state.follows.any { it.matches(team, selected.league.id) }
                        OutlinedButton(onClick = { SportsRepository.toggleFollow(selected, team) }) {
                            Text((if (followed) "★  " else "☆  ") + team.displayName, color = Color.White)
                        }
                    }
                    OutlinedButton(onClick = { picker = true }) { Text("Fix channel", color = Color.White) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tabs = listOfNotNull("Overview", if (selected.league.hasStandings()) "Table" else null, "Match Info")
                    tabs.forEach { option ->
                        Surface(onClick = { tab = option }, shape = RoundedCornerShape(30.dp),
                            color = if (tab == option) Color.White else colors.surfaceCard) {
                            Text(option, Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                color = if (tab == option) Color.Black else Color.White)
                        }
                    }
                }
                when (tab) {
                    "Table" -> SportsFeaturedStandings(selected, Modifier.fillMaxWidth(), expanded = true, fullTable = true)
                    "Match Info" -> {
                        Text(selected.name, color = Color.White, style = MaterialTheme.typography.titleMedium)
                        Text(listOf(selected.league.name, selected.note, selected.broadcasts).filter(String::isNotBlank)
                            .joinToString(" · "), color = colors.textSecondary)
                    }
                    else -> {
                        Text(SportsTime.dayLabel(SportsTime.isoOf(selected.startMs)) + "  ·  " +
                            SportsTime.clock(selected.startMs), color = Color.White)
                        if (selected.broadcasts.isNotBlank()) Text("On TV   " + selected.broadcasts, color = colors.textSecondary)
                        if (!hideScores && selected.statusDetail.isNotBlank()) Text(selected.statusDetail, color = colors.textSecondary)
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().background(colors.surfaceCard, RoundedCornerShape(14.dp)).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("YOUR CHANNELS", Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { alphabetical = !alphabetical }) {
                        Text(if (alphabetical) "Best match" else "Sort A–Z", color = colors.textSecondary)
                    }
                }
                val matches = hits
                when {
                    matches == null -> CircularProgressIndicator()
                    matches.isEmpty() -> {
                        Text("No matching channels in your guide yet.", color = colors.textMuted)
                        TextButton(onClick = { picker = true }) { Text("Find channels") }
                        TextButton(onClick = onOpenLiveTv) { Text("Open Live TV") }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(if (alphabetical) matches.sortedBy { it.channel.name.lowercase() } else matches,
                            key = { it.channel.key }) { hit -> SportsChannelRow(hit, matches, onPlay) }
                    }
                }
            }
        }
    }
    if (picker && active) SportsChannelPicker(selected, iptv, onDismiss = { picker = false }, onPick = {
        SportsRepository.setManualPick(selected, it)
        picker = false
    })
}

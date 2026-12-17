package com.nuvio.app.features.sports

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.sync.LiveTvCloudSetup
import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class SportsUiState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val syncFailed: Boolean = false,
    val savingFollows: Boolean = false,
    val deviceOnlyTeams: Int = 0,
    val error: String? = null,
    val day: String = "",
    val games: List<SportsGame> = emptyList(),
    val follows: List<SportsFollow> = emptyList(),
    val preferences: SportsRowPreferences = SportsRowPreferences(),
    val leagueFollows: Set<String> = emptySet(),
    val picks: Map<String, SportsPick> = emptyMap(),
    val selectedLeagueId: String? = null,
    val selectedGameId: String? = null,
    val followFilter: String? = null,
    val mode: SportsViewMode = SportsViewMode.MY_SPORTS,
    val selectedSport: String? = null,
    val hiddenLeagues: Set<String> = emptySet(),
    /** Every followed team's last game and all of its future games. */
    val followedGames: List<SportsGame> = emptyList(),
    /** Finals, playoffs and other major games from the big leagues. */
    val majorGames: List<SportsGame> = emptyList(),
    val schedulesLoading: Boolean = false,
    val scheduleError: String? = null,
    /** Leagues checked in the current day's refresh, including ones with no games. */
    val loadedLeagueIds: Set<String> = emptySet(),
    val lastUpdatedMs: Long = 0L,
    val matchVersion: Int = 0,
) {
    val selectedGame: SportsGame?
        get() = (games + followedGames + majorGames)
            .firstOrNull { it.matchKey == selectedGameId || it.id == selectedGameId }

    private val followedNames by lazy { SportsTitleFilter(preferences.words) }

    private fun followsGame(game: SportsGame): Boolean =
        followedNames.matches(game.name) ||
        game.league.id in leagueFollows || follows.any { follow ->
            game.teams.any { follow.matches(it, game.league.id) }
        }

    /** Filter cached schedules too, so an unfollow takes effect immediately. */
    val mySportsGames: List<SportsGame>
        get() {
            var list = (followedGames + games).filter(::followsGame).distinctBy { it.matchKey }
            if (selectedSport != null) list = list.filter { it.league.sport == selectedSport }
            return list
        }

    val visibleGames: List<SportsGame>
        get() {
            var list = games
            if (selectedSport != null) list = list.filter { it.league.sport == selectedSport }
            if (mode == SportsViewMode.ALL_EVENTS) {
                val enabled = eventLeagueIds + listOfNotNull(selectedLeagueId)
                list = list.filter { includesEvent(it, enabled) }
            } else if (hiddenLeagues.isNotEmpty()) list = list.filter { it.league.id !in hiddenLeagues }
            if (selectedLeagueId != null) list = list.filter { it.league.id == selectedLeagueId }
            if (followFilter != null) {
                list = list.filter { game ->
                    game.teams.any { team ->
                        team.key == followFilter ||
                            follows.any { follow ->
                                follow.matchesKey(followFilter) && follow.matches(team, game.league.id)
                            }
                    }
                }
            }
            if (mode == SportsViewMode.MY_SPORTS) {
                list = list.filter(::followsGame)
            }
            return list.sortedWith(compareBy({ it.state != "in" }, { it.startMs }))
        }

    val visibleLeagues: List<SportsLeague>
        get() = sportsLeagues.filter { league ->
            league.id !in hiddenLeagues && games.any { it.league.id == league.id }
        }

    val standingsLeagues: List<SportsLeague>
        get() = sportsLeagues.filter { league ->
            league.id !in hiddenLeagues && (selectedSport == null || league.sport == selectedSport) &&
                league.hasStandings()
        }

    fun followedLeagues(): List<SportsLeague> {
        val ids = follows.map { it.leagueId }.toSet() + leagueFollows
        return sportsLeagues.filter { it.id in ids }
    }
}

/**
 * The Sports tab state. Games come from the same public scoreboard feed as the
 * Rooster TV edge; channels come from the user's own IPTV playlists, matched by
 * the team names in their TV guide.
 */
internal object SportsRepository {
    private const val CACHE_MS = 5 * 60 * 1000L
    private const val SCHEDULE_CACHE_MS = 10 * 60 * 1000L
    private const val MONTH_CACHE_MS = 6 * 60 * 60 * 1000L
    private const val MAX_PARALLEL = 6

    private val MAJOR_LEAGUE_IDS = listOf(
        "football/nfl",
        "basketball/nba",
        "baseball/mlb",
        "hockey/nhl",
        "soccer/uefa.champions",
        "soccer/fifa.world",
        "soccer/uefa.euro",
        "football/college-football",
    )
    private val MAJOR_WORDS = listOf(
        "super bowl", "world cup", "championship", "final", "playoff",
        "semifinal", "quarterfinal", "conference", "bowl", "cup",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(SportsUiState())
    val uiState: StateFlow<SportsUiState> = _state.asStateFlow()

    private var initialized = false
    private var loadedProfile: Int? = null
    private var loadJob: Job? = null
    private var scheduleJob: Job? = null
    private var persisted = SportsPersistedState()
    private val editLock = SynchronizedObject()
    internal var accountOwner: () -> String? = LiveTvCloudSetupClient::setupOwner
    internal var cloudSetupWriter: suspend (SportsEdits) -> LiveTvCloudSetup = LiveTvCloudSetupClient::saveSports
    private val cache = mutableMapOf<String, Pair<Long, List<SportsGame>>>()
    private val scheduleCache = mutableMapOf<String, Pair<Long, List<SportsGame>>>()
    private val monthCache = mutableMapOf<String, Pair<Long, List<SportsGame>>>()
    private val cacheMutex = Mutex()
    private val inFlight = mutableSetOf<String>()

    /** Replaced in tests so the account read can be checked without a network call. */
    internal var cloudSetupLoader: suspend (Int) -> LiveTvCloudSetup? = { LiveTvCloudSetupClient.load(it) }

    /** Replaced in tests so the account follow path can be checked without a network call. */
    internal var scoreboardLoader: suspend (SportsLeague, String) -> List<SportsGame> =
        { league, day -> SportsApi.loadScoreboard(league, day) }

    /** A followed team's full season schedule, past and future. */
    internal var teamScheduleLoader: suspend (SportsLeague, String) -> List<SportsGame> =
        { league, teamId -> SportsApi.loadTeamSchedule(league, teamId) }

    /** One month of a big league's games, for finals and other major events. */
    internal var monthLoader: suspend (SportsLeague, String) -> List<SportsGame> =
        { league, month -> SportsApi.loadMonth(league, month) }

    /** The follows, channel picks and hidden leagues saved in the account. */
    fun exportForSync(): String? {
        if (!initialized) ensureLoaded()
        val state = _state.value
        return runCatching {
            json.encodeToString(
                SportsPersistedState(
                    follows = state.follows, preferences = state.preferences,
                    leagueFollows = state.leagueFollows,
                    picks = state.picks.values.toList(),
                    hiddenLeagues = state.hiddenLeagues,
                ),
            )
        }.getOrNull()
    }

    /** Applies the copy pulled from the account. The account is authoritative for these lists. */
    fun applyAccountSetup(payload: String) = synchronized(editLock) {
        val restored = runCatching {
            json.decodeFromString<SportsPersistedState>(payload)
        }.getOrNull() ?: return@synchronized
        // A delayed account pull cannot replace a durable unacknowledged click.
        if (persisted.pending != null && loadedProfile == ProfileRepository.activeProfileId) return@synchronized
        val current = _state.value
        if (
            current.preferences == restored.preferences && current.follows == restored.follows && current.leagueFollows == restored.leagueFollows &&
            current.picks.values.toList() == restored.picks &&
            current.hiddenLeagues == restored.hiddenLeagues
        ) {
            return@synchronized
        }
        val followsChanged = current.follows != restored.follows || current.leagueFollows != restored.leagueFollows
        val dayMissing = current.day.isBlank()
        initialized = true
        loadedProfile = ProfileRepository.activeProfileId
        persisted = restored
        _state.update { state ->
            state.copy(
                follows = restored.follows, preferences = restored.preferences,
                leagueFollows = restored.leagueFollows,
                picks = restored.picks.associateBy { pick -> pick.gameKey },
                hiddenLeagues = restored.hiddenLeagues,
                day = state.day.ifBlank { SportsTime.todayIso().ifBlank { "2026-01-01" } },
                loaded = true,
                matchVersion = state.matchVersion + 1,
            )
        }
        persist()
        // A follow from the account can be in a league the current plan did not
        // include, so start a new fetch instead of waiting for a manual refresh.
        if (dayMissing || followsChanged) refresh()
        if (dayMissing && AuthRepository.state.value is AuthState.Authenticated) {
            scope.launch { pullCloudSetup() }
        }
    }

    fun ensureLoaded(): Unit = synchronized(editLock) {
        if (initialized) {
            if (loadedProfile != ProfileRepository.activeProfileId) reloadForProfile()
            return@synchronized
        }
        initialized = true
        loadedProfile = ProfileRepository.activeProfileId
        persisted = readPersisted()
        val day = SportsTime.todayIso().ifBlank { "2026-01-01" }
        _state.update {
            it.copy(
                loaded = true,
                follows = persisted.follows, preferences = persisted.preferences,
                leagueFollows = persisted.leagueFollows,
                picks = persisted.picks.associateBy { pick -> pick.gameKey },
                hiddenLeagues = persisted.hiddenLeagues,
                day = day,
            )
        }
        refresh()
        // Followed teams are kept in the account by the other Rooster TV apps.
        if (AuthRepository.state.value is AuthState.Authenticated) {
            scope.launch { pullCloudSetup() }
        }
    }

    /** Reloads follows and picks after the active profile changes. */
    fun reloadForProfile(): Unit = synchronized(editLock) {
        if (!initialized) return@synchronized
        loadJob?.cancel()
        scheduleJob?.cancel()
        loadedProfile = ProfileRepository.activeProfileId
        persisted = readPersisted()
        _state.value = SportsUiState(
            loaded = true, day = SportsTime.todayIso(),
            follows = persisted.follows, preferences = persisted.preferences, leagueFollows = persisted.leagueFollows,
            picks = persisted.picks.associateBy { it.gameKey }, hiddenLeagues = persisted.hiddenLeagues,
        )
        refresh()
        if (AuthRepository.state.value is AuthState.Authenticated) scope.launch { pullCloudSetup() }
    }

    suspend fun refreshGuideEvents(iptv: com.nuvio.app.features.iptv.IptvUiState, day: String, profileId: Int) {
        val events = kotlinx.coroutines.withContext(Dispatchers.Default) {
            guideSportsEvents(iptv, day, SportsTime.nowMs(), _state.value.preferences)
        }
        if (profileId != loadedProfile || profileId != ProfileRepository.activeProfileId) return
        _state.update { current ->
            if (current.day != day) current else current.copy(
                games = mergeGames(current.games.filterNot { it.league.guideOnly }, events, emptySet()),
            )
        }
    }

    /** Called inside editLock. Persist before the network starts, including offline edits. */
    private fun queueEdit(transform: (SportsEdits) -> SportsEdits) {
        val owner = accountOwner()
        val profile = loadedProfile
        if (owner == null || profile == null || profile != ProfileRepository.activeProfileId) {
            persist()
            _state.update { it.copy(syncFailed = true, savingFollows = false) }
            return
        }
        val pending = persisted.pending?.takeIf { it.owner == owner && it.profile == profile }
            ?: SportsEdits(owner, profile)
        val edit = transform(pending)
        persisted = persisted.copy(pending = edit)
        persist()
        _state.update { it.copy(savingFollows = true, syncFailed = false) }
        scope.launch {
            // Keep retrying while the app is open, even if Sports is no longer visible.
            for (wait in listOf(50L, 2_000L, 10_000L, 30_000L, 60_000L)) {
                delay(wait)
                if (synchronized(editLock) { persisted.pending !== edit || loadedProfile != profile } ||
                    accountOwner() != owner || ProfileRepository.activeProfileId != profile) break
                pullCloudSetup(profile)
            }
        }
    }

    // Old installs have no account identifier on device-only teams. Require an
    // explicit tap before exporting these to the account currently signed in.
    fun syncDeviceTeams() = synchronized(editLock) {
        if (accountOwner() == null || loadedProfile != ProfileRepository.activeProfileId) return@synchronized
        val teams = _state.value.follows.filterNot { it.identity in persisted.importedTeams }
        if (teams.isNotEmpty()) queueEdit { edit -> edit.copy(teams = edit.teams + teams.associateBy { it.identity }) }
    }

    fun updatePreferences(key: String, values: List<String>) = synchronized(editLock) {
        val before = _state.value.preferences
        val after = before.update(key, values, local = true)
        if (after == before) return@synchronized
        _state.update { state -> state.copy(preferences = after, matchVersion = state.matchVersion + 1) }
        queueEdit { it.preference(key, before, after) }
    }

    fun refreshDashboard() {
        refresh()
        if (AuthRepository.state.value is AuthState.Authenticated) {
            val profile = ProfileRepository.activeProfileId
            scope.launch { pullCloudSetup(profile, forceRefresh = true) }
        }
    }

    private val cloudReadMutex = Mutex()

    internal suspend fun pullCloudSetup(
        profileId: Int = ProfileRepository.activeProfileId,
        forceRefresh: Boolean = false,
    ) = cloudReadMutex.withLock {
        val owner = accountOwner()
        val queued = synchronized(editLock) { persisted.pending }
        val edit = queued?.takeIf { it.owner == owner && it.profile == profileId }
        if (profileId != loadedProfile || profileId != ProfileRepository.activeProfileId) return@withLock
        val setup = try {
            when {
                edit != null -> cloudSetupWriter(edit).also { snapshot ->
                    if (edit.teams.isNotEmpty() && (!snapshot.hasTeamSnapshot || edit.teams.any { (key, expected) ->
                            snapshot.sportsFollows.any { it.identity == key } != (expected != null)
                        })) error("The server has not confirmed the team changes")
                }
                forceRefresh -> LiveTvCloudSetupClient.load(profileId, true)
                else -> cloudSetupLoader(profileId)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (edit != null && owner == accountOwner() && profileId == loadedProfile) {
                if (synchronized(editLock) { persisted.pending === edit }) _state.update { it.copy(syncFailed = true, savingFollows = false) }
            }
            null
        } ?: return@withLock
        synchronized(editLock) {
            // A later click owns the next write. Never apply an older response over it.
            if (owner != accountOwner() || ProfileRepository.activeProfileId != profileId ||
                loadedProfile != profileId || persisted.pending !== queued) return@synchronized
            applySportsSnapshot(setup, edit)
        }
    }

    private fun applySportsSnapshot(setup: LiveTvCloudSetup, acknowledged: SportsEdits?) {
        val current = _state.value
        val before = persisted
        if (acknowledged != null) {
            persisted = persisted.copy(pending = null)
            _state.update { it.copy(syncFailed = false, savingFollows = false) }
        }
        var merged = current.follows
        var leagues = current.leagueFollows
        if (setup.hasTeamSnapshot) {
            val imported = setup.sportsFollows.map { it.identity }.toSet()
            val localOnly = current.follows.filterNot { local ->
                local.identity in before.importedTeams || setup.sportsFollows.any { it.sameFollow(local) }
            }
            _state.update { it.copy(deviceOnlyTeams = localOnly.size) }
            merged = (setup.sportsFollows.filterNot { it.identity in before.removedFollows } + localOnly)
                .distinctBy { it.identity }
            persisted = persisted.copy(importedTeams = imported, removedFollows = before.removedFollows intersect imported)
        }
        if (setup.hasLeagueSnapshot) {
            leagues = (current.leagueFollows - before.importedLeagues) + (setup.sportsLeagues - before.removedLeagues)
            persisted = persisted.copy(importedLeagues = setup.sportsLeagues,
                removedLeagues = before.removedLeagues intersect setup.sportsLeagues)
        }
        val base = if (acknowledged == null) current.preferences else current.preferences.copy(
            localEdits = current.preferences.localEdits - acknowledged.preferenceKeys
        )
        val preferences = setup.sportsPreferences.entries.fold(base) { prefs, (key, values) ->
            prefs.update(key, values, local = false)
        }
        if (current.follows == merged && current.leagueFollows == leagues && current.preferences == preferences) {
            if (before != persisted) persist()
            return
        }
        _state.update { state ->
            state.copy(follows = merged, leagueFollows = leagues, preferences = preferences, selectedSport = null,
                followFilter = null, matchVersion = state.matchVersion + 1)
        }
        persist()
        refresh()
    }

    fun selectDay(isoDate: String) {
        if (isoDate.isBlank() || isoDate == _state.value.day) return
        _state.update {
            it.copy(day = isoDate, games = emptyList(), loadedLeagueIds = emptySet(), selectedGameId = null)
        }
        refresh()
    }

    fun selectLeague(leagueId: String?) {
        _state.update { it.copy(selectedLeagueId = leagueId) }
    }

    fun selectMode(mode: SportsViewMode) {
        _state.update { it.copy(mode = mode, followFilter = null, selectedLeagueId = null,
            selectedSport = if (it.mode == mode) it.selectedSport else null) }
    }

    fun selectSport(sport: String?) {
        _state.update { it.copy(selectedSport = if (it.selectedSport == sport) null else sport, selectedLeagueId = null) }
    }

    fun toggleLeagueVisibility(leagueId: String) {
        _state.update { state -> state.copy(hiddenLeagues = state.eventLeagueChanges(leagueId)) }
        persist()
        if (leagueId in _state.value.eventLeagueIds) ensureLeagueLoaded(leagueId)
    }

    fun showAllLeagues() {
        val extra = sportsLeagues.map { it.id }.toSet() - SportsRegions.defaults
        _state.update { it.copy(hiddenLeagues = extra.mapTo(mutableSetOf()) { id -> "+$id" }) }
        persist()
        refresh()
    }

    fun clearFilters() {
        _state.update {
            it.copy(
                selectedSport = null,
                selectedLeagueId = null,
                followFilter = null,
                mode = SportsViewMode.MY_SPORTS,
            )
        }
    }

    fun selectGame(gameId: String?) {
        _state.update { it.copy(selectedGameId = gameId) }
    }

    fun filterByFollow(teamKey: String?) {
        _state.update { it.copy(followFilter = if (it.followFilter == teamKey) null else teamKey) }
    }

    private data class FetchOutcome(
        val league: SportsLeague,
        val games: List<SportsGame>,
        val failed: Boolean,
    )

    // A five-minute browse cache must not freeze a live score. Limit the minute
    // refresh to leagues that have a game live or due to start, while Sports is open.
    suspend fun refreshLiveScores(profile: Int, day: String) {
        val before = _state.value
        if (loadedProfile != profile || before.day != day || before.loading || day != SportsTime.todayIso()) return
        val now = SportsTime.nowMs()
        val leagues = before.listedGames().filter {
            !it.league.guideOnly && (it.live || !it.finished && it.startMs in (now - 3600000L)..(now + 60000L))
        }.map { it.league }.distinctBy { it.id }
        for (batch in leagues.chunked(MAX_PARALLEL)) {
            val results = coroutineScope {
                batch.map { league ->
                    async(Dispatchers.Default) {
                        try {
                            league.id to scoreboardLoader(league, day)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull().filter { it.second.isNotEmpty() }
            }
            currentCoroutineContext().ensureActive()
            if (loadedProfile != profile || _state.value.day != day || _state.value.loading) return
            if (results.isEmpty()) continue
            cacheMutex.withLock { results.forEach { (id, games) -> cache["$id|$day"] = now to games } }
            val fresh = results.flatMap { it.second }.associateBy { it.matchKey }
            _state.update { state ->
                if (loadedProfile != profile || state.day != day || state.loading) state else state.copy(
                    games = mergeGames(state.games, fresh.values.toList(), results.mapTo(mutableSetOf()) { it.first }),
                    followedGames = state.followedGames.map { fresh[it.matchKey] ?: it },
                    lastUpdatedMs = now,
                )
            }
        }
    }

    fun refresh() {
        val day = _state.value.day
        if (day.isBlank()) return
        loadJob?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        val plan = SportsCatalog.fetchPlan(
            follows = _state.value.follows,
            extraLeagueIds = _state.value.eventLeagueIds,
        )
        loadJob = scope.launch {
            val now = SportsTime.nowMs()
            val cached = cacheMutex.withLock {
                cache.filterKeys { it.endsWith("|$day") }
                    .filterValues { (time, _) -> now - time < CACHE_MS }
                    .values
                    .flatMap { it.second }
                    .distinctBy { "${it.league.id}|${it.id}" }
            }
            if (cached.isNotEmpty() && _state.value.games.isEmpty()) {
                _state.update { it.copy(games = mergeGames(emptyList(), cached, emptySet())) }
            }
            val loaded = mutableListOf<SportsGame>()
            val checked = mutableSetOf<String>()
            val failures = mutableListOf<String>()
            suspend fun fetch(leagues: List<SportsLeague>) {
                leagues.chunked(MAX_PARALLEL).forEach { chunk ->
                    val outcomes = coroutineScope {
                        chunk.map { league ->
                            async {
                                val key = "${league.id}|$day"
                                val hit = cacheMutex.withLock {
                                    cache[key]?.takeIf { now - it.first < CACHE_MS }?.second
                                }
                                if (hit != null) {
                                    FetchOutcome(league, hit, failed = false)
                                } else {
                                    runCatching { scoreboardLoader(league, day) }.fold(
                                        onSuccess = { games ->
                                            val fetchedAt = SportsTime.nowMs()
                                            cacheMutex.withLock { cache[key] = fetchedAt to games }
                                            FetchOutcome(league, games, failed = false)
                                        },
                                        onFailure = {
                                            FetchOutcome(league, emptyList(), failed = true)
                                        },
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                    outcomes.forEach { outcome ->
                        if (outcome.failed) failures += outcome.league.name
                        else checked += outcome.league.id
                    }
                    loaded += outcomes.filterNot { it.failed }.flatMap { it.games }
                    currentCoroutineContext().ensureActive()
                    _state.update { state ->
                        state.copy(
                            games = mergeGames(state.games, loaded, checked),
                            loadedLeagueIds = state.loadedLeagueIds +
                                outcomes.filterNot { it.failed }.map { it.league.id },
                        )
                    }
                }
            }
            fetch(plan.priority.filterNot { it.guideOnly })
            currentCoroutineContext().ensureActive()
            val games = mergeGames(_state.value.games, loaded, checked)
            val error = when {
                games.isEmpty() && failures.isNotEmpty() ->
                    "Could not load games from the scoreboard. Check your internet connection."
                failures.isNotEmpty() ->
                    "Some leagues could not load: ${failures.take(3).joinToString(", ")}."
                else -> null
            }
            _state.update { state ->
                state.copy(
                    loading = false,
                    error = error,
                    games = games,
                    loadedLeagueIds = state.loadedLeagueIds + checked,
                    lastUpdatedMs = SportsTime.nowMs(),
                    selectedGameId = state.selectedGameId?.takeIf { id -> games.any { it.matchKey == id || it.id == id } }
                        ?: games.firstOrNull()?.id,
                )
            }
        }
        refreshSchedules()
    }

    /**
     * Loads every followed team's last game and all of its future games, plus the
     * major games from the big leagues. It is not tied to one day, so My Sports
     * keeps its games after the day changes.
     */
    fun refreshSchedules() {
        val follows = _state.value.follows.filter { it.teamId.isNotBlank() }
        scheduleJob?.cancel()
        _state.update { it.copy(schedulesLoading = true, scheduleError = null) }
        if (follows.isEmpty()) {
            // Big games still belong on the Calendar when the user follows no team.
            scheduleJob = scope.launch {
                val majors = majorGames(SportsTime.nowMs())
                _state.update { it.copy(followedGames = emptyList(), majorGames = majors, schedulesLoading = false) }
            }
            return
        }
        scheduleJob = scope.launch {
            val now = SportsTime.nowMs()
            val failedTeams = mutableListOf<String>()
            val followed = coroutineScope {
                follows.distinctBy { "${it.leagueId}|${it.teamId}" }.map { follow ->
                    async {
                        val league = SportsCatalog.league(follow.leagueId) ?: return@async emptyList()
                        val key = "${league.id}|${follow.teamId}"
                        val hit = cacheMutex.withLock {
                            scheduleCache[key]?.takeIf { now - it.first < SCHEDULE_CACHE_MS }?.second
                        }
                        val all = if (hit != null) hit else runCatching {
                            teamScheduleLoader(league, follow.teamId)
                        }.getOrElse {
                            cacheMutex.withLock { failedTeams += follow.name }
                            return@async emptyList()
                        }
                        if (hit == null) cacheMutex.withLock { scheduleCache[key] = now to all }
                        val last = all.filter { !it.live && it.startMs <= now }.maxByOrNull { it.startMs }
                        val future = all.filter { it.live || it.startMs > now }
                        (listOfNotNull(last) + future).distinctBy { it.matchKey }
                    }
                }.awaitAll()
            }.flatten().distinctBy { it.matchKey }
            currentCoroutineContext().ensureActive()
            // Show team schedules straight away while the separate major-event feeds load.
            _state.update { it.copy(followedGames = followed) }
            val majors = majorGames(now)
            _state.update { state ->
                state.copy(
                    followedGames = followed,
                    majorGames = majors,
                    schedulesLoading = false,
                    scheduleError = if (failedTeams.isNotEmpty()) {
                        "Some team schedules could not load. Check your internet connection."
                    } else {
                        null
                    },
                )
            }
        }
    }

    private suspend fun majorGames(now: Long): List<SportsGame> {
        val today = SportsTime.todayIso()
        if (today.isBlank()) return emptyList()
        val months = (0..2).map { offset -> monthOffset(today.take(7), offset) }
        val games = coroutineScope {
            months.flatMap { month ->
                MAJOR_LEAGUE_IDS.map { id -> async { monthGames(id, month, now) } }
            }.awaitAll()
        }.flatten()
        return games
            .filter { it.startMs >= now - 3 * 3_600_000L && isMajorEvent(it) }
            .distinctBy { it.matchKey }
            .sortedBy { it.startMs }
            .take(16)
    }

    private suspend fun monthGames(leagueId: String, month: String, now: Long): List<SportsGame> {
        val league = SportsCatalog.league(leagueId) ?: return emptyList()
        val key = "${league.id}|$month"
        cacheMutex.withLock {
            monthCache[key]?.takeIf { now - it.first < MONTH_CACHE_MS }?.second
        }?.let { return it }
        val games = runCatching { monthLoader(league, month) }.getOrDefault(emptyList())
        cacheMutex.withLock { monthCache[key] = now to games }
        return games
    }

    private fun monthOffset(month: String, offset: Int): String {
        var date = "$month-01"
        repeat(offset) { date = SportsTime.shiftIso(date, 32) }
        return date.take(7)
    }

    private fun isMajorEvent(game: SportsGame): Boolean {
        if (game.league.id == "soccer/fifa.world" || game.league.id == "soccer/uefa.euro") return true
        val text = "${game.note} ${game.name} ${game.shortName}".lowercase()
        return MAJOR_WORDS.any { text.contains(it) }
    }

    /** Loads one league outside the fast set, for a league the user chose to show. */
    fun ensureLeagueLoaded(leagueId: String, force: Boolean = false) {
        val league = SportsCatalog.league(leagueId) ?: return
        if (league.guideOnly) return
        val day = _state.value.day
        if (day.isBlank()) return
        scope.launch {
            val key = "${league.id}|$day"
            val now = SportsTime.nowMs()
            val hit = cacheMutex.withLock {
                cache[key]?.takeIf { now - it.first < CACHE_MS }?.second
            }
            if (!force && hit != null) {
                _state.update { state ->
                    if (state.day != day) return@update state
                    state.copy(
                        games = mergeGames(state.games, hit, setOf(league.id)),
                        loadedLeagueIds = state.loadedLeagueIds + league.id,
                        lastUpdatedMs = SportsTime.nowMs(),
                    )
                }
                return@launch
            }
            val acquired = cacheMutex.withLock { inFlight.add(key) }
            if (!acquired) return@launch
            try {
                val result = runCatching { scoreboardLoader(league, day) }
                if (result.isFailure) {
                    _state.update { state ->
                        if (state.day != day) state
                        else state.copy(error = "Could not load ${league.name}.")
                    }
                    return@launch
                }
                val games = result.getOrThrow()
                cacheMutex.withLock { cache[key] = SportsTime.nowMs() to games }
                _state.update { state ->
                    if (state.day != day) return@update state
                    state.copy(
                        games = mergeGames(state.games, games, setOf(league.id)),
                        loadedLeagueIds = state.loadedLeagueIds + league.id,
                        error = null,
                        lastUpdatedMs = SportsTime.nowMs(),
                    )
                }
            } finally {
                cacheMutex.withLock { inFlight.remove(key) }
            }
        }
    }

    private fun mergeGames(
        existing: List<SportsGame>,
        fresh: List<SportsGame>,
        checkedLeagueIds: Set<String>,
    ): List<SportsGame> =
        (existing.filter { it.league.id !in checkedLeagueIds } + fresh)
            .distinctBy { "${it.league.id}|${it.id}" }
            .sortedWith(compareBy({ it.state != "in" }, { it.startMs }))

    fun isFollowing(team: SportsTeam, leagueId: String? = null): Boolean =
        _state.value.follows.any { it.isFor(team, leagueId) }

    fun toggleFollow(game: SportsGame, team: SportsTeam) = toggleTeam(game.league, team)

    fun toggleTeam(league: SportsLeague, team: SportsTeam) = synchronized(editLock) {
        val existing = _state.value.follows.firstOrNull { it.matches(team, league.id) }
        if (existing != null) {
            unfollow(existing.teamKey, existing.leagueId)
            return@synchronized
        }
        val follow = SportsFollow(team.key, league.id, team.name, team.abbr, team.logo, team.color, team.id)
        persisted = persisted.copy(removedFollows = persisted.removedFollows - follow.identity,
            importedTeams = persisted.importedTeams - follow.identity)
        _state.update { it.copy(follows = it.follows + follow, selectedSport = null) }
        queueEdit { it.copy(teams = it.teams + (follow.identity to follow)) }
        refresh()
    }

    fun toggleLeagueFollow(leagueId: String) =
        setLeagueFollows(setOf(leagueId), leagueId !in _state.value.leagueFollows)

    fun setLeagueFollows(ids: Set<String>, enabled: Boolean) = synchronized(editLock) {
        val old = _state.value.leagueFollows
        val changed = if (enabled) ids - old else ids intersect old
        if (changed.isEmpty()) return@synchronized
        persisted = persisted.copy(
            removedLeagues = if (enabled) persisted.removedLeagues - changed else persisted.removedLeagues + changed,
            importedLeagues = persisted.importedLeagues - changed,
        )
        _state.update { it.copy(leagueFollows = if (enabled) old + changed else old - changed, selectedSport = null) }
        queueEdit { it.copy(pins = it.pins + changed.associateWith { enabled }) }
        refresh()
    }

    fun unfollow(teamKey: String, leagueId: String? = null) = synchronized(editLock) {
        val removed = _state.value.follows.filter { it.teamKey == teamKey && (leagueId == null || leagueId == it.leagueId) }
        if (removed.isEmpty()) return@synchronized
        persisted = persisted.copy(removedFollows = persisted.removedFollows + removed.map { it.identity })
        _state.update { it.copy(follows = it.follows - removed.toSet(), selectedSport = null) }
        queueEdit { it.copy(teams = it.teams + removed.associate { team -> team.identity to null }) }
        refreshSchedules()
    }

    /** Saves the user's own channel choice for one game. */
    fun setManualPick(game: SportsGame, channel: IptvChannel) {
        val pick = SportsPick(
            gameKey = game.matchKey,
            channelKey = channel.key,
            channelName = channel.name,
            playlistName = channel.playlistName,
            savedAtMs = SportsTime.nowMs(),
        )
        _state.update { state ->
            state.copy(
                picks = state.picks + (game.matchKey to pick),
                matchVersion = state.matchVersion + 1,
            )
        }
        persist()
    }

    fun clearManualPick(game: SportsGame) {
        _state.update { state ->
            state.copy(
                picks = state.picks - game.matchKey,
                matchVersion = state.matchVersion + 1,
            )
        }
        persist()
    }

    fun rematch() {
        _state.update { it.copy(matchVersion = it.matchVersion + 1) }
    }

    /**
     * Channels that look like they carry the game. A channel the user picked by
     * hand comes first, whatever the guide says. The rest are ranked by evidence
     * in [SportsMatcher].
     */
    fun channelsFor(game: SportsGame): List<SportsChannelHit> {
        val iptv = IptvRepository.uiState.value
        val exclusions = _state.value.preferences.excludedGuideTitles
        val excluded = SportsTitleFilter(exclusions)
        val ranked = SportsMatcher.rank(
            game = game,
            channels = iptv.channels,
            programmesFor = { channel ->
                val listings = iptv.programmesFor(channel)
                if (exclusions.isEmpty()) listings else listings.filterNot { excluded.matches(it.title) }
            },
            nowMs = SportsTime.nowMs(),
            hiddenChannels = iptv.hiddenChannels,
            hiddenGroups = iptv.hiddenGroups,
        )
        val manual = _state.value.picks[game.matchKey]?.let { pick ->
            iptv.channels.firstOrNull { channel ->
                channel.key == pick.channelKey &&
                    channel.key !in iptv.hiddenChannels &&
                    channel.groupId !in iptv.hiddenGroups
            }?.let { channel ->
                SportsChannelHit(
                    channel = channel,
                    reason = "Your pick",
                    confidence = SportsMatchConfidence.MANUAL,
                )
            }
        }
        return if (manual == null) {
            ranked
        } else {
            (listOf(manual) + ranked.filterNot { hit -> hit.channel.key == manual.channel.key }).take(SportsMatcher.MAX_HITS)
        }
    }

    private fun persist() = synchronized(editLock) {
        val state = _state.value
        if (loadedProfile != ProfileRepository.activeProfileId) return@synchronized
        persisted = persisted.copy(
            follows = state.follows, preferences = state.preferences,
            leagueFollows = state.leagueFollows,
            picks = state.picks.values.toList(),
            hiddenLeagues = state.hiddenLeagues,
        )
        val encoded = runCatching { json.encodeToString(persisted) }.getOrNull() ?: return@synchronized
        SportsStorage.saveFollows(encoded)
    }

    private fun readPersisted(): SportsPersistedState {
        val payload = SportsStorage.loadFollows() ?: return SportsPersistedState()
        runCatching { json.decodeFromString<SportsPersistedState>(payload) }
            .getOrNull()
            ?.let { return it }
        // Older builds stored a bare list of follows.
        return runCatching {
            SportsPersistedState(follows = json.decodeFromString<List<SportsFollow>>(payload))
        }.getOrDefault(SportsPersistedState())
    }

    private fun SportsFollow.isFor(team: SportsTeam, leagueId: String?): Boolean =
        if (teamId.isNotBlank()) {
            teamId == team.id && (
                leagueId == null || this.leagueId == leagueId ||
                    sportsTeamFamily(this.leagueId) == sportsTeamFamily(leagueId)
                )
        } else {
            teamKey == team.key && (leagueId == null || sportsTeamFamily(this.leagueId) == sportsTeamFamily(leagueId))
        }

    private fun SportsFollow.sameFollow(other: SportsFollow): Boolean =
        if (teamId.isNotBlank() && other.teamId.isNotBlank()) {
            teamId == other.teamId && (
                leagueId == other.leagueId ||
                    sportsTeamFamily(leagueId) == sportsTeamFamily(other.leagueId)
                )
        } else {
            teamKey == other.teamKey && sportsTeamFamily(leagueId) == sportsTeamFamily(other.leagueId)
        }
}

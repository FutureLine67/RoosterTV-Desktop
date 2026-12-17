package com.nuvio.app.features.sports

import kotlinx.serialization.Serializable

/**
 * One league in the Rooster TV sports set. The list matches the leagues the
 * Rooster TV edge feed serves, so the desktop app shows the same competitions.
 */
internal enum class SportsViewMode {
    MY_SPORTS,
    ALL_EVENTS,
    TABLES,
    LEAGUE_NETWORKS,
}

internal data class SportsLeague(
    val id: String,
    val sport: String,
    val name: String,
    val short: String,
    val homeFirst: Boolean = false,
    /** Racing, fights, golf and tennis list entrants rather than two teams. */
    val teamSport: Boolean = true,
    /** Extra query for the feed (college groups). */
    val espnQuery: String = "",
    /** Feed path when it is different from the league id. */
    val espnPath: String = "",
    /** National teams that share a group, such as soccer or rugby countries. */
    val nationalGroup: String = "",
)

/** The full team-sport catalog from the source pack, plus the event leagues this app had. */
internal val sportsLeagues: List<SportsLeague> = SportsCatalog.leagues

internal data class SportsTeam(
    val id: String,
    val name: String,
    val short: String,
    val abbr: String,
    val logo: String,
    val color: Long?,
    val score: String,
    val record: String,
    val winner: Boolean,
    val home: Boolean,
) {
    /** Stable key for follows, across days and score updates. */
    val key: String get() = "${abbr.ifBlank { name }}|$name".lowercase()

    val displayName: String get() = short.ifBlank { name }
}

internal data class SportsGame(
    val id: String,
    val league: SportsLeague,
    val name: String,
    val shortName: String,
    val startMs: Long,
    val state: String,
    val statusDetail: String,
    val statusShort: String,
    val home: SportsTeam?,
    val away: SportsTeam?,
    val broadcasts: String,
    /** The feed's own label for a special game, such as "Super Bowl LXI". */
    val note: String = "",
    val venue: String = "",
    val week: Int? = null,
    val endMs: Long? = null,
) {
    private val roundLabel: String? get() = note.takeIf {
        it.startsWith("Round ") || it.startsWith("Week ") || it.startsWith("Matchday ")
    } ?: week?.let { "Week $it" }
    val cardHeading: String get() = listOfNotNull(league.name, roundLabel).joinToString(" · ")
    val cardPlace: String get() = venue.ifBlank { note.takeUnless { it == roundLabel }.orEmpty() }
    val orderedTeams: List<SportsTeam> get() = teams.sortedBy { it.home != league.homeFirst }

    val live: Boolean get() = state == "in"
    val finished: Boolean get() = state == "post"

    val teams: List<SportsTeam> get() = listOfNotNull(home, away)

    val hasTeams: Boolean get() = home != null && away != null

    /** Stable key for a manual channel pick, across score updates. */
    val matchKey: String get() = "${league.id}|$id"

    /** The two team names and the league, used to find the game in a TV guide. */
    val matchText: String
        get() = buildString {
            append(league.name)
            append(' ')
            append(shortName)
            append(' ')
            append(name)
            teams.forEach { team ->
                append(' ')
                append(team.name)
                append(' ')
                append(team.short)
                append(' ')
                append(team.abbr)
            }
        }
}

/** A followed team, kept on this computer. */
@Serializable
internal data class SportsFollow(
    val teamKey: String,
    val leagueId: String,
    val name: String,
    val abbr: String,
    val logo: String = "",
    val color: Long? = null,
    /** The feed's team id. Empty in follows saved before 0.1.50. */
    val teamId: String = "",
) {
    /**
     * True when this follow is [team] in [leagueId]. The account saves the team id,
     * so this still matches when the guide names the team differently. Team ids are
     * shared across a sport's competitions, as in the source pack's team family.
     */
    fun matches(team: SportsTeam, leagueId: String): Boolean {
        // An id saved by the account is authoritative. The name key is the fallback
        // for follows saved on this computer before the id was kept.
        if (teamId.isNotBlank()) {
            return teamId == team.id && (
                this.leagueId == leagueId ||
                    sportsTeamFamily(this.leagueId) == sportsTeamFamily(leagueId)
                )
        }
        return teamKey == team.key && sportsTeamFamily(this.leagueId) == sportsTeamFamily(leagueId)
    }

    /** True for a My Sports filter key: the saved name key or the team id. */
    fun matchesKey(key: String): Boolean =
        teamKey == key || (teamId.isNotBlank() && teamId == key)
}

/**
 * The competitions that share a feed's team ids, from the source pack's
 * `SportsCatalog.teamFamily`. A club's id is the same in its league and its cups,
 * so one follow covers every competition it plays.
 */
internal fun sportsTeamFamily(leagueId: String): String = when {
    leagueId.startsWith("tsdb/") -> "tsdb"
    leagueId.startsWith("soccer/") -> "soccer"
    leagueId.startsWith("rugby/") -> "rugby"
    leagueId.startsWith("lacrosse/") -> "lacrosse"
    else -> leagueId
}

/** A channel the user picked by hand for one game. */
@Serializable
internal data class SportsPick(
    val gameKey: String,
    val channelKey: String,
    val channelName: String,
    val playlistName: String,
    val savedAtMs: Long = 0L,
)

/** Everything the Sports tab keeps on this computer. */
@Serializable
internal data class SportsPersistedState(
    val pending: SportsEdits? = null,
    val preferences: SportsRowPreferences = SportsRowPreferences(),
    val leagueFollows: Set<String> = emptySet(),
    val removedFollows: Set<String> = emptySet(),
    val removedLeagues: Set<String> = emptySet(),
    // Only previously imported choices may be removed by a later account snapshot.
    val importedTeams: Set<String> = emptySet(),
    val importedLeagues: Set<String> = emptySet(),
    val follows: List<SportsFollow> = emptyList(),
    val picks: List<SportsPick> = emptyList(),
    /** Leagues the user removed from the league list. */
    val hiddenLeagues: Set<String> = emptySet(),
)

/** Platform storage for the sports follows. Installed by the desktop entry point. */
internal object SportsStorage {
    var loadFollows: () -> String? = { null }
    var saveFollows: (String) -> Unit = {}
}

/** Clock helpers. The desktop entry point installs them with the computer's time zone. */
internal object SportsTime {
    var nowMs: () -> Long = { 0L }
    var todayIso: () -> String = { "" }
    var shiftIso: (String, Int) -> String = { date, _ -> date }
    var isoOf: (Long) -> String = { "" }
    /** The US Eastern days (yyyy-MM-dd) that cover the user's [todayIso] style day. */
    var easternDays: (String) -> List<String> = { date -> listOf(date) }
    var dayLabel: (String) -> String = { date -> date }
    var clock: (Long) -> String = { epochMs -> ((epochMs.coerceAtLeast(0L) / 60_000L) % 1_440L).toString() }
}

/**
 * True when [startMs] falls on the user's local [isoDate] day. A feed can group a
 * late game under the next US Eastern day, so the caller filters by local date.
 * A game with no start time cannot be checked and is kept.
 */
internal fun isOnLocalDay(startMs: Long, isoDate: String): Boolean {
    val local = SportsTime.isoOf(startMs)
    return if (local.isNotBlank()) local == isoDate else true
}

/** The ISO date (yyyy-MM-dd) a scoreboard date is requested with (yyyyMMdd). */
internal fun SportsLeague.dateParam(isoDate: String): String = isoDate.replace("-", "")

/** A compact "yyyy-MM-dd" from an IS0 timestamp, for grouping. */
internal fun isoDayOf(timestamp: String): String = timestamp.take(10)

internal fun parseIsoUtcMs(text: String): Long {
    val value = text.trim()
    if (value.length < 16) return 0L
    val year = value.substring(0, 4).toIntOrNull() ?: return 0L
    val month = value.substring(5, 7).toIntOrNull() ?: return 0L
    val day = value.substring(8, 10).toIntOrNull() ?: return 0L
    val hour = value.substring(11, 13).toIntOrNull() ?: 0
    val minute = value.substring(14, 16).toIntOrNull() ?: 0
    val second = if (value.length >= 19) value.substring(17, 19).toIntOrNull() ?: 0 else 0
    var offsetMinutes = 0
    if (value.endsWith("Z", ignoreCase = true)) {
        // UTC, no offset.
    } else if (value.length >= 25 && (value[19] == '+' || value[19] == '-')) {
        val sign = if (value[19] == '-') -1 else 1
        val offsetHours = value.substring(20, 22).toIntOrNull() ?: 0
        val offsetMins = value.substring(23, 25).toIntOrNull() ?: 0
        offsetMinutes = sign * (offsetHours * 60 + offsetMins)
    }
    // Days from the civil date (Howard Hinnant's algorithm), then the UTC offset.
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yearOfEra = y - era * 400
    val monthIndex = (month + 9) % 12
    val dayOfYear = (153 * monthIndex + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    val days = era * 146_097L + dayOfEra - 719_468L
    return ((days * 86_400L + hour * 3_600L + minute * 60L + second) - offsetMinutes * 60L) * 1_000L
}

/** Local "Today" / "Tomorrow" style label for a yyyy-MM-dd date. */
internal fun relativeDayLabel(isoDate: String, todayIso: String, shift: (String, Int) -> String): String {
    if (isoDate.isBlank()) return ""
    if (isoDate == todayIso) return "Today"
    if (isoDate == shift(todayIso, -1)) return "Yesterday"
    if (isoDate == shift(todayIso, 1)) return "Tomorrow"
    return SportsTime.dayLabel(isoDate)
}

/** Same window and ordering as Android TV SportsRows. The team shelves keep the full schedule. */
internal fun List<SportsGame>.liveAndUpcoming(now: Long): List<SportsGame> =
    filter { it.live || (it.state == "pre" && it.startMs in (now - 3 * 3600000L)..(now + 8 * 86400000L)) }
        .sortedWith(compareBy<SportsGame> { !it.live }.thenBy { it.startMs })
        .take(24)


internal val SportsFollow.identity: String
    get() = "${sportsTeamFamily(leagueId)}|${teamId.ifBlank { teamKey }}"

@Serializable
internal data class SportsRowPreferences(
    val order: List<String> = emptyList(),
    val words: List<String> = emptyList(),
    val excludedGuideTitles: List<String> = emptyList(),
    val localEdits: Set<String> = emptySet(),
) {
    fun update(key: String, values: List<String>, local: Boolean): SportsRowPreferences {
        if (!local && key in localEdits) return this
        val next = when (key) {
            "order" -> copy(order = values.distinct())
            "words" -> copy(words = uniqueSportsTitles(values))
            "excludedGuideTitles" -> copy(excludedGuideTitles = uniqueSportsTitles(values))
            else -> return this
        }
        return if (local) next.copy(localEdits = next.localEdits + key) else next
    }
}

internal data class SportsFollowRow(
    val key: String, val name: String, val team: SportsFollow? = null, val league: SportsLeague? = null,
)

internal fun sportsFollowRows(
    teams: List<SportsFollow>, leagues: Set<String>, preferences: SportsRowPreferences,
): List<SportsFollowRow> {
    val rows = teams.map { SportsFollowRow("t:${it.leagueId}:${it.teamId.ifBlank { it.teamKey }}", it.name, team = it) } +
        leagues.mapNotNull { id -> SportsCatalog.league(id)?.let { SportsFollowRow("l:$id", it.name, league = it) } } +
        preferences.words.map { SportsFollowRow("w:$it", it) }
    val positions = preferences.order.withIndex().associate { it.value to it.index }
    return rows.distinctBy { it.key }.sortedBy { positions[it.key] ?: Int.MAX_VALUE }
}

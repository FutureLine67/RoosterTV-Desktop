package com.nuvio.app.features.sports

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class SportsStanding(val name: String, val stats: Map<String, String>, val logo: String = "",
    val shortName: String = name, val id: String = "", val rank: Int? = null, val seed: Int? = null,
    val abbr: String = "", val color: Long? = null, val clinch: String? = null, val clinchText: String? = null,
)
internal data class SportsStandingGroup(val name: String, val teams: List<SportsStanding>, val parent: String? = null)

private enum class RecordKind { RECORD, HOCKEY, TABLE }

private fun Map<String, String>.recordKind() = when {
    "otLosses" in this -> RecordKind.HOCKEY
    "points" in this && ("ties" in this || "draws" in this) && "winPercent" !in this -> RecordKind.TABLE
    else -> RecordKind.RECORD
}

internal fun sportsStandingColumns(teams: List<SportsStanding>): List<Pair<String, String>> {
    // A "points" field also exists in MLB. Only points-based competitions use it for ranking.
    val available = teams.flatMap { it.stats.keys }.associateWith { "" }
    val columns = when (available.recordKind()) {
        RecordKind.HOCKEY -> listOf("gamesPlayed" to "GP", "wins" to "W", "losses" to "L",
            "otLosses" to "OTL", "points" to "PTS", "streak" to "STRK")
        RecordKind.TABLE -> listOf("gamesPlayed" to "P", "wins" to "W",
            (if ("ties" in available) "ties" else "draws") to "D", "losses" to "L",
            "pointDifferential" to "GD", "points" to "PTS")
        RecordKind.RECORD -> listOf("conf" to "CONF", "wins" to "W", "losses" to "L",
            "ties" to "T", "winPercent" to "PCT", "gamesBehind" to "GB", "streak" to "STRK")
    }
    return columns.filter { (key, label) ->
        teams.any { row -> !row.stats[key].isNullOrBlank() && (label != "T" || row.stats[key]?.toIntOrNull() != 0) }
    }
}

internal fun SportsStanding.recordSummary(showBehind: Boolean): String {
    val streak = stats["streak"]?.let { text ->
        val n = text.drop(1).toIntOrNull()?.takeIf { it >= 2 } ?: return@let null
        when (text.firstOrNull()) {
            'W' -> "$n wins in a row"
            'L' -> "$n losses in a row"
            else -> null
        }
    }
    val points = stats["points"]?.let { "$it points" }
    fun record(third: String?) = listOfNotNull(stats["wins"], stats["losses"], third)
        .joinToString("–").ifEmpty { null }
    return when (stats.recordKind()) {
        RecordKind.HOCKEY -> listOfNotNull(points, record(stats["otLosses"]), streak)
        RecordKind.TABLE -> listOfNotNull(points, listOfNotNull(stats["wins"]?.let { "$it won" },
            (stats["ties"] ?: stats["draws"])?.let { "$it drawn" }, stats["losses"]?.let { "$it lost" })
            .joinToString(", ").ifBlank { null }, stats["pointDifferential"]?.let { "goal difference $it" })
        RecordKind.RECORD -> listOfNotNull(record(stats["ties"]?.takeUnless { it == "0" }), streak,
            stats["gamesBehind"]?.takeIf { showBehind && it !in setOf("–", "-", "0") }?.let { "$it games behind" })
    }.joinToString(" · ")
}

internal fun SportsLeague.hasStandings() = standingsUrl() != null || OtherSportsFeeds.hasTable(id)

internal fun SportsLeague.standingsUrl(): String? {
    val path = espnPath.ifBlank { id }
    if (!teamSport || OtherSportsFeeds.handles(path)) return null
    val format = if (path in setOf("football/nfl", "basketball/nba", "hockey/nhl", "baseball/mlb")) "?level=3" else ""
    return "https://site.api.espn.com/apis/v2/sports/$path/standings$format"
}

internal fun parseSportsStandings(document: JsonElement?, leagueName: String): List<SportsStandingGroup> {
    val rootIsCollege = (document as? JsonObject)?.text("name")?.let {
        it.contains("college", true) || it.contains("ncaa", true)
    } == true
    fun read(node: JsonObject, parent: String, conference: String? = null): List<SportsStandingGroup> {
        val name = node.text("name")?.takeIf(String::isNotBlank)
        val label = if (name == null || name == parent) parent else "$parent · $name"
        val divisions = (node["children"] as? JsonArray).orEmpty().flatMap { child ->
            (child as? JsonObject)?.let { read(it, label, if (node === document) null else name) }.orEmpty()
        }
        if (divisions.isNotEmpty()) return divisions

        val standings = node["standings"] as? JsonObject ?: node
        val teams = (standings["entries"] as? JsonArray).orEmpty().mapNotNull { value ->
            val entry = value as? JsonObject ?: return@mapNotNull null
            val team = entry["team"] as? JsonObject ?: return@mapNotNull null
            val teamName = team.text("displayName")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val stats = mutableMapOf<String, String>()
            var record: String? = null
            var conf: String? = null
            var rank: Int? = null
            var seed: Int? = null
            var clinchText: String? = null
            for (item in (entry["stats"] as? JsonArray).orEmpty()) {
                val stat = item as? JsonObject ?: continue
                val shown = stat.text("displayValue")?.trim()?.takeIf(String::isNotEmpty)
                val summary = stat.text("summary") ?: shown
                when (stat.text("type")?.lowercase()) {
                    "total" -> record = summary
                    "vsconf" -> conf = summary
                }
                val key = stat.text("name") ?: continue
                // ESPN repeats each overall stat for home, away and conference splits.
                if (key in stats) continue
                val number = (stat.text("value") ?: shown)?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
                if (key == "clincher") clinchText = stat.text("description")
                if (key == "rank") rank = number
                if (key == "playoffSeed") seed = number
                stats[key] = shown ?: stat.text("value") ?: continue
            }
            if (stats["gamesBehind"] == "-") stats["gamesBehind"] = "–"
            if (leagueName.contains("college", true) || leagueName.contains("ncaa", true) ||
                rootIsCollege) conf?.let { stats["conf"] = it }
            val parts = record?.split("-")?.map { it.trim().toIntOrNull() }
            if (parts != null && parts.size in 2..3 && parts.all { it != null }) {
                val wins = parts[0]!!
                val losses = parts[1]!!
                val ties = parts.getOrNull(2) ?: 0
                stats.getOrPut("wins") { wins.toString() }
                stats.getOrPut("losses") { losses.toString() }
                if (parts.size == 3) stats.getOrPut("ties") { ties.toString() }
                val total = wins + losses + ties
                if (total > 0 && stats.recordKind() == RecordKind.RECORD) stats.getOrPut("winPercent") {
                    val pct = kotlin.math.round((wins + ties / 2.0) * 1000 / total).toInt()
                    if (pct == 1000) "1.000" else "." + pct.toString().padStart(3, '0')
                }
            }
            val logo = team.text("logo") ?: (team["logos"] as? JsonArray).orEmpty()
                .firstNotNullOfOrNull { (it as? JsonObject)?.text("href") }.orEmpty()
            SportsStanding(teamName, stats, logo, team.text("shortDisplayName") ?: team.text("shortName") ?: teamName,
                team.text("id").orEmpty(), rank, seed, team.text("abbreviation").orEmpty(),
                team.text("color")?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { it or 0xFF000000L },
                stats["clincher"]?.takeIf { it != "*" && it.length in 1..2 }, clinchText)
        }
        if (teams.isEmpty()) return emptyList()
        val ranked = when {
            teams.all { it.rank != null } -> teams.sortedBy { it.rank }
            teams.all { it.seed != null } -> teams.sortedBy { it.seed }
            else -> teams
        }
        return listOf(SportsStandingGroup(label, ranked, conference))
    }

    val root = document as? JsonObject ?: return emptyList()
    return read(root, root.text("name")?.takeIf(String::isNotBlank) ?: leagueName)
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

internal enum class TableScope { Division, Conference, League }

internal val SportsStandingGroup.divisionName get() = name.substringAfterLast(" · ")

internal fun tableTab(name: String): String = when (name) {
    "American Football Conference" -> "AFC"
    "National Football Conference" -> "NFC"
    "American League" -> "AL"
    "National League" -> "NL"
    "Southeastern Conference" -> "SEC"
    else -> name.removeSuffix(" Conference")
}

internal val SportsStandingGroup.tab get() = parent ?: divisionName

internal fun tableGroups(
    groups: List<SportsStandingGroup>, scope: TableScope, tab: String?, leagueName: String,
): List<SportsStandingGroup> {
    val selected = tab?.takeIf { option -> groups.any { it.tab == option } } ?: groups.firstOrNull()?.tab
    val subset = if (scope == TableScope.League) groups else groups.filter { it.tab == selected }
    if (scope == TableScope.Division) return subset
    val teams = subset.flatMap { it.teams }
    if (teams.isEmpty()) return emptyList()
    val sorted = if (scope == TableScope.Conference && teams.all { it.seed != null }) teams.sortedBy { it.seed }
    else teams.sortedByDescending { row ->
        fun value(stat: String) = row.stats[stat]?.toDoubleOrNull() ?: 0.0
        if (row.stats.recordKind() != RecordKind.RECORD) value("points") * 1000 + value("pointDifferential")
        else value("winPercent") * 1000 + value("wins")
    }
    return listOf(SportsStandingGroup(if (scope == TableScope.League) leagueName else selected.orEmpty(),
        sorted.mapIndexed { index, row -> row.copy(rank = index + 1) }))
}

internal fun standingPlace(position: Int, group: SportsStandingGroup): String {
    val suffix = when {
        position % 100 in 11..13 -> "th"
        position % 10 == 1 -> "st"
        position % 10 == 2 -> "nd"
        position % 10 == 3 -> "rd"
        else -> "th"
    }
    return "$position$suffix in ${tableTab(group.divisionName)}"
}

internal fun SportsStanding.asTeam() = SportsTeam(id, name, shortName, abbr.ifBlank { shortName.take(3).uppercase() },
    logo, color, "", "", false, false)

internal fun SportsUiState.tableLeagues(): List<SportsLeague> {
    val byId = standingsLeagues.associateBy { it.id }
    val chosen = sportsFollowRows(follows, leagueFollows, preferences)
        .mapNotNull { it.team?.leagueId ?: it.league?.id }.distinct().mapNotNull { byId[it] }
    return chosen.ifEmpty { byId.values.toList() }
}

// The feature, team rows and Tables share the same public standings for five minutes.
private val tableCache = mutableMapOf<String, Pair<Long, List<SportsStandingGroup>>>()
private val tableLocks = sportsLeagues.associate { it.id to Mutex() }
private val tableCacheLock = Mutex()

internal suspend fun loadSportsStandings(league: SportsLeague): List<SportsStandingGroup> {
    if (!league.hasStandings()) return emptyList()
    val key = league.id
    val lock = tableLocks[league.id] ?: return emptyList()
    return lock.withLock {
        val cached = tableCacheLock.withLock { tableCache[key] }
        if (cached != null && SportsTime.nowMs() - cached.first in 0L until 300_000L) {
            return@withLock cached.second
        }
        val groups = league.standingsUrl()?.let { parseSportsStandings(SportsApi.getJson(it), league.name) }
            ?: OtherSportsFeeds.standings(league.id)
        if (groups.isNotEmpty()) tableCacheLock.withLock { tableCache[key] = SportsTime.nowMs() to groups }
        groups
    }
}

// Mirror Android TV's compact standings. Keep both opponents in view even across divisions.
internal fun standingIndices(size: Int, marked: List<Int>, budget: Int): List<Int> {
    if (size <= budget) return (0 until size).toList()
    if (marked.isEmpty()) return (0 until budget).toList()
    val low = marked.min()
    val high = marked.max()
    fun around(center: Int, count: Int): List<Int> {
        val start = (center - count / 2).coerceIn(0, size - count)
        return (start until start + count).toList()
    }
    if (high - low >= budget) {
        val half = (budget / 2).coerceAtLeast(1)
        return around(low, half) + around(high, half)
    }
    val first = ((low + high) / 2 - budget / 2).coerceIn((high - budget + 1).coerceAtLeast(0), minOf(low, size - budget))
    return (first until first + budget).toList()
}

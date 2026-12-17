package com.nuvio.app.features.sports

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.utils.io.errors.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Scoreboards for the Rooster TV sports set. ESPN's public scoreboard feed is the
 * same source the Rooster TV edge uses, so a game here matches the games the web
 * and TV apps show. Nothing about the user's IPTV setup leaves this computer.
 */
internal object SportsApi {
    private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/"
    private const val MAX_BYTES = 4 * 1024 * 1024
    // Division I standings contain hundreds of team records in a single response.
    private const val STANDINGS_MAX_BYTES = 12 * 1024 * 1024

    private val client by lazy {
        createApiHttpClient().config {
            followRedirects = true
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    val leagueLogos = MutableStateFlow<Map<String, String>>(emptyMap())

    internal fun leagueLogo(root: JsonObject): String? {
        val league = (root["leagues"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        return (league["logos"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .sortedByDescending { logo -> (logo["rel"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content == "dark" } }
            .firstNotNullOfOrNull { it.text("href")?.takeIf { url -> url.startsWith("https://") } }
    }

    suspend fun loadScoreboard(league: SportsLeague, isoDate: String): List<SportsGame> {
        val path = league.espnPath.ifBlank { league.id }
        if (league.guideOnly) return emptyList()
        if (OtherSportsFeeds.handles(path)) return OtherSportsFeeds.scoreboard(league, isoDate)
        // ESPN groups games by US Eastern days. A local day can span two Eastern
        // days: a 10 pm Pacific game is after midnight Eastern. Ask for every
        // Eastern day that covers the local day, then keep the games that start on
        // the local day. This stops late West Coast games from going missing.
        val days = SportsTime.easternDays(isoDate).ifEmpty { listOf(isoDate) }.distinct()
        val games = coroutineScope {
            days.map { day ->
                async {
                    // This is one day. The catalog's college leagues can have more than
                    // 60 games in a day, so ask for enough to include a followed team.
                    val url = "$BASE$path/scoreboard?dates=${league.dateParam(day)}&limit=200${league.espnQuery}"
                    val root = getJson(url) as? JsonObject
                        ?: throw IOException("Bad scoreboard for ${league.id}")
                    if (league.id !in leagueLogos.value) leagueLogo(root)?.let { url ->
                        leagueLogos.update { it + (league.id to url) }
                    }
                    val events = root["events"] as? JsonArray ?: return@async emptyList<SportsGame>()
                    events.mapNotNull { element -> gameOf(element as? JsonObject ?: return@mapNotNull null, league) }
                }
            }.awaitAll().flatten()
        }
        return games
            .filter { isOnLocalDay(it.startMs, isoDate) }
            .distinctBy { it.id }
    }

    // Schedules commonly omit colors. The league roster supplies both sides in one request.
    suspend fun loadTeamColors(league: SportsLeague): Map<String, Long> {
        val path = league.espnPath.ifBlank { league.id }
        if (!league.teamSport || OtherSportsFeeds.handles(path)) return emptyMap()
        val root = getJson("${BASE}$path/teams?limit=500") as? JsonObject ?: return emptyMap()
        return parseTeamColors(root)
    }

    internal fun parseTeamColors(root: JsonObject): Map<String, Long> {
        val sport = (root["sports"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return emptyMap()
        val league = (sport["leagues"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return emptyMap()
        return (league["teams"] as? JsonArray).orEmpty().mapNotNull { row ->
            val team = (row as? JsonObject)?.get("team") as? JsonObject ?: return@mapNotNull null
            val id = team.text("id") ?: return@mapNotNull null
            val color = team.text("color")?.removePrefix("#")?.takeIf { it.length == 6 }
                ?.toLongOrNull(16) ?: return@mapNotNull null
            id to (0xFF000000L or color)
        }.toMap()
    }

    private val rosterLock = Mutex()
    private val rosterCache = mutableMapOf<String, Pair<Long, List<SportsTeam>>>()

    suspend fun loadRoster(league: SportsLeague): List<SportsTeam> {
        if (!league.teamSport) return emptyList()
        val path = league.espnPath.ifBlank { league.id }
        val now = SportsTime.nowMs()
        rosterLock.withLock { rosterCache[path] }?.let { (saved, teams) ->
            if (now - saved in 0L until 24L * 60 * 60 * 1000) return teams
        }
        val teams = if (OtherSportsFeeds.handles(path)) OtherSportsFeeds.roster(league) else {
            val root = getJson("${BASE}$path/teams?limit=1000") as? JsonObject ?: return emptyList()
            parseRoster(root)
        }
        if (teams.isNotEmpty()) rosterLock.withLock { rosterCache[path] = now to teams }
        return teams
    }

    internal fun parseRoster(root: JsonObject): List<SportsTeam> =
        (root["sports"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().flatMap { sport ->
            (sport["leagues"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().flatMap { league ->
                (league["teams"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull(::teamOf)
            }
        }.distinctBy { it.id.ifBlank { it.key } }

    /** Every game on a team's season schedule, past and future. */
    suspend fun loadTeamSchedule(league: SportsLeague, teamId: String): List<SportsGame> {
        val path = league.espnPath.ifBlank { league.id }
        if (OtherSportsFeeds.handles(path)) return OtherSportsFeeds.teamSchedule(league, teamId)
        val url = "$BASE$path/teams/$teamId/schedule"
        val root = getJson(url) as? JsonObject ?: throw IOException("Bad team schedule for ${league.id}")
        val events = root["events"] as? JsonArray ?: return emptyList()
        return events.mapNotNull { element -> gameOf(element as? JsonObject ?: return@mapNotNull null, league) }
            .distinctBy { it.id }
    }

    /** One month of a league's games, for finals and other major events. */
    suspend fun loadMonth(league: SportsLeague, month: String): List<SportsGame> {
        val path = league.espnPath.ifBlank { league.id }
        if (OtherSportsFeeds.handles(path)) return emptyList()
        val url = "$BASE$path/scoreboard?dates=$month&limit=1000${league.espnQuery}"
        val root = getJson(url) as? JsonObject ?: throw IOException("Bad month for ${league.id}")
        val events = root["events"] as? JsonArray ?: return emptyList()
        return events.mapNotNull { element -> gameOf(element as? JsonObject ?: return@mapNotNull null, league) }
            .distinctBy { it.id }
    }

    /**
     * Reads JSON from a feed. A non-2xx answer is an error, not an empty scoreboard,
     * so the caller can keep the games it already has for that league.
     */
    internal suspend fun getJson(url: String, unwrap: Boolean = false): JsonElement? {
        var statusCode = 0
        val body = client.prepareRequest(url) {
            method = HttpMethod.Get
            header("Accept", "application/json")
            header("User-Agent", "RoosterTV/1.0 (Windows)")
            timeout {
                requestTimeoutMillis = 20_000
                socketTimeoutMillis = 20_000
            }
        }.execute { response ->
            statusCode = response.status.value
            if (statusCode !in 200..299) {
                ""
            } else {
                val limit = if (url.substringBefore('?').endsWith("/standings")) STANDINGS_MAX_BYTES else MAX_BYTES
                readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), limit)
            }
        }
        if (statusCode !in 200..299) throw IOException("Feed returned HTTP $statusCode")
        return json.parseToJsonElement(if (unwrap) unwrapJson(body) else body)
    }

    /** Some HockeyTech views wrap their JSON in a callback: take only the JSON. */
    private fun unwrapJson(raw: String): String {
        val text = raw.trim()
        if (text.startsWith("{") || text.startsWith("[")) return text
        val open = text.indexOf('(')
        val close = text.lastIndexOf(')')
        return if (open >= 0 && close > open) text.substring(open + 1, close).trim() else text
    }

    internal fun gameOf(event: JsonObject, league: SportsLeague): SportsGame? {
        val id = event.text("id") ?: return null
        val competition = (event["competitions"] as? JsonArray)?.firstOrNull() as? JsonObject
        val competitors = (competition?.get("competitors") as? JsonArray) ?: emptyList()
        val teams = competitors.mapNotNull { row -> teamOf(row as? JsonObject ?: return@mapNotNull null) }
        val home = teams.firstOrNull { it.home } ?: teams.firstOrNull()
        val away = teams.firstOrNull { !it.home && it != home } ?: teams.getOrNull(1)
        val status = event["status"] as? JsonObject ?: competition?.get("status") as? JsonObject
        val statusType = status?.get("type") as? JsonObject
        val note = ((competition?.get("notes") as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.text("headline")
            .orEmpty()
        val week = (event["week"] as? JsonObject)?.text("number")?.toIntOrNull()?.takeIf { it > 0 }
        val broadcasts = rankedBroadcasts(competition)
        return SportsGame(
            id = id,
            league = league,
            name = event.text("name") ?: league.name,
            shortName = event.text("shortName") ?: event.text("name") ?: league.name,
            startMs = parseIsoUtcMs(event.text("date").orEmpty()),
            state = statusType?.text("state") ?: "pre",
            statusDetail = statusType?.text("detail") ?: "",
            statusShort = statusType?.text("shortDetail") ?: "",
            home = if (league.teamSport) home else null,
            away = if (league.teamSport) away else null,
            broadcasts = broadcasts,
            note = note,
            week = week,
            venue = (competition?.get("venue") as? JsonObject)?.text("fullName").orEmpty(),
        )
    }

    // The TV card only fits one network. Match Android TV's market priority and use
    // the first TV station in that market before an app, website, or subscription.
    private fun rankedBroadcasts(competition: JsonObject?): String {
        fun market(value: String?) = when (value?.lowercase()) {
            "national" -> 0
            "home" -> 1
            "away" -> 2
            else -> 3
        }
        fun app(name: String) = name.lowercase().let {
            it.endsWith(" app") || ".com" in it || it.endsWith("league pass") || it.endsWith("+")
        }
        return listOf("broadcasts", "geoBroadcasts").flatMap { key ->
            (competition?.get(key) as? JsonArray).orEmpty().flatMap { value ->
                val entry = value as? JsonObject
                val rank = market((entry?.get("market") as? JsonObject)?.text("type") ?: entry?.text("market"))
                val names = (entry?.get("names") as? JsonArray).orEmpty().mapNotNull {
                    (it as? JsonPrimitive)?.takeUnless { name -> name is JsonNull }?.content
                }
                (names + listOfNotNull((entry?.get("media") as? JsonObject)?.text("shortName")))
                    .filter(String::isNotBlank).map { rank to it.trim() }
            }
        }.sortedWith(compareBy({ it.first }, { app(it.second) })).map { it.second }.distinct().joinToString(", ")
    }

    private fun teamOf(row: JsonObject): SportsTeam? {
        val team = row["team"] as? JsonObject ?: return null
        val records = (row["records"] as? JsonArray) ?: emptyList()
        val record = records
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.text("type") == "total" }
            ?.text("summary")
            ?: (records.firstOrNull() as? JsonObject)?.text("summary")
            .orEmpty()
        val name = team.text("displayName") ?: team.text("name") ?: return null
        val logos = (team["logos"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val standard = logos.firstOrNull { logo ->
            val rel = (logo["rel"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            "default" in rel && "dark" !in rel
        }
        return SportsTeam(
            id = team.text("id").orEmpty(),
            name = name,
            short = team.text("shortDisplayName") ?: name,
            abbr = team.text("abbreviation").orEmpty().uppercase(),
            logo = team.text("logo") ?: standard?.text("href") ?: logos.firstNotNullOfOrNull { it.text("href") }.orEmpty(),
            color = team.text("color")?.let { hexColor -> hexColor.toLongOrNull(16)?.let { 0xFF000000L or it } },
            score = row.text("score") ?: (row["score"] as? JsonObject)?.text("displayValue").orEmpty(),
            record = record,
            winner = (row["winner"] as? JsonPrimitive)?.content?.equals("true", true) == true,
            home = row.text("homeAway")?.equals("home", true) == true,
        )
    }

    private fun JsonObject.text(key: String): String? {
        val element: JsonElement = this[key] ?: return null
        if (element is JsonNull) return null
        val content = (element as? JsonPrimitive)?.content ?: return null
        return content.takeIf { it.isNotBlank() && !it.equals("null", true) }
    }
}

package com.nuvio.app.features.sports

import io.ktor.utils.io.errors.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Scoreboards for the leagues that do not use ESPN's usual day feed. The source
 * pack reads the leagues' own services, so the same leagues can be followed here:
 *  - HockeyTech: AHL, ECHL, PWHL, OHL, WHL, QMJHL and USHL.
 *  - MLB Stats API: Minor League Baseball.
 *  - ESPN's cricket score panel: international cricket.
 */
internal object OtherSportsFeeds {
    private const val HOCKEYTECH = "https://lscluster.hockeytech.com/feed/index.php?feed=modulekit&fmt=json&lang=en"
    private const val MLB = "https://statsapi.mlb.com/api/v1/"
    private const val CRICKET_PANEL = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel?dates="
    private val PANEL_FORMATS = setOf("Test", "ODI", "T20I")
    private val HOCKEYTECH_KEYS = mapOf(
        "ahl" to "50c2cd9b5e18e390",
        "echl" to "2c2b89ea7345cae8",
        "pwhl" to "446521baf8c38984",
        "ohl" to "f1aa699db3d81487",
        "whl" to "f1aa699db3d81487",
        "lhjmq" to "f1aa699db3d81487",
        "ushl" to "e828f89b243dc43f",
    )
    private val COLOURS = listOf(
        0xFFB71C1CL, 0xFF0D47A1L, 0xFF1B5E20L, 0xFF4A148CL,
        0xFFE65100L, 0xFF006064L, 0xFF880E4FL, 0xFF263238L,
        0xFF33691EL, 0xFF1A237EL, 0xFFBF360CL, 0xFF3E2723L,
    )

    fun handles(path: String): Boolean =
        path == "cricket/panel" || path.startsWith("hockeytech/") || path.startsWith("milb/")

    suspend fun scoreboard(league: SportsLeague, isoDate: String): List<SportsGame> = when {
        league.id == "cricket/panel" -> cricketPanel(league, isoDate)
        league.id.startsWith("hockeytech/") -> hockeyTech(league, isoDate)
        else -> milb(league, isoDate)
    }

    suspend fun roster(league: SportsLeague): List<SportsTeam> = when {
        league.id.startsWith("hockeytech/") ->
            hockeySeason(league).flatMap { it.teams }.distinctBy { it.id }
        league.id.startsWith("milb/") -> {
            val sport = league.id.substringAfter('/').toIntOrNull()
            val root = sport?.let { SportsApi.getJson("${MLB}teams?sportId=$it") as? JsonObject }
            root?.array("teams").orEmpty().mapNotNull { team ->
                milbTeam(JsonObject(mapOf("team" to team)), home = false)
            }
        }
        else -> emptyList()
    }

    /** A team's season schedule for the leagues that are not on ESPN. */
    suspend fun teamSchedule(league: SportsLeague, teamId: String): List<SportsGame> = when {
        league.id.startsWith("hockeytech/") ->
            hockeySeason(league).filter { game -> game.teams.any { it.id == teamId } }
        league.id.startsWith("milb/") -> {
            val today = SportsTime.todayIso()
            if (today.isBlank()) emptyList()
            else milbSchedule(
                league,
                SportsTime.shiftIso(today, -10),
                SportsTime.shiftIso(today, 40),
            ).filter { game -> game.teams.any { it.id == teamId } }
        }
        else -> emptyList()
    }

    // ------------------------------------------------------------------ HockeyTech

    private suspend fun hockeyTech(league: SportsLeague, isoDate: String): List<SportsGame> {
        val code = league.id.removePrefix("hockeytech/")
        val key = HOCKEYTECH_KEYS[code] ?: throw IOException("Unknown HockeyTech league")
        val bar = fetchHockeyTech(code, key, "scorebar", "&numberofdaysback=7&numberofdaysahead=7")
            ?.array("Scorebar")
            .orEmpty()
        val games = linkedMapOf<String, SportsGame>()
        hockeySeason(league).forEach { game ->
            if (isOnLocalDay(game.startMs, isoDate)) games[game.id] = game
        }
        // The score bar has the live scores, so it replaces the season's copy.
        for (element in bar) {
            val game = hockeyGame(league, code, element as? JsonObject ?: continue) ?: continue
            if (isOnLocalDay(game.startMs, isoDate)) games[game.id] = game
        }
        return games.values.toList()
    }

    private suspend fun hockeySeason(league: SportsLeague): List<SportsGame> {
        val code = league.id.removePrefix("hockeytech/")
        val key = HOCKEYTECH_KEYS[code] ?: throw IOException("Unknown HockeyTech league")
        return fetchHockeyTech(code, key, "schedule", "")
            ?.array("Schedule")
            .orEmpty()
            .mapNotNull { element -> hockeyGame(league, code, element as? JsonObject ?: return@mapNotNull null) }
    }

    private suspend fun fetchHockeyTech(
        code: String,
        key: String,
        view: String,
        extra: String,
    ): JsonObject? {
        val root = SportsApi.getJson(
            "$HOCKEYTECH&view=$view&client_code=$code&key=$key$extra",
            unwrap = true,
        ) as? JsonObject ?: return null
        return root.obj("SiteKit")
    }

    private fun hockeyGame(league: SportsLeague, code: String, row: JsonObject): SportsGame? {
        val id = row.str("game_id", "ID", "id") ?: return null
        val rawDate = row.str("GameDateISO8601") ?: return null
        val startMs = parseIsoUtcMs(rawDate).takeIf { it > 0L } ?: return null
        val rawStatus = row.str("game_status", "GameStatusStringLong", "GameStatusString").orEmpty()
        val low = rawStatus.lowercase()
        val statusCode = row.str("GameStatus", "status")
        val postponed = low == "ppd" || low.contains("postpon") || low.contains("cancel")
        val state = when {
            low.startsWith("final") || statusCode == "4" -> "post"
            postponed -> "pre"
            Regex("""\b(1st|2nd|3rd|ot|so|intermission)\b|\d+:\d{2}\s*(1st|2nd|3rd|ot)""")
                .containsMatchIn(low) && !Regex("""\d{1,2}:\d{2}\s*(am|pm)""").containsMatchIn(low) -> "in"
            statusCode == "2" || statusCode == "3" -> "in"
            else -> "pre"
        }
        val home = hockeyTeam(row, code, "home", "Home", home = true) ?: return null
        val away = hockeyTeam(row, code, "visiting", "Visitor", home = false) ?: return null
        val finished = state == "post"
        val homeScore = home.score.toIntOrNull()
        val awayScore = away.score.toIntOrNull()
        val homeWinner = finished && homeScore != null && awayScore != null && homeScore > awayScore
        val awayWinner = finished && homeScore != null && awayScore != null && awayScore > homeScore
        val detail = when {
            postponed -> "Postponed"
            rawStatus.isNotBlank() -> rawStatus
            else -> ""
        }
        val short = when (state) {
            "in" -> rawStatus.ifBlank { "Live" }
            "post" -> rawStatus.ifBlank { "Final" }
            else -> ""
        }
        return SportsGame(
            id = "$code-$id",
            league = league,
            name = "${away.name} at ${home.name}",
            shortName = "${away.abbr} at ${home.abbr}",
            startMs = startMs,
            state = state,
            statusDetail = detail,
            statusShort = short,
            home = home.copy(winner = homeWinner),
            away = away.copy(winner = awayWinner),
            broadcasts = "",
        )
    }

    private fun hockeyTeam(
        row: JsonObject,
        code: String,
        side: String,
        alt: String,
        home: Boolean,
    ): SportsTeam? {
        val id = row.str("${side}_team", "${alt}ID") ?: return null
        val city = row.str("${side}_team_city", "${alt}City").orEmpty()
        val nickname = row.str("${side}_team_nickname", "${alt}Nickname").orEmpty()
        val name = listOf(city, nickname)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { row.str("${side}_team_name", "${alt}LongName") ?: return null }
        val abbr = row.str("${side}_team_code", "${alt}Code") ?: name.take(3).uppercase()
        val logo = row.str("${alt}Logo")
            ?.replace("http://", "https://")
            ?: "https://assets.leaguestat.com/$code/logos/$id.png"
        val score = row.str("${side}_goal_count", "${alt}Goals").orEmpty()
        return SportsTeam(
            id = id,
            name = name,
            short = nickname.ifBlank { name },
            abbr = abbr,
            logo = logo,
            color = colourOf(name),
            score = score,
            record = "",
            winner = false,
            home = home,
        )
    }

    // ------------------------------------------------------------------ Minor League Baseball

    private suspend fun milb(league: SportsLeague, isoDate: String): List<SportsGame> {
        // MLB's schedule dates are US Eastern days, like ESPN's.
        val days = SportsTime.easternDays(isoDate).ifEmpty { listOf(isoDate) }.distinct()
        return milbSchedule(league, days.first(), days.last())
            .filter { isOnLocalDay(it.startMs, isoDate) }
    }

    private suspend fun milbSchedule(
        league: SportsLeague,
        startIso: String,
        endIso: String,
    ): List<SportsGame> {
        val sportId = league.id.removePrefix("milb/")
        val url = "${MLB}schedule?sportId=$sportId&startDate=$startIso&endDate=$endIso" +
            "&hydrate=team,venue,linescore,broadcasts(all)"
        val root = SportsApi.getJson(url) as? JsonObject ?: throw IOException("Bad MiLB scoreboard")
        val dates = root.array("dates") ?: return emptyList()
        val games = mutableListOf<SportsGame>()
        for (date in dates) {
            val day = date as? JsonObject ?: continue
            for (element in day.array("games").orEmpty()) {
                milbGame(league, element as? JsonObject ?: continue)?.let { games += it }
            }
        }
        return games
    }

    private fun milbGame(league: SportsLeague, game: JsonObject): SportsGame? {
        val id = game.str("gamePk") ?: return null
        val startMs = parseIsoUtcMs(game.str("gameDate").orEmpty()).takeIf { it > 0L } ?: return null
        val status = game.obj("status")
        val abstract = status?.str("abstractGameState").orEmpty()
        val detail = status?.str("detailedState").orEmpty()
        val postponed = Regex("Postponed|Cancelled|Canceled|Suspended", RegexOption.IGNORE_CASE)
            .containsMatchIn(detail)
        val state = when {
            postponed -> "pre"
            abstract == "Final" -> "post"
            abstract == "Live" -> "in"
            else -> "pre"
        }
        val line = game.obj("linescore")
        val inning = listOf(
            line?.str("inningState").orEmpty(),
            line?.str("inningHalf").orEmpty(),
            line?.str("currentInningOrdinal").orEmpty(),
        ).filter { it.isNotBlank() }.joinToString(" ")
        val short = when (state) {
            "in" -> inning.ifBlank { "Live" }
            "post" -> "Final"
            else -> ""
        }
        val teams = game.obj("teams") ?: return null
        val home = milbTeam(teams.obj("home"), home = true) ?: return null
        val away = milbTeam(teams.obj("away"), home = false) ?: return null
        val broadcasts = game.array("broadcasts").orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter {
                it.str("type").orEmpty().equals("TV", true) || it.str("type").isNullOrBlank()
            }
            .mapNotNull { it.str("name") }
            .distinct()
            .joinToString(", ")
        return SportsGame(
            id = "milb-$id",
            league = league,
            name = "${away.name} at ${home.name}",
            shortName = "${away.abbr} at ${home.abbr}",
            startMs = startMs,
            state = state,
            statusDetail = if (postponed) "Postponed" else detail,
            statusShort = short,
            home = home,
            away = away,
            broadcasts = broadcasts,
        )
    }

    private fun milbTeam(row: JsonObject?, home: Boolean): SportsTeam? {
        val side = row ?: return null
        val team = side.obj("team") ?: return null
        val id = team.str("id") ?: return null
        val name = team.str("name") ?: return null
        return SportsTeam(
            id = id,
            name = name,
            short = team.str("teamName") ?: name,
            abbr = team.str("abbreviation") ?: name.take(3).uppercase(),
            logo = "https://www.mlbstatic.com/team-logos/$id.svg",
            color = colourOf(name),
            score = side.str("score").orEmpty(),
            record = "",
            winner = (side["isWinner"] as? JsonPrimitive)?.content?.equals("true", true) == true,
            home = home,
        )
    }

    // ------------------------------------------------------------------ International cricket

    private suspend fun cricketPanel(league: SportsLeague, isoDate: String): List<SportsGame> {
        val url = CRICKET_PANEL + isoDate.replace("-", "")
        val root = SportsApi.getJson(url) as? JsonObject ?: throw IOException("Bad cricket scoreboard")
        val scores = root.array("scores") ?: return emptyList()
        val games = linkedMapOf<String, SportsGame>()
        for (block in scores) {
            val events = (block as? JsonObject)?.array("events") ?: continue
            for (element in events) {
                val event = element as? JsonObject ?: continue
                val competition = event.array("competitions")?.firstOrNull() as? JsonObject ?: continue
                val card = competition.obj("class")?.str("generalClassCard") ?: continue
                if (card !in PANEL_FORMATS) continue
                val game = SportsApi.gameOf(event, league) ?: continue
                games[game.id] = game.copy(
                    home = game.home?.let { team ->
                        if (team.short.length <= 4) team.copy(short = team.name) else team
                    },
                    away = game.away?.let { team ->
                        if (team.short.length <= 4) team.copy(short = team.name) else team
                    },
                )
            }
        }
        return games.values.toList()
    }

    private val hockeyLeagueIds = mapOf("ahl" to "4", "pwhl" to "1", "ohl" to "1", "whl" to "7", "lhjmq" to "6")

    fun hasTable(path: String) = (path.startsWith("hockeytech/") && path.substringAfter('/') in HOCKEYTECH_KEYS) ||
        (path.startsWith("milb/") && path.substringAfter('/').toIntOrNull() != null)

    suspend fun standings(path: String): List<SportsStandingGroup> {
        val code = path.substringAfter('/')
        val today = SportsTime.todayIso()
        if (path.startsWith("milb/")) {
            val year = today.take(4).toIntOrNull() ?: return emptyList()
            val season = if (today.substring(5, 7) < "03") year - 1 else year
            suspend fun names(kind: String) = (SportsApi.getJson("${MLB}$kind?sportId=$code&season=$season") as? JsonObject)
                ?.array(kind).orEmpty().filterIsInstance<JsonObject>().mapNotNull {
                    val id = it.str("id")?.toIntOrNull() ?: return@mapNotNull null
                    id.toString() to (it.str("name") ?: return@mapNotNull null)
                }.toMap()
            val leagues = names("leagues")
            if (leagues.isEmpty()) return emptyList()
            val divisions = names("divisions")
            val data = SportsApi.getJson("${MLB}standings?leagueId=${leagues.keys.joinToString(",")}&season=$season&standingsTypes=regularSeason&hydrate=team")
            return baseballTable(data, leagues, divisions)
        }
        val key = HOCKEYTECH_KEYS[code] ?: return emptyList()
        val seasons = fetchHockeyTech(code, key, "seasons", "")?.array("Seasons").orEmpty().filterIsInstance<JsonObject>()
        val regular = seasons.filter { it.str("playoff") != "1" && it.str("career") != "0" }
        val season = (regular.firstOrNull { it.str("start_date").orEmpty() <= today } ?: regular.firstOrNull()
            ?: seasons.firstOrNull())?.str("season_id")?.toIntOrNull() ?: return emptyList()
        val url = HOCKEYTECH.substringBefore('?') + "?feed=statviewfeed&view=teams&groupTeamsBy=division&context=overall" +
            "&site_id=0&season=$season&special=false&key=$key&client_code=$code&league_id=${hockeyLeagueIds[code].orEmpty()}" +
            "&division=-1&sort=points&lang=en"
        return hockeyTable(code, SportsApi.getJson(url, unwrap = true))
    }

    internal fun hockeyTable(code: String, doc: JsonElement?): List<SportsStandingGroup> {
        val sections = (doc as? JsonArray ?: (doc as? JsonObject)?.array("sections")).orEmpty()
        return sections.filterIsInstance<JsonObject>().flatMap {
            it.array("sections").orEmpty().filterIsInstance<JsonObject>().ifEmpty { listOf(it) }
        }.mapNotNull { block ->
            val teams = block.array("data").orEmpty().filterIsInstance<JsonObject>().mapNotNull team@{ item ->
                val row = item.obj("row") ?: return@team null
                val prop = item.obj("prop") ?: return@team null
                val id = (prop.obj("name")?.str("teamLink") ?: prop.obj("team_code")?.str("teamLink"))
                    ?.takeIf { it.all(Char::isDigit) } ?: return@team null
                val raw = row.str("name", "team_name") ?: return@team null
                val clinch = Regex("""^([a-z*]{1,2})\s*-\s+""").find(raw)
                val name = raw.removePrefix(clinch?.value.orEmpty()).trim()
                fun number(key: String) = row.str(key)?.toIntOrNull()
                fun total(a: String, b: String) = listOfNotNull(number(a), number(b)).takeIf { it.isNotEmpty() }?.sum()
                val stats = buildMap {
                    number("games_played")?.let { put("gamesPlayed", it.toString()) }
                    (number("wins") ?: total("regulation_wins", "non_reg_wins"))?.let { put("wins", it.toString()) }
                    number("losses")?.let { put("losses", it.toString()) }
                    (total("ot_losses", "shootout_losses") ?: number("non_reg_losses"))?.let { put("otLosses", it.toString()) }
                    number("points")?.let { put("points", it.toString()) }
                    row.str("streak")?.let { put("streak", it) }
                }
                SportsStanding(name, stats, "https://assets.leaguestat.com/$code/logos/$id.png",
                    id = id, rank = number("rank") ?: number("overall_rank"),
                    abbr = row.str("team_code")?.substringAfter("- ") ?: name.take(3).uppercase(),
                    clinch = clinch?.groupValues?.get(1))
            }
            if (teams.isEmpty()) null else SportsStandingGroup(block.str("title") ?: code.uppercase(), teams)
        }
    }

    internal fun baseballTable(doc: JsonElement?, leagues: Map<String, String>, divisions: Map<String, String>) =
        (doc as? JsonObject)?.array("records").orEmpty().filterIsInstance<JsonObject>().mapNotNull { group ->
            val league = leagues[group.obj("league")?.str("id")]
            val division = divisions[group.obj("division")?.str("id")]
            val teams = group.array("teamRecords").orEmpty().filterIsInstance<JsonObject>().mapNotNull team@{ row ->
                val team = milbTeam(row, home = false) ?: return@team null
                val stats = buildMap {
                    row.str("wins")?.let { put("wins", it) }
                    row.str("losses")?.let { put("losses", it) }
                    row.str("winningPercentage")?.let { put("winPercent", it) }
                    row.str("gamesBack")?.let { put("gamesBehind", it) }
                    row.obj("streak")?.str("streakCode")?.let { put("streak", it) }
                }
                SportsStanding(team.name, stats, team.logo, team.short, team.id,
                    rank = row.str("divisionRank", "leagueRank")?.toIntOrNull(), abbr = team.abbr, color = team.color)
            }
            if (teams.isEmpty()) null else SportsStandingGroup(division ?: league ?: "Standings", teams,
                league.takeIf { division != null })
        }

    // ------------------------------------------------------------------ helpers

    private fun colourOf(name: String): Long =
        COLOURS[(name.lowercase().hashCode() and Int.MAX_VALUE) % COLOURS.size]

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.str(vararg keys: String): String? {
        for (key in keys) {
            val value = (this[key] as? JsonPrimitive)?.content
            if (value != null && value.isNotBlank() && !value.equals("null", true)) return value
        }
        return null
    }
}

package com.nuvio.app.features.sports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsMySportsTest {
    private val soccer = SportsCatalog.league("soccer/uefa.champions") ?: error("Champions League missing")
    private val nfl = SportsCatalog.league("football/nfl") ?: error("NFL missing")
    private val liverpool = team("364", "Liverpool", "LIV")
    private val roma = team("1", "Roma", "ROM")
    private val follow = SportsFollow(
        teamKey = liverpool.key,
        leagueId = soccer.id,
        name = liverpool.name,
        abbr = liverpool.abbr,
        teamId = liverpool.id,
    )

    @Test
    fun mySportsKeepsOnlyFollowedTeamsAndBigEventsStayOffTheHome() {
        val followedGame = game("liv-roma", soccer, liverpool, roma)
        val bigEvent = game("final", soccer, roma, team("2", "Inter", "INT"))
        val otherSportGame = game("nfl-game", nfl, liverpool, roma)
        val state = SportsUiState(
            follows = listOf(follow),
            followedGames = listOf(followedGame),
            majorGames = listOf(bigEvent),
            games = listOf(otherSportGame),
        )

        assertEquals(listOf(followedGame.matchKey), state.mySportsGames.map { it.matchKey })
    }

    @Test
    fun mySportsUsesTheSelectedSport() {
        val followedGame = game("liv-roma", soccer, liverpool, roma)
        val state = SportsUiState(
            follows = listOf(follow),
            followedGames = listOf(followedGame),
        )

        assertEquals(1, state.copy(selectedSport = "Football").mySportsGames.size)
        assertTrue(state.copy(selectedSport = "Basketball").mySportsGames.isEmpty())
    }

    @Test
    fun nextWeekShelfPrioritizesLiveAndLeavesFullScheduleIntact() {
        val full = game("test", soccer, liverpool, roma)
        val now = 1_000_000_000L
        val cutoff = now + 8 * 86400000L
        val games = listOf(
            full.copy(id = "later", startMs = cutoff + 1),
            full.copy(id = "boundary", startMs = cutoff),
            full.copy(id = "late", startMs = now - 3 * 3600000L),
            full.copy(id = "final", state = "post", startMs = now),
            full.copy(id = "live", state = "in", startMs = now),
        )
        assertEquals(listOf("live", "late", "boundary"), games.liveAndUpcoming(now).map { it.id })
        assertEquals(5, games.size)
        assertEquals(24, List(30) { full.copy(id = it.toString(), startMs = now) }.liveAndUpcoming(now).size)
    }

    @Test
    fun teamScheduleReadsNestedBroadcastStatusAndDefaultLogo() {
        val json = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"1","competitions":[{"venue":{"fullName":"Stadium"},
                "status":{"type":{"state":"in"}},"broadcasts":[{"media":{"shortName":"ESPN"}}],
                "competitors":[{"homeAway":"home","team":{"displayName":"Roma",
                "logos":[{"rel":["dark","default"],"href":"dark"},{"rel":["default"],"href":"regular"}]},
                "score":{"displayValue":"3"}}]}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val game = requireNotNull(SportsApi.gameOf(json, soccer))
        assertTrue(game.live)
        assertEquals("Stadium", game.venue)
        assertEquals("ESPN", game.broadcasts)
        assertEquals("regular", game.home?.logo)
        assertEquals("3", game.home?.score)
    }

    @Test
    fun rosterColorsAreOpaqueAndIgnoreInvalidEntries() {
        val json = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"sports":[{"leagues":[{"teams":[{"team":{"id":"1","color":"ff5f05"}},
                {"team":{"id":"2","color":"invalid"}},{"team":{"id":"3"}}]}]}]}"""
        ) as kotlinx.serialization.json.JsonObject
        assertEquals(mapOf("1" to 0xFFFF5F05L), SportsApi.parseTeamColors(json))
    }

    @Test
    fun rosterIncludesTeamsThatAreNotPlayingAndLeagueFollowsPopulateMySports() {
        val roster = SportsApi.parseRoster(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"sports":[{"leagues":[{"teams":[{"team":{"id":"1","displayName":"Off Day FC"}},
                 {"team":{"id":"2","displayName":"Town United"}}]}]}]}"""
        ) as kotlinx.serialization.json.JsonObject)
        assertEquals(listOf("Off Day FC", "Town United"), roster.map { it.name })
        val match = game("one", soccer, roster.first(), roster.last())
        val state = SportsUiState(leagueFollows = setOf(soccer.id), games = listOf(match))
        assertEquals(listOf(match), state.mySportsGames)
        assertEquals(listOf(match), state.copy(mode = SportsViewMode.MY_SPORTS).visibleGames)
        assertTrue(state.copy(leagueFollows = emptySet(), followedGames = listOf(match)).mySportsGames.isEmpty())
    }

    private fun team(id: String, name: String, abbr: String) = SportsTeam(
        id = id,
        name = name,
        short = name,
        abbr = abbr,
        logo = "",
        color = null,
        score = "",
        record = "",
        winner = false,
        home = false,
    )

    private fun game(
        id: String,
        league: SportsLeague,
        home: SportsTeam,
        away: SportsTeam,
    ) = SportsGame(
        id = id,
        league = league,
        name = "${home.name} at ${away.name}",
        shortName = "${home.abbr} at ${away.abbr}",
        startMs = 1_000L,
        state = "pre",
        statusDetail = "",
        statusShort = "",
        home = home,
        away = away,
        broadcasts = "",
    )

    @Test
    fun cardsUseFeedWeekAndPrioritizeNationalTvAsOnAndroid() {
        val event = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"3","week":{"number":12},"competitions":[{
                "competitors":[{"homeAway":"home","team":{"id":"1","displayName":"Home"}},
                {"homeAway":"away","team":{"id":"2","displayName":"Away"}}],
                "notes":[{"headline":"Rivalry"}],"venue":{"fullName":"Field"},
                "broadcasts":[{"market":"away","names":["Regional"]},{"market":"national","names":["ESPN+"]}],
                "geoBroadcasts":[{"market":{"type":"home"},"media":{"shortName":"Local"}},
                {"market":{"type":"national"},"media":{"shortName":"ESPN"}},
                {"market":{"type":"national"},"media":{"shortName":"ESPN+"}}]}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val game = requireNotNull(SportsApi.gameOf(event, nfl))
        assertEquals("ESPN, ESPN+, Local, Regional", game.broadcasts)
        assertEquals("NFL · Week 12", game.cardHeading)
        assertEquals("Field", game.cardPlace)
        assertEquals("Away", game.orderedTeams.first().name)
        val match = game.copy(league = soccer, note = "Matchday 4", week = null)
        assertEquals("Home", match.orderedTeams.first().name)
        assertEquals("${soccer.name} · Matchday 4", match.cardHeading)
        assertEquals("NFL", game.copy(note = "", week = null, venue = "").cardHeading)
    }

    @Test fun regionalLeaguesAcceptBothOverridesAndAlwaysKeepFollowedLeagues() {
        val us = SportsRegions.forCountry("US")
        assertEquals(46, us.size)
        assertTrue("hockeytech/ahl" in us)
        assertTrue("guide/cricket" !in us)
        assertEquals(SportsRegions.forCountry("GB"), SportsRegions.forCountry("UK"))
        assertTrue("guide/cricket" in SportsRegions.forCountry("GB"))
        val state = SportsUiState(leagueFollows = setOf("guide/darts"))
        val extra = state.copy(hiddenLeagues = state.eventLeagueChanges("guide/cricket"))
        assertTrue("guide/cricket" in extra.eventLeagueIds)
        assertTrue("guide/darts" in extra.eventLeagueIds)
        assertEquals(setOf("+guide/cricket"), extra.hiddenLeagues)
        val hidden = extra.copy(hiddenLeagues = extra.eventLeagueChanges("football/nfl"))
        assertTrue("football/nfl" !in hidden.eventLeagueIds)
        assertTrue("football/nfl" in hidden.copy(leagueFollows = setOf("football/nfl")).eventLeagueIds)
    }
}

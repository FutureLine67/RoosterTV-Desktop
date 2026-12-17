package com.nuvio.app.features.sports

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SportsStandingsTest {
    @Test
    fun usesDivisionStandingsAndPreservesFeedOrder() {
        val document = Json.parseToJsonElement(
            """{
                "name":"NFL", "children":[{"name":"AFC","children":[{"name":"East","standings":{"entries":[
                    {"team":{"displayName":"Buffalo Bills"},"stats":[{"name":"wins","value":11},{"name":"winPercent","displayValue":".786"}]},
                    {"team":{"displayName":"New England Patriots"},"stats":[{"name":"wins","value":10}]},
                    {"team":{},"stats":[]}
                ]}}]}]
            }""",
        )
        val group = parseSportsStandings(document, "NFL").single()
        assertEquals("NFL · AFC · East", group.name)
        assertEquals(listOf("Buffalo Bills", "New England Patriots"), group.teams.map { it.name })
        assertEquals(".786", group.teams.first().stats["winPercent"])
        assertEquals(listOf("W", "PCT"), sportsStandingColumns(group.teams).map { it.second })
    }

    @Test
    fun collegeRecordsUseOverallStatsAndSeparateConferenceSummariesInRankOrder() {
        val league = SportsLeague("basketball/mens-college-basketball", "Basketball", "NCAA", "NCAA")
        assertEquals("https://site.api.espn.com/apis/v2/sports/basketball/mens-college-basketball/standings", league.standingsUrl())
        val entries = Json.parseToJsonElement("""{"entries":[
            {"team":{"displayName":"Illinois Fighting Illini","shortDisplayName":"Illinois"},"stats":[
              {"name":"rank","value":3},{"name":"wins","value":10},{"name":"losses","value":1},
              {"name":"winPercent","displayValue":".909"},{"type":"vsconf","summary":"2-0"},
              {"name":"wins","value":2},{"name":"losses","value":0},{"name":"winPercent","displayValue":"1.000"}]},
            {"team":{"displayName":"USC"},"stats":[{"name":"rank","value":2},{"type":"total","summary":"11-1"}]}
        ]}""")
        val teams = parseSportsStandings(entries, league.name).single().teams
        assertEquals(listOf("USC", "Illinois"), teams.map { it.shortName })
        assertEquals(".917", teams.first().stats["winPercent"])
        assertEquals(listOf("2-0", "10", "1", ".909"), listOf("conf", "wins", "losses", "winPercent").map { teams.last().stats[it] })
    }

    @Test
    fun usesRealTeamLeagueStandingsEndpoints() {
        assertEquals(
            "https://site.api.espn.com/apis/v2/sports/football/nfl/standings?level=3",
            SportsLeague("football/nfl", "American football", "NFL", "NFL").standingsUrl(),
        )
        assertNull(SportsLeague("mma/ufc", "Fighting", "UFC", "UFC", teamSport = false).standingsUrl())
    }

    @Test
    fun divisionsKeepTheirConferenceAndLeagueStandingsRankByRecord() {
        val data = Json.parseToJsonElement("""{"name":"MLB","children":[{"name":"National League","children":[
          {"name":"Central","entries":[{"team":{"id":"24","displayName":"Cardinals"},
            "stats":[{"name":"winPercent","displayValue":".475"},{"name":"playoffSeed","value":1},
              {"name":"clincher","displayValue":"e","description":"Eliminated"}]}]},
          {"name":"West","entries":[{"team":{"id":"3","displayName":"Dodgers"},
            "stats":[{"name":"winPercent","displayValue":".607"},{"name":"playoffSeed","value":2}]}]}
        ]}]}""")
        val groups = parseSportsStandings(data, "MLB")
        assertEquals("NL", tableTab(groups.first().tab))
        assertEquals("Eliminated", groups.first().teams.first().clinchText)
        assertEquals("Cardinals", tableGroups(groups, TableScope.Conference, null, "MLB").single().teams.first().name)
        assertEquals("Dodgers", tableGroups(groups, TableScope.League, null, "MLB").single().teams.first().name)
        assertEquals("11th in Central", standingPlace(11, groups.first()))
        assertEquals("22nd in Central", standingPlace(22, groups.first()))
    }

    @Test
    fun baseballUsesRecordAndStreakInsteadOfPointsOrZeroTies() {
        val cards = SportsStanding("Cardinals", mapOf("wins" to "77", "losses" to "85", "ties" to "0",
            "points" to "-4.0", "winPercent" to ".475", "gamesBehind" to "26", "streak" to "L4"))
        assertEquals(listOf("W", "L", "PCT", "GB", "STRK"), sportsStandingColumns(listOf(cards)).map { it.second })
        assertEquals("77–85 · 4 losses in a row · 26 games behind", cards.recordSummary(true))
        val higher = SportsStanding("Winner", mapOf("wins" to "90", "winPercent" to ".556", "points" to "-6"))
        val group = SportsStandingGroup("NL", listOf(cards, higher))
        assertEquals(higher.name, tableGroups(listOf(group), TableScope.League, null, "MLB").single().teams.first().name)
    }

    @Test
    fun hockeyAndSoccerKeepPointsAndDifferentiateDrawsFromOvertimeLosses() {
        val team = SportsStanding("Blues", mapOf("wins" to "10", "losses" to "5", "otLosses" to "2",
            "points" to "22", "streak" to "W3", "winPercent" to ".588"))
        assertEquals(listOf("W", "L", "OTL", "PTS", "STRK"), sportsStandingColumns(listOf(team)).map { it.second })
        assertEquals("22 points · 10–5–2 · 3 wins in a row", team.recordSummary(true))
        val club = SportsStanding("Club", mapOf("gamesPlayed" to "5", "wins" to "2", "losses" to "2",
            "ties" to "1", "points" to "7", "pointDifferential" to "+2"))
        assertEquals(listOf("P", "W", "D", "L", "GD", "PTS"), sportsStandingColumns(listOf(club)).map { it.second })
    }

    @Test fun hockeyTechStandingsReadNestedDivisionsAndCombineExtraTimeLosses() {
        val doc = Json.parseToJsonElement("""[{"sections":[{"title":"Pacific","data":[
            {"row":{"name":"x - Barracuda","team_code":"SJ","rank":"9","games_played":"28","wins":"13","losses":"15",
            "ot_losses":"1","shootout_losses":2,"points":29},"prop":{"name":{"teamLink":"7"}}},
            {"row":{"team_name":"Firebirds","regulation_wins":13,"non_reg_wins":1,"non_reg_losses":"3"},
             "prop":{"team_code":{"teamLink":8}}},{"row":{}}
        ]}]}]""")
        val group = OtherSportsFeeds.hockeyTable("ahl", doc).single()
        assertEquals("Pacific", group.name)
        assertEquals(listOf("Barracuda", "Firebirds"), group.teams.map { it.name })
        assertEquals(listOf("3", "3"), group.teams.map { it.stats["otLosses"] })
        assertEquals(9, group.teams.first().rank)
        assertEquals("x", group.teams.first().clinch)
        assertEquals("14", group.teams.last().stats["wins"])
        assertEquals("8", group.teams.last().id)
        assertEquals(7, sportsLeagues.count { it.id.startsWith("hockeytech/") && it.hasStandings() })
    }

    @Test fun minorLeagueStandingsRetainTheDivisionAndStreak() {
        val doc = Json.parseToJsonElement("""{"records":[{"division":{"id":4},"league":{"id":2},"teamRecords":[
            {"team":{"name":"Test Caps","id":15},"wins":7,"losses":3,"winningPercentage":".700","divisionRank":"2",
             "streak":{"streakCode":"W3"}}]}]}""")
        val group = OtherSportsFeeds.baseballTable(doc, mapOf("2" to "National"), mapOf("4" to "Central")).single()
        assertEquals("National", group.parent)
        assertEquals("Central", group.name)
        assertEquals("W3", group.teams.single().stats["streak"])
        assertEquals(2, group.teams.single().rank)
        assertEquals(4, sportsLeagues.count { it.id.startsWith("milb/") && it.hasStandings() })
    }

    @Test fun compactStandingsKeepBothTeamsInView() {
        assertEquals((2..9).toList(), standingIndices(10, listOf(5, 8), 8))
        assertEquals(listOf(15,16,17), standingIndices(18, listOf(16), 3))
        assertEquals(listOf(0,1,16,17), standingIndices(18, listOf(0,17), 4))
        assertEquals((0..7).toList(), standingIndices(10, listOf(0,7), 8))
    }
}

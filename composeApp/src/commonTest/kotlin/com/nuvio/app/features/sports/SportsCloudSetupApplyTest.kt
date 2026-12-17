package com.nuvio.app.features.sports

import com.nuvio.app.core.sync.LiveTvCloudSetup
import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SportsCloudSetupApplyTest {
    @BeforeTest
    fun noNetwork() {
        SportsRepository.scoreboardLoader = { _, _ -> emptyList() }
    }

    @AfterTest
    fun reset() {
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
        SportsRepository.cloudSetupLoader = { LiveTvCloudSetupClient.load(it) }
    }

    @Test
    fun accountFollowsAreAddedWithoutDroppingAFollowMadeHere() = runTest {
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
        SportsRepository.applyAccountSetup(
            """{"follows":[{"teamKey":"loc|local team","leagueId":"football/nfl","name":"Local Team","abbr":"LOC"}],"picks":[],"hiddenLeagues":[]}""",
        )
        SportsRepository.cloudSetupLoader = {
            LiveTvCloudSetup(
                playlists = emptyList(),
                guides = emptyList(),
                sportsFollows = listOf(
                    SportsFollow(
                        teamKey = "bos|boston celtics",
                        leagueId = "basketball/nba",
                        name = "Boston Celtics",
                        abbr = "BOS",
                    ),
                ),
            )
        }

        SportsRepository.pullCloudSetup(profileId = 1)

        assertEquals(
            listOf("Boston Celtics", "Local Team"),
            SportsRepository.uiState.value.follows.map { it.name },
        )
    }

    @Test
    fun aFollowSavedByTeamIdMatchesTheSameClubInAnotherCompetition() {
        val follow = SportsFollow(
            teamKey = "liverpool|liverpool",
            leagueId = "soccer/uefa.champions",
            name = "Liverpool",
            abbr = "",
            teamId = "364",
        )
        val team = SportsTeam(
            id = "364", name = "Liverpool", short = "Liverpool", abbr = "LIV",
            logo = "", color = null, score = "", record = "", winner = false, home = true,
        )
        assertTrue(follow.matches(team, "soccer/eng.1"))
        assertFalse(follow.matches(team, "basketball/nba"))
        // An id saved by the account wins over a matching name key.
        assertFalse(follow.copy(teamId = "999", teamKey = team.key).matches(team, "soccer/eng.1"))
        // A follow saved on Windows before the id was kept still matches by name.
        assertTrue(follow.copy(teamId = "", teamKey = team.key).matches(team, "soccer/eng.1"))

        val league = SportsLeague("soccer/eng.1", "Football", "Premier League", "EPL", homeFirst = true)
        val other = team.copy(id = "999", name = "Other", short = "Other", abbr = "OTH")
        val game = SportsGame(
            id = "g1", league = league, name = "Liverpool v Other", shortName = "LIV v OTH",
            startMs = 0L, state = "pre", statusDetail = "", statusShort = "",
            home = team, away = other, broadcasts = "",
        )
        val state = SportsUiState(
            games = listOf(game),
            follows = listOf(follow),
            mode = SportsViewMode.MY_SPORTS,
        )
        assertEquals(listOf(game), state.visibleGames)
        assertEquals(
            listOf(game),
            state.copy(mode = SportsViewMode.ALL_EVENTS, followFilter = "364").visibleGames,
        )
    }

    @Test
    fun profileRefreshTracksRemoteUnfollowsWithoutLosingLocalPicks() = runTest {
        SportsStorage.loadFollows = { null }
        var stored = ""
        SportsStorage.saveFollows = { stored = it }
        SportsRepository.applyAccountSetup(
            """{"follows":[{"teamKey":"local","leagueId":"football/nfl","name":"Local","abbr":"L"}],"leagueFollows":["football/nfl"]}"""
        )
        var slot = """{"teams":[{"l":"basketball/nba","n":"Boston","a":"BOS"}],"pins":["basketball/nba"]}"""
        SportsRepository.cloudSetupLoader = {
            LiveTvCloudSetupClient.parseSetup(
                kotlinx.serialization.json.Json.parseToJsonElement("""{"sports_mine":$slot}""") as kotlinx.serialization.json.JsonObject, it
            )
        }
        SportsRepository.pullCloudSetup(1)
        assertTrue("basketball/nba|bos|boston" in stored)
        assertEquals(listOf("Boston", "Local"), SportsRepository.uiState.value.follows.map { it.name })
        slot = """{"teams":[{}],"pins":null}"""
        SportsRepository.pullCloudSetup(1)
        assertEquals(2, SportsRepository.uiState.value.follows.size)
        assertEquals(2, SportsRepository.uiState.value.leagueFollows.size)
        slot = """{"pins":[]}"""
        SportsRepository.pullCloudSetup(1)
        assertEquals(setOf("football/nfl"), SportsRepository.uiState.value.leagueFollows)
        assertEquals(2, SportsRepository.uiState.value.follows.size)
        slot = """{"teams":[]}"""
        SportsRepository.pullCloudSetup(1)
        assertEquals(listOf("Local"), SportsRepository.uiState.value.follows.map { it.name })
    }

    @Test
    fun localUnfollowSurvivesStalePullUntilAccountConfirmsRemoval() = runTest {
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
        SportsRepository.applyAccountSetup("""{"leagueFollows":["baseball/mlb"]}""")
        val ids = setOf("football/nfl", "football/cfl")
        var remote = ids
        SportsRepository.cloudSetupLoader = { LiveTvCloudSetup(emptyList(), emptyList(), emptyList(), remote) }
        SportsRepository.pullCloudSetup(1)
        SportsRepository.setLeagueFollows(ids, false)
        SportsRepository.pullCloudSetup(1)
        assertEquals(setOf("baseball/mlb"), SportsRepository.uiState.value.leagueFollows)
        remote = emptySet()
        SportsRepository.pullCloudSetup(1)
        remote = ids
        SportsRepository.pullCloudSetup(1)
        assertEquals(ids + "baseball/mlb", SportsRepository.uiState.value.leagueFollows)
    }
}

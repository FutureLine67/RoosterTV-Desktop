package com.nuvio.app.features.sports

import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import com.nuvio.app.core.sync.patchSportsSetup
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class SportsPendingSyncTest {
    private val previousLoader = SportsRepository.cloudSetupLoader
    private val previousWriter = SportsRepository.cloudSetupWriter
    private val previousOwner = SportsRepository.accountOwner
    private val previousScores = SportsRepository.scoreboardLoader
    private val previousMonth = SportsRepository.monthLoader
    private val previousTeams = SportsRepository.teamScheduleLoader
    private var stored = """{"leagueFollows":["legacy"]}"""
    private var remote = Json.parseToJsonElement("""{"sports_mine":{"pins":["baseball/mlb"],"words":["keep"]}}""").jsonObject
    private var owner = "server|owner"

    @BeforeTest fun init() {
        SportsStorage.saveFollows = { stored = it }
        SportsStorage.loadFollows = { stored }
        SportsRepository.scoreboardLoader = { _, _ -> emptyList() }
        SportsRepository.monthLoader = { _, _ -> emptyList() }
        SportsRepository.teamScheduleLoader = { _, _ -> emptyList() }
        SportsRepository.accountOwner = { owner }
        SportsRepository.cloudSetupLoader = { LiveTvCloudSetupClient.parseSetup(remote, it) }
        SportsRepository.cloudSetupWriter = { edit ->
            remote = patchSportsSetup(remote, edit)
            LiveTvCloudSetupClient.parseSetup(remote, edit.profile)
        }
        SportsRepository.ensureLoaded()
        SportsRepository.reloadForProfile()
    }
    @AfterTest fun reset() {
        SportsRepository.accountOwner = previousOwner
        SportsRepository.cloudSetupLoader = previousLoader
        SportsRepository.cloudSetupWriter = previousWriter
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
        SportsRepository.reloadForProfile()
        SportsRepository.scoreboardLoader = previousScores
        SportsRepository.monthLoader = previousMonth
        SportsRepository.teamScheduleLoader = previousTeams
    }

    private fun pending() = Json.decodeFromString<SportsPersistedState>(stored).pending

    @Test fun offlineRetryRetainsOnlyEditsAndReceivesLaterAndroidChanges() = runTest {
        SportsRepository.pullCloudSetup(1)
        assertNull(pending())
        val save = SportsRepository.cloudSetupWriter
        SportsRepository.cloudSetupWriter = { error("offline") }
        SportsRepository.setLeagueFollows(setOf("football/nfl"), true)
        SportsRepository.updatePreferences("words", listOf("keep", "new"))
        SportsRepository.pullCloudSetup(1)
        assertTrue(SportsRepository.uiState.value.syncFailed)
        assertEquals(mapOf("football/nfl" to true), pending()?.pins)
        SportsRepository.reloadForProfile()
        SportsRepository.cloudSetupWriter = save
        SportsRepository.pullCloudSetup(1)
        assertNull(pending())
        assertFalse(SportsRepository.uiState.value.syncFailed)
        assertEquals(setOf("baseball/mlb","football/nfl"), LiveTvCloudSetupClient.parseSetup(remote,1).sportsLeagues)
        assertEquals(listOf("keep","new"), LiveTvCloudSetupClient.parseSetup(remote,1).sportsPreferences["words"])
        remote = Json.parseToJsonElement("""{"sports_mine":{"pins":[],"words":["remote"]}}""").jsonObject
        SportsRepository.pullCloudSetup(1)
        assertEquals(setOf("legacy"), SportsRepository.uiState.value.leagueFollows)
        assertEquals(listOf("remote"), SportsRepository.uiState.value.preferences.words)
    }

    @Test fun aSecondClickDuringWriteIsNotLost() = runTest {
        SportsRepository.pullCloudSetup(1)
        val save = SportsRepository.cloudSetupWriter
        SportsRepository.cloudSetupWriter = { edit ->
            SportsRepository.setLeagueFollows(setOf("football/nfl"), false)
            save(edit)
        }
        SportsRepository.setLeagueFollows(setOf("football/nfl"), true)
        SportsRepository.pullCloudSetup(1)
        assertEquals(mapOf("football/nfl" to false), pending()?.pins)
        assertFalse("football/nfl" in SportsRepository.uiState.value.leagueFollows)
        SportsRepository.cloudSetupWriter = save
        SportsRepository.pullCloudSetup(1)
        assertNull(pending())
        assertEquals(setOf("baseball/mlb"), LiveTvCloudSetupClient.parseSetup(remote,1).sportsLeagues)
    }

    @Test fun signInChangeNeverReplaysAnEditToAnotherAccount() = runTest {
        val original = owner
        SportsRepository.setLeagueFollows(setOf("football/nfl"), true)
        owner = "server|another"
        SportsRepository.cloudSetupWriter = { fail("Another account received the previous account's edit") }
        SportsRepository.pullCloudSetup(1)
        assertEquals(original, pending()?.owner)
    }

    @Test fun teamPickedOnWindowsCanBeUnfollowedByAndroid() = runTest {
        val club = SportsTeam("9", "Boston", "Boston", "BOS", "", null, "", "", false, true)
        SportsRepository.toggleTeam(SportsLeague("basketball/nba", "Basketball", "NBA", "NBA"), club)
        SportsRepository.pullCloudSetup(1)
        assertEquals("9", LiveTvCloudSetupClient.parseSetup(remote,1).sportsFollows.single().teamId)
        remote = Json.parseToJsonElement("""{"sports_mine":{"teams":[]}}""").jsonObject
        SportsRepository.pullCloudSetup(1)
        assertTrue(SportsRepository.uiState.value.follows.isEmpty())
    }

    @Test fun bluesSurviveStaleResponseRestartAndConcurrentProfileSync() = runTest {
        val writer = SportsRepository.cloudSetupWriter
        remote = Json.parseToJsonElement("""{"sports_mine":{"teams":[{"l":"baseball/mlb","id":"24","n":"Cardinals","a":"STL"}]},"local_channels":{"zip":"62232"}}""").jsonObject
        SportsRepository.pullCloudSetup(1)
        SportsRepository.cloudSetupWriter = { LiveTvCloudSetupClient.parseSetup(remote, 1) }
        SportsRepository.toggleTeam(SportsLeague("hockey/nhl", "Hockey", "NHL", "NHL"),
            SportsTeam("19", "St. Louis Blues", "Blues", "STL", "", null, "", "", false, true))
        SportsRepository.pullCloudSetup(1)
        assertNotNull(pending())
        assertTrue(SportsRepository.uiState.value.syncFailed)
        SportsRepository.applyAccountSetup("""{"follows":[]}""")
        assertNotNull(pending())
        SportsRepository.reloadForProfile()
        SportsRepository.cloudSetupWriter = writer
        SportsRepository.pullCloudSetup(1)
        assertNull(pending())
        SportsRepository.reloadForProfile()
        SportsRepository.pullCloudSetup(1)
        assertEquals(setOf("19","24"), SportsRepository.uiState.value.follows.map { it.teamId }.toSet())
        assertTrue(remote["local_channels"].toString().contains("62232"))
    }
}

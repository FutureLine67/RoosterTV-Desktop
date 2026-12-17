package com.nuvio.app.features.sports

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsAccountSyncTest {
    private val json = Json { encodeDefaults = true }

    @BeforeTest
    fun noNetwork() {
        SportsRepository.scoreboardLoader = { _, _ -> emptyList() }
    }

    @AfterTest
    fun resetStorage() {
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
    }

    @Test
    fun accountPayloadAppliesAndExportsFollowsPicksAndHiddenLeagues() {
        SportsStorage.loadFollows = { null }
        SportsStorage.saveFollows = {}
        val payload = json.encodeToString(
            SportsPersistedState(
                follows = listOf(
                    SportsFollow(
                        teamKey = "haw|hawai'i",
                        leagueId = "basketball/nba",
                        name = "Hawai'i",
                        abbr = "HAW",
                    ),
                ),
                picks = listOf(
                    SportsPick(
                        gameKey = "basketball/nba|401",
                        channelKey = "p1|14050",
                        channelName = "FOX 2",
                        playlistName = "Demo IPTV",
                    ),
                ),
                hiddenLeagues = setOf("football/nfl"),
            ),
        )

        SportsRepository.applyAccountSetup(payload)

        val state = SportsRepository.uiState.value
        assertEquals(listOf("Hawai'i"), state.follows.map { it.name })
        assertEquals("FOX 2", state.picks["basketball/nba|401"]?.channelName)
        assertEquals(setOf("football/nfl"), state.hiddenLeagues)
        assertTrue(SportsRepository.isFollowing(SportsTeam(
            id = "hawaii", name = "Hawai'i", short = "Hawai'i", abbr = "HAW",
            logo = "", color = null, score = "", record = "", winner = false, home = true,
        )))

        val exported = SportsRepository.exportForSync()
        assertTrue(!exported.isNullOrBlank())
        val restored = json.decodeFromString<SportsPersistedState>(exported)
        assertEquals(listOf("Hawai'i"), restored.follows.map { it.name })
        assertEquals(setOf("football/nfl"), restored.hiddenLeagues)

        SportsRepository.applyAccountSetup("""{"follows":[],"picks":[],"hiddenLeagues":[]}""")
        assertEquals(0, SportsRepository.uiState.value.follows.size)
        assertEquals(0, SportsRepository.uiState.value.picks.size)
        assertEquals(0, SportsRepository.uiState.value.hiddenLeagues.size)
    }
}

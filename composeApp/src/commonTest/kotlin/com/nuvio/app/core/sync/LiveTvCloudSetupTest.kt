package com.nuvio.app.core.sync

import com.nuvio.app.features.iptv.IptvSourceKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveTvCloudSetupTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun readsPlaylistsGuidesAndFollowedTeamsFromTheAccountSetup() {
        val data = json.parseToJsonElement(
            """
            {
              "playlists": {"t":"str","v":"[{\"id\":\"p1\",\"name\":\"Provider\",\"xtreamServer\":\"https://panel.example\",\"xtreamUsername\":\"user\",\"xtreamPassword\":\"pass\",\"enabled\":true,\"importLive\":true,\"importVod\":true},{\"id\":\"p2\",\"name\":\"Playlist\",\"url\":\"https://example.com/list.m3u\",\"enabled\":false}]"},
              "epg_sources": {"t":"str","v":"[{\"id\":\"g1\",\"name\":\"Guide\",\"url\":\"https://example.com/guide.xml\",\"enabled\":true}]"},
              "sports_mine": {"t":"str","v":"{\"teams\":[{\"l\":\"basketball/nba\",\"id\":\"2\",\"n\":\"Boston Celtics\",\"a\":\"BOS\",\"c\":4294922263,\"logo\":\"https://example.com/bos.png\"}]}"}
            }
            """.trimIndent(),
        ).jsonObject

        val setup = LiveTvCloudSetupClient.parseSetup(data, profileId = 1)

        assertEquals(listOf("Provider", "Playlist"), setup.playlists.map { it.name })
        assertEquals(IptvSourceKind.XTREAM, setup.playlists[0].kind)
        assertEquals("https://panel.example", setup.playlists[0].server)
        assertEquals("user", setup.playlists[0].username)
        assertEquals(IptvSourceKind.M3U, setup.playlists[1].kind)
        assertEquals("https://example.com/list.m3u", setup.playlists[1].m3uUrl)
        assertTrue(!setup.playlists[1].enabled)

        assertEquals(listOf("Guide"), setup.guides.map { it.name })
        assertEquals("https://example.com/guide.xml", setup.guides.single().url)

        assertEquals(1, setup.sportsFollows.size)
        assertEquals("bos|boston celtics", setup.sportsFollows.single().teamKey)
        assertEquals("2", setup.sportsFollows.single().teamId)
        assertEquals("basketball/nba", setup.sportsFollows.single().leagueId)
        assertEquals(4294922263L, setup.sportsFollows.single().color)
    }

    @Test
    fun usesTheProfileCopyAndLeavesOutSourcesThisAppCannotPlay() {
        val data = json.parseToJsonElement(
            """
            {
              "playlists": {"t":"str","v":"[{\"id\":\"p3\",\"name\":\"Portal\",\"url\":\"https://portal.example\",\"sourceType\":\"stalker\",\"stalkerConfig\":{\"portal\":\"https://portal.example\"}}]"},
              "sports_mine": {"t":"str","v":"{\"teams\":[{\"l\":\"football/nfl\",\"id\":\"1\",\"n\":\"First profile team\",\"a\":\"ONE\"}]}"},
              "sports_mine_p2": {"t":"str","v":"{\"teams\":[{\"l\":\"football/nfl\",\"id\":\"2\",\"n\":\"Second profile team\",\"a\":\"TWO\"}]}"}
            }
            """.trimIndent(),
        ).jsonObject

        val setup = LiveTvCloudSetupClient.parseSetup(data, profileId = 2)

        assertTrue(setup.playlists.isEmpty())
        assertEquals(listOf("Second profile team"), setup.sportsFollows.map { it.name })
        assertEquals("2", setup.sportsFollows.single().teamId)
    }

    @Test
    fun anEmptyProfileListDoesNotFallBackToTheSharedList() {
        val data = json.parseToJsonElement(
            """
            {
              "sports_mine_p2": {"t":"str","v":"{\"teams\":[]}"},
              "sports_mine_all": {"t":"str","v":"{\"teams\":[{\"l\":\"football/nfl\",\"id\":\"1\",\"n\":\"Shared team\",\"a\":\"SHR\"}]}"}
            }
            """.trimIndent(),
        ).jsonObject

        val setup = LiveTvCloudSetupClient.parseSetup(data, profileId = 2)

        assertTrue(setup.sportsFollows.isEmpty())
    }
}

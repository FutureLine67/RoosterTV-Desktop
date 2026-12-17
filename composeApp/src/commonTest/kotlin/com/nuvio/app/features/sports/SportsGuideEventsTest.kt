package com.nuvio.app.features.sports

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme
import com.nuvio.app.features.iptv.IptvUiState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SportsGuideEventsTest {
    @Test
    fun aGuideEventIsListedOnceAndOffersOnlyItsVisibleSimulcasts() {
        val show = IptvProgramme(100L, 200L, "WWE Monday Night Raw", null)
        val listings = listOf(show, show.copy(title = "WWE Highlights"), show.copy(title = "Boxing Day Special"))
        val channel = IptvChannel("primary", "Guide", 1L, "Sports", null, "sports", "Sports", 1, "feed")
        val other = channel.copy(streamId = 2L)
        val hidden = channel.copy(streamId = 3L)
        val later = channel.copy(streamId = 4L, epgChannelId = "late")
        val state = IptvUiState(channels = listOf(hidden, channel, other, later),
            programmes = mapOf("feed" to listings, "late" to listOf(show.copy(startMs = 300L, stopMs = 400L))),
            hiddenChannels = setOf(hidden.key))
        val games = guideSportsEvents(state, SportsTime.isoOf(100L), 150L)
        assertEquals(2, games.size)
        val event = games.single { it.live }
        assertEquals("guide/wwe", event.league.id)
        val hits = SportsMatcher.rank(event, state.channels, state::programmesFor, 150L, state.hiddenChannels, emptySet())
        assertEquals(listOf(channel, other), hits.map { it.channel })
        assertTrue(hits.all { it.strong })
        assertTrue(guideSportsEvents(state.copy(hiddenGroups = setOf("sports")), SportsTime.isoOf(100L), 150L).isEmpty())
    }

    @Test
    fun leagueLogoPrefersDarkBackgroundAndRejectsInsecureLinks() {
        val root = Json.parseToJsonElement("""{"leagues":[{"logos":[{"href":"http://unsafe","rel":["dark"]},
            {"href":"https://normal"},{"href":"https://dark","rel":["dark"]}]}]}""") as JsonObject
        assertEquals("https://dark", SportsApi.leagueLogo(root))
    }

    @Test
    fun arrangeAndExcludeUseTheTvProfileKeysAndSurviveRefresh() {
        val team = SportsFollow("ill", "basketball/mens-college-basketball", "Illinois", "ILL", teamId = "356")
        val order = listOf("w:Joe Smith", "l:football/nfl", "t:basketball/mens-college-basketball:356")
        val prefs = SportsRowPreferences().update("order", order, true)
            .update("order", emptyList(), false).update("words", listOf("Joe Smith", "JOE-SMITH"), false)
            .update("excludedGuideTitles", listOf("WWE Raw"), true)
        assertEquals(order, sportsFollowRows(listOf(team), setOf("football/nfl"), prefs).map { it.key })
        assertEquals(listOf("Joe Smith"), prefs.words)
        val channel = IptvChannel("primary", "Guide", 1L, "Sports", null, "sports", "Sports", 1, "feed")
        val listings = listOf("WWE: Raw Live", "Joe Smith vs Jones", "Joe Smithsonian", "WWE: Rawhide")
            .map { IptvProgramme(100L, 200L, it, "Live coverage") }
        val state = IptvUiState(channels = listOf(channel), programmes = mapOf("feed" to listings))
        val events = guideSportsEvents(state, SportsTime.isoOf(100L), 150L, prefs)
        assertEquals(listOf("Joe Smith vs Jones", "WWE: Rawhide"), events.map { it.name })
        assertEquals("Joe Smith vs Jones", SportsUiState(preferences = prefs, games = events).mySportsGames.single().name)
    }

    @Test
    fun onlyRealSportsBroadcastsCountAsLive() {
        val channel = IptvChannel("primary", "Guide", 1L, "Sports", null, "sports", "Sports", 1, "feed")
        val loop = channel.copy(name = "24/7: WWE", epgChannelId = "loop", streamId = 2L)
        val titles = listOf("Precious Metal Smackdown", "WWE Wrestling 24/7", "WWE Raw Rewind", "WWE Greatest Moments",
            "AEW Collision", "All Elite Wrestling: Dynamite", "Live Boxing", "Boxing", "TNA iMPACT!", "Friday Night SmackDown")
        val state = IptvUiState(channels = listOf(channel, loop), programmes = mapOf(
            "feed" to titles.map { IptvProgramme(100L, 200L, it, null) },
            "loop" to listOf(IptvProgramme(100L, 200L, "WWE Raw", null))))
        assertEquals(listOf("AEW Collision", "All Elite Wrestling: Dynamite", "Live Boxing", "Friday Night SmackDown"),
            guideSportsEvents(state, SportsTime.isoOf(100L), 150L).map { it.name })
    }
}

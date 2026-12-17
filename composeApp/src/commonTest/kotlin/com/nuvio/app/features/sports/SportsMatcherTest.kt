package com.nuvio.app.features.sports

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SportsMatcherTest {
    private val now = 1_700_000_000_000L
    private val nba = sportsLeagues.first { it.id == "basketball/nba" }
    private val celtics = team("Boston Celtics", "Celtics", "BOS", home = true)
    private val lakers = team("Los Angeles Lakers", "Lakers", "LAL", home = false)
    private val knicks = team("New York Knicks", "Knicks", "NYK", home = false)
    private val game = game(celtics, lakers)

    @Test
    fun bothTeamsInTitleIsStrong() {
        val hits = rank("NBA: Boston Celtics vs Los Angeles Lakers")
        assertEquals(1, hits.size)
        assertEquals(SportsMatchConfidence.STRONG, hits.single().confidence)
        assertTrue(hits.single().reason.contains("both teams"))
    }

    @Test
    fun oneTeamAndLeagueIsLikely() {
        val hits = rank("NBA Basketball: Boston Celtics")
        assertEquals(SportsMatchConfidence.LIKELY, hits.single().confidence)
        assertTrue(hits.single().reason.contains("NBA"))
    }

    @Test
    fun oneTeamOnlyIsLikely() {
        val hits = rank("Boston Celtics at New York Knicks")
        assertEquals(SportsMatchConfidence.LIKELY, hits.single().confidence)
    }

    @Test
    fun channelNameOnlyIsTentative() {
        val channel = channel("Lakers TV")
        val hits = SportsMatcher.rank(
            game = game,
            channels = listOf(channel),
            programmesFor = { emptyList() },
            nowMs = now,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
        )
        assertEquals(SportsMatchConfidence.TENTATIVE, hits.single().confidence)
        assertTrue(hits.single().reason.contains("Channel name"))
    }

    @Test
    fun otherTeamsAreRejected() {
        val hits = rank("Golden State Warriors vs Miami Heat")
        assertTrue(hits.isEmpty())
    }

    @Test
    fun replayTitlesAreRejected() {
        val hits = rank("NBA Replay: Boston Celtics vs Los Angeles Lakers")
        assertTrue(hits.isEmpty())
    }

    @Test
    fun listingsOutsideTheWindowAreRejected() {
        val old = programme("Boston Celtics vs Los Angeles Lakers", now - 12 * 3_600_000L)
        val hits = SportsMatcher.rank(
            game = game,
            channels = listOf(channel("Some channel", programmes = listOf(old))),
            programmesFor = { listOf(old) },
            nowMs = now,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun hiddenChannelsAreRejected() {
        val channel = channel("Lakers TV")
        val hits = SportsMatcher.rank(
            game = game,
            channels = listOf(channel),
            programmesFor = { emptyList() },
            nowMs = now,
            hiddenChannels = setOf(channel.key),
            hiddenGroups = emptySet(),
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun leagueOwnedChannelIsNotAHitWithoutGuideEvidence() {
        val hits = SportsMatcher.rank(
            game = game,
            channels = listOf(channel("NBA TV")),
            programmesFor = { emptyList() },
            nowMs = now,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun nationalBroadcasterIsTentativeWithoutGuideEvidence() {
        val hits = SportsMatcher.rank(
            game = game,
            channels = listOf(channel("ESPN")),
            programmesFor = { emptyList() },
            nowMs = now,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
        )
        assertEquals(SportsMatchConfidence.TENTATIVE, hits.single().confidence)
    }

    @Test
    fun aManualPickIsNotCreatedByTheMatcher() {
        val hits = rank("Unrelated programme")
        assertNull(hits.firstOrNull())
    }

    private fun rank(title: String): List<SportsChannelHit> {
        val listing = programme(title, now - 3_600_000L)
        val channel = channel("Some channel", programmes = listOf(listing))
        return SportsMatcher.rank(
            game = game,
            channels = listOf(channel),
            programmesFor = { listOf(listing) },
            nowMs = now,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
        )
    }

    private fun team(name: String, short: String, abbr: String, home: Boolean) = SportsTeam(
        id = abbr,
        name = name,
        short = short,
        abbr = abbr,
        logo = "",
        color = null,
        score = "",
        record = "",
        winner = false,
        home = home,
    )

    private fun game(home: SportsTeam, away: SportsTeam) = SportsGame(
        id = "401",
        league = nba,
        name = "${away.name} vs ${home.name}",
        shortName = "${away.abbr} vs ${home.abbr}",
        startMs = now,
        state = "pre",
        statusDetail = "",
        statusShort = "",
        home = home,
        away = away,
        broadcasts = "ESPN, NBA TV",
    )

    private fun programme(title: String, startMs: Long): IptvProgramme = IptvProgramme(
        startMs = startMs,
        stopMs = startMs + 3 * 3_600_000L,
        title = title,
        description = null,
    )

    private fun channel(name: String, programmes: List<IptvProgramme> = emptyList()): IptvChannel =
        IptvChannel(
            playlistId = "p1",
            playlistName = "Test playlist",
            streamId = 1,
            name = name,
            logo = null,
            groupId = "g1",
            groupName = "Sports",
            number = 1,
            epgChannelId = if (programmes.isEmpty()) null else "epg1",
            directUrl = null,
        )

    @Test fun channelLimitMatchesAndroidTvAndDoesNotCountHiddenChannels() {
        val listing = programme("NBA: Boston Celtics vs Los Angeles Lakers", now - 3600000L)
        val channels = (1L..43L).map { channel("Feed $it", listOf(listing)).copy(streamId = it) }
        val hits = SportsMatcher.rank(game, channels, { listOf(listing) }, now, setOf(channels.first().key), emptySet())
        assertEquals(40, hits.size)
        assertTrue(hits.none { it.channel == channels.first() })
    }

    @Test fun liveGameRejectsLoopChannelsOtherOpponentsAndExpiredAirings() {
        val listing = programme("Lakers vs Celtics", now - 3600000L)
        val channels = listOf("24/7: Sanford and Son", "NBA 1 Lakers vs Knicks", "Arena", "Live feed")
            .mapIndexed { i, name -> channel(name).copy(streamId = i.toLong()) }
        val hits = SportsMatcher.rank(game.copy(state = "in"), channels, {
            when (it.name) {
                "Arena" -> listOf(listing.copy(stopMs = now))
                "NBA 1 Lakers vs Knicks" -> emptyList()
                else -> listOf(listing)
            }
        }, now, emptySet(), emptySet())
        assertEquals(listOf("Live feed"), hits.map { it.channel.name })
    }

    @Test fun hockeyUsesLeagueOrderAndPeriodClock() {
        val sharks = game.copy(league = sportsLeagues.first { it.id == "hockey/nhl" }, state = "in",
            statusShort = "10:00 - 3rd")
        val other = sharks.copy(league = sportsLeagues.first { it.id == "hockeytech/ahl" }, startMs = now - 1000)
        val state = SportsUiState(mode = SportsViewMode.ALL_EVENTS, selectedSport = "Hockey",
            games = listOf(other, sharks), leagueFollows = setOf(other.league.id, sharks.league.id))
        assertEquals(listOf("NHL", "AHL"), state.leaguesForSport().take(2).map { it.short })
        assertEquals(sharks, state.eventSections().first().second.first())
        assertEquals("3rd · 10:00", sharks.liveClock())
        assertEquals(5f / 6f, sharks.progress(now))
    }

    @Test fun liveMatchesPreferBothTeamsAndLimitNetworkBackups() {
        val channels = (listOf("NBA: Lakers vs Celtics", "Lakers", "ESPN South") +
            (1..15).map { "ESPN $it" }).mapIndexed { index, name -> channel(name).copy(streamId = index.toLong()) }
        val hits = SportsMatcher.rank(game.copy(state = "in"), channels, {
            if (it.name == "ESPN South") listOf(programme("Cooking", now)) else emptyList()
        }, now, emptySet(), emptySet())
        assertTrue(hits.first().strong)
        assertEquals("NBA: Lakers vs Celtics", hits.first().channel.name)
        assertEquals(9, hits.size)
        assertTrue(hits.none { it.channel.name in setOf("Lakers", "ESPN South") })
    }
}

package com.nuvio.app.features.calendar.events

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme
import com.nuvio.app.features.sports.SportsGame
import com.nuvio.app.features.sports.sportsLeagues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CalendarEntriesTest {
    private val start = 1_700_000_000_000L
    private val day = "day${start / 86_400_000L}"
    private val dayOf: (Long) -> String = { ms -> "day${ms / 86_400_000L}" }

    @Test
    fun sameShowOnTwoChannelsBecomesOneEntry() {
        val listings = listOf(
            IptvProgramme(start, start + 3_600_000L, "Evening News", null),
        )
        val channels = listOf(
            channel(1, "News One", "epg-a"),
            channel(2, "News Two", "epg-b"),
        )
        val entries = buildCalendarEntries(
            day = day,
            nowMs = start + 60_000L,
            games = emptyList(),
            channels = channels,
            programmes = mapOf("epg-a" to listings, "epg-b" to listings),
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
            dayOf = dayOf,
        )
        val show = entries.single()
        assertEquals(CalendarKind.SHOW, show.kind)
        assertEquals(2, show.channelCount)
        assertTrue(show.live)
    }

    @Test
    fun hiddenChannelsAreLeftOut() {
        val listings = listOf(
            IptvProgramme(start, start + 3_600_000L, "Evening News", null),
        )
        val hidden = channel(1, "News One", "epg-a")
        val entries = buildCalendarEntries(
            day = day,
            nowMs = start,
            games = emptyList(),
            channels = listOf(hidden),
            programmes = mapOf("epg-a" to listings),
            hiddenChannels = setOf(hidden.key),
            hiddenGroups = emptySet(),
            dayOf = dayOf,
        )
        assertTrue(entries.isEmpty())
    }

    @Test
    fun gamesAreMergedWithShows() {
        val league = sportsLeagues.first()
        val game = SportsGame(
            id = "1",
            league = league,
            name = "A vs B",
            shortName = "A vs B",
            startMs = start + 3_600_000L,
            state = "pre",
            statusDetail = "",
            statusShort = "",
            home = null,
            away = null,
            broadcasts = "ESPN",
        )
        val entries = buildCalendarEntries(
            day = day,
            nowMs = start,
            games = listOf(game),
            channels = emptyList(),
            programmes = emptyMap(),
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
            dayOf = dayOf,
        )
        assertEquals(1, entries.size)
        assertEquals(CalendarKind.SPORTS, entries.single().kind)
        assertEquals("1", entries.single().gameId)
    }

    @Test
    fun otherDaysAreLeftOutInGuide() {
        val listings = listOf(
            IptvProgramme(start + 2 * 86_400_000L, start + 2 * 86_400_000L + 3_600_000L, "Old Show", null),
        )
        val entries = buildCalendarEntries(
            day = day,
            nowMs = start,
            games = emptyList(),
            channels = listOf(channel(1, "News One", "epg-a")),
            programmes = mapOf("epg-a" to listings),
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
            dayOf = dayOf,
        )
        assertTrue(entries.isEmpty())
    }

    @Test
    fun sportsCalendarKeepsEventsAcrossDays() {
        val league = sportsLeagues.first()
        fun game(id: String, startMs: Long) = SportsGame(
            id = id,
            league = league,
            name = "A vs B",
            shortName = "A vs B",
            startMs = startMs,
            state = "pre",
            statusDetail = "",
            statusShort = "",
            home = null,
            away = null,
            broadcasts = "",
        )
        val entries = sportsCalendarEntries(
            games = listOf(
                game("today", start + 3_600_000L),
                game("next-week", start + 7 * 86_400_000L),
            ),
            nowMs = start,
        )
        assertEquals(listOf("today", "next-week"), entries.map { it.gameId })
    }

    @Test
    fun gamesSurviveTheShowCap() {
        val league = sportsLeagues.first()
        val channels = (1..600).map { i -> channel(i.toLong(), "Channel $i", "epg-$i") }
        val programmes = channels.associate { ch ->
            ch.epgChannelId.orEmpty() to listOf(
                IptvProgramme(start, start + 3_600_000L, "Show ${ch.streamId}", null),
            )
        }
        val game = SportsGame(
            id = "cap-game",
            league = league,
            name = "A vs B",
            shortName = "A vs B",
            startMs = start + 3_600_000L,
            state = "pre",
            statusDetail = "",
            statusShort = "",
            home = null,
            away = null,
            broadcasts = "",
        )
        val entries = buildCalendarEntries(
            day = day,
            nowMs = start,
            games = listOf(game),
            channels = channels,
            programmes = programmes,
            hiddenChannels = emptySet(),
            hiddenGroups = emptySet(),
            dayOf = dayOf,
            limit = 5,
        )
        assertEquals(5, entries.size)
        assertTrue(entries.any { it.kind == CalendarKind.SPORTS })
    }

    private fun channel(id: Long, name: String, epg: String) = IptvChannel(
        playlistId = "p1",
        playlistName = "Test playlist",
        streamId = id,
        name = name,
        logo = null,
        groupId = "g1",
        groupName = "News",
        number = id.toInt(),
        epgChannelId = epg,
        directUrl = null,
    )
}

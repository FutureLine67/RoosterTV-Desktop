package com.nuvio.app.features.calendar.events

import com.nuvio.app.core.sync.patchCalendarFollows
import com.nuvio.app.core.sync.readCalendarFollows
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.sports.parseIsoUtcMs
import kotlinx.serialization.json.*
import kotlin.test.*

class CalendarBellsTest {
    private val title = CalendarFollow("tt009", "series", "Series", "poster", "backdrop", "tt009", 78L)
    private val now = parseIsoUtcMs("2026-12-16T12:00:00Z")

    @Test fun followsMergeWithLiveTvAndUnhideOnlyTheSelectedTitle() {
        val old = Json.parseToJsonElement("""{
            "calendar_follows":[{"id":"other","type":"series","name":"other"}],
            "calendar_follows_p2":{"t":"str","v":"[{\"id\":\"air|1|2\",\"type\":\"airing\",\"start\":123}]"},
            "calendar_hidden_shows_p2":[{"id":"tt009"},{"id":"keep"}],
            "playlists":"original",
            "sports_mine":{"pins":["football/nfl"]}
        }""").jsonObject
        val enabled = patchCalendarFollows(old, 2, mapOf(title.id to title))
        assertEquals(listOf(title), readCalendarFollows(enabled, 2))
        assertEquals(old["calendar_follows"], enabled["calendar_follows"])
        assertEquals(old["playlists"], enabled["playlists"])
        assertEquals(old["sports_mine"], enabled["sports_mine"])
        assertEquals("keep", enabled.getValue("calendar_hidden_shows_p2").jsonArray.single().jsonObject["id"]?.jsonPrimitive?.content)
        assertEquals(enabled, patchCalendarFollows(enabled, 2, mapOf(title.id to title)))
        val disabled = patchCalendarFollows(enabled, 2, mapOf(title.id to null))
        assertTrue(readCalendarFollows(disabled, 2).isEmpty())
        assertEquals(old.getValue("calendar_follows_p2"), disabled.getValue("calendar_follows_p2"))
    }

    @Test fun futureAndAiredEpisodesReachHomeByExactPlaybackId() {
        val meta = MetaDetails(title.id, "series", title.name, videos = listOf(
            MetaVideo("tt009:1:1", "Pilot", "2026-12-15", season = 1, episode = 1),
            MetaVideo("tt009:1:2", "Second", "2026-12-17", season = 1, episode = 2),
            MetaVideo("tt009:1:3", "Undated", null, season = 1, episode = 3)))
        val rows = CalendarReleasesRepository.releasesOf(meta, now)
        assertEquals(2, rows.size)
        val recent = bellHomeReleases(rows, now, true, emptySet()) { false }.getValue(title.id).second
        assertTrue(recent.isReleaseAlert)
        assertEquals("tt009:1:1", recent.videoId)
        assertEquals(0, recent.resumePositionMs)
        val upcoming = bellHomeReleases(rows, now, true, emptySet()) { it.episode == 1 }.getValue(title.id).second
        assertEquals("tt009:1:2", upcoming.videoId)
        assertFalse(upcoming.isReleaseAlert)
        assertEquals(2, upcoming.episodeNumber)
        assertTrue(bellHomeReleases(rows, now, false, emptySet()) { it.episode == 1 }.isEmpty())
        assertTrue(bellHomeReleases(rows, now, true, setOf(title.id)) { false }.isEmpty())
    }

    @Test fun movieReleaseNeedsAnActualDate() {
        val movie = MetaDetails("tt777", "movie", "Film", releaseInfo = "2026-12-17")
        val rows = CalendarReleasesRepository.releasesOf(movie, now)
        assertEquals("tt777", bellHomeReleases(rows, now, true, emptySet()) { false }.getValue("tt777").second.videoId)
        assertTrue(CalendarReleasesRepository.releasesOf(movie.copy(releaseInfo = "2026"), now).isEmpty())
    }

    @Test fun offlineChangesRetainLatestChoiceAndNeverQueueGuestActions() {
        val state = BellSnapshot(1, "account").change(title, true).change(title, false)
        val restored = Json.decodeFromString(BellSnapshot.serializer(), Json.encodeToString(BellSnapshot.serializer(), state))
        assertTrue(restored.titles.isEmpty())
        assertTrue(title.id in restored.pending)
        assertNull(restored.pending[title.id])
        assertTrue(BellSnapshot(1).change(title, true).pending.isEmpty())
    }
}

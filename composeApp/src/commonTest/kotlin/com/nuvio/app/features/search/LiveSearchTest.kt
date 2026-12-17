package com.nuvio.app.features.search

import com.nuvio.app.features.iptv.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveSearchTest {
    private val state = IptvUiState(playlists = listOf(IptvPlaylist("p", "Main"),
        IptvPlaylist("disabled", "Other", enabled = false), IptvPlaylist("movies", "VOD", importLive = false)))
    private fun channel(id: Int, name: String) = IptvChannel("p", "Main", id.toLong(), name, null,
        "all", "All", id, "epg$id")

    @Test
    fun exactNamesThenQualityThenPrefixAndWord() {
        val channels = listOf("Sports TNT", "TNT Sports", "TNT Backup", "US: TNT HD", "US | TNT 4K",
            "TNT SD", "TNT", "TNT FHD").mapIndexed(::channel)
        val results = searchLiveTv(state.copy(channels = channels + channels.last()), " tNt ", 0)
        assertEquals(listOf(4, 7, 3, 6, 5, 2, 1, 0), results.map { it.channel.number })
    }

    @Test
    fun numberAndGuideAcrossSourcesExcludeHiddenAndDisabled() {
        val c = channel(22, "Local News")
        val channels = listOf(c, c.copy(playlistId = "disabled"), c.copy(playlistId = "movies"),
            c.copy(groupId = "hidden", streamId = 33), c.copy(streamId = 34))
        val ui = state.copy(channels = channels, hiddenGroups = setOf("hidden"), hiddenChannels = setOf("p|34"),
            selectedGroupId = IptvGroup.FAVORITES, selectedPlaylistId = "disabled",
            programmes = mapOf("epg22" to listOf(IptvProgramme(0, 20, "City", null))))
        for (q in listOf("22", "City", "local")) {
            assertEquals(c, searchLiveTv(ui, q, 10).single().channel)
        }
    }

    @Test
    fun guideSixHourBoundaryAndCurrentProgrammePrecedence() {
        val end = 10L + 6 * 3600000
        fun show(start: Long, stop: Long) = IptvProgramme(start, stop, "Cup", null)
        val ui = state.copy(channels = (1..5).map { channel(it, if (it == 5) "Cup" else "News") },
            programmes = mapOf(
                "epg1" to listOf(show(0, 10)), "epg2" to listOf(show(end, end + 10)),
                "epg3" to listOf(show(end - 1, end)), "epg4" to listOf(show(40, 50), show(10, 30)),
                "epg5" to listOf(show(25, 30)),
            ))
        val results = searchLiveTv(ui, "cup", 10)
        assertEquals(listOf(5, 3, 4), results.map { it.channel.number })
        assertEquals(listOf(null, end - 1, 10L), results.map { it.program?.startMs })
    }

    @Test
    fun removeGuideTagsButRetainWordsWithinTheActualTitle() {
        val hit = LiveSearchHit(channel(1, "Sports"), IptvProgramme(0, 1, "Live: Saturday Night Live \u1D38\u1D35\u2C7D\u1D31", null))
        assertEquals("Saturday Night Live", hit.displayTitle())
    }

    @Test
    fun shortQueriesAndCap() {
        val ui = state.copy(channels = (1..201).map { channel(it, "Sports") })
        assertTrue(searchLiveTv(ui, "s ", 0).isEmpty())
        assertEquals(200, searchLiveTv(ui, "sports", 0).size)
    }
}

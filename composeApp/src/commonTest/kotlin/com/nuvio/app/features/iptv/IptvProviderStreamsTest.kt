package com.nuvio.app.features.iptv

import com.nuvio.app.core.sync.vodTicketQuery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvProviderStreamsTest {
    @Test
    fun nativePlaybackUsesTheSignedAccountRedirect() {
        assertEquals(
            "https://example.com/functions/v1/livetv-cloud/v1/stream?ticket=abc%26x%3D1",
            com.nuvio.app.core.sync.vodPlayerUrl("https://example.com", "abc&x=1"),
        )
    }

    @Test
    fun ticketRequestEncodesPlaylistAndUsesOnlyVodKinds() {
        val query = ::vodTicketQuery
        assertEquals("playlistId=a%26b&kind=series&id=17&ext=mkv", query("a&b", "series", 17, "MKV"))
        assertNull(query("p", "live", 17, "ts"))
        assertNull(query("p", "movie", 0, "mp4"))
    }
    @Test
    fun m3uKeepsCommasInNamesAndOmitsDisabledVod() {
        val playlist = IptvPlaylist("provider", "Provider", kind = IptvSourceKind.M3U, importVod = false)
        val result = IptvApi.parseM3u(
            playlist,
            """
            #EXTM3U
            #EXTINF:-1 group-title="News, Local",News, Today
            https://example.test/live/1.ts
            #EXTINF:-1,Movie
            https://example.test/movie/1.mp4
            """.trimIndent(),
        )
        assertEquals("News, Today", result.channels.single().name)
        assertEquals("News, Local", result.channels.single().groupName)
        assertTrue(result.vodItems.isEmpty())
    }

    @Test
    fun normalizedTitleAllowsProviderTagsButRejectsSequelsAndRemakes() {
        assertTrue(matchesProviderVodTitle("Dune", 2021, "4K - Dune (2021)"))
        assertFalse(matchesProviderVodTitle("Dune", 2021, "Dune: Part Two (2024)"))
        assertFalse(matchesProviderVodTitle("Dune", 2021, "Dune (1984)"))
    }

    @Test
    fun everyPlaylistKeepsItsBestQuality() {
        val best = bestProviderVodItems(
            listOf(
                vod("a", 1, "Dune (2021)"),
                vod("a", 2, "4K - Dune (2021)"),
                vod("b", 3, "Dune (2021) 1080p"),
            ),
        )

        assertEquals(2, best.size)
        assertEquals(2L, best.first { it.playlistId == "a" }.id)
        assertEquals(3L, best.first { it.playlistId == "b" }.id)
    }

    @Test
    fun sourceSubtitleShowsTitleYearAndEpisode() {
        val movie = vod("a", 1, "Dune", year = "2021")
        assertEquals("Dune • (2021)", providerVodSubtitle(movie, null, null))

        val series = vod("a", 2, "Arrow", year = "2012", kind = IptvVodKind.SERIES)
        assertEquals(
            "Arrow • (2012) • S1 E2 • Honor Thy Father",
            providerVodSubtitle(series, 1, 2, "Honor Thy Father"),
        )

        val m3u = vod("a", 3, "Arrow S01E02", year = "2012", kind = IptvVodKind.SERIES)
        assertEquals("Arrow S01E02 • (2012)", providerVodSubtitle(m3u, 1, 2))
    }

    @Test
    fun qualityNamesAreReadable() {
        assertEquals("4K", providerVodQuality("4K - Dune"))
        assertEquals("1080p", providerVodQuality("FHD - Dune"))
        assertEquals("1080p", providerVodQuality("Dune 1080p"))
        assertEquals("HD", providerVodQuality("HD | Dune"))
        assertNull(providerVodQuality("Dune"))
    }

    @Test
    fun categoriesAreScopedToTheirPlaylistAndMissingOnesAreAllowed() {
        val categories = mapOf(
            "a|1" to category("a", "1", "Movies"),
            "b|1" to category("b", "1", "Adult"),
        )

        assertTrue(providerVodCategoryAllowed(categories, vod("a", 1, "Dune").copy(categoryId = "1")))
        assertFalse(providerVodCategoryAllowed(categories, vod("b", 1, "Dune").copy(categoryId = "1")))
        assertTrue(providerVodCategoryAllowed(categories, vod("c", 1, "Dune").copy(categoryId = "1")))
    }

    @Test
    fun directXtreamLinksUseTheProviderMovieAndEpisodePaths() {
        val playlist = IptvPlaylist(
            id = "p",
            name = "Provider",
            server = "https://provider.test/",
            username = "user",
            password = "pass",
        )
        val movie = vod("p", 42, "Dune").copy(containerExtension = "mkv")
        assertEquals(
            "https://provider.test/movie/user/pass/42.mkv",
            providerDirectUrl(playlist, movie, IptvVodKind.MOVIE, null),
        )

        val series = vod("p", 7, "Arrow", kind = IptvVodKind.SERIES)
        val episode = IptvEpisode(
            id = 99,
            season = 1,
            episode = 2,
            title = "Honor",
            containerExtension = "mp4",
        )
        assertEquals(
            "https://provider.test/series/user/pass/99.mp4",
            providerDirectUrl(playlist, series, IptvVodKind.SERIES, episode),
        )
        assertNull(providerDirectUrl(playlist, series, IptvVodKind.SERIES, null))

        val m3u = IptvPlaylist(id = "m", name = "M3U", kind = IptvSourceKind.M3U)
        val m3uItem = vod("m", 1, "Dune").copy(directUrl = "https://example.test/movie.mp4")
        assertEquals(
            "https://example.test/movie.mp4",
            providerDirectUrl(m3u, m3uItem, IptvVodKind.MOVIE, null),
        )
    }

    private fun category(playlist: String, id: String, name: String) = IptvVodCategory(
        id = id,
        name = name,
        kind = IptvVodKind.MOVIE,
        playlistId = playlist,
        playlistName = "playlist-$playlist",
    )

    private fun vod(
        playlist: String,
        id: Long,
        name: String,
        year: String? = null,
        kind: IptvVodKind = IptvVodKind.MOVIE,
    ) = IptvVodItem(
        playlistId = playlist,
        playlistName = "playlist-$playlist",
        categoryId = "category",
        kind = kind,
        id = id,
        name = name,
        logo = null,
        year = year,
    )
}

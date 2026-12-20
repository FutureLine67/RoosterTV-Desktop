package com.nuvio.app.features.iptv

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class VodResumeTest {
    private val series = IptvVodItem("list", "Provider", "3", IptvVodKind.SERIES, 55, "4K: 1899 (2022)", "cover")
    private val parent = "iptv:${series.key}"
    private val entry = ContinueWatchingItem(parent, "series", "$parent:1:2", series.name, "", null,
        logo = "cover", resumePositionMs = 1200, durationMs = 60000, progressFraction = .02f)
    private val preview = MetaPreview("tt1234567", "series", "1899", releaseInfo = "2022")
    private val video = MetaVideo("catalog:1:2", "The Boy", season = 1, episode = 2, thumbnail = "still")
    private val meta = MetaDetails(preview.id, "series", preview.name, logo = "logo", background = "art", videos = listOf(video))

    @Test fun oldProgressShowsEpisodeAndArtworkWithoutChangingProviderIdentity() {
        val fixed = entry.withProviderArtwork(series, preview, meta)
        assertEquals("1899", fixed.title)
        assertEquals("still", fixed.imageUrl)
        assertEquals("The Boy", fixed.episodeTitle)
        assertEquals("logo", fixed.logo)
        assertEquals("art", fixed.background)
        assertEquals("cover", fixed.poster)
        assertEquals(entry.videoId, fixed.videoId)
        assertEquals(entry.parentMetaId, fixed.parentMetaId)
        assertEquals(1200L, fixed.resumePositionMs)
        assertEquals(1 to 2, fixed.providerEpisode())
        assertNull(entry.withProviderArtwork(series, null, null).logo)
    }

    @Test fun chooserUsesOnlyMatchingCatalogEpisode() {
        val stream = assertNotNull(entry.forCatalog(series, preview, meta))
        assertEquals(preview.id, stream.parentMetaId)
        assertEquals(video.id, stream.videoId)
        assertEquals(entry.resumePositionMs, stream.resumePositionMs)
        assertNull(entry.forCatalog(series, preview, meta.copy(videos = listOf(video.copy(episode = 3)))))
        assertNull(entry.forCatalog(series, preview.copy(name = "Other"), meta))
        assertNull(entry.copy(videoId = "unrelated:1:2").forCatalog(series, preview, meta))
    }

    @Test fun directResumeRequiresTheOriginalPlaylistAndEpisode() = runTest {
        val other = series.copy(playlistId = "other")
        val state = IptvUiState(vodItems = listOf(other, series))
        val episode = IptvEpisode(91, 1, 2, "The Boy", "mkv")
        val resolved = entry.resolveProvider(state) {
            assertSame(series, it)
            listOf(IptvSeason(1, listOf(episode.copy(episode = 1), episode)))
        }
        assertSame(episode, resolved?.episode)
        assertNull(entry.resolveProvider(state.copy(vodItems = listOf(other))) { error("wrong provider") })
        assertNull(entry.resolveProvider(state) { listOf(IptvSeason(1, listOf(episode.copy(episode = 1)))) })
    }

    @Test fun androidTvResumeUsesTheSyncedPlaylistAndEpisode() = runTest {
        val key = "nuviovod:series:list:55"
        val saved = entry.copy(parentMetaId = key, videoId = "$key:1:2", title = "$key:1:2")
        val other = series.copy(playlistId = "other")
        val state = IptvUiState(
            vodItems = listOf(other, series),
            playlists = listOf(IptvPlaylist("list", "Provider"), IptvPlaylist("other", "Other")),
        )
        val episode = IptvEpisode(91, 1, 2, "The Boy", "mkv")
        assertTrue(saved.providerProgress)
        assertEquals("On Demand", saved.withProviderArtwork(null, null, null).title)
        assertEquals("1899", saved.withProviderArtwork(series, preview, meta).title)
        val resolved = saved.resolveProvider(state) {
            assertSame(series, it)
            listOf(IptvSeason(1, listOf(episode)))
        }
        assertSame(episode, resolved?.episode)
        assertNull(saved.resolveProvider(state.copy(playlists = listOf(IptvPlaylist("list", "Provider", enabled = false)))) {
            error("disabled playlist")
        })
        assertNull(saved.resolveProvider(state.copy(vodItems = listOf(other))) { error("wrong playlist") })
    }

    @Test fun duplicateCatalogEpisodeOnlyReplacesLegacyTileWhenItPreservesResumeProgress() {
        val key = "nuviovod:series:list:55"
        val saved = entry.copy(parentMetaId = key, videoId = "$key:1:2", title = key)
        val enriched = saved.withProviderArtwork(series, preview, meta)
        val canonical = assertNotNull(saved.forCatalog(series, preview, meta))
        val resolved = mapOf(saved.videoId to VodProgressDisplay(enriched, canonical))
        assertEquals(listOf(canonical), displayVodProgress(listOf(saved, canonical), resolved))
        val earlier = canonical.copy(resumePositionMs = 600, progressFraction = .01f)
        assertEquals(listOf(enriched, earlier), displayVodProgress(listOf(saved, earlier), resolved))
        val differentEpisode = canonical.copy(episodeNumber = 3)
        assertEquals(listOf(enriched, differentEpisode), displayVodProgress(listOf(saved, differentEpisode), resolved))
    }

    @Test fun movieDoesNotFetchEpisodes() = runTest {
        val movie = series.copy(kind = IptvVodKind.MOVIE)
        val key = "iptv:${movie.key}"
        val saved = entry.copy(parentMetaId = key, parentMetaType = "movie", videoId = key)
        val found = saved.resolveProvider(IptvUiState(vodItems = listOf(movie))) { error("not a series") }
        assertSame(movie, found?.item)
        assertNull(found?.episode)
        assertNull(saved.providerEpisode())
    }

    @Test fun newMatchesSyncWithCatalogIdsAndKeepTheSelectedSource() {
        val launch = com.nuvio.app.features.player.PlayerLaunch(
            profileId = 1, title = "1899", sourceUrl = "https://example.invalid/episode",
            streamTitle = "4K", providerName = "Original", parentMetaId = parent, parentMetaType = "series",
            contentType = "iptv", seasonNumber = 1, episodeNumber = 2, videoId = entry.videoId)
        val matched = launch.withCatalogIdentity(series, preview, meta)
        assertEquals("series", matched.contentType)
        assertEquals(preview.id, matched.parentMetaId)
        assertEquals(video.id, matched.videoId)
        assertEquals(launch.sourceUrl, matched.sourceUrl)
        assertSame(launch, launch.withCatalogIdentity(series, preview, meta.copy(videos = emptyList())))
        assertSame(launch, launch.withCatalogIdentity(series, preview.copy(releaseInfo = "2002"), meta))
    }

    @Test fun remoteMovieWithOnlyIptvTypeStillFindsTheOriginalPlaylist() = runTest {
        val movie = series.copy(kind = IptvVodKind.MOVIE)
        val key = "iptv:${movie.key}"
        val remote = entry.copy(parentMetaId = key, parentMetaType = "iptv", videoId = key)
        val item = remote.resolveProvider(IptvUiState(vodItems = listOf(movie))) { error("not a series") }
        assertSame(movie, item?.item)
        assertEquals("movie", remote.withProviderArtwork(movie, null, null).parentMetaType)
    }
}

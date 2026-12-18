package com.nuvio.app.features.details

import com.nuvio.app.features.home.MetaPreview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.iptv.IptvApi
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.IptvVodKind
import com.nuvio.app.features.iptv.IptvVodSource
import com.nuvio.app.features.iptv.OnDemandStreams
import com.nuvio.app.features.iptv.providerDirectUrl
import com.nuvio.app.features.iptv.providerVodCategoryAllowed
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal fun restrictedIptvScope(): List<Any?> {
    IptvRepository.ensureLoaded()
    val state = IptvRepository.uiState.value
    return listOf(state.playlists, state.vodItems, state.vodCategories, state.hiddenGroups)
}

@Composable
internal fun observeRestrictedIptvScope(): List<Any?> {
    val state by IptvRepository.uiState.collectAsStateWithLifecycle()
    return listOf(state.playlists, state.vodItems, state.vodCategories, state.hiddenGroups)
}

internal suspend fun restrictedIptvDetails(type: String, id: String, hint: MetaPreview? = null): List<MetaDetails> {
    IptvRepository.ensureLoaded()
    val state = IptvRepository.uiState.value
    val playlists = state.playlists.filter { it.enabled && it.importVod }.associateBy { it.id }
    if (playlists.isEmpty()) return emptyList()
    val kind = if (type == "movie") IptvVodKind.MOVIE else IptvVodKind.SERIES
    val categories = state.vodCategories.associateBy { "${it.playlistId}|${it.id}" }
    val direct = id.removePrefix("iptv:").takeIf { id.startsWith("iptv:") }
    val allowed = state.vodItems.filter { item ->
        item.source == IptvVodSource.PROVIDER && item.kind == kind && item.playlistId in playlists &&
            providerVodCategoryAllowed(categories, item)
    }
    if (allowed.isEmpty()) return emptyList()
    val identity = MetaDetails(id, type, hint?.name.orEmpty(), releaseInfo = hint?.releaseInfo)
    var candidates = allowed.filter { item ->
        if (direct != null) item.key == direct else OnDemandStreams.matches(identity, item)
    }
    if (candidates.isEmpty() && direct == null) {
        // Metadata only identifies this requested title within configured provider inventory.
        val lookup = withTimeoutOrNull(8_000) {
            val tmdbId = TmdbService.ensureTmdbId(id, type) ?: return@withTimeoutOrNull null
            TmdbMetadataService.fetchStandaloneMeta(type, "tmdb:$tmdbId", TmdbSettingsRepository.snapshot())
        }
        if (lookup != null) candidates = allowed.filter { OnDemandStreams.matches(lookup, it) }
    }
    return candidates.mapNotNull { item ->
        val playlist = playlists.getValue(item.playlistId)
        try {
            val info = if (playlist.isXtream) {
                if (kind == IptvVodKind.SERIES) IptvApi.seriesInfo(playlist, item.id) else IptvApi.movieInfo(playlist, item.id)
            } else null
            val episodes = info?.seasons.orEmpty().flatMap { it.episodes }
            val videos = if (kind == IptvVodKind.MOVIE) {
                if (providerDirectUrl(playlist, item, kind, null).isNullOrBlank()) return@mapNotNull null
                emptyList()
            } else episodes.filter { !providerDirectUrl(playlist, item, kind, it).isNullOrBlank() }.map {
                MetaVideo("$id:${it.season}:${it.episode}", it.title, season = it.season, episode = it.episode)
            }
            if (kind == IptvVodKind.SERIES && videos.isEmpty()) return@mapNotNull null
            MetaDetails(id, type, item.name, poster = item.logo, background = item.backdrop ?: item.logo,
                description = info?.plot ?: item.description, releaseInfo = info?.releaseDate ?: item.year, videos = videos)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
    }
}

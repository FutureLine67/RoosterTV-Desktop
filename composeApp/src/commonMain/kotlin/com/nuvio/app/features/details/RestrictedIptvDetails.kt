package com.nuvio.app.features.details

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

internal suspend fun restrictedIptvDetails(type: String, id: String): List<MetaDetails> {
    IptvRepository.ensureLoaded()
    val state = IptvRepository.uiState.value
    val playlists = state.playlists.filter { it.enabled && it.importVod }.associateBy { it.id }
    if (playlists.isEmpty()) return emptyList()
    val kind = if (type == "movie") IptvVodKind.MOVIE else IptvVodKind.SERIES
    val categories = state.vodCategories.associateBy { "${it.playlistId}|${it.id}" }
    val direct = id.removePrefix("iptv:").takeIf { id.startsWith("iptv:") }
    // Metadata is used only to match this requested id against configured providers.
    // Its catalog, episode list, and recommendations are never displayed here.
    val lookup = if (direct == null) withTimeoutOrNull(8_000) {
        TmdbMetadataService.fetchStandaloneMeta(type, id, TmdbSettingsRepository.snapshot())
    } else null
    val candidates = state.vodItems.filter { item ->
        item.source == IptvVodSource.PROVIDER && item.kind == kind && item.playlistId in playlists &&
            providerVodCategoryAllowed(categories, item) &&
            (if (direct != null) item.key == direct else lookup?.let { OnDemandStreams.matches(it, item) } == true)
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

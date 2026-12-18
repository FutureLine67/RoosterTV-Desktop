package com.nuvio.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.iptvProviderSource
import com.nuvio.app.features.iptv.providerProgress
import com.nuvio.app.features.iptv.resumeProvider
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlinx.coroutines.CancellationException

@Composable
internal fun playableProgress(items: List<ContinueWatchingItem>, profileId: Int): List<ContinueWatchingItem> {
    if (!AppFeaturePolicy.sourceLibraryOnly || items.isEmpty()) return items
    ServerRepository.ensureLoaded()
    DownloadsRepository.ensureLoaded()
    val servers by ServerRepository.uiState.collectAsStateWithLifecycle()
    val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val vod by IptvRepository.uiState.collectAsStateWithLifecycle()
    return key(profileId, items, servers.connections, servers.revision, downloads.completedItems, vod.playlists, vod.vodItems, vod.vodCategories) {
        val playable by produceState(emptyList<ContinueWatchingItem>()) {
            value = items.filter { item ->
                try {
                    item.hasPlaybackSource()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
            }
        }
        playable
    }
}

private suspend fun ContinueWatchingItem.hasPlaybackSource(): Boolean {
    if (DownloadsRepository.findPlayableDownload(parentMetaId, seasonNumber, episodeNumber, videoId) != null) return true
    if (ServerStreams.sources(parentMetaType, videoId, seasonNumber, episodeNumber).any { it.load().streams.isNotEmpty() }) return true
    if (providerProgress) return !parentMetaId.startsWith("vodstack:") && resumeProvider(fromStart = false) != null
    return iptvProviderSource(parentMetaType, videoId, parentMetaId, seasonNumber, episodeNumber)
        ?.load()?.streams?.isNotEmpty() == true
}

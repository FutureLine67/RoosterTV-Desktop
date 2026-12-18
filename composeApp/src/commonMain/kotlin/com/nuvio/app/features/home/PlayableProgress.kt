package com.nuvio.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.iptv.iptvProviderSource
import com.nuvio.app.features.iptv.providerProgress
import com.nuvio.app.features.iptv.resumeProvider
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlinx.coroutines.CancellationException

@Composable
internal fun playableProgress(items: List<ContinueWatchingItem>, profileId: Int): List<ContinueWatchingItem> {
    if (!AppFeaturePolicy.sourceLibraryOnly || items.isEmpty()) return items
    val availabilityScope = com.nuvio.app.features.details.observeRestrictedMediaScope()
    return key(profileId, items, availabilityScope) {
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
    if ((parentMetaType == "series" || parentMetaType == "tv") && seasonNumber != null && episodeNumber != null) {
        val current = com.nuvio.app.features.details.MetaDetailsRepository.fetch(parentMetaType, parentMetaId) ?: return false
        if (current.videos.none { it.available && it.season == seasonNumber && it.episode == episodeNumber }) return false
    }
    if (DownloadsRepository.findPlayableDownload(parentMetaId, seasonNumber, episodeNumber, videoId) != null) return true
    if (ServerStreams.sources(parentMetaType, videoId, seasonNumber, episodeNumber).any { it.load().streams.isNotEmpty() }) return true
    if (providerProgress) return !parentMetaId.startsWith("vodstack:") && resumeProvider(fromStart = false) != null
    return iptvProviderSource(parentMetaType, videoId, parentMetaId, seasonNumber, episodeNumber)
        ?.load()?.streams?.isNotEmpty() == true
}

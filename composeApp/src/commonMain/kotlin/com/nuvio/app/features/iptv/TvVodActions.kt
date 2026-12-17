package com.nuvio.app.features.iptv

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.*
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import com.nuvio.app.features.tracking.TrackingMembershipApplyResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watching.application.WatchingActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun VodLibraryActions(preview: MetaPreview, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val library by LibraryRepository.uiState.collectAsState()
    val watched by WatchedRepository.uiState.collectAsState()
    val saved = remember(library, preview) { LibraryRepository.isSaved(preview.id, preview.type) }
    val seen = remember(watched, preview) {
        WatchedRepository.isWatched(preview.id, preview.type) ||
            (preview.type == "series" && WatchedRepository.isFullyWatchedSeries(preview.id, preview.type))
    }
    var pending by remember(preview) { mutableStateOf<PendingTrackingMembershipRemoval?>(null) }
    var saving by remember(preview) { mutableStateOf(false) }
    var marking by remember(preview) { mutableStateOf(false) }
    VodIcon(if (saved) Icons.Filled.Check else Icons.Filled.Add,
        if (saved) "Remove from library" else "Add to library", modifier) {
        if (!saving) scope.launch {
            saving = true
            try {
                val toggle: suspend (Set<TrackingProviderId>) -> TrackingMembershipApplyResult = {
                    LibraryRepository.toggleSaved(preview.toLibraryItem(0L), it)
                }
                val failure: suspend (Throwable) -> Unit = { NuvioToastController.show("Could not update library") }
                executeTrackingMembershipOperation({ toggle(emptySet()) }, { result ->
                    if (result.requiresRemovalConfirmation) {
                        pending = PendingTrackingMembershipRemoval(preview.name, result.requiredRemovalConfirmations,
                            toggle, ::showTrackingMembershipRewriteFeedback, failure)
                    } else showTrackingMembershipRewriteFeedback(result)
                }, failure)
            } finally {
                saving = false
            }
        }
    }
    TrackingMembershipRemovalConfirmationHost(pending) { pending = it }
    com.nuvio.app.features.calendar.events.rememberCalendarBell(preview.id, preview.type, preview.name,
        preview.poster, preview.banner, null, preview.rawReleaseDate ?: preview.releaseInfo)?.let { bell ->
        VodIcon(if (bell.enabled) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsNone,
            bell.label, modifier, bell.toggle)
    }
    VodIcon(if (seen) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
        if (seen) "Mark unwatched" else "Mark watched", modifier) {
        if (!marking) scope.launch {
            marking = true
            try {
                WatchingActions.togglePosterWatched(preview)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                NuvioToastController.show("Could not update watch history")
            } finally {
                marking = false
            }
        }
    }
}

internal fun downloadVod(item: IptvVodItem, episode: IptvEpisode?, launch: PlayerLaunch) {
    DownloadsRepository.ensureLoaded()
    if (DownloadsRepository.uiState.value.items.any {
            it.parentMetaId == launch.parentMetaId && it.seasonNumber == episode?.season && it.episodeNumber == episode?.episode
        }) {
        NuvioToastController.show("Already in Downloads")
        return
    }
    val stream = StreamItem(name = item.name, title = launch.title, url = launch.sourceUrl,
        sourceName = launch.providerName, addonId = launch.providerAddonId ?: launch.parentMetaId, addonName = launch.providerName,
        behaviorHints = StreamBehaviorHints(proxyHeaders = StreamProxyHeaders(
            request = launch.sourceHeaders, response = launch.sourceResponseHeaders)))
    val result = DownloadsRepository.enqueueFromStream(
        contentType = launch.contentType ?: launch.parentMetaType,
        videoId = launch.videoId ?: launch.parentMetaId, parentMetaId = launch.parentMetaId,
        parentMetaType = launch.parentMetaType, title = item.displayTitle, logo = null,
        poster = item.logo, background = item.backdrop, seasonNumber = episode?.season,
        episodeNumber = episode?.episode, episodeTitle = episode?.title, episodeThumbnail = null, stream = stream
    )
    NuvioToastController.show(result.toastMessage())
}

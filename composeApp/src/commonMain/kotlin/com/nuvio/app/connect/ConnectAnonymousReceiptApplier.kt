package com.nuvio.app.connect

import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.isWatchProgressComplete

internal fun applyAnonymousGuestReceipt(profileId: Int, receipt: ConnectAnonymousReceipt): Boolean {
    if (!receipt.watchConfirmed) return false
    if (ProfileRepository.activeProfileId != profileId) return false
    when (ConnectAnonymousLocalHistory.applyDurably(profileId, receipt)) {
        ConnectGuestReceiptWrite.Failed -> return false
        ConnectGuestReceiptWrite.Suppressed -> return true
        ConnectGuestReceiptWrite.Applied -> Unit
    }
    val content = receipt.content
    if (content.kind == "live" || content.kind == "catchup") {
        // Keep the exact station/program fact even without the TV's playlist.
        IptvRepository.uiState.value.channels.firstOrNull { it.key == content.stationId }
            ?.let(IptvRepository::markRecent)
        return true
    }
    if (content.kind != "movie" && content.kind != "episode") return false
    val catalogId = content.catalogId?.takeIf { it.isNotBlank() } ?: return false
    val videoId = content.videoId?.takeIf { it.isNotBlank() } ?: return false
    val duration = receipt.durationMs?.coerceAtLeast(0L) ?: 0L
    val position = receipt.positionMs.coerceAtLeast(0L)
    val series = content.kind == "episode"
    return WatchProgressRepository.applyExternalProgressDurably(
        profileId,
        listOf(WatchProgressEntry(
            contentType = if (series) "series" else "movie",
            parentMetaId = catalogId,
            parentMetaType = if (series) "series" else "movie",
            videoId = videoId,
            title = receipt.preview?.title?.takeIf { it.isNotBlank() } ?: catalogId,
            poster = receipt.preview?.artworkUrl,
            episodeThumbnail = if (series) receipt.preview?.artworkUrl else null,
            seasonNumber = content.season,
            episodeNumber = content.episode,
            lastPositionMs = position,
            durationMs = duration,
            lastUpdatedEpochMs = receipt.observedAtMs,
            isCompleted = isWatchProgressComplete(position, duration, receipt.eventKind == "ended"),
        )),
    )
}

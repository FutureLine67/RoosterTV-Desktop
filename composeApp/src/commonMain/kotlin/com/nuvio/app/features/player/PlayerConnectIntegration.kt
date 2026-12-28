package com.nuvio.app.features.player

import com.nuvio.app.connect.ConnectContent
import com.nuvio.app.connect.ConnectIds
import com.nuvio.app.connect.ConnectLocalPlayback
import com.nuvio.app.connect.ConnectMediaSource
import com.nuvio.app.connect.ConnectPlaybackBridge
import com.nuvio.app.connect.ConnectPreview
import com.nuvio.app.connect.ConnectRuntime
import com.nuvio.app.connect.ConnectTrack
import com.nuvio.app.connect.ConnectTracks
import com.nuvio.app.connect.ConnectTransferIntent
import com.nuvio.app.connect.sanitized
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Player launches started by the Connect receiver must never bounce back through phone handoff. */
object ConnectReceiverLaunchRegistry {
    private val launchIds = mutableSetOf<Long>()

    fun add(launchId: Long) {
        synchronized(launchIds) { launchIds.add(launchId) }
    }

    fun consume(launchId: Long): Boolean = synchronized(launchIds) { launchIds.remove(launchId) }
}

/**
 * Adapter between the Desktop player and the Rooster TV Connect phone controller. Only safe
 * metadata (content identity, position, track names) crosses into [ConnectPlaybackBridge].
 * The transient stream URL and headers stay in memory for the registration call only.
 */
internal fun PlayerScreenRuntime.connectContent(): ConnectContent {
    val kind = when {
        contentType == "live" || contentType == "livetv" || parentMetaType == "live" -> "live"
        activeSeasonNumber != null && activeEpisodeNumber != null -> "episode"
        parentMetaType == "series" -> "episode"
        else -> "movie"
    }
    return when (kind) {
        "live" -> ConnectContent(
            kind = "live",
            stationId = activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            feed = "main",
        ).sanitized()
        "episode" -> ConnectContent(
            kind = "episode",
            catalogId = parentMetaId,
            videoId = activeVideoId ?: "$parentMetaId:${activeSeasonNumber}:${activeEpisodeNumber}",
            season = activeSeasonNumber,
            episode = activeEpisodeNumber,
        ).sanitized()
        else -> ConnectContent(
            kind = "movie",
            catalogId = parentMetaId,
            videoId = activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
        ).sanitized()
    }
}

internal fun PlayerScreenRuntime.connectMediaRef(): String? =
    activeVideoId?.takeIf { it.isNotBlank() } ?: parentMetaId.takeIf { it.isNotBlank() }

/** Transient source for the handoff registration call only; never stored in UI state. */
internal fun PlayerScreenRuntime.connectMediaSource(): ConnectMediaSource? {
    val url = activeSourceUrl.trim()
    if (url.isBlank()) return null
    return ConnectMediaSource(url = url, headers = activeSourceHeaders.toMap())
}

internal fun PlayerScreenRuntime.connectTracksSnapshot(): ConnectTracks {
    val audio = audioTracks.map { track ->
        ConnectTrack(
            id = track.id.takeIf { it.isNotBlank() } ?: "a-${track.index}",
            label = track.label.take(64).takeIf { it.isNotBlank() },
            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
            selected = track.isSelected || track.index == selectedAudioIndex,
        )
    }
    val subtitles = subtitleTracks.map { track ->
        ConnectTrack(
            id = track.id.takeIf { it.isNotBlank() } ?: "s-${track.index}",
            label = track.label.take(64).takeIf { it.isNotBlank() },
            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
            selected = track.isSelected || track.index == selectedSubtitleIndex,
        )
    }
    return ConnectTracks(audio = audio.take(32), subtitles = subtitles.take(32))
}

internal fun PlayerScreenRuntime.publishConnectPlayback() {
    val content = connectContent()
    val selectedAudioLanguage = ConnectIds.language(
        audioTracks.firstOrNull { it.isSelected || it.index == selectedAudioIndex }?.language,
    )
    ConnectPlaybackBridge.updateMediaSource(connectMediaSource())
    ConnectPlaybackBridge.update(
        ConnectLocalPlayback(
            content = content,
            title = title,
            artworkUrl = ConnectIds.artworkUrl(episodeThumbnail)
                ?: ConnectIds.artworkUrl(poster) ?: ConnectIds.artworkUrl(logo),
            positionMs = playbackSnapshot.positionMs.coerceAtLeast(0L),
            playing = shouldPlay || (playbackSnapshot.isPlaying && !playbackSnapshot.isLoading && !playbackSnapshot.isEnded),
            mediaRef = connectMediaRef(),
            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
            tracks = connectTracksSnapshot(),
            audioLanguage = selectedAudioLanguage,
            staged = false,
        ),
    )
}

/**
 * Phone-side cutover: called only after the TV prepared the request and just before commit.
 * Flushes local playback and waits for the native release barrier before TV commit.
 */
internal suspend fun PlayerScreenRuntime.releaseForConnectCutover() = withContext(Dispatchers.Default) {
    connectResumeAfterCutover = shouldPlay || playbackSnapshot.isPlaying
    connectResumePositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    connectCutoverReleased = true
    flushWatchProgress()
    shouldPlay = false
    try {
        playerController?.pause()
    } catch (_: Throwable) {
    }
    playbackSnapshot = playbackSnapshot.copy(isPlaying = false, isLoading = false, isEnded = false)
    publishConnectPlayback()
    val releasingController = playerLifecycleController ?: playerController
    if (releasingController != null) {
        withTimeout(15_000L) {
            suspendCancellableCoroutine<Unit> { continuation ->
                releasingController.releaseBeforeNavigation(
                    onReleased = { if (continuation.isActive) continuation.resume(Unit) },
                    onReleaseFailed = { message -> if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message)) },
                )
            }
        }
        if (playerController === releasingController) playerController = null
        if (playerLifecycleController === releasingController) playerLifecycleController = null
    }
}

internal suspend fun PlayerScreenRuntime.restoreAfterFailedConnectCutover() = withContext(Dispatchers.Default) {
    if (!connectCutoverReleased) return@withContext
    connectCutoverReleased = false
    val resumePositionMs = connectResumePositionMs
    connectResumePositionMs = 0L
    if (resumePositionMs > 0L) {
        activeInitialPositionMs = resumePositionMs
        initialSeekApplied = false
        try {
            playerController?.seekTo(resumePositionMs)
        } catch (_: Throwable) {
        }
    }
    connectResumeAfterCutover = false
    publishConnectPlayback()
}

/** Converts a Desktop player launch into the handoff request used by full handoff mode. */
internal fun PlayerLaunch.toConnectTransferIntent(): ConnectTransferIntent {
    val isLive = contentType.orEmpty() in setOf("live", "livetv") || parentMetaType == "live"
    val isEpisode = seasonNumber != null && episodeNumber != null
    val content = when {
        isLive -> ConnectContent(
            kind = "live",
            stationId = videoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
            feed = "main",
        ).sanitized()
        isEpisode -> ConnectContent(
            kind = "episode",
            catalogId = parentMetaId,
            videoId = videoId?.takeIf { it.isNotBlank() } ?: "$parentMetaId:$seasonNumber:$episodeNumber",
            season = seasonNumber,
            episode = episodeNumber,
        ).sanitized()
        else -> ConnectContent(
            kind = "movie",
            catalogId = parentMetaId,
            videoId = videoId?.takeIf { it.isNotBlank() } ?: parentMetaId,
        ).sanitized()
    }
    return ConnectTransferIntent(
        mode = "handoff",
        content = content,
        positionMs = if (isLive) 0L else initialPositionMs.coerceAtLeast(0L),
        playing = false,
        preview = ConnectPreview(
            title = ConnectIds.text(title, 120),
            artworkUrl = ConnectIds.artworkUrl(episodeThumbnail)
                ?: ConnectIds.artworkUrl(poster) ?: ConnectIds.artworkUrl(logo),
        ),
        mediaRef = null,
        next = null,
        audioLanguage = null,
    )
}

/**
 * Full handoff: while this desktop is connected to a TV, a new local play starts on the TV.
 * Returns true when the TV took the item (the local player must not open).
 */
internal suspend fun tryHandoffPlayerLaunchToConnect(launch: PlayerLaunch): Boolean {
    if (!ConnectRuntime.handoffActive()) return false
    val failure = ConnectRuntime.sendHandoff(
        intent = launch.toConnectTransferIntent(),
        source = ConnectMediaSource(url = launch.sourceUrl, headers = launch.sourceHeaders),
    )
    if (failure == null) {
        val name = ConnectRuntime.controller.snapshot().selectedReceiver?.name?.takeIf { it.isNotBlank() }
            ?: "the TV"
        NuvioToastController.show("Playing on $name.")
        return true
    }
    val message = (failure as? com.nuvio.app.connect.ConnectApiException)?.message
        ?: "The TV could not start this item. Try again."
    NuvioToastController.show(message)
    ConnectRuntime.controller.reportError(message)
    return false
}

package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.connect.receiver.ConnectPlayerControls
import com.nuvio.app.connect.receiver.ConnectPlaybackEvent
import com.nuvio.app.connect.receiver.ConnectReceiverPlaybackBridge
import com.nuvio.app.connect.receiver.ConnectReceiverRuntime
import com.nuvio.app.connect.receiver.ConnectTrackItem
import com.nuvio.app.connect.receiver.ConnectTrackSet
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.nuvio.app.connect.ConnectIds
import com.nuvio.app.connect.receiver.ConnectReceiverPolicy

/**
 * Binds the Desktop player to the Connect receiver: registers the remote-control surface while a
 * Connect session is active and reports real playback events back to the receiver coordinator.
 * Also publishes local playback metadata for the phone-side Connect remote (handoff).
 */
@Composable
internal fun PlayerScreenRuntime.BindConnectPlayerHost() {
    val receiverState by ConnectReceiverRuntime.state.collectAsStateWithLifecycle()
    val latestRuntime by rememberUpdatedState(this)
    val activeSession = receiverState.activeSession?.takeIf {
        isConnectReceiver && connectReceiverItem == (it.sessionId to it.itemId)
    }

    // Publish local playback metadata for the phone remote / handoff.
    LaunchedEffect(this) {
        snapshotFlow {
            ConnectPublishSignal(
                isPlaying = playbackSnapshot.isPlaying,
                positionMs = playbackSnapshot.positionMs,
                durationMs = playbackSnapshot.durationMs,
                shouldPlay = shouldPlay,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                selectedAudioIndex = selectedAudioIndex,
                selectedSubtitleIndex = selectedSubtitleIndex,
                sourceUrl = activeSourceUrl,
            )
        }
            .distinctUntilChanged()
            .collect {
                if (!connectCutoverReleased) publishConnectPlayback()
            }
    }

    DisposableEffect(this) {
        val release: suspend () -> Unit = { latestRuntime.releaseForConnectCutover() }
        val restore: suspend () -> Unit = { latestRuntime.restoreAfterFailedConnectCutover() }
        val gate = com.nuvio.app.connect.ConnectLocalPlaybackGate
        val nativePause: (String) -> Unit = { url ->
            val runtime = latestRuntime
            if (!runtime.isConnectReceiver && runtime.activeSourceUrl == url) {
                runtime.shouldPlay = false
                runtime.playerController?.pause()
                runtime.flushWatchProgress()
            }
        }
        gate.pauseForNativeCast = nativePause
        gate.releaseForCutover = release
        gate.restoreAfterFailedCutover = restore
        onDispose {
            if (gate.pauseForNativeCast === nativePause) gate.pauseForNativeCast = null
            if (gate.releaseForCutover === release) gate.releaseForCutover = null
            if (gate.restoreAfterFailedCutover === restore) gate.restoreAfterFailedCutover = null
        }
    }

    // A player opened directly on this PC is controllable too, without creating a handoff
    // session or duplicating local watch history. Change IDs whenever the displayed item changes.
    val lanIds = ConnectReceiverPlaybackBridge.localLanLaunch?.takeIf { it.first == args.launchId }?.second
    val localSessionId = remember(this, lanIds) { lanIds?.first ?: ConnectReceiverPolicy.newRequestId("local") }
    val localItemId = remember(this, activeVideoId, activeSeasonNumber, activeEpisodeNumber) {
        lanIds?.second?.takeIf { activeVideoId == args.videoId && activeSeasonNumber == args.seasonNumber &&
            activeEpisodeNumber == args.episodeNumber } ?: ConnectReceiverPolicy.newRequestId("item")
    }
    if (!isConnectReceiver && !receiverState.guestGate && receiverState.activeSession == null) {
        DisposableEffect(this, localSessionId, localItemId) {
            val controls = DesktopConnectPlayerControls({ latestRuntime }, localSessionId, localItemId)
            ConnectReceiverPlaybackBridge.localLanControls = controls
            onDispose {
                if (ConnectReceiverPlaybackBridge.localLanControls === controls) {
                    ConnectReceiverPlaybackBridge.localLanControls = null
                }
            }
        }
    }
    val publishLocal = lanIds == null && !isConnectReceiver && receiverState.accountConnected && !receiverState.guestGate && receiverState.activeSession == null
    if (publishLocal) {
        DisposableEffect(this, localSessionId, localItemId) {
            val controls = DesktopConnectPlayerControls({ latestRuntime }, localSessionId, localItemId)
            ConnectReceiverPlaybackBridge.activeControls = controls
            onDispose {
                if (ConnectReceiverPlaybackBridge.activeControls === controls) ConnectReceiverPlaybackBridge.activeControls = null
                ConnectReceiverRuntime.coordinator.clearLocalPlayback(localItemId)
            }
        }
        LaunchedEffect(this, localSessionId, localItemId) {
            val json = Json { explicitNulls = false; encodeDefaults = false }
            while (true) {
                val runtime = latestRuntime
                val sample = runtime.playbackSnapshot
                if (runtime.connectCutoverReleased || sample.isEnded) {
                    ConnectReceiverRuntime.coordinator.clearLocalPlayback(localItemId)
                } else if (runtime.activeSourceUrl.isNotBlank()) {
                    val content = runtime.connectContent()
                    val duration = sample.durationMs.takeIf { it in 1..604800000L }
                    val payload = buildJsonObject {
                        put("sessionId", localSessionId)
                        put("itemId", localItemId)
                        put("content", json.encodeToJsonElement(com.nuvio.app.connect.ConnectContent.serializer(), content))
                        put("preview", buildJsonObject {
                            put("title", ConnectIds.text(runtime.title, 120) ?: "Rooster TV")
                            if (content.kind == "episode") {
                                ConnectIds.text(runtime.activeEpisodeTitle, 120)?.let { put("subtitle", it) }
                            }
                            val artwork = if (content.kind == "live") {
                                ConnectIds.artworkUrl(runtime.logo) ?: ConnectIds.artworkUrl(runtime.poster)
                            } else {
                                ConnectIds.artworkUrl(runtime.activeEpisodeThumbnail)
                                    ?: ConnectIds.artworkUrl(runtime.poster) ?: ConnectIds.artworkUrl(runtime.logo)
                            }
                            artwork?.let { put("artworkUrl", it) }
                        })
                        put("state", if (sample.isLoading) "opening" else if (sample.isPlaying) "playing" else "paused")
                        put("positionMs", sample.positionMs.coerceIn(0L, 604800000L))
                        put("durationMs", duration?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("seekable", content.kind != "live" && duration != null)
                        put("tracks", json.encodeToJsonElement(com.nuvio.app.connect.ConnectTracks.serializer(), runtime.connectTracksSnapshot()))
                    }
                    ConnectReceiverRuntime.coordinator.publishLocalPlayback(payload)
                }
                delay(2500L)
            }
        }
    }

    // Register remote controls while a receiver session is open on this player.
    DisposableEffect(this, activeSession?.sessionId, activeSession?.itemId) {
        val session = activeSession
        if (session == null) {
            onDispose { }
        } else {
            val controls = DesktopConnectPlayerControls(
                runtimeProvider = { latestRuntime },
                sessionId = session.sessionId,
                itemId = session.itemId,
            )
            ConnectReceiverPlaybackBridge.activeControls = controls
            onDispose {
                if (ConnectReceiverPlaybackBridge.activeControls === controls) {
                    ConnectReceiverPlaybackBridge.activeControls = null
                }
                val current = ConnectReceiverRuntime.state.value.activeSession
                if (current?.sessionId == session.sessionId && current.itemId == session.itemId) {
                    val sample = latestRuntime.playbackSnapshot
                    ConnectReceiverRuntime.coordinator.endPlayback(
                        session.sessionId, session.itemId,
                        if (sample.isEnded) "ended" else "closed",
                        sample.positionMs.coerceAtLeast(0L), sample.durationMs.takeIf { it > 0L },
                        if (sample.isEnded) "ended" else "paused",
                    )
                }
            }
        }
    }

    // Report real playback events to the receiver while a Connect item is active.
    LaunchedEffect(this, activeSession?.sessionId, activeSession?.itemId) {
        val session = activeSession ?: return@LaunchedEffect
        var firstFrameSent = false
        var endedSent = false
        var lastPlaying: Boolean? = null
        var lastLoggedPosition = -10_000L
        snapshotFlow {
            ReceiverPlaybackSample(
                isPlaying = playbackSnapshot.isPlaying && !playbackSnapshot.isLoading,
                isLoading = playbackSnapshot.isLoading,
                isEnded = playbackSnapshot.isEnded,
                positionMs = playbackSnapshot.positionMs,
                durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                selectedAudioIndex = selectedAudioIndex,
                selectedSubtitleIndex = selectedSubtitleIndex,
            )
        }
            .distinctUntilChanged()
            .collect { sample ->
                val coordinator = ConnectReceiverRuntime.coordinator
                fun report(
                    event: String,
                    state: String,
                    tracks: ConnectTrackSet? = null,
                ) = coordinator.report(
                    ConnectPlaybackEvent(
                        sessionId = session.sessionId,
                        itemId = session.itemId,
                        state = state,
                        event = event,
                        positionMs = sample.positionMs.coerceAtLeast(0L),
                        durationMs = sample.durationMs,
                        tracks = tracks,
                    ),
                )
                val tracks = ConnectTrackSet(
                    audio = sample.audioTracks.take(32).map { track ->
                        ConnectTrackItem(
                            id = track.id.takeIf { it.isNotBlank() } ?: "a-${track.index}",
                            label = track.label.take(64).takeIf { it.isNotBlank() },
                            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
                            selected = track.isSelected || track.index == sample.selectedAudioIndex,
                        )
                    },
                    subtitles = sample.subtitleTracks.take(32).map { track ->
                        ConnectTrackItem(
                            id = track.id.takeIf { it.isNotBlank() } ?: "s-${track.index}",
                            label = track.label.take(64).takeIf { it.isNotBlank() },
                            language = track.language?.take(64)?.takeIf { it.isNotBlank() },
                            selected = track.isSelected || track.index == sample.selectedSubtitleIndex,
                        )
                    },
                )
                if (sample.isEnded) {
                    if (!endedSent) {
                        report("ended", "ended")
                        endedSent = true
                        lastPlaying = false
                    }
                } else if (sample.isPlaying) {
                    if (!firstFrameSent) {
                        firstFrameSent = true
                        report("firstFrame", "playing", tracks)
                    }
                    if (lastPlaying != true) {
                        report("playing", "playing", tracks)
                        lastPlaying = true
                        lastLoggedPosition = sample.positionMs
                    } else if (kotlin.math.abs(sample.positionMs - lastLoggedPosition) >= 15_000L) {
                        report("playing", "playing")
                        lastLoggedPosition = sample.positionMs
                    }
                } else if (!sample.isLoading) {
                    if (lastPlaying == true) {
                        report("paused", "paused", tracks)
                        lastPlaying = false
                    }
                }
            }
    }
}

private data class ConnectPublishSignal(
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val shouldPlay: Boolean,
    val audioTracks: List<AudioTrack>,
    val subtitleTracks: List<SubtitleTrack>,
    val selectedAudioIndex: Int,
    val selectedSubtitleIndex: Int,
    val sourceUrl: String,
)

private data class ReceiverPlaybackSample(
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isEnded: Boolean,
    val positionMs: Long,
    val durationMs: Long?,
    val audioTracks: List<AudioTrack>,
    val subtitleTracks: List<SubtitleTrack>,
    val selectedAudioIndex: Int,
    val selectedSubtitleIndex: Int,
)

private class DesktopConnectPlayerControls(
    private val runtimeProvider: () -> PlayerScreenRuntime,
    override val sessionId: String,
    override val itemId: String,
) : ConnectPlayerControls {
    override fun localLanPlaybackStarted(): Boolean {
        val snapshot = runtimeProvider().playbackSnapshot
        return snapshot.isPlaying && !snapshot.isLoading && !snapshot.isOpening &&
            (snapshot.positionMs > 0L || snapshot.videoWidth > 0)
    }

    override fun localLanDurationMs(): Long = runtimeProvider().playbackSnapshot.durationMs

    override fun setLocalLanAutoplay(enabled: Boolean): Boolean {
        val runtime = runtimeProvider()
        if (!runtime.isSeries) return false
        runtime.localLanAutoplay = enabled
        if (!enabled) {
            runtime.cancelNextEpisodeAutoPlay()
            runtime.cancelStillWatchingPrompt()
        }
        return true
    }

    override fun setPaused(paused: Boolean): Boolean {
        val runtime = runtimeProvider()
        val controller = runtime.playerController ?: return false
        return runCatching {
            if (paused) {
                runtime.shouldPlay = false
                controller.pause()
            } else {
                if (runtime.playbackSnapshot.isEnded) controller.seekTo(0L)
                runtime.shouldPlay = true
                controller.play()
            }
            true
        }.getOrDefault(false)
    }

    override fun seekTo(positionMs: Long): Boolean {
        val runtime = runtimeProvider()
        val controller = runtime.playerController ?: return false
        return runCatching {
            controller.seekTo(positionMs.coerceAtLeast(0L))
            true
        }.getOrDefault(false)
    }

    override fun setAudioTrack(trackId: String): Boolean {
        val runtime = runtimeProvider()
        val controller = runtime.playerController ?: return false
        val index = runtime.audioTracks.firstOrNull { it.id == trackId }?.index
            ?: trackId.toIntOrNull()
            ?: return false
        return runCatching {
            controller.selectAudioTrack(index)
            true
        }.getOrDefault(false)
    }

    override fun setSubtitleTrack(trackId: String?): Boolean {
        val runtime = runtimeProvider()
        val controller = runtime.playerController ?: return false
        return runCatching {
            if (trackId == null) {
                controller.selectSubtitleTrack(-1)
            } else {
                val index = runtime.subtitleTracks.firstOrNull { it.id == trackId }?.index
                    ?: trackId.toIntOrNull()
                    ?: return false
                controller.selectSubtitleTrack(index)
            }
            true
        }.getOrDefault(false)
    }

    override fun goLive(): Boolean {
        val runtime = runtimeProvider()
        if (runtime.playbackSnapshot.durationMs > 0L) return false
        return setPaused(false)
    }

    override fun showInfo(show: Boolean): Boolean {
        return runCatching {
            runtimeProvider().showStreamInfo = show
            true
        }.getOrDefault(false)
    }

    override fun cancelNext(): Boolean {
        ConnectReceiverRuntime.coordinator.cancelAutomaticAdvance()
        runtimeProvider().cancelNextEpisodeAutoPlay()
        return true
    }

    override fun setRate(rate: Float): Boolean {
        val runtime = runtimeProvider()
        val controller = runtime.playerController ?: return false
        return runCatching {
            controller.setPlaybackSpeed(rate.coerceIn(0.25f, 4f))
            true
        }.getOrDefault(false)
    }

    override fun navigate(action: String): Boolean {
        val runtime = runtimeProvider()
        return when (action) {
            "back" -> {
                runCatching { runtime.requestBack() }.isSuccess
            }
            "appHome" -> {
                runCatching { runtime.requestBack() }.isSuccess
            }
            else -> false
        }
    }

    override fun stop(): Boolean {
        val runtime = runtimeProvider()
        return runCatching {
            runtime.shouldPlay = false
            runtime.playerController?.pause()
            runtime.flushWatchProgress()
            false
        }.getOrDefault(false)
    }
}

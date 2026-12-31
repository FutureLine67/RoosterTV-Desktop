package com.nuvio.app.connect.receiver

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Playback boundary for the Connect receiver.
 *
 * The player host that owns the decoder registers a sink. Handoff requests already contain a
 * validated direct media descriptor; they must open without a TV playlist, guide or source search.
 */
interface ConnectPlaybackSink {
    suspend fun prepareItem(request: ConnectPlaybackRequest): String = "unsupported_media"
    /** Open one committed item. Return "applied" once the player accepted it, or "rejected". */
    suspend fun openItem(request: ConnectPlaybackRequest): String

    /** Apply a playback, track, seek or navigation command. Return "applied", "rejected" or "skipped". */
    suspend fun applyCommand(command: ConnectCommand): String

    /** Local player closed or failed; the coordinator settles the session and watch boundary. */
    fun onSessionClosed(reason: String) {}
}

/** Optional observer for UI state changes from the sink (first frame, pause, seek settle, end). */
interface ConnectPlaybackReporter {
    fun report(event: ConnectPlaybackEvent)
    fun endPlayback(sessionId: String, itemId: String, reason: String, positionMs: Long, durationMs: Long?, state: String)
}

/** Pure Up Next and guest-gate rules for the Desktop receiver. */
object ConnectNextRules {
    const val OFFER_BEFORE_END_MS = 60_000L
    const val COUNTDOWN_MS = 10_000L
    const val MIN_NEXT_DURATION_MS = 60_000L

    /** Offer the prepared next item only after confirmed playback and near the end. */
    fun shouldOfferNext(
        hasNext: Boolean,
        watchConfirmed: Boolean,
        isLive: Boolean,
        durationMs: Long?,
        positionMs: Long,
        alreadyOffered: Boolean,
        dismissed: Boolean,
    ): Boolean {
        if (!hasNext || !watchConfirmed || isLive) return false
        if (alreadyOffered || dismissed) return false
        if (durationMs == null || durationMs < MIN_NEXT_DURATION_MS) return false
        val remaining = durationMs - positionMs.coerceAtLeast(0L)
        return remaining in 0..OFFER_BEFORE_END_MS
    }

    /** Guest host sources need local approval; personal handoff uses fresh controller confirmation. */
    fun requiresLocalConsent(sourceMode: String, isGuest: Boolean): Boolean =
        sourceMode.equals("host", ignoreCase = true)

    /**
     * A guest inside its playback route may see the Connect player. Every other route, and every
     * host screen while the guest gate is set, is blocked by the neutral gate.
     */
    fun shouldShowGuestGate(
        guestGate: Boolean,
        guestSessionActive: Boolean,
        onConnectPlayerRoute: Boolean,
    ): Boolean {
        if (guestSessionActive) return !onConnectPlayerRoute
        return guestGate
    }
}

/** Ownership rules shared by profile binding, telemetry and third-party trackers. */
object ConnectOwnershipRules {
    fun shouldBindMemberProfile(isGuest: Boolean, ownerKind: String): Boolean =
        !isGuest && ownerKind.equals("member", ignoreCase = true)

    /** Only same-account member playback carries a TV profile index. Guests never send one. */
    fun eventProfileId(isGuest: Boolean, ownerKind: String, effectiveProfileId: Int?): Int? =
        if (shouldBindMemberProfile(isGuest, ownerKind)) effectiveProfileId?.takeIf { it > 0 } else null

    /** Third-party trackers receive same-account member playback only. Guests stay isolated. */
    fun allowsThirdPartyTracking(isGuest: Boolean): Boolean = !isGuest
}

object ConnectEventValidation {
    private val events = setOf(
        "ready", "buffering", "firstFrame", "playing", "paused", "seekSettled", "trackChanged",
        "nextOffered", "nextDismissed", "advance", "ended", "stopped", "error",
    )

    fun shouldAcceptEvent(activeSession: ConnectActiveSession?, event: ConnectPlaybackEvent): Boolean {
        val session = activeSession ?: return false
        if (event.sessionId != session.sessionId || event.itemId != session.itemId) return false
        if (event.event !in events) return false
        if (event.event == "firstFrame" && event.state != "playing") return false
        if (event.positionMs < 0L) return false
        if (event.durationMs != null && event.durationMs < 0L) return false
        if (event.tracks != null && (event.tracks.audio.size > 32 || event.tracks.subtitles.size > 32)) return false
        return true
    }
}

/** Launch parameters handed from the Connect sink to the real player screen. */
data class ConnectLaunchSpec(
    val sessionId: String,
    val itemId: String,
    val title: String,
    val streamUrl: String,
    val headers: Map<String, String>,
    val contentType: String?,
    val contentId: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val startPositionMs: Long?,
    val loadSavedProgress: Boolean,
    val isGuest: Boolean,
    val isLocal: Boolean,
    val profileId: Int?,
    val nextRef: String?,
    val nextContentJson: String?,
    val nextPreviewTitle: String? = null,
    val useLocalControl: Boolean = false,
)

/** Real player controls registered by the player screen while a Connect item is on screen. */
interface ConnectPlayerControls {
    val sessionId: String
    val itemId: String
    fun localLanPlaybackStarted(): Boolean = false
    fun localLanDurationMs(): Long = 0
    fun setLocalLanAutoplay(enabled: Boolean): Boolean = false
    fun setPaused(paused: Boolean): Boolean
    fun seekTo(positionMs: Long): Boolean
    fun setAudioTrack(trackId: String): Boolean
    fun setSubtitleTrack(trackId: String?): Boolean
    fun goLive(): Boolean
    fun showInfo(show: Boolean): Boolean
    fun cancelNext(): Boolean
    fun setRate(rate: Float): Boolean
    fun navigate(action: String): Boolean
    fun stop(): Boolean
}

/** Narrow UI bridge; the coordinator itself keeps no surface or navigator. */
object ConnectReceiverPlaybackBridge {
    var openHandler: ((ConnectLaunchSpec) -> Boolean)? = null
    var closeHandler: (() -> Boolean)? = null
    var navigationHandler: ((String) -> Boolean)? = null
    var navigationAllowed: (() -> Boolean)? = null
    var activeControls: ConnectPlayerControls? = null
    var localLanControls: ConnectPlayerControls? = null
    var localLanLaunch: Pair<Long, Pair<String, String>>? = null
    private var pendingNext: ConnectNextMeta? = null
    private val _upNext = MutableStateFlow<ConnectNextOffer?>(null)
    val upNext: StateFlow<ConnectNextOffer?> = _upNext

    fun requestOpen(spec: ConnectLaunchSpec): Boolean = openHandler?.invoke(spec) ?: false
    fun requestClose(): Boolean = closeHandler?.invoke() ?: false
    fun dispatchNavigation(action: String): Boolean = navigationHandler?.invoke(action) ?: false

    /** Routes keys inside a Connect-managed player without depending on Compose focus. */
    fun dispatchPlayerNavigation(action: String): Boolean {
        if (navigationAllowed?.invoke() == false) return false
        return activeControls?.navigate(action) ?: false
    }

    fun setPendingNext(meta: ConnectNextMeta?) {
        pendingNext = meta
    }

    fun consumePendingNext(sessionId: String, itemId: String): ConnectNextMeta? {
        val meta = pendingNext ?: return null
        if (meta.sessionId != sessionId || meta.itemId != itemId) return null
        pendingNext = null
        return meta
    }

    fun showUpNext(offer: ConnectNextOffer) {
        _upNext.value = offer
    }

    fun clearUpNext() {
        _upNext.value = null
    }
}

data class ConnectResolvedSource(
    val url: String,
    val headers: Map<String, String>,
    val label: String?,
    val contentType: String,
    val contentId: String?,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
)

/**
 * Exact lookup for local ("Play using TV") requests. The Desktop app has no indexed TV catalog
 * resolver yet, so the lead can plug one in; when absent the request returns no_exact_match.
 */
interface ConnectReceiverLocalResolver {
    suspend fun resolve(request: ConnectPlaybackRequest): ConnectResolvedSource?
}

object ConnectReceiverLocalResolvers {
    var resolver: ConnectReceiverLocalResolver? = com.nuvio.app.features.player.DesktopConnectLocalResolver
}

/** Connects the coordinator to the Desktop player through [ConnectReceiverPlaybackBridge]. */
class ConnectReceiverSinkImpl(
    private val localResolver: () -> ConnectReceiverLocalResolver? = { ConnectReceiverLocalResolvers.resolver },
    private val activeProfileId: () -> Int = { ProfileRepository.activeProfileId },
) : ConnectPlaybackSink {
    private var preparedLocal: Pair<ConnectPlaybackRequest, ConnectResolvedSource>? = null
    private var preparedUntilMs = 0L

    override suspend fun prepareItem(request: ConnectPlaybackRequest): String {
        preparedLocal = null
        if (request.mode != "local") return "unsupported_media"
        val source = localResolver()?.resolve(request) ?: return "no_exact_match"
        preparedLocal = request to source
        preparedUntilMs = connectReceiverNowMs() + 30_000L
        return "applied"
    }

    private fun openOnMain(spec: ConnectLaunchSpec): String = try {
        if (ConnectReceiverPlaybackBridge.requestOpen(spec)) "applied" else "rejected"
    } catch (error: Throwable) {
        println("RoosterConnect: player open failed for session ${spec.sessionId}: ${error.message}")
        "rejected"
    }

    override suspend fun openItem(request: ConnectPlaybackRequest): String {
        if (request.mode == "local") {
            val cached = preparedLocal
            preparedLocal = null
            val resolved = cached?.takeIf {
                connectReceiverNowMs() < preparedUntilMs && it.first.sessionId == request.sessionId &&
                    it.first.content == request.content && it.first.profileId == request.profileId &&
                    it.first.isGuest == request.isGuest && it.first.sourceMode == request.sourceMode
            }?.second ?: localResolver()?.resolve(request) ?: return "no_exact_match"
            val spec = ConnectLaunchSpec(
                sessionId = request.sessionId,
                itemId = request.itemId,
                title = request.content.title ?: resolved.label ?: "TV item",
                streamUrl = resolved.url,
                headers = resolved.headers,
                contentType = resolved.contentType,
                contentId = resolved.contentId,
                videoId = resolved.videoId,
                season = resolved.season,
                episode = resolved.episode,
                startPositionMs = null,
                loadSavedProgress = !request.isGuest,
                isGuest = request.isGuest,
                isLocal = true,
                profileId = ConnectOwnershipRules.eventProfileId(
                    isGuest = request.isGuest,
                    ownerKind = request.ownerKind,
                    effectiveProfileId = activeProfileId(),
                ),
                nextRef = null,
                nextContentJson = null,
                nextPreviewTitle = null,
            )
            return openOnMain(spec)
        }

        val descriptor = request.descriptor ?: return "unsupported_media"
        if (!ConnectReceiverPolicy.isAllowedMediaUrl(descriptor.url, allowHttp = !request.isGuest)) return "unsupported_media"
        // Profile activation is staged here and committed by the player only after the
        // first confirmed frame. A failed open or redeem leaves the prior profile active.
        val content = request.content
        val contentType = when (content.kind.lowercase()) {
            "episode", "series" -> "series"
            "movie" -> "movie"
            "live" -> "live"
            else -> content.kind
        }
        val spec = ConnectLaunchSpec(
            sessionId = request.sessionId,
            itemId = request.itemId,
            title = content.title ?: request.previewTitle ?: "TV item",
            streamUrl = descriptor.url,
            headers = descriptor.headers,
            contentType = contentType,
            contentId = content.catalogId ?: content.videoId,
            videoId = content.videoId ?: content.catalogId,
            season = content.season,
            episode = content.episode,
            startPositionMs = request.positionMs.coerceAtLeast(0L),
            loadSavedProgress = false,
            isGuest = request.isGuest,
            isLocal = false,
            profileId = ConnectOwnershipRules.eventProfileId(
                isGuest = request.isGuest,
                ownerKind = request.ownerKind,
                effectiveProfileId = request.profileId,
            ),
            nextRef = request.nextRef,
            nextContentJson = request.nextContentJson,
            nextPreviewTitle = request.nextPreviewTitle,
        )
        return openOnMain(spec)
    }

    override suspend fun applyCommand(command: ConnectCommand): String {
        val intent = ConnectCommandRules.parse(command.action, command.argsJson)
        if (intent is ConnectCommandIntent.Stop) return closeForStop(command)
        return when (intent) {
            is ConnectCommandIntent.Navigate -> {
                try {
                    val handled = ConnectReceiverPlaybackBridge.dispatchPlayerNavigation(intent.action) ||
                        ConnectReceiverPlaybackBridge.dispatchNavigation(intent.action)
                    if (handled) "applied" else "skipped"
                } catch (error: Throwable) {
                    println("RoosterConnect: navigation '${intent.action}' failed: ${error.message}")
                    "rejected"
                }
            }
            ConnectCommandIntent.Rejected -> "rejected"
            is ConnectCommandIntent.Skipped -> "skipped"
            else -> {
                val controls = ConnectReceiverPlaybackBridge.activeControls ?: return "rejected"
                if (command.expectedSessionId != null && controls.sessionId != command.expectedSessionId) return "rejected"
                if (command.expectedItemId != null && controls.itemId != command.expectedItemId) return "rejected"
                val applied = when (intent) {
                    is ConnectCommandIntent.SetPaused -> controls.setPaused(intent.paused)
                    is ConnectCommandIntent.SeekTo -> controls.seekTo(intent.positionMs)
                    ConnectCommandIntent.GoLive -> controls.goLive()
                    is ConnectCommandIntent.SetAudioTrack -> controls.setAudioTrack(intent.trackId)
                    is ConnectCommandIntent.SetSubtitleTrack -> controls.setSubtitleTrack(intent.trackId)
                    is ConnectCommandIntent.ShowInfo -> controls.showInfo(intent.show)
                    ConnectCommandIntent.CancelNext -> controls.cancelNext()
                    is ConnectCommandIntent.SetRate -> controls.setRate(intent.rate)
                    else -> false
                }
                if (applied) "applied" else "skipped"
            }
        }
    }

    /**
     * A stop can arrive while the player is still opening, before it registers its controls.
     * Close the player view in every case so the stream cannot keep playing behind the gate.
     */
    private suspend fun closeForStop(command: ConnectCommand): String {
        val controls = ConnectReceiverPlaybackBridge.activeControls
        if (controls != null) {
            if (command.expectedSessionId != null && controls.sessionId != command.expectedSessionId) return "rejected"
            if (command.expectedItemId != null && controls.itemId != command.expectedItemId) return "rejected"
        }
        val stopped = if (controls != null) {
            try {
                controls.stop()
            } catch (error: Throwable) {
                println("RoosterConnect: player stop failed: ${error.message}")
                false
            }
        } else false
        val closed = if (stopped) false else try {
            ConnectReceiverPlaybackBridge.requestClose()
        } catch (error: Throwable) {
            println("RoosterConnect: player close failed: ${error.message}")
            false
        }
        return if (stopped || closed) "applied" else "skipped"
    }
}

sealed interface ConnectCommandIntent {
    data class Navigate(val action: String) : ConnectCommandIntent
    data class SetPaused(val paused: Boolean) : ConnectCommandIntent
    data class SeekTo(val positionMs: Long) : ConnectCommandIntent
    data object GoLive : ConnectCommandIntent
    data class SetAudioTrack(val trackId: String) : ConnectCommandIntent
    data class SetSubtitleTrack(val trackId: String?) : ConnectCommandIntent
    data class ShowInfo(val show: Boolean) : ConnectCommandIntent
    data object CancelNext : ConnectCommandIntent
    data class SetRate(val rate: Float) : ConnectCommandIntent
    data object Stop : ConnectCommandIntent
    data class Skipped(val reason: String) : ConnectCommandIntent
    data object Rejected : ConnectCommandIntent
}

/** Pure parsing rules for remote command args. */
object ConnectCommandRules {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(action: String, argsJson: String): ConnectCommandIntent {
        val args: JsonObject = runCatching { json.parseToJsonElement(argsJson).jsonObject }.getOrElse { JsonObject(emptyMap()) }
        if (action in ConnectReceiverPolicy.NAVIGATION_ACTIONS) return ConnectCommandIntent.Navigate(action)
        fun primitive(key: String): JsonPrimitive? = args[key] as? JsonPrimitive
        return when (action) {
            "setPlaying" -> {
                val playing = primitive("playing")?.booleanOrNull ?: return ConnectCommandIntent.Rejected
                ConnectCommandIntent.SetPaused(!playing)
            }
            "seekTo" -> {
                val position = primitive("positionMs")?.longOrNull ?: return ConnectCommandIntent.Rejected
                if (position < 0L) ConnectCommandIntent.Rejected else ConnectCommandIntent.SeekTo(position)
            }
            "goLive" -> ConnectCommandIntent.GoLive
            "setAudioTrack" -> {
                val trackId = primitive("trackId").contentOrNullOrEmpty().takeIf { it.isNotBlank() }
                if (trackId == null) ConnectCommandIntent.Rejected else ConnectCommandIntent.SetAudioTrack(trackId)
            }
            "setSubtitleTrack" -> {
                val element = args["trackId"]
                if (element == null || element is kotlinx.serialization.json.JsonNull) {
                    ConnectCommandIntent.SetSubtitleTrack(null)
                } else {
                    val raw = primitive("trackId")?.contentOrNullOrEmpty().orEmpty()
                    if (raw.isBlank() || raw.equals("off", ignoreCase = true)) {
                        ConnectCommandIntent.SetSubtitleTrack(null)
                    } else {
                        ConnectCommandIntent.SetSubtitleTrack(raw)
                    }
                }
            }
            "showInfo" -> ConnectCommandIntent.ShowInfo(true)
            "dismissInfo" -> ConnectCommandIntent.ShowInfo(false)
            "cancelNext" -> ConnectCommandIntent.CancelNext
            "setRate" -> {
                val rate = primitive("rate")?.doubleOrNull?.toFloat() ?: return ConnectCommandIntent.Rejected
                if (!rate.isFinite() || rate <= 0f) ConnectCommandIntent.Rejected
                else ConnectCommandIntent.SetRate(rate.coerceIn(0.25f, 2.0f))
            }
            "stop" -> ConnectCommandIntent.Stop
            "setQuality", "slow" -> ConnectCommandIntent.Skipped("unsupported")
            else -> ConnectCommandIntent.Skipped("unsupported")
        }
    }

    fun seekTarget(requestMs: Long, durationMs: Long?): Long? {
        if (requestMs < 0L) return null
        return ConnectReceiverPolicy.clampSeek(requestMs, durationMs)
    }
}

private fun JsonPrimitive?.contentOrNullOrEmpty(): String =
    this?.let { if (it is kotlinx.serialization.json.JsonNull) "" else it.content } ?: ""

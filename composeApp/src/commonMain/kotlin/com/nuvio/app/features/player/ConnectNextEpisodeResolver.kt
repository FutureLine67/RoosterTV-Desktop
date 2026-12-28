package com.nuvio.app.features.player

import com.nuvio.app.connect.*
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

internal data class ConnectNextHandoff(
    val next: ConnectNext,
    val source: ConnectMediaSource?,
)

/**
 * Resolves the next episode and a playable HTTPS stream for an episode handoff. Returns null
 * when there is no next episode, it has not aired, or no connect-compatible stream resolves.
 */
internal suspend fun PlayerLaunch.resolveConnectNextHandoff(): ConnectNextHandoff? =
    resolveConnectNextHandoff(parentMetaId, parentMetaType, contentType, seasonNumber, episodeNumber)

internal suspend fun resolveConnectNextContent(catalogId: String, season: Int?, episode: Int?): ConnectNext? {
    if (season == null || episode == null) return null
    val videos = MetaDetailsRepository.fetch("series", catalogId)?.videos ?: return null
    val next = PlayerNextEpisodeRules.resolveNextEpisode(videos, season, episode) ?: return null
    if (!PlayerNextEpisodeRules.hasEpisodeAired(next.released)) return null
    val content = ConnectContent(kind = "episode", catalogId = catalogId, videoId = next.id,
        season = next.season ?: return null, episode = next.episode ?: return null).sanitized()
    return ConnectNext(ref = "next_" + (Random.nextLong() ushr 1).toString(36), content = content,
        preview = ConnectPreview(title = next.title.take(120)))
}

internal suspend fun resolveConnectNextHandoff(
    parentMetaId: String, parentMetaType: String, contentType: String?,
    seasonNumber: Int?, episodeNumber: Int?,
): ConnectNextHandoff? {
    val season = seasonNumber ?: return null
    val episode = episodeNumber ?: return null
    if (!parentMetaType.equals("series", ignoreCase = true) &&
        !contentType.equals("series", ignoreCase = true)
    ) return null
    return try {
        withTimeoutOrNull(25_000L) {
            val nextVideo = MetaDetailsRepository.fetch("series", parentMetaId)
                ?.videos
                ?.let { videos ->
                    PlayerNextEpisodeRules.resolveNextEpisode(videos, season, episode)
                } ?: return@withTimeoutOrNull null
            val nextSeason = nextVideo.season ?: return@withTimeoutOrNull null
            val nextEpisode = nextVideo.episode ?: return@withTimeoutOrNull null
            if (!PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released)) {
                return@withTimeoutOrNull null
            }
            PlayerStreamsRepository.loadEpisodeStreams(
                type = parentMetaType,
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
                parentMetaId = parentMetaId,
            )
            // Use the first playable HTTPS stream as soon as its addon answers, without waiting
            // for every other addon or plugin to finish its search.
            val source = PlayerStreamsRepository.episodeStreamsState
                .transformWhile { state ->
                    if (!PlayerStreamsRepository.episodeRequestMatches(parentMetaType, nextVideo.id, nextSeason, nextEpisode)) {
                        return@transformWhile false
                    }
                    val candidates = state.groups.flatMap { group -> group.streams }
                    val match = candidates.firstNotNullOfOrNull { candidate ->
                        resolveNextEpisodeSource(candidate, nextSeason, nextEpisode)
                    }
                    if (match != null) {
                        emit(match)
                        false
                    } else {
                        // A pending provider can still return the next episode.
                        state.isAnyLoading || state.groups.any { it.isLoading }
                    }
                }
                .firstOrNull() ?: return@withTimeoutOrNull null
            val content = ConnectContent(
                kind = "episode",
                catalogId = parentMetaId,
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
            ).sanitized()
            val title = ConnectIds.text(
                "S$nextSeason E$nextEpisode - ${nextVideo.title}",
                120,
            )?.let { ConnectPreview(title = it) }
            val ref = "next_" + (Random.nextLong() ushr 1).toString(36)
            ConnectNextHandoff(
                next = ConnectNext(ref = ref, content = content, preview = title),
                source = source,
            )
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private suspend fun resolveNextEpisodeSource(
    candidate: StreamItem,
    season: Int,
    episode: Int,
): ConnectMediaSource? {
    val resolved = when (
        val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
            candidate,
            season,
            episode,
        )
    ) {
        is DirectDebridPlayableResult.Success -> result.stream
        else -> return null
    }
    val url = resolved.playableDirectUrl?.trim().orEmpty()
    if (!url.startsWith("https://", ignoreCase = true)) return null
    val source = ConnectMediaSource(
        url = url,
        headers = sanitizePlaybackHeaders(resolved.behaviorHints.proxyHeaders?.request),
    )
    if (runCatching { ConnectMediaRules.descriptorFor(source, isGuest = false) }.isFailure) {
        return null
    }
    return source
}


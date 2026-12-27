package com.nuvio.app.features.player

import com.nuvio.app.connect.ConnectMediaRules
import com.nuvio.app.connect.ConnectMediaSource
import com.nuvio.app.connect.receiver.ConnectPlaybackRequest
import com.nuvio.app.connect.receiver.ConnectReceiverLocalResolver
import com.nuvio.app.connect.receiver.ConnectResolvedSource
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withTimeoutOrNull

/** Resolves one exact content identity through this desktop's configured sources. */
object DesktopConnectLocalResolver : ConnectReceiverLocalResolver {
    override suspend fun resolve(request: ConnectPlaybackRequest): ConnectResolvedSource? {
        if (request.mode != "local") return null
        val sourceProfile = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
        if (!request.isGuest && request.profileId != null && request.profileId != sourceProfile) return null
        val content = request.content
        val type = when (content.kind) {
            "movie" -> "movie"
            "episode", "series" -> "series"
            else -> return null
        }
        val videoId = content.videoId ?: content.catalogId ?: return null
        return try {
            withTimeoutOrNull(25_000L) {
                PlayerStreamsRepository.loadSources(type, videoId, content.season, content.episode, parentMetaId = content.catalogId)
                PlayerStreamsRepository.sourceState.transformWhile { state ->
                    if (com.nuvio.app.features.profiles.ProfileRepository.activeProfileId != sourceProfile) return@transformWhile false
                    if (!PlayerStreamsRepository.sourceRequestMatches(type, videoId, content.season, content.episode)) return@transformWhile false
                    val resolved = state.groups.flatMap { it.streams }.firstNotNullOfOrNull { candidate ->
                        val result = DirectDebridPlaybackResolver.resolveToPlayableStream(candidate, content.season, content.episode)
                        val stream = (result as? DirectDebridPlayableResult.Success)?.stream ?: return@firstNotNullOfOrNull null
                        val url = stream.playableDirectUrl ?: return@firstNotNullOfOrNull null
                        val headers = sanitizePlaybackHeaders(stream.behaviorHints.proxyHeaders?.request)
                        if (runCatching { ConnectMediaRules.descriptorFor(ConnectMediaSource(url, headers), isGuest = false) }.isFailure) return@firstNotNullOfOrNull null
                        ConnectResolvedSource(url, headers, stream.name, type, content.catalogId, videoId, content.season, content.episode)
                    }
                    if (resolved != null) {
                        if (com.nuvio.app.features.profiles.ProfileRepository.activeProfileId != sourceProfile) return@transformWhile false
                        emit(resolved)
                        false
                    } else state.isAnyLoading || state.groups.any { it.isLoading }
                }.firstOrNull()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

package com.nuvio.app.features.iptv

import androidx.compose.runtime.*
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.buildContinueWatchingEpisodeSubtitle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

internal val ContinueWatchingItem.providerProgress: Boolean get() =
    parentMetaId.startsWith("iptv:movie|") || parentMetaId.startsWith("iptv:series|") || parentMetaId.startsWith("vodstack:")

private fun ContinueWatchingItem.findTitle(state: IptvUiState): IptvVodItem? {
    val kind = when {
        parentMetaId.startsWith("iptv:movie|") -> IptvVodKind.MOVIE
        parentMetaId.startsWith("iptv:series|") -> IptvVodKind.SERIES
        parentMetaType == "movie" || parentMetaType == "iptv" && videoId == parentMetaId -> IptvVodKind.MOVIE
        else -> IptvVodKind.SERIES
    }
    val key = parentMetaId.removePrefix("iptv:")
    val external = parentMetaId.removePrefix("vodstack:")
    val id = key.substringAfterLast('|').toLongOrNull()
    return state.vodItems.firstOrNull { item ->
        item.kind == kind && if (parentMetaId.startsWith("vodstack:")) {
            item.source == IptvVodSource.VODSTACK && item.externalId == external
        } else {
            item.source == IptvVodSource.PROVIDER && item.id == id && item.key == key
        }
    }
}

internal fun ContinueWatchingItem.providerEpisode(): Pair<Int, Int>? {
    if (parentMetaType == "movie") return null
    if (seasonNumber != null && episodeNumber != null) return seasonNumber to episodeNumber
    if (!videoId.startsWith("$parentMetaId:")) return null
    val parts = videoId.removePrefix("$parentMetaId:").split(':')
    if (parts.size != 2) return null
    val season = parts[0].toIntOrNull() ?: return null
    val episode = parts[1].toIntOrNull() ?: return null
    return season to episode
}

internal fun ContinueWatchingItem.withProviderArtwork(
    item: IptvVodItem?, preview: MetaPreview?, details: MetaDetails?,
): ContinueWatchingItem {
    if (!providerProgress) return this
    val numbers = providerEpisode()
    val video = numbers?.let { (s, e) -> details?.videos?.firstOrNull { it.season == s && it.episode == e } }
    val art = details?.background ?: preview?.banner ?: preview?.landscapePoster ?: item?.backdrop ?: background
    // Old Windows versions put the poster in the logo field and omitted the season and episode.
    val legacy = poster == null && background == null
    val cover = details?.poster ?: preview?.poster ?: item?.logo ?: poster ?: logo
    val thumb = video?.thumbnail ?: episodeThumbnail
    return copy(
        parentMetaType = when (item?.kind) {
            IptvVodKind.MOVIE -> "movie"
            IptvVodKind.SERIES -> "series"
            null -> parentMetaType
        },
        title = details?.name ?: preview?.name ?: item?.displayTitle ?: title.takeUnless { it == parentMetaId } ?: "On Demand",
        poster = cover, logo = details?.logo ?: preview?.logo ?: logo?.takeUnless { legacy },
        background = art, imageUrl = thumb ?: art ?: cover ?: imageUrl,
        seasonNumber = numbers?.first, episodeNumber = numbers?.second,
        subtitle = buildContinueWatchingEpisodeSubtitle(numbers?.first, numbers?.second, video?.title ?: episodeTitle),
        episodeTitle = video?.title ?: episodeTitle, episodeThumbnail = thumb,
        pauseDescription = video?.overview ?: details?.description ?: preview?.description ?: item?.description ?: pauseDescription,
    )
}

@Composable
internal fun rememberVodProgress(items: List<ContinueWatchingItem>, profile: Int): List<ContinueWatchingItem> {
    val targets = remember(items) { items.filter { it.providerProgress } }
    if (targets.isEmpty()) return items
    val artwork by key(profile, targets) { produceState<Map<String, ContinueWatchingItem>>(emptyMap(), targets, profile) {
        value = emptyMap()
        IptvRepository.uiState.map { it.vodItems }.distinctUntilChanged { a, b -> a === b }.collect {
            val state = IptvRepository.uiState.value
            for (entry in targets) {
                val item = withContext(Dispatchers.Default) { entry.findTitle(state) }
                val key = entry.videoId
                if (key in value) continue
                if (item == null) continue
                if (entry.background != null && entry.logo != null && (entry.episodeThumbnail != null || entry.parentMetaType == "movie")) continue
                value = value + (key to entry.withProviderArtwork(item, null, null))
                val preview = withContext(Dispatchers.Default) { withTimeoutOrNull(6000) { vodArtwork(item) } }
                    ?: continue
                val details = preview.resumeMeta(entry.providerEpisode() != null)
                if (ProfileRepository.activeProfileId != profile) return@collect
                value = value + (key to entry.withProviderArtwork(item, preview, details))
            }
        }
    } }
    return items.map { entry ->
        if (!entry.providerProgress) entry else artwork[entry.videoId] ?: entry.withProviderArtwork(null, null, null)
    }
}

internal data class VodResumeTarget(val item: IptvVodItem, val episode: IptvEpisode?)

internal suspend fun ContinueWatchingItem.resolveProvider(
    state: IptvUiState,
    episodes: suspend (IptvVodItem) -> List<IptvSeason>,
): VodResumeTarget? {
    if (!providerProgress) return null
    val item = findTitle(state) ?: return null
    val target = if (item.kind == IptvVodKind.SERIES) {
        val (season, episode) = providerEpisode() ?: return null
        episodes(item).firstOrNull { it.season == season }?.episodes?.firstOrNull {
            it.season == season && it.episode == episode
        } ?: return null
    } else null
    return VodResumeTarget(item, target)
}

internal suspend fun ContinueWatchingItem.providerItem(): IptvVodItem? {
    val profile = ProfileRepository.activeProfileId
    IptvRepository.ensureLoaded()
    val state = withTimeoutOrNull(12000) {
        IptvRepository.uiState.first { findTitle(it) != null || (!it.refreshing && !it.vodstackLoading) }
    } ?: return null
    return findTitle(state)?.takeIf { ProfileRepository.activeProfileId == profile }
}

internal suspend fun ContinueWatchingItem.resumeProvider(fromStart: Boolean): PlayerLaunch? {
    val profile = ProfileRepository.activeProfileId
    providerItem() ?: return null
    val state = IptvRepository.uiState.value
    val target = resolveProvider(state) { item ->
        if (item.source == IptvVodSource.VODSTACK) {
            val source = state.vodstackSources.firstOrNull { it.key == item.playlistId } ?: return@resolveProvider emptyList()
            vodStackDetails(source, item).seasons
        } else {
            val playlist = state.playlists.firstOrNull { it.id == item.playlistId && it.enabled && it.importVod }
                ?: return@resolveProvider emptyList()
            IptvApi.seriesInfo(playlist, item.id).seasons
        }
    } ?: return null
    if (ProfileRepository.activeProfileId != profile) return null
    val launch = if (target.item.source == IptvVodSource.VODSTACK) {
        IptvRepository.vodStackLaunch(target.item, target.episode)
    } else IptvRepository.vodLaunch(target.item, target.episode)
    if (launch == null || ProfileRepository.activeProfileId != profile) return null
    return launch.copy(
        title = title, logo = logo, poster = poster ?: target.item.logo, background = background ?: target.item.backdrop,
        pauseDescription = pauseDescription, episodeThumbnail = episodeThumbnail,
        episodeTitle = episodeTitle ?: target.episode?.title, seasonNumber = target.episode?.season,
        episodeNumber = target.episode?.episode, initialPositionMs = if (fromStart) 0 else resumePositionMs,
        initialProgressFraction = if (fromStart) null else resumeProgressFraction,
    )
}

private suspend fun MetaPreview.resumeMeta(fetchEpisode: Boolean): MetaDetails? =
    try {
        (MetaDetailsRepository.peek(type, id) ?: if (fetchEpisode) {
            withContext(Dispatchers.Default) { withTimeoutOrNull(6000) { MetaDetailsRepository.fetch(type, id) } }
        } else null)?.takeIf { it.id == id && it.type == type }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

// Only the stream chooser uses catalog IDs. The original provider progress remains addressable.
internal fun ContinueWatchingItem.forCatalog(item: IptvVodItem, preview: MetaPreview, meta: MetaDetails?): ContinueWatchingItem? {
    if (!providerProgress || !preview.matchesItem(item) || preview.type != item.kind.name.lowercase()) return null
    val id = if (item.kind == IptvVodKind.MOVIE) meta?.defaultVideoId ?: preview.id else {
        val (s, e) = providerEpisode() ?: return null
        meta?.videos?.firstOrNull { it.season == s && it.episode == e }?.id ?: return null
    }
    return withProviderArtwork(item, preview, meta).copy(parentMetaId = preview.id, videoId = id)
}

internal suspend fun ContinueWatchingItem.catalogResume(): ContinueWatchingItem? {
    val item = providerItem() ?: return null
    val preview = withTimeoutOrNull(8000) { vodArtwork(item) } ?: return null
    return forCatalog(item, preview, preview.resumeMeta(true))
}

// A new exact catalog match should sync as a movie or episode on Android TV too.
// Never move an existing provider bookmark or change the source chosen by the user.
internal fun PlayerLaunch.withCatalogIdentity(
    item: IptvVodItem, preview: MetaPreview?, meta: MetaDetails?, hasProviderBookmark: Boolean,
): PlayerLaunch {
    if (hasProviderBookmark || preview == null || preview.id.isBlank() || !preview.matchesItem(item)) return this
    val details = meta?.takeIf { it.type == preview.type && it.id == preview.id }
    val video = when (item.kind) {
        IptvVodKind.MOVIE -> if (preview.type == "movie") details?.defaultVideoId ?: preview.id else return this
        IptvVodKind.SERIES -> {
            if (preview.type != "series" || seasonNumber == null || episodeNumber == null) return this
            details?.videos?.singleOrNull { it.season == seasonNumber && it.episode == episodeNumber }?.id ?: return this
        }
    }
    if (video.isBlank()) return this
    return copy(parentMetaId = preview.id, contentType = preview.type, parentMetaType = preview.type, videoId = video)
}

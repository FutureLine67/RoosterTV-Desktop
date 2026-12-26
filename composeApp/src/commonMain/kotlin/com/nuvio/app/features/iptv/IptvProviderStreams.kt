package com.nuvio.app.features.iptv

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal const val PROVIDER_VOD_GROUP = "iptv:on-demand"
private const val GROUP_NAME = "On Demand"
private val yearTag = Regex("""\s*[\[(]((?:19|20)\d{2})[\])]""")
private val decoration = Regex("""(?i)^(?:(?:4kdv|4k|uhd|fhd|hd|sd)\b\s*[-|:]?\s*|[a-z]{2}\s*\|\s*)""")
private val episodeTag = Regex("""(?i)\bS(\d{1,3})\s*E(\d{1,4})\b""")
private val adultCategory = Regex("""(?i)\b(?:adult|xxx|porn)\b|18\+""")
private val qualityTag = Regex("""(?i)\b(4kdv|4k|uhd|fhd|1080p|720p|hd|sd)\b""")

// Derived from Nuvio Plus IPTV's OnDemandRepository.sourcesFor and OnDemandStreams.
internal fun matchesProviderVodTitle(title: String, year: Int?, name: String, providerYear: String? = null): Boolean {
    val offeredYear = providerYear?.take(4)?.toIntOrNull() ?: yearTag.find(name)?.groupValues?.get(1)?.toIntOrNull()
    if (year != null && offeredYear != null && kotlin.math.abs(year - offeredYear) > 1) return false
    fun key(value: String): String = yearTag.replace(value, "").trim()
        .replace(decoration, "").lowercase().filter { it.isLetterOrDigit() }
    val wanted = key(title)
    return wanted.isNotEmpty() && wanted == key(name)
}

/** The quality a provider puts in a title, such as "4K" or "1080p". */
internal fun providerVodQuality(name: String): String? {
    val value = qualityTag.find(name)?.groupValues?.get(1)?.lowercase() ?: return null
    return when (value) {
        "4kdv", "4k", "uhd" -> "4K"
        "fhd", "1080p" -> "1080p"
        "720p" -> "720p"
        "hd" -> "HD"
        "sd" -> "SD"
        else -> null
    }
}

private fun providerVodQualityRank(name: String): Int = when (providerVodQuality(name)) {
    "4K" -> 5
    "1080p" -> 4
    "720p" -> 3
    "HD" -> 2
    "SD" -> 1
    else -> 0
}

/** One result for each playlist, keeping the best quality that playlist offers. */
internal fun bestProviderVodItems(items: List<IptvVodItem>): List<IptvVodItem> =
    items.groupBy { it.playlistId }.values.mapNotNull { versions ->
        versions.maxWithOrNull(
            compareBy<IptvVodItem> { providerVodQualityRank(it.name) }
                .thenBy { it.name.length },
        )
    }

/**
 * Category ids are only unique inside one playlist. A missing category is allowed,
 * so a playlist is never hidden because its catalog did not list the category.
 */
internal fun providerVodCategoryAllowed(
    categories: Map<String, IptvVodCategory>,
    item: IptvVodItem,
): Boolean {
    val category = categories["${item.playlistId}|${item.categoryId}"] ?: return true
    return !adultCategory.containsMatchIn(category.name)
}

/** The direct provider link for a movie or episode. */
internal fun providerDirectUrl(
    playlist: IptvPlaylist,
    item: IptvVodItem,
    kind: IptvVodKind,
    episode: IptvEpisode?,
): String? = when {
    playlist.kind == IptvSourceKind.M3U -> item.directUrl?.takeIf { it.isNotBlank() }
    playlist.isXtream && kind == IptvVodKind.MOVIE ->
        playlist.movieStreamUrl(item.id, item.containerExtension)
    playlist.isXtream && kind == IptvVodKind.SERIES ->
        episode?.let { playlist.seriesStreamUrl(it.id, it.containerExtension) }
    else -> null
}

/** The title line under a source: title, year, episode and episode name. */
internal fun providerVodSubtitle(
    item: IptvVodItem,
    season: Int?,
    episode: Int?,
    episodeTitle: String? = null,
): String {
    val parts = mutableListOf(item.name.trim())
    item.year?.takeIf { it.isNotBlank() && !item.name.contains(it) }?.let { parts += "($it)" }
    if (season != null && episode != null && episodeTag.find(item.name) == null) {
        parts += "S$season E$episode"
    }
    episodeTitle?.takeIf { it.isNotBlank() && !item.name.contains(it) }?.let { parts += it }
    return parts.joinToString(" • ")
}

internal fun iptvProviderSource(
    type: String,
    videoId: String,
    parentId: String?,
    season: Int?,
    episode: Int?,
): ServerStreamSource? {
    val kind = when (type) {
        "movie" -> IptvVodKind.MOVIE
        "series", "tv" -> IptvVodKind.SERIES
        else -> return null
    }
    if (kind == IptvVodKind.SERIES && (season == null || episode == null)) return null
    IptvRepository.ensureLoaded()
    if (IptvRepository.uiState.value.playlists.none { it.enabled && it.importVod }) return null
    val profile = ProfileRepository.activeProfileId
    return ServerStreamSource(PROVIDER_VOD_GROUP, GROUP_NAME, preferred = false) {
        val snapshot = withTimeoutOrNull(8_000) { IptvRepository.uiState.first { !it.refreshing || it.vodItems.isNotEmpty() } }
            ?: IptvRepository.uiState.value
        val sources = snapshot.playlists.filter { it.enabled && it.importVod }.associateBy { it.id }
        val categories = snapshot.vodCategories.associateBy { "${it.playlistId}|${it.id}" }
        val id = parentId ?: videoId.substringBeforeEpisode()
        val meta = MetaDetailsRepository.peek(type, id)
            ?: MetaDetailsRepository.uiState.value.meta?.takeIf { it.id == id && it.type == type }
            ?: MetaDetailsRepository.fetch(type, id)
        if (meta == null || meta.name.isBlank()) return@ServerStreamSource emptyList()
        if (ProfileRepository.activeProfileId != profile) return@ServerStreamSource emptyList()
        val matching = withContext(Dispatchers.Default) { snapshot.vodItems.asSequence()
            .filter { it.kind == kind && it.source == IptvVodSource.PROVIDER && it.playlistId in sources }
            .filter { providerVodCategoryAllowed(categories, it) }
            .filter { item ->
                val tag = episodeTag.find(item.name)
                if (kind == IptvVodKind.SERIES && item.directUrl != null) {
                    tag != null && tag.groupValues[1].toInt() == season && tag.groupValues[2].toInt() == episode &&
                        OnDemandStreams.matches(meta, item.copy(name = item.name.substring(0, tag.range.first).trimEnd(' ', '-', '_')))
                } else OnDemandStreams.matches(meta, item)
            }
            .toList() }
        if (ProfileRepository.activeProfileId != profile) return@ServerStreamSource emptyList()

        // Resolve language/quality variants in small batches. A missing or timed-out
        // season on one provider should not hide an available episode on another.
        val out = mutableListOf<StreamItem>()
        val ordered = matching.distinctBy { it.key }.sortedByDescending { providerVodQualityRank(it.name) }
        for (batch in ordered.chunked(3)) {
            if (ProfileRepository.activeProfileId != profile) return@ServerStreamSource emptyList()
            out += coroutineScope {
                batch.map { item ->
                    async {
                        val playlist = sources[item.playlistId] ?: return@async emptyList<StreamItem>()
                        withTimeoutOrNull(15_000) { providerStreams(item, playlist, kind, season, episode, profile) }.orEmpty()
                    }
                }.awaitAll().flatten()
            }
        }
        val device = com.nuvio.app.features.player.DeviceLanguagePreferences.preferredLanguageCodes().firstOrNull()
        if (ProfileRepository.activeProfileId != profile || device == null) {
            if (ProfileRepository.activeProfileId == profile) out else emptyList()
        } else out.sortedBy { stream ->
            when {
                com.nuvio.app.features.player.languageMatchesPreference(stream.onDemandAudioLanguage, device) -> 0
                stream.onDemandAudioLanguage == null &&
                    com.nuvio.app.features.player.languageMatchesPreference(stream.onDemandCatalogLanguage, device) -> 1
                else -> 2
            }
        }
    }
}

private suspend fun providerStreams(
    item: IptvVodItem,
    playlist: IptvPlaylist,
    kind: IptvVodKind,
    season: Int?,
    episode: Int?,
    profile: Int,
): List<StreamItem> {
    if (ProfileRepository.activeProfileId != profile) return emptyList()
    val providerEpisode = if (kind == IptvVodKind.SERIES && playlist.isXtream && item.directUrl == null) {
        try {
            IptvApi.seriesInfo(playlist, item.id).seasons.flatMap { it.episodes }
                .firstOrNull { it.season == season && it.episode == episode }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    } else {
        null
    }
    if (kind == IptvVodKind.SERIES && playlist.isXtream && providerEpisode == null) return emptyList()
    if (ProfileRepository.activeProfileId != profile) return emptyList()

    // Keep provider credentials out of the stream list. Use the same account ticket as the On Demand tab.
    val url = try {
        IptvRepository.vodLaunch(item, providerEpisode)?.sourceUrl ?: return emptyList()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return emptyList()
    }
    val headers = if (playlist.kind == IptvSourceKind.M3U && playlist.userAgent.isNotBlank()) {
        mapOf("User-Agent" to playlist.userAgent)
    } else {
        emptyMap()
    }
    val description = listOfNotNull(
        providerVodSubtitle(item, season, episode, providerEpisode?.title),
        providerEpisode?.audioLanguage?.let { "${it.uppercase()} audio" },
        VodSourceEdition.label(item.name)?.let { "Catalog: $it" }
            ?: "Audio language unknown".takeIf { providerEpisode?.audioLanguage == null },
    ).joinToString(" · ")
    val title = providerEpisode?.let { "${item.name} • S${it.season} E${it.episode}" } ?: item.name
    return listOf(
        providerStream(
            item = item,
            name = item.playlistName,
            description = description,
            url = url,
            title = title,
            headers = headers,
            audioLanguage = providerEpisode?.audioLanguage,
        ),
    )
}

private fun providerStream(
    item: IptvVodItem,
    name: String,
    description: String,
    url: String,
    title: String,
    headers: Map<String, String>,
    audioLanguage: String?,
): StreamItem = StreamItem(
    name = name,
    title = title,
    description = description,
    url = url,
    addonName = GROUP_NAME,
    addonId = PROVIDER_VOD_GROUP,
    onDemandAudioLanguage = audioLanguage,
    onDemandCatalogLanguage = VodSourceEdition.label(item.name),
    behaviorHints = StreamBehaviorHints(
        filename = item.name,
        proxyHeaders = headers.takeIf { it.isNotEmpty() }?.let { StreamProxyHeaders(request = it) },
    ),
)

private fun String.substringBeforeEpisode(): String =
    replace(Regex(""":\d+:\d+$"""), "")

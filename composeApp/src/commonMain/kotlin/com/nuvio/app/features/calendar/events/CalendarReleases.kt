package com.nuvio.app.features.calendar.events

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.sports.SportsTime
import com.nuvio.app.features.sports.parseIsoUtcMs
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One upcoming episode or movie release for a title the user already follows. */
internal data class CalendarRelease(
    val key: String,
    val title: String,
    val subtitle: String,
    val poster: String?,
    val startMs: Long,
    val contentId: String,
    val type: String = "series",
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val episodeId: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val released: String? = null,
)

/**
 * Finds future releases for the shows and movies the user follows. A title is
 * followed when it is in the library or in Continue Watching. The add-on or TMDB
 * metadata gives the episode dates; a title with no dates adds nothing.
 */
internal object CalendarReleasesRepository {
    private const val CACHE_MS = 30 * 60 * 1000L
    private const val MAX_TITLES = 24
    private const val KEEP_PAST_MS = 7 * 24 * 60 * 60 * 1000L

    private val cache = mutableMapOf<String, Pair<Long, List<CalendarRelease>>>()
    private val mutex = Mutex()

    fun clearCache() {
        cache.clear()
    }

    fun homeRelease(item: com.nuvio.app.features.watchprogress.ContinueWatchingItem): CalendarRelease? {
        val start = item.released?.let(::releaseMs) ?: return null
        val type = releaseType(item.parentMetaType) ?: return null
        val subtitle = listOfNotNull(item.seasonNumber?.let { "S$it" }, item.episodeNumber?.let { "E$it" },
            item.episodeTitle).joinToString(" · ").ifBlank { item.subtitle }
        return CalendarRelease(
            key = "release|$type|${item.parentMetaId}|${item.videoId}",
            title = item.title, subtitle = subtitle, poster = item.poster, startMs = start,
            contentId = item.parentMetaId, type = type, logo = item.logo,
            background = item.background ?: item.episodeThumbnail ?: item.imageUrl,
            description = item.pauseDescription,
        )
    }

    suspend fun load(bells: List<CalendarFollow> = emptyList(), bellsOnly: Boolean = false): List<CalendarRelease> {
        val refs = LinkedHashMap<String, Pair<String, String>>()
        bells.forEach { refs["${it.type}|${it.id}"] = it.type to it.id }
        val limit = refs.size + MAX_TITLES
        if (!bellsOnly) LibraryRepository.uiState.value.items.forEach { item ->
            val type = releaseType(item.type) ?: return@forEach
            refs.putIfAbsent("$type|${item.id}", type to item.id)
        }
        if (!bellsOnly) WatchProgressRepository.uiState.value.continueWatchingEntries.forEach { entry ->
            val type = releaseType(entry.parentMetaType) ?: return@forEach
            refs.putIfAbsent("$type|${entry.parentMetaId}", type to entry.parentMetaId)
        }
        if (refs.isEmpty()) return emptyList()

        val now = SportsTime.nowMs()
        val profile = ProfileRepository.activeProfileId
        val releases = coroutineScope {
            refs.entries.take(limit).chunked(6).flatMap { batch ->
                batch.map { (id, ref) -> async {
                    if (ProfileRepository.activeProfileId != profile) return@async emptyList()
                    val key = "$profile|$id"
                    val hit = mutex.withLock {
                        cache[key]?.takeIf { now - it.first < CACHE_MS }?.second
                    }
                    if (hit != null) return@async hit
                    val meta = try {
                        MetaDetailsRepository.fetch(ref.first, ref.second)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    } ?: return@async emptyList()
                    if (ProfileRepository.activeProfileId != profile) return@async emptyList()
                    val found = releasesOf(meta, now)
                    mutex.withLock { cache[key] = now to found }
                    found
                } }.awaitAll()
            }
        }.flatten()

        // Old releases stay for a week so Recently aired is not empty.
        return releases
            .filter { it.startMs >= now - KEEP_PAST_MS }
            .distinctBy { it.key }
            .sortedBy { it.startMs }
    }

    internal fun releasesOf(meta: MetaDetails, now: Long): List<CalendarRelease> {
        val series = releaseType(meta.type) == "series"
        val videos = if (!series && meta.videos.none { !it.released.isNullOrBlank() } &&
            meta.releaseInfo?.take(10)?.let { it.length == 10 && it[4] == '-' && it[7] == '-' } == true) {
            listOf(com.nuvio.app.features.details.MetaVideo(meta.defaultVideoId ?: meta.id, meta.name, released = meta.releaseInfo))
        } else meta.videos
        return videos.mapNotNull { video ->
            val date = video.released?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val startMs = releaseMs(date) ?: return@mapNotNull null
            if (startMs < now - KEEP_PAST_MS) return@mapNotNull null
            val code = if (series) {
                if (video.season != null && video.episode != null) {
                    "S${video.season}E${video.episode}"
                } else {
                    "Next episode"
                }
            } else {
                "Movie release"
            }
            val subtitle = buildString {
                append(code)
                video.title
                    .takeIf { it.isNotBlank() && !it.equals(meta.name, ignoreCase = true) }
                    ?.let { append(" · ").append(it) }
            }
            CalendarRelease(
                key = "release|${meta.type}|${meta.id}|${video.id}",
                title = meta.name,
                subtitle = subtitle,
                poster = meta.poster,
                startMs = startMs,
                contentId = meta.id,
                type = if (series) "series" else "movie",
                background = video.thumbnail ?: meta.background,
                logo = meta.logo,
                description = video.overview ?: meta.description,
                episodeId = video.id, season = video.season, episode = video.episode,
                episodeTitle = video.title, released = date,
            )
        }
    }

    private fun releaseType(raw: String): String? = when (raw.lowercase()) {
        "series", "tv", "show", "anime", "anime-series" -> "series"
        "movie" -> "movie"
        else -> null
    }

    /** A date-only release is put at noon UTC so the local day is stable. */
    private fun releaseMs(raw: String): Long? {
        val text = raw.trim()
        val value = if (text.length <= 10) "${text}T12:00:00Z" else text
        return parseIsoUtcMs(value).takeIf { it > 0L }
    }
}

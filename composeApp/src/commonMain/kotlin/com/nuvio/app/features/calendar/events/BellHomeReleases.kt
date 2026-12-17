package com.nuvio.app.features.calendar.events

import com.nuvio.app.features.watchprogress.ContinueWatchingItem

/** Select one recent or upcoming release per title. Never use an invented episode or replace progress. */
internal fun bellHomeReleases(
    releases: List<CalendarRelease>,
    now: Long,
    showUpcoming: Boolean,
    excluded: Set<String>,
    watched: (CalendarRelease) -> Boolean,
): Map<String, Pair<Long, ContinueWatchingItem>> {
    val week = 7 * 86400000L
    return releases.asSequence().filter { release ->
        release.contentId !in excluded && release.episodeId.isNotBlank() &&
            release.startMs in (now - week)..(if (showUpcoming) now + week else now) &&
            (release.type == "movie" || (release.season ?: 0) > 0 && release.episode != null) && !watched(release)
    }.groupBy { it.contentId }.mapValues { (_, entries) ->
        val release = entries.filter { it.startMs <= now }.maxByOrNull { it.startMs } ?: entries.minBy { it.startMs }
        val available = release.startMs <= now
        val card = ContinueWatchingItem(
            parentMetaId = release.contentId, parentMetaType = release.type, videoId = release.episodeId,
            title = release.title, subtitle = release.subtitle, imageUrl = release.background ?: release.poster,
            logo = release.logo, poster = release.poster, background = release.background,
            seasonNumber = release.season, episodeNumber = release.episode, episodeTitle = release.episodeTitle,
            episodeThumbnail = release.background, pauseDescription = release.description, released = release.released,
            isNextUp = true, isReleaseAlert = available, resumePositionMs = 0L, durationMs = 0L, progressFraction = 0f,
        )
        release.startMs.coerceAtMost(now) to card
    }
}

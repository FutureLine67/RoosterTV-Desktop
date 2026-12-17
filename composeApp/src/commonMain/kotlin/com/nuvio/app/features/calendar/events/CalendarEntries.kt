package com.nuvio.app.features.calendar.events

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme
import com.nuvio.app.features.sports.SportsGame
import com.nuvio.app.features.sports.SportsTime

internal enum class CalendarKind { SPORTS, SHOW, RELEASE }

/** One row in the Calendar: a game or a guide airing. */
internal data class CalendarEntry(
    val key: String,
    val kind: CalendarKind,
    val title: String,
    val subtitle: String,
    val startMs: Long,
    val stopMs: Long,
    val live: Boolean = false,
    val channel: IptvChannel? = null,
    val channelCount: Int = 1,
    val gameId: String? = null,
    /** Poster for a release from the library or Continue Watching. */
    val poster: String? = null,
) {
    val endLabel: String get() = SportsTime.clock(stopMs)
}

/**
 * Merges the games loaded for one day with the user's own guide listings for the
 * same day. The same show on several channels becomes one row with a channel count.
 * Sports rows open the Sports tab; guide rows play their channel when the airing
 * is live, and otherwise open Live TV.
 */
internal fun buildCalendarEntries(
    day: String,
    nowMs: Long,
    games: List<SportsGame>,
    channels: List<IptvChannel>,
    programmes: Map<String, List<IptvProgramme>>,
    hiddenChannels: Set<String>,
    hiddenGroups: Set<String>,
    dayOf: (Long) -> String,
    followedTeamKeys: Set<String> = emptySet(),
    onlyFollowed: Boolean = false,
    limit: Int = 500,
    gameChannels: Map<String, IptvChannel> = emptyMap(),
): List<CalendarEntry> {
    val entries = mutableListOf<CalendarEntry>()

    games.forEach { game ->
        if (onlyFollowed && game.teams.none { team -> team.key in followedTeamKeys }) return@forEach
        val subtitle = buildString {
            append(game.league.name)
            when {
                game.live -> append(" · LIVE")
                game.finished -> append(" · Final")
                else -> append(" · ").append(SportsTime.clock(game.startMs))
            }
            if (game.broadcasts.isNotBlank()) append(" · ").append(game.broadcasts)
        }
        entries += CalendarEntry(
            key = "sports|${game.matchKey}",
            kind = CalendarKind.SPORTS,
            title = game.name,
            subtitle = subtitle,
            startMs = game.startMs,
            stopMs = game.startMs + 3 * 3_600_000L,
            live = game.live,
            channel = gameChannels[game.matchKey],
            gameId = game.id,
        )
    }

    val shows = LinkedHashMap<String, CalendarEntry>()
    channels.forEach { channel ->
        if (channel.key in hiddenChannels || channel.groupId in hiddenGroups) return@forEach
        val listings = channel.epgChannelId?.let { programmes[it] }.orEmpty()
        listings.forEach { programme ->
            if (programme.title.isBlank()) return@forEach
            val startsToday = dayOf(programme.startMs) == day
            val endsToday = dayOf((programme.stopMs - 1L).coerceAtLeast(programme.startMs)) == day
            if (!startsToday && !endsToday) return@forEach
            val bucket = programme.startMs / (5 * 60_000L)
            val key = "show|${normalize(programme.title)}|$bucket"
            val live = nowMs >= programme.startMs && nowMs < programme.stopMs
            val existing = shows[key]
            if (existing == null) {
                shows[key] = CalendarEntry(
                    key = key,
                    kind = CalendarKind.SHOW,
                    title = programme.title,
                    subtitle = channel.groupName,
                    startMs = programme.startMs,
                    stopMs = programme.stopMs,
                    live = live,
                    channel = channel,
                    channelCount = 1,
                )
            } else {
                shows[key] = existing.copy(channelCount = existing.channelCount + 1)
            }
        }
    }
    // Keep every game: a long guide must not push the games out of the list.
    val roomForShows = (limit - entries.size).coerceAtLeast(0)
    entries += shows.values
        .sortedWith(compareBy({ it.startMs }, { it.title.lowercase() }))
        .take(roomForShows)

    return entries.sortedWith(compareBy({ it.startMs }, { it.title.lowercase() }))
}

/**
 * The Calendar's sports list. It is not tied to one day: every future game from
 * the followed teams and the big leagues is here, plus the last result of a
 * followed team when the caller adds it to [games].
 */
internal fun sportsCalendarEntries(games: List<SportsGame>, nowMs: Long): List<CalendarEntry> =
    games
        .filter { it.startMs > 0L }
        .distinctBy { it.matchKey }
        .map { game ->
            val subtitle = buildString {
                append(game.league.name)
                when {
                    game.live -> append(" · LIVE")
                    game.finished -> append(" · Final")
                    else -> append(" · ").append(SportsTime.clock(game.startMs))
                }
                if (game.note.isNotBlank()) append(" · ").append(game.note)
                if (game.broadcasts.isNotBlank()) append(" · ").append(game.broadcasts)
            }
            CalendarEntry(
                key = "sports|${game.matchKey}",
                kind = CalendarKind.SPORTS,
                title = if (game.name.contains("TBD", ignoreCase = true) && game.note.isNotBlank()) {
                    game.note
                } else {
                    game.name
                },
                subtitle = subtitle,
                startMs = game.startMs,
                stopMs = game.startMs + 3 * 3_600_000L,
                live = game.live,
                gameId = game.id,
            )
        }
        .sortedBy { it.startMs }

/** The Calendar's release list: future episodes and movie releases. */
internal fun releaseCalendarEntries(releases: List<CalendarRelease>): List<CalendarEntry> =
    releases.map { release ->
        CalendarEntry(
            key = release.key,
            kind = CalendarKind.RELEASE,
            title = release.title,
            subtitle = release.subtitle,
            startMs = release.startMs,
            stopMs = release.startMs + 3_600_000L,
            poster = release.poster,
        )
    }.sortedBy { it.startMs }

private fun normalize(title: String): String =
    // Strip guide decoration while keeping episode identifiers and distinguishing subtitles.
    title.replace(Regex("""(?i)^\s*(?:new(?: episode)?|premiere)\s*[:|\-]\s*"""), "")
        .replace(Regex("""(?i)\s*\[(?:new|hd|fhd|uhd|4k|live|premiere)]"""), "")
        .lowercase()
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        .trim()

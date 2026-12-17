package com.nuvio.app.features.sports

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme

/** How sure the app is that a channel carries a game. */
internal enum class SportsMatchConfidence {
    MANUAL,
    STRONG,
    LIKELY,
    TENTATIVE,
    ;

    val weight: Int
        get() = when (this) {
            MANUAL -> 4
            STRONG -> 3
            LIKELY -> 2
            TENTATIVE -> 1
        }
}

/** One channel from the user's own playlists that looks like it carries a game. */
internal data class SportsChannelHit(
    val channel: IptvChannel,
    val reason: String,
    val confidence: SportsMatchConfidence,
    val programmeTitle: String? = null,
    val programmeStartMs: Long = 0L,
    val network: String? = null,
) {
    val strong: Boolean
        get() = confidence == SportsMatchConfidence.MANUAL || confidence == SportsMatchConfidence.STRONG
}

/**
 * Matches a game to channels in the user's own guide. It searches the guide from
 * 8 hours before now to 56 hours after now, the same window the Android app uses.
 *
 * Evidence order:
 * - both teams in a guide title: strong
 * - both teams across a guide title and description: strong
 * - a team and its league in a guide title: likely
 * - one team in a guide title or description: likely
 * - a team in the channel name only: maybe
 * - a broadcaster in the channel name only: maybe
 *
 * Studio, replay, highlights and press-conference titles are rejected. Anything
 * the user picked by hand is added by SportsRepository, not by this matcher.
 */
internal object SportsMatcher {
    const val WINDOW_BACK_MS = 8L * 3_600_000L
    const val WINDOW_AHEAD_MS = 56L * 3_600_000L

    internal const val MAX_HITS = 40

    private val loopMarker = Regex("""(?i)\b24\s*[/x-]\s*7\b|\b247\s*[:|]""")
    internal fun loopChannel(channel: IptvChannel) =
        loopMarker.containsMatchIn(channel.name) || loopMarker.containsMatchIn(channel.groupName)

    private val matchup = Regex("""(?i)\s(?:vs\.?|v\.?|at|versus|@)\s""")
    private val emptySlot = Regex("""(?i)\bno\s+events?\b|\boff[\s-]?air\b""")
    private val numberedEventFeed = Regex("""(?i)\b(?:espn|disney|sec|acc)\s*(?:\+|plus)\s*(?:events?\s*)?#?\d+\b""")
    private val fillerPhrases = listOf(
        "sportscenter",
        "sports center",
        "nba countdown",
        "nfl live",
        "studio",
        "pregame",
        "pre-game",
        "postgame",
        "post-game",
        "halftime",
        "half-time",
        "highlights",
        "classic",
        "replay",
        "encore",
        "best of",
        "breakdown",
        "film room",
        "press conference",
        "red carpet",
        "draw show",
        "talk show",
        "analysis",
        "wrap-up",
        "wrap up",
    )

    private val national = setOf(
        "espn", "espn2", "espnu", "espnews", "espn plus", "espn deportes", "fs1", "fs2", "nfl net", "nfl network", "nfln",
        "nba tv", "nhl net", "nhl network", "mlb net", "mlb network", "tnt", "tbs", "trutv", "usa net", "usa network",
        "cbssn", "cbs sports network", "btn", "big ten network", "secn", "sec network", "accn", "acc network",
        "golf", "golf channel", "tennis channel", "fox deportes", "tudn", "univision", "telemundo", "universo", "peacock",
        "prime video", "paramount plus", "apple tv", "netflix", "bein sports", "nbcsn", "mlb tv", "max", "truetv",
        // UK, Canada, Australia: these don't vary by local market the way US RSNs do.
        "sky sports", "sky sports main event", "sky sports football", "sky sports premier league", "sky sports arena",
        "tnt sports", "dazn", "itv", "itv1", "itv4", "bbc", "bbc one", "bbc two", "bbc iplayer",
        "tsn", "sportsnet", "sportsnet one", "ctv", "cbc",
        "fox sports australia", "kayo", "stan sport", "seven", "nine", "optus sport"
    )

    private val eventStopWords = setOf(
        "2024", "2025", "2026", "2027",
        "grand", "prix", "race", "round", "session", "day", "final", "finals",
        "cup", "game", "match", "tournament", "championship", "series", "week",
        "night", "the", "and", "vs", "at", "of", "live",
    )

    fun isFillerTitle(title: String): Boolean =
        fillerPhrases.any { phrase -> title.contains(phrase, ignoreCase = true) }

    fun rank(
        game: SportsGame,
        channels: List<IptvChannel>,
        programmesFor: (IptvChannel) -> List<IptvProgramme>,
        nowMs: Long,
        hiddenChannels: Set<String>,
        hiddenGroups: Set<String>,
    ): List<SportsChannelHit> {
        if (game.league.guideOnly) {
            // Bind a listing to its actual airing, including simulcasts on other providers.
            return channels.asSequence().filterNot { it.key in hiddenChannels || it.groupId in hiddenGroups || loopChannel(it) }
                .mapNotNull { channel ->
                    val airing = programmesFor(channel).firstOrNull {
                        it.startMs == game.startMs && it.title.trim().equals(game.name.trim(), ignoreCase = true)
                    } ?: return@mapNotNull null
                    SportsChannelHit(channel, "Exact guide listing", SportsMatchConfidence.STRONG, airing.title, airing.startMs)
                }.take(MAX_HITS).toList()
        }
        val leagueTokens = listOf(game.league.short, game.league.name)
            .map { it.trim() }
            .filter { it.length >= 3 }
            .distinctBy { it.lowercase() }
        val broadcasts = broadcastTokens(game, leagueTokens)
        val eventTokens = if (game.hasTeams) emptyList() else eventNameTokens(game)
        if (!game.hasTeams && eventTokens.isEmpty()) return emptyList()

        val networkCounts = mutableMapOf<String, Int>()
        return channels.asSequence()
            .filterNot { channel -> channel.key in hiddenChannels || channel.groupId in hiddenGroups || loopChannel(channel) }
            .mapNotNull { channel ->
                bestHit(
                    game = game,
                    channel = channel,
                    listings = programmesFor(channel),
                    nowMs = nowMs,
                    leagueTokens = leagueTokens,
                    broadcasts = broadcasts,
                    eventTokens = eventTokens,
                )
            }
            .sortedWith(
                compareByDescending<SportsChannelHit> { it.confidence.weight }
                    .thenByDescending { hit -> hit.strong && broadcasts.any { containsWord(hit.channel.name, it) } }
                    .thenBy { it.channel.groupName.lowercase() }
                    .thenBy { it.channel.name.lowercase() },
            )
            .filter { hit ->
                val network = hit.network ?: return@filter true
                val count = networkCounts.getOrElse(network) { 0 }
                networkCounts[network] = count + 1
                count < (if (network in national) 8 else 12)
            }
            .take(MAX_HITS)
            .toList()
    }

    private fun bestHit(
        game: SportsGame,
        channel: IptvChannel,
        listings: List<IptvProgramme>,
        nowMs: Long,
        leagueTokens: List<String>,
        broadcasts: List<String>,
        eventTokens: List<String>,
    ): SportsChannelHit? {
        if (emptySlot.containsMatchIn(channel.name)) return null
        var best: Hit? = null
        listings.forEach { programme ->
            if (programme.stopMs < nowMs - WINDOW_BACK_MS) return@forEach
            if (programme.startMs > nowMs + WINDOW_AHEAD_MS) return@forEach
            if (game.live && !programme.isLive(nowMs)) return@forEach
            if (programme.stopMs - programme.startMs >= 6 * 3600000L) return@forEach
            if (isFillerTitle(programme.title)) return@forEach
            val hit = guideHit(game, programme, leagueTokens, eventTokens) ?: return@forEach
            if (best == null || hit.confidence.weight > best!!.confidence.weight) {
                best = hit.copy(programmeTitle = programme.title, programmeStartMs = programme.startMs)
            }
        }
        best?.let { hit ->
            return SportsChannelHit(
                channel = channel,
                reason = hit.reason,
                confidence = hit.confidence,
                programmeTitle = hit.programmeTitle,
                programmeStartMs = hit.programmeStartMs,
            )
        }

        // Event channels often still name last week's opponents. A single nickname
        // in a different matchup is weaker evidence than a neutral network name.
        val named = game.teams.filter { teamMatches(channel.name, it) }
        if (game.hasTeams && matchup.containsMatchIn(channel.name) && named.size < 2) return null
        if (game.hasTeams && named.size == 2) {
            return SportsChannelHit(channel, "Channel names both teams", SportsMatchConfidence.STRONG)
        }
        val nameTeam = named.firstOrNull()?.takeUnless { game.live && game.hasTeams }
        if (nameTeam != null) {
            return SportsChannelHit(
                channel = channel,
                reason = "Channel name matches ${nameTeam.displayName}",
                confidence = SportsMatchConfidence.TENTATIVE,
            )
        }
        if (eventTokens.any { token -> containsWord(channel.name, token) }) {
            return SportsChannelHit(
                channel = channel,
                reason = "Channel name matches the event",
                confidence = SportsMatchConfidence.TENTATIVE,
            )
        }
        val broadcaster = broadcasts.firstOrNull { token ->
            containsWord(channel.name, token)
        }
        if (broadcaster != null) {
            // Numbered feeds rotate between events. A network alone cannot identify the game.
            if (numberedEventFeed.containsMatchIn(channel.name) || isFillerTitle(channel.name)) return null
            val network = broadcaster.lowercase().replace("+", " plus").trim()
            if (game.live) {
                val airing = listings.firstOrNull { it.isLive(nowMs) }
                if (airing == null && network !in national) return null
                if (airing != null && (matchup.containsMatchIn(airing.title) || isFillerTitle(airing.title) ||
                    (leagueTokens + game.league.sport).none { containsWord(airing.title, it) })) return null
            }
            return SportsChannelHit(
                channel = channel,
                reason = "Broadcaster channel ($broadcaster)",
                network = network,
                confidence = SportsMatchConfidence.TENTATIVE,
            )
        }
        return null
    }

    private fun guideHit(
        game: SportsGame,
        programme: IptvProgramme,
        leagueTokens: List<String>,
        eventTokens: List<String>,
    ): Hit? {
        val title = programme.title
        val bothTeams = game.hasTeams && game.teams.all { team -> teamMatches(title, team) }
        if (bothTeams) return Hit("Guide lists both teams", SportsMatchConfidence.STRONG)

        // Use the title and description together, as the Android IPTV matcher does.
        val description = programme.description.orEmpty()
        if (game.hasTeams && game.teams.all { team -> teamMatches(title, team) || teamMatches(description, team) }) {
            return Hit("Guide identifies the matchup", SportsMatchConfidence.STRONG)
        }

        if (!game.hasTeams) {
            val eventHits = eventTokens.count { token -> containsWord(title, token) }
            val leagueHit = leagueTokens.any { token -> containsWord(title, token) }
            return when {
                eventHits >= 2 || (eventHits == 1 && leagueHit) ->
                    Hit("Guide lists the event", SportsMatchConfidence.STRONG)
                eventHits == 1 -> Hit("Guide mentions the event", SportsMatchConfidence.LIKELY)
                else -> null
            }
        }

        val titleTeam = game.teams.firstOrNull { team -> teamMatches(title, team) }
        if (game.live && (matchup.containsMatchIn(title) ||
            (leagueTokens + game.league.sport).none { containsWord(title, it) } &&
            game.teams.none { it.name.isNotBlank() && containsWord(title, it.name) })) return null
        if (titleTeam != null) {
            val leagueHit = leagueTokens.any { token -> containsWord(title, token) }
            return if (leagueHit) {
                Hit(
                    "Guide lists ${titleTeam.displayName} and ${game.league.short}",
                    SportsMatchConfidence.LIKELY,
                )
            } else {
                Hit("Guide lists ${titleTeam.displayName}", SportsMatchConfidence.LIKELY)
            }
        }

        val descriptionTeam = game.teams.firstOrNull { team -> teamMatches(description, team) }
        if (descriptionTeam != null) {
            return Hit("Description lists ${descriptionTeam.displayName}", SportsMatchConfidence.LIKELY)
        }
        return null
    }

    private fun broadcastTokens(game: SportsGame, leagueTokens: List<String>): List<String> =
        game.broadcasts.split(',', '/', '&', '|')
            .flatMap { part -> listOf(part.trim(), part.trim().substringBefore(" TV").trim()) }
            .filter { token ->
                // A channel that is only the league's own name is not evidence for a game.
                token.length >= 3 && leagueTokens.none { league -> token.contains(league, ignoreCase = true) }
            }
            .distinctBy { it.lowercase() }

    private fun eventNameTokens(game: SportsGame): List<String> =
        game.name.split(Regex("[^A-Za-z0-9]+"))
            .map { it.trim() }
            .filter { it.length >= 4 && it.lowercase() !in eventStopWords }
            .distinctBy { it.lowercase() }

    private fun teamMatches(text: String, team: SportsTeam): Boolean {
        if (team.short.equals("IU Indy", ignoreCase = true) && containsWord(text, "IU Indianapolis")) return true
        return listOf(team.name, team.short, team.abbr)
            .map { it.trim() }
            .filter { it.length >= 3 }
            .any { token -> containsWord(text, token) }
    }

    private fun containsWord(text: String, token: String): Boolean {
        if (text.isBlank() || token.isBlank()) return false
        val lower = text.lowercase()
        val needle = token.lowercase()
        var start = lower.indexOf(needle)
        while (start >= 0) {
            val before = lower.getOrNull(start - 1)
            val after = lower.getOrNull(start + needle.length)
            val beforeOk = before == null || !before.isLetterOrDigit()
            val afterOk = after == null || !after.isLetterOrDigit()
            if (beforeOk && afterOk) return true
            start = lower.indexOf(needle, start + 1)
        }
        return false
    }

    private data class Hit(
        val reason: String,
        val confidence: SportsMatchConfidence,
        val programmeTitle: String? = null,
        val programmeStartMs: Long = 0L,
    )
}

package com.nuvio.app.features.sports

import com.nuvio.app.features.iptv.IptvUiState

// Android TV's guide-only leagues match programme titles in the current profile.
private val guideWords = mapOf(
    "guide/boxing" to listOf("Boxing"),
    "guide/wwe" to listOf("WWE", "SmackDown", "Monday Night Raw", "WWE Raw", "NXT", "WrestleMania", "Royal Rumble", "SummerSlam", "Survivor Series"),
    "guide/aew" to listOf("AEW", "AEW Dynamite", "AEW Collision", "AEW Rampage", "All Elite Wrestling"),
    "guide/wrestling" to listOf("TNA Wrestling", "TNA iMPACT", "NJPW", "Wrestling"),
    "guide/motogp" to listOf("MotoGP"),
    "guide/rugby-union" to listOf("Rugby Union"),
    "guide/rugby-league" to listOf("Rugby League", "Super League", "NRL", "Challenge Cup", "State of Origin"),
    "guide/cricket" to listOf("Cricket", "Test Match", "The Ashes", "IPL", "T20", "The Hundred", "ODI"),
    "guide/darts" to listOf("Darts"),
    "guide/snooker" to listOf("Snooker"),
    "guide/horse-racing" to listOf("Horse Racing", "ITV Racing", "Racing TV", "Live Racing"),
    "guide/cycling" to listOf("Cycling", "Tour de France", "Giro", "Vuelta"),
)

internal val SportsLeague.guideOnly: Boolean get() = id.startsWith("guide/")

private val guideLeagueByWord = guideWords.flatMap { (id, terms) ->
    terms.map { it.lowercase() to id }
}.toMap()
private val guideTerms = Regex(
    guideLeagueByWord.keys.sortedByDescending { it.length }.joinToString("|", prefix = "\\b(?:", postfix = ")\\b") {
        Regex.escape(it)
    }, RegexOption.IGNORE_CASE,
)

private val punctuation = Regex("""[^\p{L}\p{M}\p{N}]+""")
private fun phrase(title: String) = title.lowercase().replace(punctuation, " ").trim()
internal fun uniqueSportsTitles(titles: List<String>): List<String> =
    titles.map { it.trim() }.filter { phrase(it).isNotEmpty() }.distinctBy(::phrase)

internal class SportsTitleFilter(titles: List<String>) {
    private val phrases = uniqueSportsTitles(titles).map { " ${phrase(it)} " }
    fun matches(title: String): Boolean {
        if (phrases.isEmpty()) return false
        val text = " ${phrase(title)} "
        return phrases.any { it in text }
    }
}

// Live guide rules and show lists shared with Android TV's SportsCatalog.
private val repeats = SportsTitleFilter(listOf(
    "highlights", "replay", "classic", "classics", "rewind", "recap", "review", "reaction",
        "condensed", "mini match", "extended", "best of", "in 60", "in 90", "encore", "re air", "reair",
        "magazine", "preview show", "goals", "match of the day", "motd", "uncut", "repeat",
        "this week in", "bottom line", "untold", "vault", "biography",
        // UK guides shorten highlights ("PL: Brighton v Leeds Hlts"); re-runs of a game shown "as live".
        "hlts", "highlight", "rerun", "re run", "as live"
))
private val retrospectives = SportsTitleFilter(listOf(
    "greatest moments", "moments", "documentary", "countdown", "top 10", "top 25", "top 50", "story of",
        "the deal with", "legends", "icons", "rivals", "chronicle", "most wanted", "in the 70s", "in the 80s",
        "in the 90s", "in the 2000s", "ruthless aggression", "table for 3", "broken skull", "break it down",
        "wwe 24", "behind the", "inside the", "retrospective", "anthology", "unreleased"
))
private val weeklyShows = SportsTitleFilter(listOf(
    "raw", "smackdown", "nxt", "evolution", "dynamite", "collision", "rampage", "battle of the belts",
        "impact", "tna", "njpw",
    "wrestlemania", "royal rumble", "summerslam", "survivor series", "elimination chamber", "money in the bank",
        "saturday night's main event", "saturday nights main event", "night of champions", "crown jewel", "backlash",
        "bad blood", "clash in paris", "wrestlepalooza", "all in", "all out", "full gear", "revolution", "double or nothing",
        "worlds end", "forbidden door", "grand slam", "bound for glory", "slammiversary", "hard to kill", "rebellion",
        "halloween havoc", "wargames", "dynasty", "great american bash", "stand and deliver", "vengeance day"
))
private val promotions = SportsTitleFilter(listOf("WWE", "AEW", "TNA", "NJPW", "All Elite Wrestling", "Impact Wrestling"))
private val liveDescription = SportsTitleFilter(listOf("live coverage", "live action", "coverage of"))
private val liveLabel = Regex("""(?i)\blive\b|ᴸᴵⱽᴱ|ᴸⁱᵛᵉ""")
private val loopTitle = Regex("""(?i)\b24\s*[/x-]\s*7\b""")

private fun isBroadcast(id: String, channel: String, title: String, description: String, followed: Boolean): Boolean {
    if (loopTitle.containsMatchIn(title) || repeats.matches(title)) return false
    val clean = phrase(title).removePrefix("live ").removePrefix("new ")
    if (clean.isBlank() || clean == phrase(channel)) return false
    val terms = guideWords[id].orEmpty()
    val wrestling = id in setOf("guide/wwe", "guide/aew", "guide/wrestling")
    if (wrestling) {
        if (retrospectives.matches(title)) return false
        val show = clean.removePrefix("friday night ").removePrefix("monday night ")
        if (!promotions.matches(title) && terms.none { ("$show ").startsWith(phrase(it) + " ") }) return false
    }
    if (followed || liveLabel.containsMatchIn(title) || phrase(description).startsWith("live ") ||
        liveDescription.matches(description)) return true
    return (id == "guide/wwe" || id == "guide/aew") && weeklyShows.matches(title) &&
        !SportsTitleFilter(terms).matches(channel)
}

private val namedEvent = SportsLeague("guide/names", "Other", "Followed names", "TV", teamSport = false)

internal fun guideSportsEvents(
    iptv: IptvUiState, day: String, now: Long, preferences: SportsRowPreferences = SportsRowPreferences(),
): List<SportsGame> {
    val excluded = SportsTitleFilter(preferences.excludedGuideTitles)
    val followed = SportsTitleFilter(preferences.words)
    if (iptv.programmes.isEmpty()) return emptyList()
    val seen = mutableSetOf<String>()
    val events = linkedMapOf<String, SportsGame>()
    for (channel in iptv.channels) {
        val epgId = channel.epgChannelId ?: continue
        if (channel.key in iptv.hiddenChannels || channel.groupId in iptv.hiddenGroups ||
            SportsMatcher.loopChannel(channel) || !seen.add(epgId)) continue
        for (show in iptv.programmesFor(channel)) {
            val word = guideTerms.find(show.title)?.value
            val requested = followed.matches(show.title)
            if (word == null && !requested) continue
            if (excluded.matches(show.title)) continue
            if (!isOnLocalDay(show.startMs, day) || show.stopMs <= show.startMs ||
                SportsMatcher.isFillerTitle(show.title) || show.title.contains("Boxing Day", true)) continue
            val league = word?.let { guideLeagueByWord[it.lowercase()] }?.let(SportsCatalog::league) ?: namedEvent
            if (show.stopMs - show.startMs >= 6 * 3600000L ||
                !isBroadcast(league.id, channel.name, show.title, show.description.orEmpty(), requested)) continue
            val event = SportsGame(
                id = "${show.startMs}|${show.title.trim().lowercase()}",
                league = league, name = show.title, shortName = show.title, startMs = show.startMs,
                state = when {
                    show.isLive(now) -> "in"
                    show.stopMs <= now -> "post"
                    else -> "pre"
                },
                statusDetail = show.description.orEmpty(), statusShort = if (show.isLive(now)) "Live" else "",
                home = null, away = null, broadcasts = channel.name, endMs = show.stopMs,
            )
            if (event.matchKey !in events) events[event.matchKey] = event
        }
    }
    return events.values.toList()
}

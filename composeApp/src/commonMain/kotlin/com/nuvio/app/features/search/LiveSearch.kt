package com.nuvio.app.features.search

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvProgramme
import com.nuvio.app.features.iptv.IptvUiState

internal data class LiveSearchHit(val channel: IptvChannel, val program: IptvProgramme?)

// Same matching rules as RoosterTV Android TV's LiveTvSearch.kt.
private const val MAX_HITS = 200
private const val UPCOMING_WINDOW_MS = 6L * 60 * 60 * 1000

/** Words after a channel's name that only say which copy it is (its quality). */
private val QUALITY_WORDS = setOf("hd", "fhd", "uhd", "sd", "4k", "hevc", "h265", "backup", "1080p", "720p")

/** The channel's name without its region prefix and quality tags: "US: TNT HD" -> "tnt". */
private fun cleanChannelName(name: String): String =
    name.substringAfterLast(':').substringAfterLast('|').trim().lowercase()
        .split(' ', '-', '_').filter { it.isNotEmpty() && it !in QUALITY_WORDS }.joinToString(" ")

/** How good this copy is, best first: 4K, then FHD, HD, no tag, SD, and backups last. */
private fun qualityRank(name: String): Int {
    val words = name.lowercase().split(' ', '-', '_', '|', ':', '(', ')', '[', ']').filter { it.isNotEmpty() }.toSet()
    return when {
        "backup" in words -> 5
        words.any { it == "4k" || it == "uhd" || it == "2160p" } -> 0
        words.any { it == "fhd" || it == "1080p" } -> 1
        words.any { it == "hd" || it == "720p" || it == "hevc" || it == "h265" } -> 2
        "sd" in words -> 4
        else -> 3
    }
}

/** 0 = the channel's name is exactly [q], 1 = starts with it, 2 = a word in it starts with it, 3 = contains it. */
private fun nameMatchTier(name: String, q: String): Int {
    // "US: CNN HD" / "UK | TNT Sports 1" -> "cnn" / "tnt sports 1": no region prefix, no quality tags.
    val words = name.substringAfterLast(':').substringAfterLast('|').trim().lowercase()
        .split(' ', '-', '_').filter { it.isNotEmpty() && it !in QUALITY_WORDS }
    val clean = words.joinToString(" ")
    // Quality words typed in the search ("tnt hd") are dropped like the ones in channel names.
    val query = q.lowercase().split(' ').filter { it.isNotEmpty() && it !in QUALITY_WORDS }.joinToString(" ")
        .ifEmpty { q.lowercase() }
    return when {
        clean == query -> 0
        clean.startsWith(query) -> 1
        words.any { it.startsWith(query) } -> 2
        else -> 3
    }
}

private data class RankedChannel(val channel: IptvChannel, val tier: Int, val name: String, val quality: Int)

internal fun searchLiveTv(state: IptvUiState, query: String, now: Long): List<LiveSearchHit> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    val enabled = state.playlists.filter { it.enabled && it.importLive }.mapTo(hashSetOf()) { it.id }
    val visible = state.channels.filter {
        it.playlistId in enabled && it.groupId !in state.hiddenGroups &&
            (state.hiddenChannels.isEmpty() || it.key !in state.hiddenChannels)
    }
    // Cache the rank per channel. Some provider lists contain thousands of HD copies.
    val ranked = visible.mapNotNull { channel ->
        val number = channel.number.toString() == q
        if (!number && !channel.name.contains(q, ignoreCase = true)) return@mapNotNull null
        RankedChannel(channel, if (number) 0 else nameMatchTier(channel.name, q),
            cleanChannelName(channel.name), qualityRank(channel.name))
    }.sortedWith(compareBy({ it.tier }, { it.name }, { it.quality }))
    val seen = hashSetOf<String>()
    val hits = ArrayList<LiveSearchHit>()
    for ((channel) in ranked) {
        if (!seen.add(channel.key)) continue
        hits += LiveSearchHit(channel, state.programmesFor(channel).firstOrNull { it.isLive(now) })
        if (hits.size == MAX_HITS) return hits
    }
    if (state.programmes.isEmpty()) return hits
    // Multiple feeds may use the same XMLTV id. Scan each schedule only once.
    val matches = mutableMapOf<String, IptvProgramme?>()
    for (channel in visible) {
        val id = channel.epgChannelId ?: continue
        if (id !in matches) {
            matches[id] = state.programmesFor(channel).asSequence()
                .filter { it.stopMs > now && it.startMs < now + UPCOMING_WINDOW_MS && it.title.contains(q, true) }
                .minByOrNull { it.startMs }
        }
        val program = matches[id] ?: continue
        if (!seen.add(channel.key)) continue
        hits += LiveSearchHit(channel, program)
        if (hits.size == MAX_HITS) break
    }
    return hits
}

// Provider EPG labels use raised letters for LIVE and NEW. Keep ordinary words in titles.
private object GuideTitleMarks {
    private val LIVE_MARK = Regex("""^\s*live\s*[:\-–|]\s*""", RegexOption.IGNORE_CASE)
    private val NEW_MARK = Regex("""^\s*new\s*[:\-–|]\s*|\s*[(\[]\s*new\s*[)\]]\s*""", RegexOption.IGNORE_CASE)
    private const val SMALL = "ᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁⱽᵂᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᶦᶫᶰᶸᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ⁰¹²³⁴⁵⁶⁷⁸⁹⁺"
    private const val PLAIN = "abdeghijklmnoprtuvwabcdefghijklmnoprstuvwxyzilnuabcdefghijklmnoprstuvwyz0123456789+"
    private val smallRun = Regex("[$SMALL]+(?:\\s*[$SMALL]+)*")

    private fun plainOf(run: String): String = buildString {
        run.forEach { ch -> val i = SMALL.indexOf(ch); if (i >= 0) append(PLAIN[i]) }
    }

    fun clean(raw: String): String = raw.replace(smallRun) {
        when (plainOf(it.value)) {
            "live", "new" -> " "
            else -> it.value
        }
    }.replace(LIVE_MARK, "").replace(NEW_MARK, " ").trim().ifBlank { raw }
}

internal fun LiveSearchHit.displayTitle(): String =
    program?.title?.takeIf { it.isNotBlank() }?.let(GuideTitleMarks::clean) ?: channel.name

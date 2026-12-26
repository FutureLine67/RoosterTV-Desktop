package com.nuvio.app.features.iptv

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An IPTV match uses the catalog title, never an arbitrary first search result. */
internal object OnDemandStreams {
    private val dated = Regex("""(?:^|[\s_-])[\[(]?((?:19|20)\d\d)[\])]?\s*$""")
    private val year = Regex("""(?:19|20)\d\d""")
    private val quality = Regex("""(?i)(?:\s+|[\[|(_-])[\[|(_ -]*(?:4KDV|4K|UHD|FHD|HD|1080p|720p|2160p|HDR|HEVC)[\])]?\s*$""")
    private val prefix = Regex("""^(?:[A-Z]{2,3}\s*\||(?:US|UK|EN|FR|ES|DE|IT|NL|PT|JP|CA|AU|ENG|(?i:4KDV|4K|UHD|FHD|HD))\s*[|:])\s*""")
    // Only consider provider language tags with an explicit separator. Ordinary title words stay intact.
    private val language = Regex("""(?i)(?:\s*[-_|]\s*|\s*[\[(])(?:eng?|es[p]?|fr[a]?|it[a]?|de[u]?|pl|pt|nl|tr|ar|ru|sv|sc|sub|msub|multi|dub|dubbed|vostfr|vf|latino|spa|ger|pol|por)[\])]?\s*$""")
    private val datedLanguage = Regex("""[\[(](?:19|20)\d\d[\])]\s+(EN|ES|FR|DE|PL|IT|MULTI)$""")
    private val region = Regex("""(?i)\s*[\[(](?:US|UK|AU|CA)[\])]$""")
    private val punctuation = Regex("""[^\p{L}\p{N}]+""")
    private fun normalize(name: String) = name.lowercase().replace(punctuation, " ").trim()

    /** Catalog lookup only. Keep the provider's original label and stream id for playback. */
    fun catalogName(name: String): String {
        var label = name.trim()
        repeat(7) {
            val suffix = datedLanguage.find(label)
            val decoration = quality.find(label) ?: language.find(label) ?: region.find(label) ?: prefix.find(label)
            val tag = dated.find(label)?.takeIf { it.range.first > 0 && label[it.range.first] != '-' }
            val next = when {
                suffix != null -> label.substringBeforeLast(suffix.groupValues[1])
                decoration != null -> label.removeRange(decoration.range)
                tag != null && label.last() in ")]" -> label.take(tag.range.first)
                else -> return label
            }.trim()
            if (next.isBlank()) return label
            label = next
        }
        return label
    }

    private fun titleMatches(wanted: String, name: String, expectedYear: String?, providerYear: String?): Boolean {
        if (wanted.isEmpty()) return false
        if (expectedYear != null && providerYear != null && expectedYear != providerYear) return false
        var label = name.trim()
        // Check the intact title before stripping any decoration, including numeric movie titles.
        repeat(7) {
            val normalized = normalize(label)
            if (normalized == wanted) return true
            datedLanguage.find(label)?.let {
                label = label.substringBeforeLast(it.groupValues[1]).trimEnd()
            }
            val tag = dated.find(label)?.takeIf { it.range.first > 0 }
            if (tag != null && expectedYear != null && tag.groupValues[1] != expectedYear) return false
            val next = when {
                tag != null -> label.take(tag.range.first)
                else -> {
                    val decoration = quality.find(label) ?: language.find(label) ?: region.find(label) ?: prefix.find(label)
                    if (decoration == null) return false
                    label.removeRange(decoration.range)
                }
            }
            label = next.trim()
        }
        return false
    }

    fun matches(meta: MetaDetails, item: IptvVodItem): Boolean {
        if ((meta.type == "movie") != (item.kind == IptvVodKind.MOVIE)) return false
        val external = item.externalId.removePrefix("vodstack:")
        if (external.isNotEmpty() && (external == meta.id || external == meta.imdbId)) return true
        if (external.startsWith("tt") && (meta.id.startsWith("tt") || meta.imdbId != null)) return false
        val wanted = normalize(meta.name)
        if (wanted.isEmpty()) return false
        val alternate = when (wanted) {
            "legends of tomorrow" -> "dc s legends of tomorrow"
            "dc s legends of tomorrow" -> "legends of tomorrow"
            else -> null
        }
        val expectedYear = meta.releaseInfo?.let { year.find(it)?.value }
        val providerYear = item.year?.let { year.find(it)?.value }
        return listOfNotNull(wanted, alternate).any { candidate ->
            item.name.contains(candidate.substringBefore(' '), ignoreCase = true) &&
                titleMatches(candidate, item.name, expectedYear, providerYear)
        }
    }

    /** An exact series hit must not be buried behind dozens of titles containing the same letters. */
    fun search(items: List<IptvVodItem>, categories: List<IptvVodCategory>, query: String, limit: Int = 48): List<IptvVodItem> {
        val wanted = normalize(query)
        if (wanted.length < 2 || limit <= 0) return emptyList()
        val byCategory = categories.associateBy { "${it.playlistId}|${it.id}" }
        val firstToken = wanted.substringBefore(' ')
        val results = List(4) { mutableListOf<IptvVodItem>() }
        val seen = mutableSetOf<String>()
        for (item in items) {
            if (!item.name.contains(firstToken, true)) continue
            val text = normalize(item.name)
            if (!text.contains(wanted) || !providerVodCategoryAllowed(byCategory, item) || !seen.add(item.key)) continue
            val tier = when {
                text == wanted -> 0
                titleMatches(wanted, item.name, null, null) -> 1
                text.startsWith(wanted) -> 2
                else -> 3
            }
            if (results[tier].size < limit) results[tier].add(item)
            if (results[0].size == limit) break
        }
        return results.flatten().take(limit)
    }

    fun available(type: String): Boolean {
        if (type != "series" && type != "tv" && type != "movie") return false
        val state = IptvRepository.uiState.value
        return state.vodstackSources.isNotEmpty() || state.playlists.any { it.enabled && it.importVod }
    }

    fun sources(type: String, videoId: String, parentId: String?, season: Int?, episode: Int?): List<ServerStreamSource> {
        if (!available(type)) return emptyList()
        val id = parentId?.takeIf { it.isNotBlank() } ?: if (type == "series" || type == "tv") {
            videoId.replace(Regex(""":\d+:\d+$"""), "")
        } else videoId
        val profile = ProfileRepository.activeProfileId
        val kind = if (type == "series" || type == "tv") IptvVodKind.SERIES else IptvVodKind.MOVIE
        val parts = videoId.split(':')
        val seasonNo = season ?: parts.getOrNull(parts.size - 2)?.toIntOrNull()
        val episodeNo = episode ?: parts.lastOrNull()?.toIntOrNull()
        if (kind == IptvVodKind.SERIES && (seasonNo == null || episodeNo == null)) return emptyList()
        val cached = MetaDetailsRepository.peek(type, id)
            ?: MetaDetailsRepository.uiState.value.meta?.takeIf { it.type == type && it.id == id }
        val state = IptvRepository.uiState.value
        val providerSource = iptvProviderSource(type, videoId, id, seasonNo, episodeNo)
        return listOfNotNull(providerSource) + state.vodstackSources.mapIndexed { index, stack ->
            val key = stack.key
            val provider = stack.name
            val groupId = "roostertv-vod:$profile:$index"
            val label = "On Demand · $provider"
            ServerStreamSource(groupId, label, preferred = false) {
                val meta = cached ?: MetaDetailsRepository.fetch(type, id) ?: return@ServerStreamSource emptyList()
                withContext(Dispatchers.Default) {
                    if (ProfileRepository.activeProfileId != profile) return@withContext emptyList()
                    if (stack !in IptvRepository.uiState.value.vodstackSources) return@withContext emptyList()
                    val local = state.vodItems.asSequence().filter { it.playlistId == key && it.kind == kind && matches(meta, it) }
                        .distinctBy { it.key }.take(6).toList()
                    val items = if (local.isEmpty()) {
                        vodStackItems(stack, kind, VODSTACK_SEARCH_CATALOG, vodStackSearch(stack, kind, meta.name))
                            .filter { matches(meta, it) }.distinctBy { it.key }.take(6)
                    } else local
                    items.mapNotNull { item ->
                        try {
                            val target = if (kind == IptvVodKind.SERIES) {
                                val seasons = vodStackDetails(stack, item).seasons
                                seasons.firstOrNull { it.season == seasonNo }?.episodes
                                    ?.firstOrNull { it.episode == episodeNo && it.season == seasonNo } ?: return@mapNotNull null
                            } else null
                            if (ProfileRepository.activeProfileId != profile) return@mapNotNull null
                            val launch = IptvRepository.vodStackLaunch(item, target)
                            if (launch == null || ProfileRepository.activeProfileId != profile) return@mapNotNull null
                            StreamItem(name = meta.name, title = launch.title, url = launch.sourceUrl,
                                sourceName = provider, addonId = groupId, addonName = label,
                                behaviorHints = StreamBehaviorHints(proxyHeaders = StreamProxyHeaders(
                                    request = launch.sourceHeaders, response = launch.sourceResponseHeaders)))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }
        }
    }
}

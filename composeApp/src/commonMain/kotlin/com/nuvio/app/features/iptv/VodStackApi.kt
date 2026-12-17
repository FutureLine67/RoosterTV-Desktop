package com.nuvio.app.features.iptv

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.httpGetText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One VODStack add-on saved in the signed-in account. VODStack sends movies and series in the
 * same shape as a Stremio add-on: a manifest with catalogs, then one JSON file per catalog,
 * title and stream. Only the add-on link is stored here; the catalog is read again on each
 * launch, so the library always matches the account.
 */
internal data class VodStackSource(
    /** Local key, used as the playlist id of its titles. */
    val key: String,
    val name: String,
    /** The add-on link without /manifest.json. */
    val baseUrl: String,
    /** Query part of the add-on link, kept for deployments that need a token. */
    val query: String,
    val catalogs: List<VodStackCatalog>,
)

internal data class VodStackCatalog(
    val id: String,
    val name: String,
    val kind: IptvVodKind,
)

internal data class VodStackMeta(
    val id: String,
    val name: String,
    val poster: String?,
    val year: String?,
    val description: String?,
)

internal data class VodStackVideo(
    val id: String,
    val season: Int,
    val episode: Int,
    val title: String,
)

internal data class VodStackDetails(
    val plot: String?,
    val seasons: List<IptvSeason>,
    val note: String? = null,
)

internal const val VODSTACK_SEARCH_CATALOG = "vodstack_search"

/** The VODStack add-ons of the account: enabled, with a loaded manifest. */
internal fun vodStackSources(addons: List<ManagedAddon>): List<VodStackSource> =
    addons
        .asSequence()
        .filter { it.enabled }
        .mapNotNull { addon -> addon.manifest?.takeIf { it.servesVodStack() }?.let(::vodStackSource) }
        .distinctBy { it.key }
        .toList()

private fun AddonManifest.servesVodStack(): Boolean =
    id.contains("vodstack", ignoreCase = true) ||
        name.contains("vodstack", ignoreCase = true) ||
        catalogs.any { it.id.startsWith("vodstack_", ignoreCase = true) }

private fun vodStackSource(manifest: AddonManifest): VodStackSource {
    val path = manifest.transportUrl.substringBefore("?").trimEnd('/')
    val base = path.removeSuffix("/manifest.json")
    return VodStackSource(
        key = "vodstack:$base",
        name = manifest.name.takeIf { it.isNotBlank() } ?: "VODStack",
        baseUrl = base,
        query = manifest.transportUrl.substringAfter("?", ""),
        catalogs = manifest.catalogs.mapNotNull { catalog ->
            val kind = when (catalog.type.lowercase()) {
                "movie" -> IptvVodKind.MOVIE
                "series" -> IptvVodKind.SERIES
                else -> null
            } ?: return@mapNotNull null
            // Search rows need a query, so they are not loaded as normal rows.
            if (catalog.extra.any { it.isRequired }) return@mapNotNull null
            VodStackCatalog(
                id = catalog.id,
                name = catalog.name.ifBlank { catalog.id },
                kind = kind,
            )
        },
    )
}

/** Reads one catalog row. VODStack sends 100 titles per page. */
internal suspend fun vodStackCatalog(
    source: VodStackSource,
    catalog: VodStackCatalog,
    skip: Int = 0,
): List<VodStackMeta> {
    // Stremio-style pages carry the skip in the path; VODStack reads it from there.
    val page = skip.coerceAtLeast(0)
    val path = "catalog/${typeOf(catalog.kind)}/${encodeSegment(catalog.id)}.json"
        .let { url -> if (page > 0) url.removeSuffix(".json") + "/skip=$page.json" else url }
    return parseMetas(fetchJson(withQuery(source, path, emptyList())))
}

/** Searches the add-on's own index; only titles the library has come back. */
internal suspend fun vodStackSearch(
    source: VodStackSource,
    kind: IptvVodKind,
    query: String,
): List<VodStackMeta> {
    val text = query.trim()
    if (text.isEmpty()) return emptyList()
    val path = "catalog/${typeOf(kind)}/$VODSTACK_SEARCH_CATALOG/search=${encodeSegment(text)}.json"
    return parseMetas(fetchJson(withQuery(source, path, emptyList())))
}

internal suspend fun vodStackStream(
    source: VodStackSource,
    kind: IptvVodKind,
    id: String,
): String? {
    if (id.isBlank()) return null
    val path = "stream/${typeOf(kind)}/${encodeSegment(id)}.json"
    val root = fetchJson(withQuery(source, path, emptyList())) ?: return null
    return (root["streams"] as? JsonArray).orEmpty()
        .mapNotNull { element -> (element as? JsonObject)?.text("url") }
        .firstOrNull()
}

/** Plot and episode list for one title (a series reads the add-on's own episode list). */
internal suspend fun vodStackDetails(source: VodStackSource, item: IptvVodItem): VodStackDetails {
    var meta = readMeta(source, item.kind, item.externalId)
    if (item.kind == IptvVodKind.SERIES && meta?.videos.isNullOrEmpty() && !item.externalId.startsWith("vodstack:")) {
        // A title matched to IMDb has no episode list under its IMDb id. The add-on's search
        // finds the same title under its own id, which carries the episodes.
        val matches = runCatching { vodStackSearch(source, item.kind, item.name) }.getOrDefault(emptyList())
        val match = matches.firstOrNull {
            it.id.startsWith("vodstack:") && it.name.equals(item.name, ignoreCase = true)
        }
        if (match != null) meta = readMeta(source, item.kind, match.id) ?: meta
    }
    val videos = meta?.videos.orEmpty()
    return VodStackDetails(
        plot = meta?.description?.takeIf { it.isNotBlank() } ?: item.description,
        seasons = seasonsOf(videos),
        note = when {
            item.kind != IptvVodKind.SERIES -> null
            videos.isNotEmpty() -> null
            else -> "VODStack has no episode list for this title yet."
        },
    )
}

internal fun vodStackItems(
    source: VodStackSource,
    kind: IptvVodKind,
    catalogId: String,
    metas: List<VodStackMeta>,
): List<IptvVodItem> =
    metas
        .map { meta ->
            IptvVodItem(
                playlistId = source.key,
                playlistName = source.name,
                categoryId = catalogId,
                kind = kind,
                id = stableId(meta.id),
                name = meta.name,
                logo = meta.poster,
                year = meta.year,
                source = IptvVodSource.VODSTACK,
                externalId = meta.id,
                description = meta.description,
            )
        }
        .distinctBy { it.key }

// ----- parsing ----------------------------------------------------------------------

internal fun parseMetas(root: JsonObject?): List<VodStackMeta> =
    (root?.get("metas") as? JsonArray).orEmpty()
        .mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.text("id") ?: return@mapNotNull null
            VodStackMeta(
                id = id,
                name = obj.text("name") ?: "Untitled",
                poster = obj.text("poster"),
                year = obj.text("releaseInfo")?.take(4)?.takeIf { value ->
                    value.length == 4 && value.all(Char::isDigit)
                },
                description = obj.text("description"),
            )
        }

internal fun parseVideos(meta: JsonObject): List<VodStackVideo> =
    (meta["videos"] as? JsonArray).orEmpty()
        .mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.text("id") ?: return@mapNotNull null
            val season = obj.text("season")?.toIntOrNull() ?: return@mapNotNull null
            val episode = obj.text("episode")?.toIntOrNull() ?: return@mapNotNull null
            VodStackVideo(
                id = id,
                season = season,
                episode = episode,
                title = obj.text("title")?.takeIf { it.isNotBlank() } ?: "Episode $episode",
            )
        }
        .distinctBy { it.id }
        .sortedWith(compareBy({ it.season }, { it.episode }))

internal fun seasonsOf(videos: List<VodStackVideo>): List<IptvSeason> =
    videos
        .groupBy { it.season }
        .toSortedMap()
        .map { (season, rows) ->
            IptvSeason(
                season = season,
                episodes = rows.map { video ->
                    IptvEpisode(
                        id = 0L,
                        season = video.season,
                        episode = video.episode,
                        title = video.title,
                        containerExtension = "",
                        externalId = video.id,
                    )
                },
            )
        }

// ----- HTTP -------------------------------------------------------------------------

private val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

private suspend fun fetchJson(url: String): JsonObject? =
    runCatching {
        json.parseToJsonElement(httpGetText(url)) as? JsonObject
    }.getOrNull()

private data class MetaInfo(val description: String?, val videos: List<VodStackVideo>)

private suspend fun readMeta(source: VodStackSource, kind: IptvVodKind, id: String): MetaInfo? {
    if (id.isBlank()) return null
    val path = "meta/${typeOf(kind)}/${encodeSegment(id)}.json"
    val meta = fetchJson(withQuery(source, path, emptyList()))?.get("meta") as? JsonObject ?: return null
    return MetaInfo(
        description = meta.text("description"),
        videos = parseVideos(meta),
    )
}

private fun typeOf(kind: IptvVodKind): String =
    if (kind == IptvVodKind.MOVIE) "movie" else "series"

private fun withQuery(source: VodStackSource, path: String, params: List<Pair<String, String>>): String {
    val parts = buildList {
        if (source.query.isNotBlank()) add(source.query)
        params.forEach { (key, value) -> add("$key=$value") }
    }
    val base = "${source.baseUrl.trimEnd('/')}/$path"
    return if (parts.isEmpty()) base else "$base?${parts.joinToString("&")}"
}

private const val HEX = "0123456789ABCDEF"

/** Keeps path separators out of a value and leaves ":" alone (VODStack ids use it). */
private fun encodeSegment(value: String): String = buildString {
    for (char in value) {
        if ((char.code < 128 && (char.isLetterOrDigit() || char in "-_.~:"))) {
            append(char)
        } else {
            char.toString().encodeToByteArray().forEach { byte ->
                val code = byte.toInt() and 0xFF
                append('%')
                append(HEX[code shr 4])
                append(HEX[code and 0xF])
            }
        }
    }
}

private fun stableId(value: String): Long {
    val hash = value.hashCode().toLong()
    return (hash and 0x7FFF_FFFFL) + 1L
}

private fun JsonObject.text(key: String): String? {
    val element: JsonElement = this[key] ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && !it.equals("null", true) }
}

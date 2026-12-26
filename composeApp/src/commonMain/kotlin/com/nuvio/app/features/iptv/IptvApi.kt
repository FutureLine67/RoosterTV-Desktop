package com.nuvio.app.features.iptv

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.errors.IOException
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class IptvHttpException(val statusCode: Int, message: String) : Exception(message)

internal data class XtreamAccountInfo(
    val status: String,
    val expiresAtMs: Long,
    val maxConnections: Int,
    val activeConnections: Int,
    val serverTimezone: String? = null,
)

/** Everything one playlist produced in a refresh. */
internal data class PlaylistBundle(
    val account: XtreamAccountInfo? = null,
    val channels: List<IptvChannel> = emptyList(),
    val vodCategories: List<IptvVodCategory> = emptyList(),
    val vodItems: List<IptvVodItem> = emptyList(),
)

internal data class GuideBundle(
    val programmes: Map<String, List<IptvProgramme>>,
)

internal data class SeriesInfo(
    val seasons: List<IptvSeason>,
    val plot: String?,
    val cast: String?,
    val director: String?,
    val genres: String?,
    val releaseDate: String?,
    val duration: String?,
)

/** Xtream Codes, M3U and XMLTV access for the IPTV feature. */
internal object IptvApi {
    var readCatalogRows: (suspend (Json, ByteReadChannel) -> List<JsonObject>)? = null
    var readGuideRows: (suspend (ByteReadChannel, Set<String>) -> GuideBundle)? = null
    private const val DEFAULT_USER_AGENT = "RoosterTV/1.0 (Desktop)"
    private const val MAX_CATALOG_BYTES = 48 * 1024 * 1024
    private const val MAX_M3U_LINE_BYTES = 1024 * 1024
    private const val MAX_GUIDE_BYTES = 64 * 1024 * 1024
    internal const val MAX_GUIDE_PROGRAMMES_PER_CHANNEL = 240

    // The shared client does not follow redirects for the app's API calls. IPTV panels and CDNs
    // routinely redirect (http -> https, mirror selection) and serve gzip guides, so the feature
    // gets its own configured client rather than changing every upstream request.
    private val client by lazy {
        createApiHttpClient().config {
            followRedirects = true
        }
    }
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // ----- public loads ----------------------------------------------------------------

    suspend fun loadPlaylist(playlist: IptvPlaylist): PlaylistBundle =
        if (playlist.isXtream) loadXtream(playlist) else loadM3u(playlist)

    suspend fun loadGuide(
        url: String,
        allowedChannelIds: Set<String>,
        userAgent: String = "",
    ): GuideBundle {
        if (allowedChannelIds.isEmpty()) return GuideBundle(emptyMap())
        return try {
            fetchGuide(url, userAgent, allowedChannelIds)
        } catch (error: IptvHttpException) {
            if (error.statusCode != 503) throw error
            delay(2_000)
            fetchGuide(url, userAgent, allowedChannelIds)
        }
    }

    private suspend fun fetchGuide(url: String, userAgent: String, allowedChannelIds: Set<String>): GuideBundle {
        val readRows = readGuideRows
        return if (readRows == null) {
            parseXmltv(fetchText(url, userAgent, MAX_GUIDE_BYTES), allowedChannelIds)
        } else {
            readProviderResponse(url, userAgent) { channel, _ -> readRows(channel, allowedChannelIds) }
        }
    }

    suspend fun seriesInfo(playlist: IptvPlaylist, seriesId: Long): SeriesInfo {
        val text = fetchText(
            playlist.apiUrl("&action=get_series_info&series_id=$seriesId"),
            "",
            MAX_CATALOG_BYTES,
        )
        return parseSeriesInfo(text)
    }

    internal fun parseSeriesInfo(text: String): SeriesInfo {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw IptvHttpException(0, "The provider returned an unexpected series response.")
        val info = root["info"] as? JsonObject
        val parsed = mutableListOf<IptvEpisode>()
        fun addRow(row: JsonElement, fallbackSeason: Int?) {
            val obj = row as? JsonObject ?: return
            val details = obj["info"] as? JsonObject
            val id = obj.text("id")?.toLongOrNull()?.takeIf { it > 0L } ?: return
            val season = obj.text("season")?.toIntOrNull() ?: details?.text("season")?.toIntOrNull() ?: fallbackSeason ?: return
            val number = obj.text("episode_num")?.toIntOrNull() ?: obj.text("episode")?.toIntOrNull()
                ?: details?.text("episode_num")?.toIntOrNull() ?: details?.text("episode")?.toIntOrNull() ?: return
            parsed += IptvEpisode(
                id = id, season = season, episode = number,
                title = obj.text("title")?.takeIf { it.isNotBlank() }
                    ?: details?.text("name")?.takeIf { it.isNotBlank() } ?: "Episode $number",
                containerExtension = obj.text("container_extension")?.takeIf { it.isNotBlank() }
                    ?: details?.text("container_extension")?.takeIf { it.isNotBlank() } ?: "mp4",
                audioLanguage = (((details?.get("audio") as? JsonObject)?.get("tags")) as? JsonObject)
                    ?.text("language")?.takeIf { it.isNotBlank() && it != "und" },
            )
        }
        fun addSeason(value: JsonElement, season: Int?) {
            when (value) {
                is JsonArray -> value.forEach { addRow(it, season) }
                is JsonObject -> if ("id" in value) addRow(value, season) else value.values.forEach { addRow(it, season) }
                else -> Unit
            }
        }
        when (val episodes = root["episodes"]) {
            is JsonObject -> episodes.forEach { (key, value) -> addSeason(value, key.toIntOrNull()) }
            is JsonArray -> episodes.forEachIndexed { index, value ->
                if (value is JsonObject && "id" in value) addRow(value, null) else addSeason(value, index)
            }
            else -> Unit
        }
        val seasons = parsed.distinctBy { it.id }.groupBy { it.season }.map { (season, rows) ->
            IptvSeason(season, rows.sortedBy { it.episode })
        }.sortedBy { it.season }
        return SeriesInfo(
            seasons = seasons,
            plot = info?.text("plot"),
            cast = info?.text("cast"),
            director = info?.text("director"),
            genres = info?.text("genre") ?: info?.text("genres"),
            releaseDate = info?.text("releaseDate") ?: info?.text("releasedate") ?: info?.text("release_date"),
            duration = info?.text("duration") ?: info?.text("episode_run_time"),
        )
    }

    suspend fun movieInfo(playlist: IptvPlaylist, movieId: Long): SeriesInfo {
        val text = fetchText(
            playlist.apiUrl("&action=get_vod_info&vod_id=$movieId"),
            "",
            MAX_CATALOG_BYTES,
        )
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        val info = root?.get("info") as? JsonObject
        return SeriesInfo(
            seasons = emptyList(),
            plot = info?.text("plot") ?: info?.text("description"),
            cast = info?.text("cast") ?: info?.text("actors"),
            director = info?.text("director"),
            genres = info?.text("genre") ?: info?.text("genres"),
            releaseDate = info?.text("releasedate") ?: info?.text("releaseDate") ?: info?.text("release_date"),
            duration = info?.text("duration"),
        )
    }

    // ----- Xtream ----------------------------------------------------------------------

    private suspend fun loadXtream(playlist: IptvPlaylist): PlaylistBundle {
        val account = xtreamLogin(playlist)
        val channels = mutableListOf<IptvChannel>()
        val vodCategories = mutableListOf<IptvVodCategory>()
        val vodItems = mutableListOf<IptvVodItem>()

        if (playlist.importLive) {
            val categoryNames = xtreamObjectArray(playlist, "&action=get_live_categories")
                .mapNotNull { row ->
                    val id = row.text("category_id") ?: return@mapNotNull null
                    id to (row.text("category_name") ?: "Uncategorized")
                }
                .toMap()
            val categoryOrder = categoryNames.keys.withIndex().associate { it.value to it.index }
            var number = 0
            xtreamCatalog(playlist, "get_live_streams", categoryNames.keys).forEach { row ->
                val streamId = row.text("stream_id")?.toLongOrNull() ?: return@forEach
                val groupId = row.text("category_id").orEmpty()
                val groupName = categoryNames[groupId] ?: "Other"
                number += 1
                channels += IptvChannel(
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                    streamId = streamId,
                    name = row.text("name") ?: "Channel $streamId",
                    logo = row.text("stream_icon"),
                    groupId = groupId,
                    providerGroupOrder = categoryOrder[groupId],
                    groupName = groupName,
                    number = row.text("num")?.toIntOrNull()?.takeIf { it > 0 } ?: number,
                    epgChannelId = row.text("epg_channel_id"),
                    catchup = row.text("tv_archive_duration")?.toIntOrNull()
                        ?.takeIf { it > 0 && row.text("tv_archive") in setOf("1", "true") }
                        ?.let { IptvCatchup(type = "xtream", days = it, serverTimezone = account.serverTimezone) },
                )
            }
        }

        if (playlist.importVod) {
            val movieCategoryNames = xtreamObjectArray(playlist, "&action=get_vod_categories")
                .mapNotNull { row ->
                    val id = row.text("category_id") ?: return@mapNotNull null
                    id to (row.text("category_name") ?: "Movies")
                }
                .toMap()
            val movieGroups = linkedSetOf<String>()
            xtreamCatalog(playlist, "get_vod_streams", movieCategoryNames.keys).forEach { row ->
                val id = row.text("stream_id")?.toLongOrNull()
                    ?: row.text("vod_id")?.toLongOrNull()
                    ?: return@forEach
                val categoryId = row.text("category_id").orEmpty()
                movieGroups.add(categoryId)
                vodItems += IptvVodItem(
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                    categoryId = categoryId.ifBlank { "other" },
                    kind = IptvVodKind.MOVIE,
                    id = id,
                    name = row.text("name") ?: "Movie $id",
                    logo = row.text("stream_icon"),
                    year = row.text("year")?.takeIf { it.length >= 4 }?.take(4),
                    externalId = row.text("imdb_id")?.takeIf { it.startsWith("tt") }.orEmpty(),
                    description = row.text("plot") ?: row.text("description"),
                    genres = row.text("genre"),
                    director = row.text("director"),
                    added = (row.text("added") ?: row.text("last_modified"))?.toLongOrNull() ?: 0L,
                    backdrop = (row["backdrop_path"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull },
                    rating = row.text("rating") ?: row.text("rating_5based"),
                    containerExtension = row.text("container_extension") ?: "mp4",
                )
            }
            // The category endpoint is ordered separately from the stream listing.
            for (id in (movieCategoryNames.keys + movieGroups)) {
                if (id in movieGroups) vodCategories += IptvVodCategory(
                    id = id.ifBlank { "other" },
                    name = movieCategoryNames[id] ?: "Movies",
                    kind = IptvVodKind.MOVIE,
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                )
            }

            val seriesCategoryNames = xtreamObjectArray(playlist, "&action=get_series_categories")
                .mapNotNull { row ->
                    val id = row.text("category_id") ?: return@mapNotNull null
                    id to (row.text("category_name") ?: "Series")
                }
                .toMap()
            val seriesGroups = linkedSetOf<String>()
            xtreamCatalog(playlist, "get_series", seriesCategoryNames.keys).forEach { row ->
                val id = row.text("series_id")?.toLongOrNull() ?: return@forEach
                val categoryId = row.text("category_id").orEmpty()
                seriesGroups.add(categoryId)
                val releaseDate = row.text("releaseDate") ?: row.text("release_date")
                vodItems += IptvVodItem(
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                    categoryId = categoryId.ifBlank { "other" },
                    kind = IptvVodKind.SERIES,
                    id = id,
                    name = row.text("name") ?: "Series $id",
                    logo = row.text("cover"),
                    year = releaseDate?.take(4)?.takeIf { it.length == 4 },
                    externalId = row.text("imdb_id")?.takeIf { it.startsWith("tt") }.orEmpty(),
                    description = row.text("plot") ?: row.text("description"),
                    genres = row.text("genre"),
                    director = row.text("director"),
                    added = (row.text("added") ?: row.text("last_modified"))?.toLongOrNull() ?: 0L,
                    backdrop = (row["backdrop_path"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull },
                    rating = row.text("rating") ?: row.text("rating_5based"),
                    containerExtension = "mp4",
                )
            }
            // The category endpoint is ordered separately from the stream listing.
            for (id in (seriesCategoryNames.keys + seriesGroups)) {
                if (id in seriesGroups) vodCategories += IptvVodCategory(
                    id = id.ifBlank { "other" },
                    name = seriesCategoryNames[id] ?: "Series",
                    kind = IptvVodKind.SERIES,
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                )
            }
        }

        return PlaylistBundle(
            account = account,
            channels = channels,
            vodCategories = vodCategories,
            vodItems = vodItems,
        )
    }

    private suspend fun xtreamLogin(playlist: IptvPlaylist): XtreamAccountInfo {
        val text = fetchText(playlist.apiUrl(), "", MAX_CATALOG_BYTES)
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw IptvHttpException(0, "The provider did not answer like an Xtream panel.")
        val userInfo = root["user_info"] as? JsonObject
            ?: throw IptvHttpException(0, "The provider did not return the account details.")
        if (userInfo.text("auth") == "0") {
            throw IptvHttpException(0, "The provider rejected the username or password.")
        }
        val status = userInfo.text("status").orEmpty()
        if (status.lowercase() in setOf("expired", "disabled", "banned", "inactive", "suspended")) {
            throw IptvHttpException(0, "The account is $status.")
        }
        val expirySeconds = userInfo.text("exp_date")?.toLongOrNull() ?: 0L
        return XtreamAccountInfo(
            status = status,
            expiresAtMs = if (expirySeconds > 0L) expirySeconds * 1000L else 0L,
            maxConnections = userInfo.text("max_connections")?.toIntOrNull() ?: 0,
            activeConnections = userInfo.text("active_cons")?.toIntOrNull() ?: 0,
            serverTimezone = (root["server_info"] as? JsonObject)?.text("timezone"),
        )
    }

    private suspend fun xtreamCatalog(
        playlist: IptvPlaylist,
        action: String,
        categoryIds: Set<String>,
    ): List<JsonObject> {
        val readRows = readCatalogRows
        if (readRows != null) {
            return readProviderResponse(playlist.apiUrl("&action=$action"), "") { channel, _ ->
                readRows(json, channel)
            }
        }
        return try {
            xtreamObjectArray(playlist, "&action=$action")
        } catch (error: IOException) {
            val numericIds = categoryIds.mapNotNull { it.toLongOrNull() }.distinct()
            if (numericIds.isEmpty()) throw error
            val rows = mutableListOf<JsonObject>()
            for (id in numericIds) {
                rows += xtreamObjectArray(playlist, "&action=$action&category_id=$id")
            }
            rows
        }
    }

    private suspend fun xtreamObjectArray(playlist: IptvPlaylist, action: String): List<JsonObject> {
        val text = fetchText(playlist.apiUrl(action), "", MAX_CATALOG_BYTES)
        if (text.isBlank()) return emptyList()
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
        return when (element) {
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(element)
            else -> emptyList()
        }
    }

    // ----- M3U -------------------------------------------------------------------------

    private suspend fun loadM3u(playlist: IptvPlaylist): PlaylistBundle =
        readProviderResponse(playlist.m3uUrl, playlist.userAgent) { channel, _ ->
            parseM3uLines(playlist) { channel.readUTF8Line(MAX_M3U_LINE_BYTES) }
        }

    internal fun parseM3u(playlist: IptvPlaylist, text: String): PlaylistBundle {
        val lines = text.lineSequence().iterator()
        return parseM3uLines(playlist) { if (lines.hasNext()) lines.next() else null }
    }

    private inline fun parseM3uLines(playlist: IptvPlaylist, nextLine: () -> String?): PlaylistBundle {
        val channels = mutableListOf<IptvChannel>()
        val vodItems = mutableListOf<IptvVodItem>()
        val vodCategories = mutableMapOf<String, IptvVodCategory>()
        var pending: ExtInf? = null
        var archiveDefaults: String? = null
        var fallbackNumber = 0

        while (true) {
            val line = nextLine()?.trim() ?: break
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) {
                archiveDefaults = line
                continue
            }
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pending = parseExtInf(line, archiveDefaults)
                continue
            }
            if (line.startsWith("#")) continue
            val info = pending ?: continue
            pending = null
            fallbackNumber += 1
            val lower = line.lowercase()
            val isSeries = "/series/" in lower || "series/" in lower
            val isMovie = "/movie/" in lower || "movie/" in lower
            if (isSeries || isMovie) {
                if (!playlist.importVod) continue
                val kind = if (isSeries) IptvVodKind.SERIES else IptvVodKind.MOVIE
                val group = info.groupName.ifBlank { if (isSeries) "Series" else "Movies" }
                val categoryId = "m3u:${playlist.id}:${kind.name.lowercase()}:${group.lowercase()}"
                val category = vodCategories.getOrPut(categoryId) {
                    IptvVodCategory(categoryId, group, kind, playlist.id, playlist.name)
                }
                vodItems += IptvVodItem(
                    playlistId = playlist.id,
                    playlistName = playlist.name,
                    categoryId = category.id,
                    kind = kind,
                    id = stableUrlId(line),
                    name = info.name.ifBlank { "Untitled" },
                    logo = info.logo,
                    containerExtension = line.substringAfterLast('.', "").substringBefore('?').take(6),
                    directUrl = line,
                )
                continue
            }
            if (!playlist.importLive) continue
            val groupName = info.groupName.ifBlank { "Uncategorized" }
            channels += IptvChannel(
                playlistId = playlist.id,
                playlistName = playlist.name,
                streamId = stableUrlId(line),
                name = info.name.ifBlank { "Channel $fallbackNumber" },
                logo = info.logo,
                                    groupId = "m3u:${groupName.lowercase()}",
                    groupName = groupName,
                    number = info.channelNumber ?: fallbackNumber,
                    epgChannelId = info.tvgId,
                    directUrl = line,
                    catchup = info.catchup,
                )
        }

        return PlaylistBundle(
            channels = channels,
            vodCategories = vodCategories.values.sortedBy { it.name.lowercase() },
            vodItems = vodItems,
        )
    }

    private data class ExtInf(
        val name: String,
        val groupName: String,
        val logo: String?,
        val tvgId: String?,
        val channelNumber: Int?,
        val catchup: IptvCatchup?,
    )

    private fun parseExtInf(line: String, archiveDefaults: String?): ExtInf {
        // A comma inside a quoted attribute belongs to the value and commas in the title are legal.
        var quoted = false
        val comma = line.indexOfFirst { char ->
            if (char == '"') quoted = !quoted
            char == ',' && !quoted
        }
        val name = if (comma >= 0) line.substring(comma + 1).trim() else ""
        val attributes = if (comma >= 0) line.substring(0, comma) else line
        return ExtInf(
            name = name,
            groupName = attribute(attributes, "group-title").orEmpty(),
            logo = attribute(attributes, "tvg-logo")?.takeIf { it.isNotBlank() },
            tvgId = attribute(attributes, "tvg-id")?.takeIf { it.isNotBlank() },
            channelNumber = attribute(attributes, "tvg-chno")?.toIntOrNull()
                ?: attribute(attributes, "channel-number")?.toIntOrNull(),
            catchup = parseCatchup(attributes, archiveDefaults),
        )
    }

    private fun parseCatchup(attributes: String, defaults: String?): IptvCatchup? {
        fun value(name: String): String? = attribute(attributes, name) ?: defaults?.let { attribute(it, name) }
        val type = value("catchup")?.trim()?.lowercase()
        if (type in setOf("disabled", "none", "off", "0")) return null
        val source = value("catchup-source")?.takeIf(String::isNotBlank)
        val days = (value("catchup-days") ?: value("timeshift"))?.toIntOrNull()
        if (days != null && days <= 0) return null
        if (type.isNullOrBlank() && source == null && days == null) return null
        return IptvCatchup(
            type = type.orEmpty().ifBlank { "default" },
            source = source,
            days = days ?: 1,
            correctionHours = value("catchup-correction")?.toDoubleOrNull()?.takeIf(Double::isFinite) ?: 0.0,
        )
    }

    /** A stable id for a playlist link (its own numeric id when the link has one). */
    private fun stableUrlId(url: String): Long {
        val tail = url.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBefore('.')
        val numeric = tail.toLongOrNull()
        if (numeric != null) return numeric
        val hash = url.hashCode().toLong()
        return (hash and 0x7FFF_FFFFL) + 1L
    }

    private fun attribute(tag: String, name: String): String? {
        val token = "$name="
        var index = tag.indexOf(token, ignoreCase = true)
        while (index >= 0) {
            val before = tag.getOrNull(index - 1)
            if (before == null || !before.isLetterOrDigit()) {
                var cursor = index + token.length
                while (tag.getOrNull(cursor) == ' ') cursor++
                val quote = tag.getOrNull(cursor)
                if (quote == '"' || quote == '\'') {
                    val end = tag.indexOf(quote, cursor + 1)
                    if (end > cursor) return decodeXmlEntities(tag.substring(cursor + 1, end))
                } else {
                    val end = tag.indexOf(' ', cursor)
                    val stop = if (end < 0) tag.length else end
                    return decodeXmlEntities(tag.substring(cursor, stop))
                }
            }
            index = tag.indexOf(token, index + token.length, ignoreCase = true)
        }
        return null
    }

    // ----- XMLTV -----------------------------------------------------------------------

    internal fun parseXmltv(xml: String, allowedChannelIds: Set<String>): GuideBundle {
        val programmes = HashMap<String, MutableList<IptvProgramme>>()
        var index = 0
        var count = 0
        while (index < xml.length) {
            val open = xml.indexOf("<programme", index)
            if (open < 0) break
            val tagEnd = xml.indexOf('>', open)
            if (tagEnd < 0) break
            val close = xml.indexOf("</programme>", tagEnd)
            if (close < 0) break
            val openTag = xml.substring(open, tagEnd + 1)
            val channelId = attribute(openTag, "channel")
            val start = attribute(openTag, "start")
            val stop = attribute(openTag, "stop")
            if (!channelId.isNullOrBlank() && channelId in allowedChannelIds && start != null && stop != null) {
                val startMs = parseXmltvTime(start) ?: 0L
                val stopMs = parseXmltvTime(stop) ?: 0L
                if (startMs > 0L && stopMs > startMs) {
                    val inner = xml.substring(tagEnd + 1, close)
                    val title = elementText(inner, "title")?.ifBlank { null } ?: "No information"
                    val description = elementText(inner, "desc")?.ifBlank { null }
                    val list = programmes.getOrPut(channelId) { ArrayList() }
                    if (list.size < MAX_GUIDE_PROGRAMMES_PER_CHANNEL) {
                        list += IptvProgramme(startMs, stopMs, title, description)
                        count += 1
                    }
                }
            }
            index = close + "</programme>".length
        }
        val sorted = programmes.mapValues { (_, list) ->
            list.sortedBy { it.startMs }
        }
        return GuideBundle(sorted)
    }

    private fun elementText(xml: String, tag: String): String? {
        val open = xml.indexOf("<$tag")
        if (open < 0) return null
        val tagEnd = xml.indexOf('>', open)
        if (tagEnd < 0) return null
        if (xml.getOrNull(tagEnd - 1) == '/') return ""
        val close = xml.indexOf("</$tag>", tagEnd)
        if (close < 0) return null
        return decodeXmlEntities(xml.substring(tagEnd + 1, close)).trim()
    }

    internal fun parseXmltvTime(raw: String): Long? {
        val digits = raw.take(14)
        if (digits.length < 12 || !digits.all { it.isDigit() }) return null
        val year = digits.substring(0, 4).toIntOrNull() ?: return null
        val month = digits.substring(4, 6).toIntOrNull() ?: return null
        val day = digits.substring(6, 8).toIntOrNull() ?: return null
        val hour = digits.substring(8, 10).toIntOrNull() ?: 0
        val minute = digits.substring(10, 12).toIntOrNull() ?: 0
        val second = digits.substring(12, 14).toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return null
        var epochMs = daysFromCivil(year, month, day) * 86_400_000L +
            hour * 3_600_000L + minute * 60_000L + second * 1000L
        val offset = raw.drop(14).trim()
        if (offset.length >= 5) {
            val sign = if (offset[0] == '-') -1L else 1L
            val offsetHours = offset.substring(1, 3).toIntOrNull() ?: 0
            val offsetMinutes = offset.substring(3, 5).toIntOrNull() ?: 0
            epochMs -= sign * (offsetHours * 3_600_000L + offsetMinutes * 60_000L)
        }
        return epochMs
    }

    /** Days since 1970-01-01 for a civil date (Howard Hinnant's algorithm). */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097L + doe - 719_468L
    }

    private fun decodeXmlEntities(value: String): String {
        if ('&' !in value) return value
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char != '&') {
                out.append(char)
                index += 1
                continue
            }
            val end = value.indexOf(';', index + 1)
            if (end < 0 || end - index > 10) {
                out.append(char)
                index += 1
                continue
            }
            val entity = value.substring(index + 1, end)
            val replacement = when {
                entity == "amp" -> "&"
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity.startsWith("#x") || entity.startsWith("#X") ->
                    entity.substring(2).toIntOrNull(16)?.let(::codePoint)
                entity.startsWith("#") ->
                    entity.substring(1).toIntOrNull()?.let(::codePoint)
                else -> null
            }
            if (replacement == null) {
                out.append(char)
                index += 1
            } else {
                out.append(replacement)
                index = end + 1
            }
        }
        return out.toString()
    }

    private fun codePoint(value: Int): String? =
        if (value in 0..0x10FFFF && (value < 0xD800 || value > 0xDFFF)) {
            value.toChar().toString()
        } else {
            null
        }

    // ----- HTTP ------------------------------------------------------------------------

    private suspend fun fetchText(url: String, userAgent: String, maxBytes: Int): String =
        readProviderResponse(url, userAgent) { channel, contentLength ->
            readBoundedResponseBody(channel, contentLength, maxBytes)
        }

    private suspend fun <T> readProviderResponse(
        url: String,
        userAgent: String,
        read: suspend (ByteReadChannel, Long?) -> T,
    ): T {
        if (url.isBlank()) throw IptvHttpException(0, "The link is empty.")
        return client.prepareRequest(url) {
            method = HttpMethod.Get
            header("Accept", "*/*")
            header("User-Agent", userAgent.ifBlank { DEFAULT_USER_AGENT })
            // Large M3U playlists and XMLTV guides regularly take longer than the API default.
            timeout {
                requestTimeoutMillis = 180_000
                socketTimeoutMillis = 180_000
            }
        }.execute { response ->
            val statusCode = response.status.value
            if (statusCode !in 200..299) {
                throw IptvHttpException(statusCode, "The provider answered HTTP $statusCode.")
            }
            read(response.bodyAsChannel(), response.contentLength())
        }
    }

    // ----- JSON helpers ----------------------------------------------------------------

    private fun JsonObject.text(key: String): String? {
        val element: JsonElement = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && !it.equals("null", true) }
    }
}

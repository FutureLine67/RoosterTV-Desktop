package com.nuvio.app.features.iptv

import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable

/** Where an IPTV source comes from. */
@Serializable
internal enum class IptvSourceKind { XTREAM, M3U }

/**
 * One IPTV source. Xtream Codes logins carry the panel server plus the username and
 * password; M3U playlists carry their link. Only the connection is stored, everything
 * that is downloaded (channels, guide, movies, series) is rebuilt on refresh.
 */
@Serializable
internal data class IptvPlaylist(
    val id: String,
    val name: String,
    val kind: IptvSourceKind = IptvSourceKind.XTREAM,
    /** Xtream panel: scheme://host:port (no trailing slash). */
    val server: String = "",
    val username: String = "",
    val password: String = "",
    /** M3U link. */
    val m3uUrl: String = "",
    /** M3U: the user agent the playlist asks for (blank = the app default). */
    val userAgent: String = "",
    val enabled: Boolean = true,
    /** Xtream: import the provider's live TV channels. */
    val importLive: Boolean = true,
    /** Xtream: import the provider's movies and series (On Demand). */
    val importVod: Boolean = true,
    /** Xtream: when the account runs out (epoch ms; 0 = no date given). */
    val expiryMs: Long = 0L,
    val maxConnections: Int = 0,
    val activeConnections: Int = 0,
    /** Account-owned opaque binding for profile channel favorites, independent of local playlist ID. */
    val favoriteSourceId: String = "",
) {
    val isXtream: Boolean get() = kind == IptvSourceKind.XTREAM

    fun base(): String = server.trim().trimEnd('/')

    fun liveStreamUrl(streamId: Long, extension: String = "ts"): String =
        streamUrl("live", streamId, extension)

    fun movieStreamUrl(streamId: Long, extension: String): String =
        streamUrl("movie", streamId, extension)

    fun seriesStreamUrl(episodeId: Long, extension: String): String =
        streamUrl("series", episodeId, extension)

    fun xmltvUrl(): String =
        "${base()}/xmltv.php?username=${encode(username)}&password=${encode(password)}"

    fun apiUrl(action: String = ""): String =
        "${base()}/player_api.php?username=${encode(username)}&password=${encode(password)}$action"

    private fun streamUrl(segment: String, id: Long, extension: String): String =
        "${base()}/$segment/${encode(username)}/${encode(password)}/$id.${extension.ifBlank { "ts" }}"

    private fun encode(value: String): String = value.trim().encodeURLParameter()
}

/** A user-added XMLTV guide. */
@Serializable
internal data class IptvEpgSource(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
)

/** How Xtream live channels are requested: plain TS, HLS, or the compatible default. */
@Serializable
internal enum class IptvStreamFormat { AUTO, TRANSPORT_STREAM, HLS }

@Serializable
internal data class IptvCatchup(
    val type: String,
    val source: String? = null,
    val days: Int,
    val correctionHours: Double = 0.0,
    val serverTimezone: String? = null,
)

/** One live channel. */
@Serializable
internal data class IptvChannel(
    val playlistId: String,
    val playlistName: String,
    val streamId: Long,
    val name: String,
    val logo: String?,
    val groupId: String,
    val groupName: String,
    val number: Int,
    /** XMLTV channel id from the provider (Xtream epg_channel_id / M3U tvg-id). */
    val epgChannelId: String?,
    /** M3U playlists: the exact link taken from the playlist, used as-is. */
    val directUrl: String? = null,
    val catchup: IptvCatchup? = null,
    /** Position in the provider's category list, independent of channel numbering. */
    val providerGroupOrder: Int? = null,
) {
    val key: String get() = "$playlistId|$streamId"
}

/** One guide broadcaster group, merged across playlists by its name. */
internal data class IptvGroup(
    val id: String,
    val name: String,
    val channelCount: Int,
) {
    companion object {
        const val ALL = "__all__"
        const val FAVORITES = "__favorites__"
        const val RECENT = "__recent__"
    }
}

/** One show in the guide. */
@Serializable
internal data class IptvProgramme(
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val description: String?,
) {
    fun isLive(nowMs: Long): Boolean = nowMs >= startMs && nowMs < stopMs

    fun progress(nowMs: Long): Float {
        val span = (stopMs - startMs).coerceAtLeast(1L)
        return ((nowMs - startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
}

internal enum class IptvVodKind { MOVIE, SERIES }

/** Where a movie or series came from. */
internal enum class IptvVodSource { PROVIDER, VODSTACK }

/** One movie or one series from an Xtream provider or from the account's VODStack add-on. */
@Serializable
internal data class IptvVodItem(
    val playlistId: String,
    val playlistName: String,
    val categoryId: String,
    val kind: IptvVodKind,
    val id: Long,
    val name: String,
    val logo: String?,
    val year: String? = null,
    val rating: String? = null,
    /** Movies: the container extension used to build the stream link. */
    val containerExtension: String = "mp4",
    /** M3U imports: the exact link taken from the playlist, used as-is. */
    val directUrl: String? = null,
    /** VODStack titles have no provider stream id; they are played through the add-on. */
    val source: IptvVodSource = IptvVodSource.PROVIDER,
    /** VODStack: the add-on id of the title (an IMDb id or vodstack:<n>). */
    val externalId: String = "",
    val description: String? = null,
    val genres: String? = null,
    val director: String? = null,
    val backdrop: String? = null,
    val added: Long = 0L,
) {
    val key: String
        get() = if (source == IptvVodSource.VODSTACK) {
            "${kind.name.lowercase()}|$playlistId|$externalId"
        } else {
            "${kind.name.lowercase()}|$playlistId|$id"
        }
}

@Serializable
internal data class IptvVodCategory(
    val id: String,
    val name: String,
    val kind: IptvVodKind,
    val playlistId: String,
    val playlistName: String,
    val source: IptvVodSource = IptvVodSource.PROVIDER,
)

internal data class IptvEpisode(
    val id: Long,
    val season: Int,
    val episode: Int,
    val title: String,
    val containerExtension: String,
    /** VODStack: the add-on video id used to ask for the stream. */
    val externalId: String = "",
    val audioLanguage: String? = null,
)

internal data class IptvSeason(
    val season: Int,
    val episodes: List<IptvEpisode>,
)

/** Full details for a movie or series (loaded when its page is opened). */
internal data class IptvVodDetails(
    val item: IptvVodItem,
    val plot: String? = null,
    val cast: String? = null,
    val director: String? = null,
    val genres: String? = null,
    val releaseDate: String? = null,
    val duration: String? = null,
    val seasons: List<IptvSeason> = emptyList(),
    /** A short line under the details when the source cannot list something (for example episodes). */
    val note: String? = null,
)

/** Persistent IPTV setup. Only the user's sources and small preferences are stored. */
@Serializable
internal data class IptvPendingFavoriteEdit(
    val operationId: String,
    val ownerId: String,
    val profileId: String,
    val localChannelKey: String,
    val favorite: Boolean,
)

@Serializable
internal data class IptvPersistedState(
    val playlists: List<IptvPlaylist> = emptyList(),
    val epgSources: List<IptvEpgSource> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val pendingFavoriteEdits: List<IptvPendingFavoriteEdit> = emptyList(),
    val favoriteReconciledScope: String? = null,
    val recent: List<String> = emptyList(),
    val hiddenGroups: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val streamFormat: IptvStreamFormat = IptvStreamFormat.AUTO,
    val searchResultsView: String = "cards",
    val searchPreview: Boolean = true,
    val bufferSeconds: Int = 60,
    val selectedPlaylistId: String? = null,
    val lastChannelKey: String? = null,
    val lastUpdatedMs: Long = 0L,
    val guideUpdatedMs: Map<String, Long> = emptyMap(),
)

@Serializable
internal data class IptvLocalCatalog(
    val channels: List<IptvChannel> = emptyList(),
    val vodItems: List<IptvVodItem> = emptyList(),
    val vodCategories: List<IptvVodCategory> = emptyList(),
    val programmes: Map<String, List<IptvProgramme>> = emptyMap(),
)

/** Platform storage for IPTV setup and device-only catalog. */
internal object IptvStorage {
    var loadState: () -> String? = { null }
    var loadLegacyState: () -> String? = { null }
    var saveState: (String) -> Unit = {}
    var saveStateAcknowledged: ((String) -> Boolean)? = null
    var loadCatalog: (Int) -> IptvLocalCatalog? = { null }
    var saveCatalog: (Int, IptvLocalCatalog) -> Unit = { _, _ -> }

    fun read(): String? = runCatching { loadState() }.getOrNull()

    fun readLegacy(): String? = runCatching { loadLegacyState() }.getOrNull()

    fun write(payload: String): Boolean = runCatching {
        saveStateAcknowledged?.invoke(payload) ?: run { saveState(payload); true }
    }.getOrDefault(false)
}

internal fun iptvNowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

/** Clock formatting for the guide. The desktop entry point installs the local time zone. */
internal object IptvTime {
    var time: (Long) -> String = ::fallbackTime
    var day: (Long) -> String = ::fallbackDay

    fun clock(epochMs: Long): String = time(epochMs)

    fun calendar(epochMs: Long): String = day(epochMs)

    private fun fallbackTime(epochMs: Long): String {
        val seconds = (epochMs.coerceAtLeast(0L) / 1000L) % 86_400L
        val hour = (seconds / 3_600L).toInt()
        val minute = ((seconds % 3_600L) / 60L).toInt()
        return "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
    }

    private fun fallbackDay(epochMs: Long): String {
        val days = epochMs.coerceAtLeast(0L) / 86_400_000L
        val weekday = ((days + 4L) % 7L).toInt()
        val names = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        return "${names[weekday]} ${fallbackTime(epochMs)}"
    }
}

/** Helpers for links pasted into the Live TV settings page. */
internal object IptvLinks {
    private val invisible = Regex("[\\u200B-\\u200D\\u2060\\uFEFF\\u00A0\\s]")
    private val dashes = Regex("[\\u2010-\\u2015\\u2212\\uFE58\\uFE63\\uFF0D]")

    /** Trims a pasted link: smart dashes become hyphens, invisible characters are dropped. */
    fun tidy(raw: String): String = raw
        .replace(dashes, "-")
        .replace(invisible, "")

    /**
     * The panel base, even when a full get.php / player_api.php / xmltv.php link was pasted.
     * A panel path such as http://host/iptv is kept: some panels are not served from the root.
     */
    fun cleanServer(raw: String): String {
        var value = tidy(raw).substringBefore('?').substringBefore('#')
        if (value.isEmpty()) return value
        if (!value.startsWith("http://", ignoreCase = true) && !value.startsWith("https://", ignoreCase = true)) {
            value = "http://$value"
        }
        val schemeLength = value.indexOf("://") + 3
        val boundary = value.indexOf('/', schemeLength).let { if (it < 0) value.length else it }
        val scheme = value.substring(0, schemeLength).lowercase()
        val authority = value.substring(schemeLength, boundary)
        var path = value.substring(boundary).trimEnd('/')
        val file = path.substringAfterLast('/').lowercase()
        if (file in setOf("get.php", "player_api.php", "xmltv.php", "panel_api.php")) {
            path = path.dropLast(file.length).trimEnd('/')
        }
        return scheme + authority + path
    }

    /** Username and password from a pasted link like ".../get.php?username=a&password=b". */
    fun credentialsInLink(raw: String): Pair<String, String>? {
        val link = tidy(raw)
        val query = link.substringAfter('?', "")
        if (query.isEmpty()) return null
        val params = query.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=').lowercase()
            if (key != "username" && key != "password") return@mapNotNull null
            val rawValue = pair.substringAfter('=', "")
            val value = runCatching {
                rawValue.decodeURLQueryComponent(plusIsSpace = true)
            }.getOrDefault(rawValue)
            key to value
        }.toMap()
        val user = params["username"].orEmpty()
        val pass = params["password"].orEmpty()
        return if (user.isNotBlank() && pass.isNotBlank()) user to pass else null
    }

    /** A pasted Xtream link turned into server + username + password. */
    fun parseXtreamLink(raw: String): Triple<String, String, String>? {
        val credentials = credentialsInLink(raw) ?: return null
        val server = cleanServer(raw)
        if (server.isBlank()) return null
        return Triple(server, credentials.first, credentials.second)
    }
}

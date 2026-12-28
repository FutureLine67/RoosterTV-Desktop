package com.nuvio.app.core.sync

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import com.nuvio.app.features.iptv.IptvEpgSource
import com.nuvio.app.features.iptv.IptvPlaylist
import com.nuvio.app.features.iptv.IptvSourceKind
import com.nuvio.app.features.sports.SportsFollow
import com.nuvio.app.features.sports.SportsEdits
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.contentLength
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * The Live TV setup saved in the account by the other Rooster TV apps.
 *
 * The backend keeps one encrypted copy per account (`livetv_cloud`) and returns it
 * only to a signed-in owner. This app reads that copy so a source, guide or
 * followed team added on a phone, TV or the website is present on Windows too.
 */
internal data class LiveTvCloudSetup(
    val playlists: List<IptvPlaylist>,
    val guides: List<IptvEpgSource>,
    val sportsFollows: List<SportsFollow>,
    val sportsLeagues: Set<String> = emptySet(),
    val sportsPreferences: Map<String, List<String>> = emptyMap(),
    val hasTeamSnapshot: Boolean = true,
    val hasLeagueSnapshot: Boolean = true,
)

internal fun vodTicketQuery(playlistId: String, kind: String, id: Long, extension: String): String? {
    if (playlistId.isBlank() || id <= 0 || kind !in setOf("movie", "series")) return null
    val ext = extension.lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "mp4"
    return "playlistId=${playlistId.encodeURLParameter()}&kind=$kind&id=$id&ext=$ext"
}

// The native player follows the account-authorized redirect itself, just like Android TV.
// Only the short-lived signed ticket is passed to the stream picker.
internal fun vodPlayerUrl(origin: String, ticket: String): String =
    "$origin/functions/v1/livetv-cloud/v1/stream?ticket=${ticket.encodeURLParameter()}"

internal object LiveTvCloudSetupClient {
    private const val CACHE_MS = 60_000L
    private const val MAX_BYTES = 4 * 1024 * 1024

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
    private val mutex = Mutex()
    private var cached: CachedSetup? = null

    private data class CachedSetup(val owner: String, val atMs: Long, val data: JsonObject)

    /** The account setup for [profileId], or null when this account has not saved one. */
    suspend fun load(profileId: Int, forceRefresh: Boolean = false): LiveTvCloudSetup? {
        val data = loadData(forceRefresh) ?: return null
        return parseSetup(data, profileId)
    }

    internal fun setupOwner(): String? {
        val user = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        if (user.isAnonymous || user.userId.isBlank()) return null
        return ServerConfigurationRepository.active.value.backendUrl.trimEnd('/') + "|" + user.userId
    }

    internal suspend fun saveSports(edit: SportsEdits): LiveTvCloudSetup =
        saveProfileSettings(edit.owner, edit.profile) { patchSportsSetup(it, edit) }.let { changed ->
            if (edit.teams.isEmpty()) parseSetup(changed, edit.profile)
            else load(edit.profile, forceRefresh = true)
                ?: throw LiveTvCloudSetupException("Could not verify your saved teams.")
        }

    internal suspend fun readCalendar(profile: Int): List<com.nuvio.app.features.calendar.events.CalendarFollow>? =
        loadData(false)?.let { readCalendarFollows(it, profile) }

    internal suspend fun saveProfileSettings(
        owner: String,
        profile: Int,
        patch: (JsonObject) -> JsonObject,
    ): JsonObject = mutex.withLock {
        val configuration = ServerConfigurationRepository.active.value
        val url = "${configuration.backendUrl.trimEnd('/')}/functions/v1/livetv-cloud/setup"
        fun token(): String {
            if (setupOwner() != owner || ProfileRepository.activeProfileId != profile ||
                configuration != ServerConfigurationRepository.active.value) {
                throw LiveTvCloudSetupException("The active account or profile changed.")
            }
            return sessionInfo()?.second ?: throw LiveTvCloudSetupException("Sign in to sync your settings.")
        }
        val data = saveSetupRevision(patch, read = {
            var response = requestSetup(token())
            if (response.first == 401) {
                token()
                SupabaseProvider.client.auth.refreshCurrentSession()
                response = requestSetup(token())
            }
            when (response.first) {
                404 -> JsonObject(mapOf("revision" to JsonPrimitive(0), "data" to JsonObject(emptyMap())))
                200 -> json.parseToJsonElement(response.second) as? JsonObject
                    ?: throw LiveTvCloudSetupException("Unreadable account setup.")
                else -> throw LiveTvCloudSetupException("Could not read account setup.")
            }
        }, write = { body ->
            val access = token()
            client.prepareRequest(url) {
                method = HttpMethod.Put
                header(HttpHeaders.UserAgent, "RoosterTV/1.0 (Windows)")
                header(HttpHeaders.Authorization, "Bearer $access")
                header("apikey", configuration.publishableKey)
                contentType(ContentType.Application.Json)
                setBody(body.toString())
                timeout { requestTimeoutMillis = 12_000 }
            }.execute { it.status.value }
        })
        token()
        cached = CachedSetup(owner, kotlin.time.Clock.System.now().toEpochMilliseconds(), data)
        data
    }

    /** Updates a saved source while preserving other account data and the source's stable ID. */
    suspend fun editSavedPlaylist(playlist: IptvPlaylist) = mutex.withLock {
        val (user, token) = sessionInfo() ?: return@withLock
        val configuration = ServerConfigurationRepository.active.value
        val (status, body) = requestSetup(token)
        if (status == 404) return@withLock
        if (status !in 200..299) throw LiveTvCloudSetupException("Could not read IPTV setup ($status).")
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: throw LiveTvCloudSetupException("Could not read IPTV setup.")
        val data = root["data"] as? JsonObject ?: return@withLock
        val rows = slotArray(data, "playlists") ?: return@withLock
        val index = rows.indexOfFirst { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content == playlist.id }
        if (index < 0) return@withLock
        val previous = rows[index] as JsonObject
        val fields = previous.toMutableMap().apply {
            put("name", JsonPrimitive(playlist.name))
            put("enabled", JsonPrimitive(playlist.enabled))
            put("importLive", JsonPrimitive(playlist.importLive))
            put("importVod", JsonPrimitive(playlist.importVod))
            if (playlist.favoriteSourceId.isNotBlank()) put("favoriteSourceId", JsonPrimitive(playlist.favoriteSourceId))
            if (playlist.isXtream) {
                put("xtreamServer", JsonPrimitive(playlist.server))
                put("xtreamUsername", JsonPrimitive(playlist.username))
                put("xtreamPassword", JsonPrimitive(playlist.password))
            } else {
                put("url", JsonPrimitive(playlist.m3uUrl))
            }
        }
        val updatedRows = JsonArray(rows.toMutableList().apply { set(index, JsonObject(fields)) })
        val updated = JsonObject(data + ("playlists" to JsonObject(mapOf(
            "t" to JsonPrimitive("str"), "v" to JsonPrimitive(updatedRows.toString()),
        ))))
        if (sessionInfo()?.first != user || ServerConfigurationRepository.active.value != configuration) {
            throw LiveTvCloudSetupException("The signed-in account changed while editing.")
        }
        val revision = root["revision"] ?: throw LiveTvCloudSetupException("The IPTV setup revision is missing.")
        val url = "${configuration.backendUrl.trimEnd('/')}/functions/v1/livetv-cloud/setup"
        val result = client.prepareRequest(url) {
            method = HttpMethod.Put
            header(HttpHeaders.Authorization, "Bearer $token")
            header("apikey", configuration.publishableKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("data" to updated, "baseRevision" to revision)).toString())
            timeout { requestTimeoutMillis = 12_000 }
        }.execute { it.status.value }
        if (result !in 200..299) throw LiveTvCloudSetupException(
            if (result == 409) "The account playlist changed. Refresh and edit it again." else "Could not save IPTV setup ($result)."
        )
        cached = null
    }

    /** Keep provider logins out of the stream list and playback history. */
    suspend fun vodPlaybackUrl(playlistId: String, kind: String, id: Long, extension: String): String? {
        val (userId, token) = sessionInfo() ?: return null
        val configuration = ServerConfigurationRepository.active.value
        val origin = configuration.backendUrl.trimEnd('/')
        val query = vodTicketQuery(playlistId, kind, id, extension) ?: return null
        suspend fun request(accessToken: String): Pair<Int, String> =
            client.prepareRequest("$origin/functions/v1/livetv-cloud/v1/stream-ticket?$query") {
                method = HttpMethod.Get
                header(HttpHeaders.Authorization, "Bearer $accessToken")
                header("apikey", configuration.publishableKey)
                timeout {
                    requestTimeoutMillis = 8_000
                    socketTimeoutMillis = 8_000
                }
            }.execute { response ->
                val status = response.status.value
                status to if (status in 200..299) {
                    readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), 16_384)
                } else ""
            }
        return try {
            var (status, body) = request(token)
            if (status == 401) {
                SupabaseProvider.client.auth.refreshCurrentSession()
                val (refreshedUser, refreshedToken) = sessionInfo() ?: return null
                if (refreshedUser != userId) return null
                val retried = request(refreshedToken)
                status = retried.first
                body = retried.second
            }
            if (status !in 200..299 || sessionInfo()?.first != userId ||
                ServerConfigurationRepository.active.value != configuration) return null
            val payload = json.parseToJsonElement(body) as? JsonObject ?: return null
            val ticket = (payload["ticket"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return null
            vodPlayerUrl(origin, ticket)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    /** Parses the setup payload. Kept separate from the network call so it can be checked with fixtures. */
    internal fun parseSetup(data: JsonObject, profileId: Int): LiveTvCloudSetup {
        val slot = sportsSlot(data, profileId)
        val teams = slot?.get("teams") as? JsonArray
        val follows = parseSportsFollows(teams)
        val leagueLists = listOfNotNull(slot?.get("pins"), slot?.get("leagues"))
        val leagues = leagueLists.flatMap { (it as? JsonArray).orEmpty() }
        return LiveTvCloudSetup(
            playlists = parsePlaylists(data),
            guides = parseGuides(data),
            sportsFollows = follows,
            sportsPreferences = listOf("order", "words", "excludedGuideTitles").mapNotNull { key ->
                val values = slot?.get(key) as? JsonArray ?: return@mapNotNull null
                if (!values.all { it is JsonPrimitive && it.isString }) return@mapNotNull null
                key to values.map { (it as JsonPrimitive).content }
            }.toMap(),
            sportsLeagues = leagues.mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
            // Missing or malformed data cannot confirm an unfollow. Explicit [] can.
            hasTeamSnapshot = teams != null && teams.size == follows.size,
            hasLeagueSnapshot = leagueLists.isNotEmpty() && leagueLists.all { it is JsonArray } &&
                leagues.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() },
        )
    }

    private suspend fun loadData(forceRefresh: Boolean): JsonObject? = mutex.withLock {
        val session = sessionInfo() ?: return@withLock null
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val owner = setupOwner() ?: return@withLock null
        cached
            ?.takeIf { !forceRefresh && it.owner == owner && now - it.atMs < CACHE_MS }
            ?.data
            ?.let { return@withLock it }
        val data = fetchSetup(session.first, session.second) ?: return@withLock null
        if (owner != setupOwner()) return@withLock null
        cached = CachedSetup(owner, now, data)
        data
    }

    private suspend fun fetchSetup(userId: String, initialToken: String): JsonObject? {
        var token = initialToken
        var response = requestSetup(token)
        if (response.first == 401) {
            // The stored sign-in can be a moment past its expiry. Refresh it once.
            runCatching { SupabaseProvider.client.auth.refreshCurrentSession() }
            val refreshed = sessionInfo() ?: return null
            if (refreshed.first != userId) return null
            token = refreshed.second
            response = requestSetup(token)
        }
        val (status, body) = response
        if (status == 404) return null
        if (status !in 200..299) {
            throw LiveTvCloudSetupException("The server could not return the saved IPTV setup ($status).")
        }
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw LiveTvCloudSetupException("The server returned an unreadable IPTV setup.")
        return root["data"] as? JsonObject
            ?: throw LiveTvCloudSetupException("The server returned no IPTV setup.")
    }

    private suspend fun requestSetup(token: String): Pair<Int, String> {
        val configuration = ServerConfigurationRepository.active.value
        val url = "${configuration.backendUrl.trimEnd('/')}/functions/v1/livetv-cloud/setup"
        var status = 0
        val body = client.prepareRequest(url) {
            method = HttpMethod.Get
            header(HttpHeaders.Authorization, "Bearer $token")
            header("apikey", configuration.publishableKey)
            header(HttpHeaders.Accept, "application/json")
            header(HttpHeaders.UserAgent, "RoosterTV/1.0 (Windows)")
            timeout {
                requestTimeoutMillis = 20_000
                socketTimeoutMillis = 20_000
            }
        }.execute { response ->
            status = response.status.value
            if (status in 200..299) {
                readBoundedResponseBody(response.bodyAsChannel(), response.contentLength(), MAX_BYTES)
            } else {
                ""
            }
        }
        return status to body
    }

    private fun sessionInfo(): Pair<String, String>? {
        val state = AuthRepository.state.value
        if (state !is AuthState.Authenticated || state.isAnonymous) return null
        val status = SupabaseProvider.client.auth.sessionStatus.value
        val session = (status as? SessionStatus.Authenticated)?.session ?: return null
        val user = session.user ?: return null
        val token = session.accessToken
        if (user.id.isBlank() || token.isBlank() || user.id != state.userId) return null
        return user.id to token
    }

    private fun parsePlaylists(data: JsonObject): List<IptvPlaylist> {
        val rows = slotArray(data, "playlists") ?: return emptyList()
        val decoded = runCatching {
            json.decodeFromJsonElement<List<CloudPlaylist>>(rows)
        }.getOrDefault(emptyList())
        return decoded.mapNotNull { it.toLocal() }.distinctBy { it.id }
    }

    private fun parseGuides(data: JsonObject): List<IptvEpgSource> {
        val rows = slotArray(data, "epg_sources", "guides") ?: return emptyList()
        val decoded = runCatching {
            json.decodeFromJsonElement<List<CloudGuide>>(rows)
        }.getOrDefault(emptyList())
        return decoded.mapNotNull { guide ->
            val url = guide.url.trim()
            if (guide.id.isBlank() || !url.startsWith("http", ignoreCase = true)) return@mapNotNull null
            IptvEpgSource(
                id = guide.id,
                name = guide.name.ifBlank { "XMLTV guide" },
                url = url,
                enabled = guide.enabled,
            )
        }.distinctBy { it.id }
    }

    private fun sportsSlot(data: JsonObject, profileId: Int): JsonObject? {
        val keys = sportsSlotKeys(profileId)
        for (key in keys) {
            val slot = slotObject(data, key) ?: continue
            // An explicit empty list also belongs to this profile.
            if (listOf("teams", "leagues", "pins", "words", "order", "excludedGuideTitles").any { slot[it] is JsonArray }) return slot
        }
        return null
    }

    internal fun parseSportsFollows(teams: JsonArray?): List<SportsFollow> =
        teams.orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val league = row.text("l")
                val name = row.text("n")
                if (league.isBlank() || name.isBlank()) return@mapNotNull null
                val abbr = row.text("a")
                SportsFollow(
                    teamKey = "${abbr.ifBlank { name }}|$name".lowercase(),
                    leagueId = league,
                    name = name,
                    abbr = abbr,
                    teamId = row.text("id"),
                    logo = row.text("logo"),
                    color = row.text("c").toLongOrNull()?.takeIf { it != 0L },
                )
            }

    /** A stored value is either `{t, v}` or the bare value. */
    private fun slotValue(data: JsonObject, vararg keys: String): JsonElement? {
        for (key in keys) {
            val entry = data[key] ?: continue
            if (entry is JsonObject && entry.containsKey("v")) {
                val value = entry["v"]
                if (value != null) return value
            } else {
                return entry
            }
        }
        return null
    }

    private fun slotArray(data: JsonObject, vararg keys: String): JsonArray? =
        when (val value = slotValue(data, *keys)) {
            is JsonArray -> value
            is JsonPrimitive -> runCatching {
                json.parseToJsonElement(value.content) as? JsonArray
            }.getOrNull()
            else -> null
        }

    private fun slotObject(data: JsonObject, key: String): JsonObject? =
        when (val value = slotValue(data, key)) {
            is JsonObject -> value
            is JsonPrimitive -> runCatching {
                json.parseToJsonElement(value.content) as? JsonObject
            }.getOrNull()
            else -> null
        }

    private fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.content.orEmpty()

    @Serializable
    private data class CloudPlaylist(
        val id: String = "",
        val name: String = "",
        val url: String = "",
        val enabled: Boolean = true,
        val userAgent: String = "",
        @SerialName("xtreamServer") val xtreamServer: String = "",
        @SerialName("xtreamUsername") val xtreamUsername: String = "",
        @SerialName("xtreamPassword") val xtreamPassword: String = "",
        @SerialName("importLive") val importLive: Boolean = true,
        @SerialName("importVod") val importVod: Boolean = false,
        @SerialName("favoriteSourceId") val favoriteSourceId: String = "",
        @SerialName("sourceType") val sourceType: String = "",
        @SerialName("addonCatalog") val addonCatalog: String = "",
        @SerialName("stalkerConfig") val stalkerConfig: JsonElement? = null,
    ) {
        fun toLocal(): IptvPlaylist? {
            val source = sourceType.trim().lowercase()
            // The desktop app plays Xtream and M3U sources only. A portal or add-on
            // source would show as a login that can never load, so leave it out.
            if (source == "stalker" || source == "addon" || addonCatalog.isNotBlank() || stalkerConfig != null) {
                return null
            }
            val server = xtreamServer.trim().trimEnd('/')
            if (server.isNotBlank() && xtreamUsername.isNotBlank()) {
                return IptvPlaylist(
                    id = id,
                    name = name.ifBlank { server.substringAfter("://").substringBefore('/') },
                    kind = IptvSourceKind.XTREAM,
                    server = server,
                    username = xtreamUsername,
                    password = xtreamPassword,
                    enabled = enabled,
                    importLive = importLive,
                    importVod = importVod,
                    favoriteSourceId = favoriteSourceId,
                )
            }
            val link = url.trim()
            if (link.startsWith("http", ignoreCase = true)) {
                return IptvPlaylist(
                    id = id,
                    name = name.ifBlank { "IPTV" },
                    kind = IptvSourceKind.M3U,
                    m3uUrl = link,
                    userAgent = userAgent,
                    enabled = enabled,
                    importLive = importLive,
                    importVod = importVod,
                    favoriteSourceId = favoriteSourceId,
                )
            }
            return null
        }
    }

    @Serializable
    private data class CloudGuide(
        val id: String = "",
        val name: String = "",
        val url: String = "",
        val enabled: Boolean = true,
    )
}

internal class LiveTvCloudSetupException(message: String) : Exception(message)

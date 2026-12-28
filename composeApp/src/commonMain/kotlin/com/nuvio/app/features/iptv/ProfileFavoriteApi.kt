package com.nuvio.app.features.iptv

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.createApiHttpClient
import io.github.jan.supabase.auth.auth
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal data class ProfileFavoriteRow(
    val sourceId: String,
    val channelDigest: String,
    val favorite: Boolean,
    val revision: Long,
)

internal data class ProfileFavoritePage(
    val rows: List<ProfileFavoriteRow>,
    val nextCursor: Long,
    val hasMore: Boolean,
)

internal sealed interface ProfileFavoriteWrite {
    data class Saved(val revision: Long) : ProfileFavoriteWrite
    data object Conflict : ProfileFavoriteWrite
    data class Failed(val status: Int) : ProfileFavoriteWrite
}

/** Separate account/profile favorite transport; never sends IPTV credentials or stream URLs. */
internal object ProfileFavoriteApi {
    private val client = createApiHttpClient()
    private const val BASE = "https://api.roostertv.app/functions/v1/livetv-cloud"

    private suspend fun call(method: HttpMethod, path: String, body: JsonObject? = null): Pair<Int, JsonObject?> {
        val auth = AuthRepository.state.value as? AuthState.Authenticated ?: return 401 to null
        if (auth.isAnonymous) return 403 to null
        val config = ServerConfigurationRepository.active.value
        if (config.isCustom || !config.backendUrl.trimEnd('/').equals("https://api.roostertv.app", true)) return 403 to null
        val owner = SupabaseProvider.client.auth.currentSessionOrNull()?.user?.id ?: return 401 to null
        suspend fun once(): Pair<Int, JsonObject?> {
            val session = SupabaseProvider.client.auth.currentSessionOrNull() ?: return 401 to null
            if (session.user?.id != owner) return 401 to null
            val response = client.request(BASE + path) {
                this.method = method
                header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                header("apikey", config.publishableKey)
                if (body != null) setBody(TextContent(body.toString(), ContentType.Application.Json))
            }
            return response.status.value to runCatching {
                Json.parseToJsonElement(response.bodyAsText()).jsonObject
            }.getOrNull()
        }
        var result = once()
        if (result.first == 401 && runCatching { SupabaseProvider.client.auth.refreshCurrentSession() }.isSuccess) {
            result = once()
        }
        if (SupabaseProvider.client.auth.currentSessionOrNull()?.user?.id != owner) return 401 to null
        return result
    }

    suspend fun registerSource(sourceId: String, displayName: String): Boolean =
        call(HttpMethod.Post, "/v1/favorite-sources", buildJsonObject {
            put("sourceId", sourceId); put("displayName", displayName.take(120))
        }).first == 200

    suspend fun readState(profileId: String, since: Long = 0): ProfileFavoritePage? =
        read("/v1/favorite-state?profileId=$profileId&since=$since")

    suspend fun readOperations(profileId: String, since: Long = 0): ProfileFavoritePage? =
        read("/v1/favorite-operations?profileId=$profileId&since=$since")

    suspend fun readItem(profileId: String, sourceId: String, channelDigest: String): Pair<Boolean, Long>? {
        val (status, json) = call(HttpMethod.Get,
            "/v1/favorite-state/item?profileId=$profileId&sourceId=$sourceId&channelDigest=$channelDigest")
        if (status != 200 || json == null) return null
        val favorite = json["favorite"]?.jsonPrimitive?.booleanOrNull ?: return null
        val revision = json["revision"]?.jsonPrimitive?.longOrNull ?: return null
        return favorite to revision
    }

    private suspend fun read(path: String): ProfileFavoritePage? {
        val (status, json) = call(HttpMethod.Get, path)
        if (status != 200 || json == null) return null
        val rows = (json["items"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val sourceId = item["source_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val digest = item["channel_digest"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val favorite = item["favorite"]?.jsonPrimitive?.booleanOrNull ?: return@mapNotNull null
            val revision = item["revision"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            ProfileFavoriteRow(sourceId, digest, favorite, revision)
        }
        return ProfileFavoritePage(
            rows,
            json["nextCursor"]?.jsonPrimitive?.longOrNull ?: 0L,
            json["hasMore"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

    suspend fun write(
        profileId: String, operationId: String, sourceId: String,
        channelDigest: String, favorite: Boolean, expectedRevision: Long,
    ): ProfileFavoriteWrite {
        val (status, json) = call(HttpMethod.Post, "/v1/favorite-operations", buildJsonObject {
            put("profileId", profileId); put("operationId", operationId)
            put("sourceId", sourceId); put("channelDigest", channelDigest)
            put("favorite", favorite); put("expectedRevision", expectedRevision)
        })
        return when (status) {
            200 -> ProfileFavoriteWrite.Saved(json?.get("revision")?.jsonPrimitive?.longOrNull
                ?: return ProfileFavoriteWrite.Failed(status))
            409 -> ProfileFavoriteWrite.Conflict
            else -> ProfileFavoriteWrite.Failed(status)
        }
    }
}


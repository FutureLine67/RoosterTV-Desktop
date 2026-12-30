package com.nuvio.app.connect.receiver

import com.nuvio.app.isDesktop
import com.nuvio.app.core.network.createApiHttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.serialization.encodeToString

data class ConnectReceiverApiResult(
    val result: JsonObject,
    val serverTimeMs: Long,
    val requestId: String?,
)

/** Minimal outbound HTTPS client for the Connect v1 envelope. No media is relayed. */
class ConnectReceiverApi(
    private val client: io.ktor.client.HttpClient = createApiHttpClient(),
    private val baseUrl: String = ConnectReceiverPolicy.DEFAULT_BASE_URL,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
        isLenient = false
    }

    suspend fun post(path: String, bearer: String?, body: JsonObject): ConnectReceiverApiResult {
        if (isDesktop) throw ConnectApiException(
            code = "LAN_ONLY",
            message = "RoosterTV Connect uses the local network.",
            retryable = false,
        )
        val response = try {
            client.request("$baseUrl/${path.trimStart('/')}") {
                method = HttpMethod.Post
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                header("Cache-Control", "no-store")
                if (!bearer.isNullOrBlank()) header(HttpHeaders.Authorization, "Bearer $bearer")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(TextContent(json.encodeToString(JsonObject.serializer(), body), ContentType.Application.Json))
            }
        } catch (error: Throwable) {
            throw ConnectApiException(
                code = "UNAVAILABLE",
                message = "The Connect service cannot be reached. Check your connection.",
                retryable = true,
            )
        }
        return parse(path, response.status.value, response.bodyAsText())
    }

    suspend fun get(path: String, bearer: String?): ConnectReceiverApiResult {
        if (isDesktop) throw ConnectApiException(
            code = "LAN_ONLY",
            message = "RoosterTV Connect uses the local network.",
            retryable = false,
        )
        val response = try {
            client.request("$baseUrl/${path.trimStart('/')}") {
                method = HttpMethod.Get
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                header("Cache-Control", "no-store")
                if (!bearer.isNullOrBlank()) header(HttpHeaders.Authorization, "Bearer $bearer")
            }
        } catch (error: Throwable) {
            throw ConnectApiException(
                code = "UNAVAILABLE",
                message = "The Connect service cannot be reached. Check your connection.",
                retryable = true,
            )
        }
        return parse(path, response.status.value, response.bodyAsText())
    }

    private fun parse(path: String, httpStatus: Int, text: String): ConnectReceiverApiResult {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw ConnectApiException(
                code = if (httpStatus == 503) "UNAVAILABLE" else "INVALID_REQUEST",
                message = "The service returned an invalid response.",
                httpStatus = httpStatus,
                retryable = httpStatus >= 500,
            )
        val serverTimeMs = root.longOr("serverTimeMs", connectReceiverNowMs())
        val requestId = root.str("requestId")
        if (root.boolOr("ok", false)) {
            val result = root["result"] as? JsonObject ?: JsonObject(emptyMap())
            return ConnectReceiverApiResult(result, serverTimeMs, requestId)
        }
        val error = root["error"] as? JsonObject ?: JsonObject(emptyMap())
        val code = error.str("code") ?: "UNAVAILABLE"
        throw ConnectApiException(
            code = code,
            message = error.str("message") ?: "Request failed ($path).",
            httpStatus = httpStatus,
            retryable = error.boolOr("retryable", false),
            retryAfterMs = error["retryAfterMs"]?.takeIf { it !is JsonNull }?.let { (it as? JsonPrimitive)?.longOrNull },
            operationId = error.str("operationId"),
        )
    }
}

internal fun connectReceiverNowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

// ---- JSON helpers shared by the receiver coordinator -----------------------------------------

internal fun JsonObject.str(key: String): String? {
    val value = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    return value.takeIf { it.isNotEmpty() && it != "null" }
}

internal fun JsonObject.intOr(key: String, default: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: default

internal fun JsonObject.longOr(key: String, default: Long = 0L): Long =
    (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() } ?: default

internal fun JsonObject.optLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

internal fun JsonObject.boolOr(key: String, default: Boolean = false): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): List<JsonObject> =
    (this[key] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

internal fun JsonObject.hasValue(key: String): Boolean {
    val element: JsonElement = this[key] ?: return false
    if (element is JsonNull) return false
    return (element as? JsonPrimitive)?.contentOrNull?.let { it.isNotEmpty() && it != "null" } ?: true
}

internal fun connectJsonArray(items: List<String>): JsonElement = buildJsonArray { items.forEach { add(JsonPrimitive(it)) } }

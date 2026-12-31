package com.nuvio.app.connect.receiver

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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class ConnectReceiverApiResult(
    val result: JsonObject,
    val serverTimeMs: Long,
    val requestId: String?,
)

/** Rejects legacy hosted receiver operations. LAN playback uses the local receiver. */
@Suppress("UNUSED_PARAMETER")
class ConnectReceiverApi {
    suspend fun post(path: String, bearer: String?, body: JsonObject): ConnectReceiverApiResult =
        localNetworkRequired()

    suspend fun get(path: String, bearer: String?): ConnectReceiverApiResult =
        localNetworkRequired()

    private fun localNetworkRequired(): Nothing = throw ConnectApiException(
        code = "LAN_ONLY",
        message = "RoosterTV Connect uses the local network.",
        retryable = false,
    )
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

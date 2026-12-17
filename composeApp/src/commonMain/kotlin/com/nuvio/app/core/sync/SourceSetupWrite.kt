package com.nuvio.app.core.sync

import kotlinx.serialization.json.*

// Update only the row the user changed. Other platforms can store additional
// source types, provider metadata and unrelated account settings here.
internal fun patchSource(
    data: JsonObject,
    collection: String,
    id: String,
    fields: JsonObject?,
): JsonObject {
    val key = if (collection == "epg_sources" && collection !in data && "guides" in data) "guides" else collection
    val entry = data[key]
    val wrapper = entry as? JsonObject
    val rows = when (val value = wrapper?.get("v") ?: entry) {
        null -> JsonArray(emptyList())
        is JsonArray -> value
        is JsonPrimitive -> Json.parseToJsonElement(value.content).jsonArray
        else -> error("Invalid source list")
    }
    val updated = rows.toMutableList()
    val index = updated.indexOfFirst { it.jsonObject["id"]?.jsonPrimitive?.content == id }
    if (fields == null) {
        if (index < 0) return data
        updated.removeAt(index)
    } else if (index < 0) {
        updated.add(fields)
    } else {
        updated[index] = JsonObject(updated[index].jsonObject + fields)
    }
    val slot = JsonObject(wrapper.orEmpty() + mapOf(
        "t" to JsonPrimitive("str"),
        "v" to JsonPrimitive(JsonArray(updated).toString()),
    ))
    return JsonObject(data + (key to slot))
}

package com.nuvio.app.core.sync

import com.nuvio.app.features.calendar.events.CalendarFollow
import kotlinx.serialization.json.*

private fun calendarSlot(data: JsonObject, profile: Int, name: String): String =
    listOfNotNull("${name}_p$profile", name.takeIf { profile == 1 }, "${name}_all").firstOrNull { it in data }
        ?: if (profile == 1) name else "${name}_p$profile"

private fun invalidCalendar(): Nothing = throw LiveTvCloudSetupException("Unreadable Calendar settings.")

private fun calendarRows(data: JsonObject, key: String): List<JsonObject> {
    val entry = data[key] ?: return emptyList()
    val raw = (entry as? JsonObject)?.get("v") ?: entry
    val array = when (raw) {
        is JsonArray -> raw
        is JsonPrimitive -> Json.parseToJsonElement(raw.content) as? JsonArray ?: invalidCalendar()
        else -> invalidCalendar()
    }
    return array.map { row ->
        val item = row as? JsonObject ?: invalidCalendar()
        if (item["id"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()) invalidCalendar()
        item
    }
}

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun readCalendarFollows(data: JsonObject, profile: Int): List<CalendarFollow> =
    calendarRows(data, calendarSlot(data, profile, "calendar_follows")).mapNotNull { row ->
        val type = row.field("type").ifBlank { "series" }
        if (type != "series" && type != "movie") return@mapNotNull null
        CalendarFollow(row.field("id"), type, row.field("name"), row.field("poster"), row.field("background"),
            row.field("imdb"), row.field("at").toLongOrNull() ?: 0L)
    }

internal fun patchCalendarFollows(
    data: JsonObject,
    profile: Int,
    changes: Map<String, CalendarFollow?>,
): JsonObject {
    require(profile > 0)
    val result = data.toMutableMap()
    fun update(name: String, transform: (List<JsonObject>) -> List<JsonObject>) {
        val key = calendarSlot(data, profile, name)
        val rows = calendarRows(data, key)
        val changed = transform(rows)
        if (rows == changed) return
        val array = JsonArray(changed)
        val previous = data[key]
        val raw = (previous as? JsonObject)?.get("v") ?: previous
        val value = if (raw is JsonArray) array else JsonPrimitive(array.toString())
        result[key] = when (previous) {
            null -> buildJsonObject { put("t", "str"); put("v", value) }
            is JsonObject -> JsonObject(previous + ("v" to value))
            else -> value
        }
    }
    update("calendar_follows") { rows ->
        val kept = rows.filterNot { row ->
            val id = row.field("id")
            row.field("type") != "airing" && id in changes && changes[id] == null
        }.toMutableList()
        for (follow in changes.values.filterNotNull()) {
            if (kept.any { it.field("id") == follow.id ||
                    (follow.imdb.isNotBlank() && it.field("imdb") == follow.imdb) }) continue
            kept += buildJsonObject {
                put("id", follow.id)
                put("name", follow.name)
                put("type", follow.type)
                put("poster", follow.poster)
                put("background", follow.background)
                put("at", follow.addedAt)
                put("imdb", follow.imdb)
            }
        }
        kept
    }
    val enabled = changes.values.filterNotNull().map { it.id }.toSet()
    if (enabled.isNotEmpty()) update("calendar_hidden_shows") { rows -> rows.filterNot { it.field("id") in enabled } }
    return JsonObject(result)
}

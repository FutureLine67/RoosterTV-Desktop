package com.nuvio.app.core.sync

import com.nuvio.app.features.sports.SportsEdits
import com.nuvio.app.features.sports.identity
import kotlinx.serialization.json.*

internal fun sportsSlotKeys(profile: Int) =
    if (profile > 1) listOf("sports_mine_p$profile", "sports_mine_all")
    else listOf("sports_mine_p1", "sports_mine", "sports_mine_all")

private fun unreadable(): Nothing = throw LiveTvCloudSetupException("Could not read the account's sports settings.")

/** Preserve Android's wrapper, unknown fields, reminders, alert rules, and every unrelated account slot. */
internal fun patchSportsSetup(data: JsonObject, edit: SportsEdits): JsonObject {
    require(edit.profile > 0)
    val key = sportsSlotKeys(edit.profile).firstOrNull { it in data }
        ?: if (edit.profile == 1) "sports_mine" else "sports_mine_p${edit.profile}"
    val entry = data[key]
    val wrapper = (entry as? JsonObject)?.takeIf { "v" in it }
    val raw = wrapper?.get("v") ?: entry
    val original = when {
        raw == null -> JsonObject(emptyMap())
        raw is JsonObject -> raw
        raw is JsonPrimitive && raw.isString -> Json.parseToJsonElement(raw.content) as? JsonObject ?: unreadable()
        else -> unreadable()
    }
    val updated = original.toMutableMap()
    fun array(name: String): JsonArray = if (name in original) original[name] as? JsonArray ?: unreadable()
        else JsonArray(emptyList())
    fun strings(name: String): List<String> = array(name).map { value ->
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: unreadable()
    }
    fun put(name: String, values: Collection<String>) {
        updated[name] = JsonArray(values.map(::JsonPrimitive))
    }
    fun applyList(name: String, delta: Map<String, Boolean>) {
        if (delta.isEmpty()) return
        val values = strings(name).toMutableList()
        for ((value, enabled) in delta) {
            if (enabled) {
                if (values.none { it.equals(value, true) }) values.add(value)
            } else values.removeAll { it.equals(value, true) }
        }
        put(name, values)
    }

    if (edit.teams.isNotEmpty()) {
        val teams = array("teams")
        val parsed = LiveTvCloudSetupClient.parseSportsFollows(teams)
        if (teams.size != parsed.size) unreadable()
        val kept = mutableListOf<JsonElement>()
        val existing = mutableSetOf<String>()
        parsed.forEachIndexed { index, team ->
            if (team.identity !in edit.teams || edit.teams[team.identity] != null) {
                kept += teams[index]
                existing += team.identity
            }
        }
        edit.teams.values.filterNotNull().forEach { team ->
            if (!existing.add(team.identity)) return@forEach
            kept += buildJsonObject {
                put("l", team.leagueId)
                put("id", team.teamId)
                put("n", team.name)
                put("a", team.abbr)
                put("c", JsonPrimitive(team.color))
                put("logo", team.logo)
            }
        }
        updated["teams"] = JsonArray(kept)
    }
    if (edit.pins.isNotEmpty()) {
        // Android reads legacy "leagues" as extra pins. A removal must clear both copies.
        val pins = (strings("pins") + strings("leagues")).toMutableSet()
        val unpinned = strings("unpinned").toMutableSet()
        for ((league, follow) in edit.pins) {
            if (follow) {
                pins.add(league)
                unpinned.remove(league)
            } else {
                pins.remove(league)
                unpinned.add(league)
            }
        }
        put("pins", pins)
        put("unpinned", unpinned)
        put("leagues", emptyList())
    }
    applyList("words", edit.words)
    applyList("excludedGuideTitles", edit.exclusions)
    edit.order?.let { order -> put("order", (order + strings("order")).distinct()) }
    if (edit.teams.values.any { it != null } || true in edit.pins.values || true in edit.words.values) {
        updated["setUp"] = JsonPrimitive(true)
    }
    if (original == updated) return data
    val slot = JsonObject(updated)
    val serialized = if (raw is JsonObject) slot else JsonPrimitive(slot.toString())
    val replacement = when {
        wrapper != null -> JsonObject(wrapper + ("v" to serialized))
        entry == null -> buildJsonObject { put("t", "str"); put("v", serialized) }
        else -> serialized
    }
    return JsonObject(data + (key to replacement))
}

/** The server accepts a complete setup. Rebase each conflict on a fresh read, never a cached copy. */
internal suspend fun saveSetupRevision(
    patch: (JsonObject) -> JsonObject,
    read: suspend () -> JsonObject,
    write: suspend (JsonObject) -> Int,
): JsonObject {
    repeat(3) {
        val root = read()
        val revision = (root["revision"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: unreadable()
        val data = root["data"] as? JsonObject ?: unreadable()
        val changed = patch(data)
        if (data == changed) return data
        val request = buildJsonObject {
            put("data", changed)
            put("baseRevision", revision)
            put("device", "RoosterTV Windows")
        }
        when (val status = write(request)) {
            in 200..299 -> return changed
            409 -> Unit
            else -> throw LiveTvCloudSetupException("Could not save account settings ($status).")
        }
    }
    throw LiveTvCloudSetupException("Account settings changed on another device. Refresh to retry.")
}

package com.nuvio.app.core.sync

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertSame

class SourceSetupWriteTest {
    private val original = buildJsonObject {
        put("other", 7)
        put("playlists", buildJsonObject { put("t", "str"); put("v", """[{"id":"a","custom":1}]""") })
    }

    @Test
    fun updatesOnlyRequestedPlaylistAndPreservesUnknownFields() {
        val fields = buildJsonObject { put("id", "a"); put("name", "Updated") }
        val changed = patchSource(original, "playlists", "a", fields)
        assertEquals(JsonPrimitive(7), changed["other"])
        val value = changed.getValue("playlists").jsonObject.getValue("v").jsonPrimitive.content
        assertEquals(Json.parseToJsonElement("""[{"id":"a","custom":1,"name":"Updated"}]"""), Json.parseToJsonElement(value))
        assertSame(changed, patchSource(changed, "playlists", "absent", null))
    }

    @Test
    fun guideChangesLeavePlaylistsAlone() {
        val fields = buildJsonObject { put("id", "g"); put("name", "Guide") }
        val changed = patchSource(original, "epg_sources", "g", fields)
        assertEquals(original["playlists"], changed["playlists"])
        val cleared = patchSource(changed, "epg_sources", "g", null)
        assertEquals(JsonPrimitive("[]"), cleared.getValue("epg_sources").jsonObject["v"])
    }

    @Test
    fun malformedSourceListIsNeverOverwritten() {
        val malformed = buildJsonObject { put("playlists", "broken") }
        assertFails { patchSource(malformed, "playlists", "a", null) }
    }
}

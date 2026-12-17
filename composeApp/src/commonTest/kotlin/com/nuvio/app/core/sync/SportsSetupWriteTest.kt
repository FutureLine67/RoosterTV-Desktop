package com.nuvio.app.core.sync

import com.nuvio.app.features.sports.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SportsSetupWriteTest {
    private val team = SportsFollow("abc|club", "soccer/eng.1", "Club", "ABC", "logo", 4294922263L, "14")
    private val edit = SportsEdits("server|owner", 1, teams = mapOf(team.identity to team))
    private fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private fun setup(slot: String) = buildJsonObject {
        put("sports_mine", buildJsonObject { put("v", slot); put("t", "str"); put("future", 9) })
        put("playlists", "unchanged")
        put("sports_mine_p2", obj("""{"pins":["other"]}"""))
    }

    @Test fun androidFieldsAndOtherProfilesSurvive() {
        val before = setup("""{"teams":[{"l":"football/nfl","id":"14","n":"Another","alias":2}],
            "pins":["keep"],"unpinned":["add"],"leagues":["remove"],"alertGames":[{"e":"9"}],
            "reminders":[{"t":"saved"}],"listingSources":{"keep":"BOTH"},"words":["Keep","Old"],
            "excludedGuideTitles":["Radio"],"order":["l:keep","w:Keep"]}""")
        val changes = edit.copy(pins = mapOf("remove" to false, "add" to true),
            words = mapOf("New" to true, "old" to false), exclusions = mapOf("Review" to true),
            order = listOf("l:add", "l:keep"))
        val result = patchSportsSetup(before, changes)
        val parsed = LiveTvCloudSetupClient.parseSetup(result, 1)
        assertEquals(listOf("Another", "Club"), parsed.sportsFollows.map { it.name })
        assertEquals(team, parsed.sportsFollows.last())
        assertEquals(setOf("keep", "add"), parsed.sportsLeagues)
        assertEquals(listOf("Keep","New"), parsed.sportsPreferences["words"])
        assertEquals(listOf("Radio", "Review"), parsed.sportsPreferences["excludedGuideTitles"])
        assertEquals(listOf("l:add", "l:keep", "w:Keep"), parsed.sportsPreferences["order"])
        val wrapper = result.getValue("sports_mine").jsonObject
        val slot = obj(wrapper.getValue("v").jsonPrimitive.content)
        assertEquals(JsonPrimitive(9), wrapper["future"])
        assertEquals(JsonPrimitive(2), slot.getValue("teams").jsonArray.first().jsonObject["alias"])
        assertEquals(JsonPrimitive(true), slot["setUp"])
        assertEquals(JsonArray(listOf(JsonPrimitive("remove"))), slot["unpinned"])
        for (key in listOf("alertGames", "reminders", "listingSources")) {
            assertEquals(obj(before.getValue("sports_mine").jsonObject.getValue("v").jsonPrimitive.content)[key], slot[key])
        }
        for (key in listOf("playlists","sports_mine_p2")) assertEquals(before[key], result[key])
        assertEquals(result, patchSportsSetup(result, changes))
        val removed = patchSportsSetup(result, edit.copy(teams = mapOf(team.identity to null)))
        assertEquals(listOf("Another"), LiveTvCloudSetupClient.parseSetup(removed, 1).sportsFollows.map { it.name })
    }

    @Test fun explicitFirstProfileWinsAndNewProfilesUseSeparateAndroidSlots() {
        val before = setup("""{"teams":[]}""")
        val explicit = JsonObject(before + ("sports_mine_p1" to obj("""{"pins":["explicit"]}""")))
        val result = patchSportsSetup(explicit, edit)
        assertEquals(before["sports_mine"], result["sports_mine"])
        val parsed = LiveTvCloudSetupClient.parseSetup(result, 1)
        assertEquals(setOf("explicit"), parsed.sportsLeagues)
        assertEquals(listOf(team), parsed.sportsFollows)
        val next = patchSportsSetup(result, edit.copy(profile = 3))
        assertTrue("sports_mine_p3" in next)
        assertEquals("str", next.getValue("sports_mine_p3").jsonObject.getValue("t").jsonPrimitive.content)
        assertEquals(listOf(team), LiveTvCloudSetupClient.parseSetup(next, 3).sportsFollows)
        assertEquals(result["sports_mine_p2"], next["sports_mine_p2"])
    }

    @Test fun conflictRebasesAgainstAndroidWithoutOverwritingItsFollow() = runTest {
        var revision = 11
        var writes = 0
        val saved = saveSetupRevision({ patchSportsSetup(it, edit) }, read = {
            val raw = if (revision == 11) """{"teams":[]}""" else """{"teams":[{"l":"baseball/mlb","id":"9","n":"New"}]}"""
            buildJsonObject { put("data", setup(raw)); put("revision", revision) }
        }, write = { body ->
            assertEquals(revision, body.getValue("baseRevision").jsonPrimitive.int)
            revision++
            if (++writes == 1) 409 else 200
        })
        assertEquals(2, writes)
        assertEquals(listOf("New","Club"), LiveTvCloudSetupClient.parseSetup(saved, 1).sportsFollows.map { it.name })
        saveSetupRevision({ patchSportsSetup(it, edit) }, { buildJsonObject { put("revision", revision); put("data", saved) } }, { fail("Duplicate PUT") })
    }

    @Test fun damagedSlotOrMissingRevisionNeverWrites() = runTest {
        for (root in listOf(obj("""{"data":{}}"""), obj("""{"revision":4,"data":{"sports_mine":{"teams":[{}]}}}"""),
            obj("""{"revision":4,"data":{"sports_mine":{"v":"not valid"}}}"""))) {
            assertFailsWith<Exception> { saveSetupRevision({ patchSportsSetup(it, edit) }, { root }, { fail("Unexpected PUT") }) }
        }
    }
}

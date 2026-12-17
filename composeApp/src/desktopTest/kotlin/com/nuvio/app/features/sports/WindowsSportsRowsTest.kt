package com.nuvio.app.features.sports

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.iptv.IptvUiState
import org.junit.Rule
import kotlin.test.Test

class WindowsSportsRowsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun rendersOneUpcomingGameAndKeepsDistantGameInTeamSchedule() {
        // A local fixture without a standings endpoint or network activity.
        val league = SportsLeague("fixture", "Basketball", "Test league", "Test", teamSport = false)
        val home = SportsTeam("1", "Home", "Home", "H", "", null, "", "", false, true)
        val away = SportsTeam("2", "Away", "Away", "A", "", null, "", "", false, false)
        val now = SportsTime.nowMs()
        val game = SportsGame("one", league, "Away at Home", "A at H", now + 3600000L, "pre",
            "", "", home, away, "Network")
        val state = SportsUiState(
            loaded = true,
            follows = listOf(SportsFollow(away.key, league.id, away.name, away.abbr, teamId = away.id)),
            followedGames = listOf(game, game.copy(id = "two", startMs = now + 30 * 86400000L)),
        )
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsDashboardBody(active = false, state = state, iptvState = IptvUiState(),
                    onPlay = {}, onOpenLiveTv = {})
            }
        }
        compose.onNodeWithText("Live & Upcoming").assertIsDisplayed()
        compose.onNodeWithText("Everything you follow, soonest first").assertExists()
        compose.onAllNodesWithContentDescription("Following", useUnmergedTree = true).onFirst().assertExists()
        compose.onNodeWithText("NEXT FOR AWAY", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2 games ahead").assertIsDisplayed()
        compose.onNodeWithContentDescription("Manage follows").assertExists()
        compose.onNodeWithContentDescription("Edit league list").assertExists()
    }

    @Test
    fun addingALeagueWithoutATeamShowsItsShelfImmediately() {
        val state = androidx.compose.runtime.mutableStateOf(SportsUiState(loaded = true))
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsDashboardBody(active = false, state = state.value, iptvState = IptvUiState(),
                    onPlay = {}, onOpenLiveTv = {})
            }
        }
        compose.onNodeWithText("NFL").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(leagueFollows = setOf("football/nfl")) }
        compose.onNodeWithText("NFL").assertIsDisplayed()
        compose.onNodeWithText("No games yet").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(leagueFollows = emptySet()) }
        compose.onNodeWithText("NFL").assertDoesNotExist()
    }

    @Test
    fun americanFootballBrowsesOffDayTeamsAndSupportsBulkAndIndividualLeagueActions() {
        val selected = androidx.compose.runtime.mutableStateOf(emptySet<String>())
        val football = sportsLeagues.filter { it.sport == "American football" }
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsFollowPicker(follows = emptyList(), games = emptyList(), leagueFollows = selected.value,
                    onToggleLeague = { selected.value = selected.value - it },
                    onSetLeagues = { ids, enabled -> selected.value = if (enabled) ids else emptySet() },
                    onToggle = { _, _ -> }, onUnfollow = { _, _ -> }, onDismiss = {},
                    loadRoster = { league ->
                        listOf(SportsTeam("1", "Off day ${league.short}", "Off day ${league.short}", "C", "", null, "", "", false, true))
                    })
            }
        }
        compose.onNodeWithText("American Football").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Off day NFL").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Follow all", substring = true).performClick()
        compose.runOnIdle { kotlin.test.assertEquals(football.map { it.id }.toSet(), selected.value) }
        compose.onNodeWithText("NFL ×").performClick()
        compose.runOnIdle { kotlin.test.assertFalse("football/nfl" in selected.value) }
        compose.onNodeWithText("Follow the rest", substring = true).performClick()
        compose.onNodeWithText("Unfollow all", substring = true).performClick()
        compose.runOnIdle { kotlin.test.assertTrue(selected.value.isEmpty()) }
    }

    @Test
    fun tablesStartWithFollowedDivisionAndOpenTheTeamCard() {
        val cards = SportsStanding("St. Louis Cardinals", mapOf("wins" to "77", "losses" to "85"),
            shortName = "Cardinals", id = "24", rank = 4)
        val standings = listOf(
            SportsStandingGroup("AL East", listOf(SportsStanding("Boston", emptyMap(), id = "2")), "American League"),
            SportsStandingGroup("NL Central", listOf(cards), "National League"),
        )
        val state = SportsUiState(loaded = true, follows = listOf(
            SportsFollow("stl", "baseball/mlb", "Cardinals", "STL", teamId = "24")))
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsTablesPane(state, active = false, loadTable = { standings })
            }
        }
        compose.onNodeWithText("NL CENTRAL").assertExists()
        compose.onNodeWithText("Boston").assertDoesNotExist()
        compose.onNodeWithText("Cardinals ★").performClick()
        compose.onNodeWithText("Unfollow").assertExists()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("League").performClick()
        compose.onNodeWithText("Boston").assertExists()
    }

    @Test
    fun focusedGameStepsThroughUpcomingOpponentsAndWraps() {
        val league = SportsLeague("fixture", "Basketball", "Test league", "Test", teamSport = false)
        val home = SportsTeam("1", "Home", "Home", "H", "", null, "", "", false, true)
        val away = SportsTeam("2", "Away", "Away", "A", "", null, "", "", false, false)
        val game = SportsGame("one", league, "Away at Home", "A at H", SportsTime.nowMs() + 3600000L,
            "pre", "", "", home, away, "Network", venue = "First venue", week = 3)
        val state = SportsUiState(loaded = true,
            follows = listOf(SportsFollow(away.key, league.id, away.name, away.abbr, teamId = away.id)),
            followedGames = listOf(game, game.copy(id = "two", startMs = game.startMs + 3600000L,
                venue = "Second venue", home = home.copy(name = "Other", short = "Other"))))
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsDashboardBody(active = false, state = state, iptvState = IptvUiState(),
                    onPlay = {}, onOpenLiveTv = {})
            }
        }
        val featured = compose.onNodeWithText("NEXT FOR AWAY", substring = true)
        featured.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.onNodeWithText("First venue · Network", substring = true).assertExists()
        featured.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionLeft) }
        compose.onNodeWithText("Second venue · Network", substring = true).assertExists()
        featured.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionRight) }
        compose.onNodeWithText("First venue · Network", substring = true).assertExists()
    }

    @Test
    fun allEventsHidesExcludedLeaguesAndGroupsTheRestByStatus() {
        val league = SportsLeague("fixture", "Basketball", "Test league", "Test", teamSport = false)
        val game = SportsGame("one", league, "Game one", "One", 100L, "in", "", "", null, null, "")
        val state = SportsUiState(loaded = true, day = SportsTime.todayIso(), mode = SportsViewMode.ALL_EVENTS,
            hiddenLeagues = setOf("excluded"),
            games = listOf(game, game.copy(id = "two", name = "Coming soon", state = "pre"),
                game.copy(id = "three", name = "Closed", state = "post"),
                game.copy(league = league.copy(id = "excluded"), name = "Hidden event")))
        kotlin.test.assertEquals(1, state.listedGames().count { it.live })
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                SportsDashboardBody(active = false, state = state, iptvState = IptvUiState(),
                    onPlay = {}, onOpenLiveTv = {})
            }
        }
        compose.onNodeWithText("LIVE NOW").assertIsDisplayed()
        compose.onNodeWithText("Edit League List", substring = true).assertExists()
        compose.onNodeWithText("Hidden event").assertDoesNotExist()
        kotlin.test.assertEquals(listOf("LIVE NOW", "UPCOMING", "FINISHED"), state.eventSections().map { it.first })
    }

    @Test
    fun allEventsFocusesTheFirstGameAndOpensTheSelectedGameWithTheKeyboardOrMouse() {
        val league = SportsLeague("fixture", "Hockey", "Test league", "Test", teamSport = false)
        val game = SportsGame("a", league, "First live game", "A", 100L, "in", "", "10:00 - 3rd", null, null, "")
        val state = SportsUiState(day = SportsTime.todayIso(), mode = SportsViewMode.ALL_EVENTS,
            games = listOf(game, game.copy(id = "b", name = "Next live game", startMs = 200L)))
        val opened = mutableListOf<String>()
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                AllSportsEvents(state, IptvUiState(), active = true, hideScores = false, onEdit = {},
                    onOpen = { opened += it.id }, onPlay = {})
            }
        }
        val first = compose.onNode(hasText("First live game") and isFocused())
        first.assertExists()
        first.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }
        compose.onNode(hasText("Next live game") and isFocused()).performKeyInput {
            pressKey(androidx.compose.ui.input.key.Key.Enter)
        }
        compose.onNodeWithText("First live game").performMouseInput { rightClick() }
        compose.runOnIdle { kotlin.test.assertEquals(listOf("b", "a"), opened) }
    }
}

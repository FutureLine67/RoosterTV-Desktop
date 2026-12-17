package com.nuvio.app.features.iptv

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertTrue

class WindowsGuideNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun guideRetainsProviderOrderAndExposesToolsFromHeader() {
        val channels = listOf(
            IptvChannel("p", "Provider", 1, "One", null, "z", "Z Sports", 1, "one"),
            IptvChannel("p", "Provider", 2, "Two", null, "a", "A Movies", 2, "two"),
        )
        val state = IptvUiState(
            loaded = true,
            channels = channels,
            groups = channels.map { IptvGroup(it.groupId, it.groupName, 1) },
            programmes = mapOf("one" to listOf(IptvProgramme(0, 3600000, "First game", "Inside the stadium"))),
        )
        var openedSettings = false
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                IptvLiveGuidePane(state, nowMs = 900000, onPlay = {}, onSettings = { openedSettings = true })
            }
        }
        compose.onNodeWithText("Inside the stadium").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add to favorites · One").assertIsDisplayed()
        val divider = compose.onNodeWithContentDescription("Resize categories").assertIsDisplayed()
        val before = divider.fetchSemanticsNode().boundsInRoot.left
        divider.performMouseInput {
            moveTo(center)
            press()
            moveBy(androidx.compose.ui.geometry.Offset(68f, 0f))
            release()
        }
        compose.waitForIdle()
        assertTrue(divider.fetchSemanticsNode().boundsInRoot.left > before)
        compose.onAllNodesWithText("First game", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("One", useUnmergedTree = true).performMouseInput { rightClick() }
        compose.onNodeWithText("Watch live").assertExists()
        compose.onNodeWithText("Hide channel").assertExists()
        compose.onNodeWithText("Add to favorites").assertExists()
        compose.onNodeWithText("Watch live").performClick()
        compose.onNodeWithContentDescription("Hide categories").assertIsDisplayed()
        val first = compose.onNodeWithText("Z Sports").fetchSemanticsNode()
        val second = compose.onNodeWithText("A Movies").fetchSemanticsNode()
        assertTrue(first.boundsInRoot.top < second.boundsInRoot.top)
        compose.onNodeWithContentDescription("Guide settings").performClick()
        compose.runOnIdle { assertTrue(openedSettings) }
        compose.onNodeWithText("All sources").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search and guide controls").performClick()
        compose.onNodeWithText("All sources").assertIsDisplayed()
        compose.onNodeWithContentDescription("Later programmes").performClick()
        compose.onNodeWithText("Now").performClick()
        compose.onNodeWithContentDescription("Search and guide controls").performClick()
        compose.onNodeWithText("All sources").assertDoesNotExist()
        compose.onNodeWithText("All channels").performClick()
        compose.onNodeWithContentDescription("Show categories").performClick()
        compose.onNodeWithText("All channels").assertIsDisplayed()
    }

    @Test
    fun channelStarAndRightClickSharePersistedFavorites() {
        val channel = IptvChannel("p", "Provider", 1, "One", null, "z", "Z Sports", 1, "one")
        val originalLoad = IptvStorage.loadState
        val originalSave = IptvStorage.saveState
        val originalCatalog = IptvStorage.loadCatalog
        var saved: String? = null
        try {
            IptvStorage.loadState = { saved }
            IptvStorage.saveState = { saved = it }
            IptvStorage.loadCatalog = { null }
            IptvRepository.reloadForProfile()
            compose.setContent {
                val state = IptvRepository.uiState.collectAsState().value.copy(channels = listOf(channel))
                NuvioTheme(darkTheme = true) {
                    IptvLiveGuidePane(state, nowMs = 900000, onPlay = { error("Favoriting started playback") },
                        onSettings = {})
                }
            }
            compose.onNodeWithContentDescription("Add to favorites · One").performClick()
            compose.onNodeWithContentDescription("Remove from favorites · One").assertExists()
            compose.runOnIdle {
                IptvRepository.reloadForProfile()
                val state = IptvRepository.uiState.value.copy(channels = listOf(channel))
                assertTrue(state.channelsIn(IptvGroup.FAVORITES, null) == listOf(channel))
            }
            compose.onNode(hasText("One") and hasAnyDescendant(hasContentDescription("Remove from favorites · One")))
                .performMouseInput { rightClick() }
            compose.onNodeWithText("Remove from favorites").performClick()
            compose.onNodeWithContentDescription("Add to favorites · One").assertExists()
            compose.runOnIdle {
                IptvRepository.reloadForProfile()
                assertTrue(IptvRepository.uiState.value.favorites.isEmpty())
            }
        } finally {
            IptvStorage.loadState = originalLoad
            IptvStorage.saveState = originalSave
            IptvStorage.loadCatalog = originalCatalog
        }
    }
}

package com.nuvio.app.features.search

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.controller.ControllerDirection
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.ControllerManager
import kotlin.test.assertTrue
import com.nuvio.app.features.iptv.*
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsLiveSearchTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun controllerCanReachAndActivateTheNextChannel() {
        val results = LiveResults((1..2).map {
            LiveSearchHit(IptvChannel("p", "Main", it.toLong(), "Sports $it", null, "sport", "Sport", it, null), null)
        }, 10)
        var selected: IptvChannel? = null
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                val first = remember { FocusRequester() }
                LazyColumn {
                    liveSearchRows(results, "cards", 16.dp, 2, 12, emptySet(), null, first,
                        {}, {}, { selected = it }, {})
                }
            }
        }
        try {
            compose.runOnIdle {
                assertTrue(ControllerFocusEngine.requestFocus("live_search_p|1"))
                assertTrue(ControllerManager.dispatchKeyboardNavigation(ControllerDirection.Right))
            }
            compose.runOnIdle {
                assertEquals("live_search_p|2", ControllerFocusEngine.focusedNodeId.value)
                assertTrue(ControllerManager.dispatchKeyboardSelect())
                assertEquals(2, selected?.number)
            }
        } finally {
            compose.runOnIdle {
                ControllerFocusEngine.clearFocus()
                ControllerManager.notifyMouseOrKeyboardInput()
            }
        }
    }

    @Test
    fun viewsMenuAndPlayback() {
        val channel = IptvChannel("p", "Main", 17, "Sports", null, "sport", "Sport", 17, "s")
        val results = LiveResults(listOf(LiveSearchHit(channel, IptvProgramme(0, 50000, "Cup", null))), 10)
        var selected: IptvChannel? = null
        var watched: IptvChannel? = null
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                var view by remember { mutableStateOf("cards") }
                val first = remember { FocusRequester() }
                LazyColumn {
                    liveSearchRows(results, view, 16.dp, 2, 12, emptySet(), null, first,
                        { view = it }, {}, { selected = it }, { watched = it })
                }
            }
        }
        for (view in listOf("Cards", "List", "Posters")) {
            compose.onNodeWithText("Cup").assertIsDisplayed()
            compose.onNodeWithContentDescription("Add to favorites · Sports").assertIsDisplayed()
            compose.onNodeWithText("View: $view").performClick()
        }
        compose.onNodeWithText("Cup").performClick()
        compose.runOnIdle { assertEquals(channel, selected) }
        compose.onNodeWithText("Cup", useUnmergedTree = true).performMouseInput { rightClick() }
        compose.onNodeWithText("Hide channel").assertExists()
        compose.onNodeWithText("Add to favorites").assertExists()
        compose.onNodeWithText("Watch live").performClick()
        compose.runOnIdle { assertEquals(channel, watched) }
    }
}

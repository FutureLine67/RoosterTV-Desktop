package com.nuvio.app.features.iptv

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import kotlin.test.*

class WindowsVodBrowserTest {
    @get:Rule val compose = createComposeRule()
    private val movie = IptvVodKind.MOVIE
    private val first = IptvVodItem("a", "First provider", "1", movie, 1, "Zulu", null,
        genres = "Drama", director = "Director A", rating = "7", added = 1)
    private val second = first.copy(id = 2, name = "Alpha", genres = "Drama, Comedy", rating = "9", added = 2)
    private val third = first.copy(playlistId = "b", playlistName = "Second provider", name = "Another", director = "Director B")
    private val categories = listOf(IptvVodCategory("1", "First shelf", movie, "a", "First provider"),
        IptvVodCategory("1", "Second shelf", movie, "b", "Second provider"))
    private val titles = listOf(third, first, second)

    @Test
    fun shelvesUseProviderOrderAndKeepTheOriginalStreamIdentity() {
        val rows = vodShelves(titles, categories, false).rows
        assertEquals(listOf("First shelf", "Second shelf"), rows.map { it.label })
        assertEquals(listOf(first, second), rows.first().items)
        assertEquals(listOf(third), rows.last().items)
    }

    @Test
    fun tidyGroupsGenresDirectorsAndRatingsFromPlayableItems() {
        val view = vodShelves(titles, categories, true)
        assertEquals(second, view.rows.first { it.label == "Top Rated" }.items.first())
        assertEquals(second, view.rows.first { it.label == "Recently added" }.items.first())
        assertEquals(listOf(second), view.genres.first { it.label == "Comedy" }.items)
        assertEquals(listOf(first, second), view.directors.single().items)
        assertEquals("Director A", view.directors.single().label)
    }

    @Test
    fun switchingPlaylistAndChoosingAPosterUsesThatProvider() {
        val state = IptvUiState(loaded = true, vodCategories = categories, vodItems = titles, selectedPlaylistId = "b")
        var selected: IptvVodItem? = null
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                TvVodBrowser(state, movie, {}, {}, {}, {}, onDetails = { selected = it }, artworkFor = { null })
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText("First shelf").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("All playlists").performClick()
        compose.onNodeWithText("Second provider").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("First shelf").fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodesWithText("Second shelf").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Another") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(third, selected) }
        compose.onNodeWithText("Tidy View").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Recently added").fetchSemanticsNodes().isNotEmpty() }
    }
    @Test
    fun seasonSwitchKeepsTheExactProviderEpisodeEvenWithoutCatalogData() {
        val episode = IptvEpisode(77, 2, 3, "Selected episode", "mkv")
        val details = IptvVodDetails(first.copy(kind = IptvVodKind.SERIES), seasons = listOf(
            IptvSeason(0, listOf(episode.copy(season = 0, title = "Special"))),
            IptvSeason(1, listOf(episode.copy(season = 1, title = "Pilot"))),
            IptvSeason(2, listOf(episode))))
        var selected: IptvEpisode? = null
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                TvVodDetails(details, false, null, null, {}, null) { selected = it }
            }
        }
        compose.onNodeWithText("Play S1 E3").assertExists()
        compose.onNodeWithText("More ways to watch").assertDoesNotExist()
        // Scroll the page first. performScrollTo on a season chip only scrolls its horizontal LazyRow.
        compose.onRoot().performMouseInput { scroll(18f) }
        compose.waitForIdle()
        compose.onNodeWithText("Season 2").assertIsDisplayed().performClick()
        compose.onNodeWithText("Pilot").assertDoesNotExist()
        compose.onNodeWithText("Selected episode").assertIsDisplayed().performClick()
        compose.runOnIdle { assertSame(episode, selected) }
    }

    @Test
    fun movieCanOpenCatalogOrPlayDirectly() {
        val preview = com.nuvio.app.features.home.MetaPreview("tt1234567", "movie", first.name)
        var opened: String? = null
        var played = false
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                TvVodDetails(IptvVodDetails(first), false, preview, null, {}, { opened = it.id }) {
                    assertNull(it)
                    played = true
                }
            }
        }
        compose.onNodeWithText("More ways to watch").performScrollTo().performClick()
        compose.onNodeWithText("Play").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(preview.id, opened); assertTrue(played) }
    }

    @Test
    fun bellFollowsAndUnfollowsWithoutStartingPlayback() {
        val preview = com.nuvio.app.features.home.MetaPreview("tt0012345", "series", first.name)
        val details = IptvVodDetails(first.copy(kind = IptvVodKind.SERIES))
        val bells = com.nuvio.app.features.calendar.events.CalendarBells
        assertNull(bells.snapshot.value.owner)
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                TvVodDetails(details, false, preview, null, {}, null) { error("bell started playback") }
            }
        }
        compose.onNodeWithContentDescription("Follow on Home and Calendar").performClick()
        compose.runOnIdle { assertTrue(bells.snapshot.value.titles.any { it.id == preview.id }) }
        compose.onNodeWithContentDescription("Turn off the bell").performClick()
        compose.runOnIdle { assertFalse(bells.snapshot.value.titles.any { it.id == preview.id }) }
    }
}

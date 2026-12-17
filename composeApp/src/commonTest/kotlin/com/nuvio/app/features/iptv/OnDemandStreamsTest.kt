package com.nuvio.app.features.iptv

import com.nuvio.app.features.details.MetaDetails
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnDemandStreamsTest {
    private val movie = MetaDetails(id = "tt0099785", type = "movie", name = "Home Alone", releaseInfo = "1990")
    private val item = IptvVodItem("provider", "Movies", "holiday", IptvVodKind.MOVIE, 12, "US | Home Alone (1990) HD", null)

    @Test
    fun normalizesProviderLabelsButRejectsSequelsAndRemakes() {
        assertTrue(OnDemandStreams.matches(movie, item))
        assertTrue(OnDemandStreams.matches(movie, item.copy(name = "Home Alone", year = "1990")))
        assertFalse(OnDemandStreams.matches(movie, item.copy(name = "Home Alone 2")))
        assertFalse(OnDemandStreams.matches(movie, item.copy(name = "Home Alone (2021)")))
        assertFalse(OnDemandStreams.matches(movie, item.copy(kind = IptvVodKind.SERIES)))
    }

    @Test
    fun distinguishesTitlePrefixesFromQualityLabels() {
        val itMovie = movie.copy(name = "It: Chapter Two", releaseInfo = "2019")
        val itItem = item.copy(name = "It: Chapter Two (2019)")
        assertTrue(OnDemandStreams.matches(itMovie, itItem))
        assertFalse(OnDemandStreams.matches(itMovie.copy(name = "Chapter Two"), itItem))
        assertTrue(OnDemandStreams.matches(movie, item.copy(name = "4KDV: Home Alone (1990)")))
        assertTrue(OnDemandStreams.matches(movie.copy(name = "ADHD"), item.copy(name = "ADHD")))
    }

    @Test
    fun prefersExactSourceIdsAndPreservesNumericTitles() {
        assertTrue(OnDemandStreams.matches(movie, item.copy(externalId = movie.id, name = "Localized")))
        assertFalse(OnDemandStreams.matches(movie, item.copy(externalId = "tt9999999")))
        assertTrue(OnDemandStreams.matches(movie.copy(name = "1917", releaseInfo = "2019"), item.copy(name = "1917")))
    }

    @Test
    fun matchesSeriesVariantsWithoutIncludingSimilarTitles() {
        val arrow = movie.copy(type = "series", name = "Arrow", releaseInfo = "2012–2020", id = "tt2193021")
        val series = item.copy(kind = IptvVodKind.SERIES)
        for (name in listOf("Arrow-fr", "Arrow_it", "Arrow_PL", "Arrow-eng", "Arrow (2012) ES",
            "Arrow (2012)_DE", "Arrow (2012)-MULTI", "Arrow (US)_msub")) {
            assertTrue(OnDemandStreams.matches(arrow, series.copy(name = name)), name)
        }
        for (name in listOf("Harrow-eng", "Broken Arrow (2012)", "Arrow (2021)-eng", "Arrow 2")) {
            assertFalse(OnDemandStreams.matches(arrow, series.copy(name = name)), name)
        }
    }

    @Test
    fun ranksExactAndLanguageTaggedHitsBeforeSubstringMatches() {
        val items = (1L..60L).map { item.copy(id = it, name = "Harrow $it") } +
            listOf(item.copy(id = 61, name = "Arrow-eng"), item.copy(id = 62, name = "Arrow"))
        assertEquals(listOf("Arrow", "Arrow-eng"),
            OnDemandStreams.search(items, emptyList(), "arrow", limit = 2).map { it.name })
    }

    @Test
    fun findsEpisodesInGroupedIndexedAndFlatProviderResponses() {
        val row = """{"id":"12","episode_num":"22"}"""
        for (episodes in listOf("""{"4":[$row]}""", """[[],[],[],[],[$row]]""",
            """[{"id":12,"season":4,"episode":22}]""", """{"4":{"22":$row}}""")) {
            val info = IptvApi.parseSeriesInfo("""{"episodes":$episodes}""")
            val episode = info.seasons.single().episodes.single()
            assertEquals(4, episode.season)
            assertEquals(22, episode.episode)
            assertEquals(12L, episode.id)
        }
    }
    @Test
    fun lookupUsesUndecoratedNamesAndPreservesNumericTitles() {
        assertEquals("Home Alone", OnDemandStreams.catalogName(item.name))
        for (label in listOf("Arrow-eng", "Arrow (2012) ES", "Arrow (US)_msub", "Arrow (2012)-MULTI")) {
            assertEquals("Arrow", OnDemandStreams.catalogName(label))
        }
        assertEquals("1917", OnDemandStreams.catalogName("1917 (2019) HD"))
        assertEquals("Blade Runner 2049", OnDemandStreams.catalogName("Blade Runner 2049"))
        assertEquals("It: Chapter Two", OnDemandStreams.catalogName("It: Chapter Two"))
        assertFalse(OnDemandStreams.matches(movie, item.copy(name = "Home Alone (2021)-MULTI")))
    }
}

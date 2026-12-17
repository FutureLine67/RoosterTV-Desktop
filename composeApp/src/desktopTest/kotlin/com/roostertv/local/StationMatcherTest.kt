package com.roostertv.local

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StationMatcherTest {
    private val kmov = Station("KMOV-TV", "4", "CBS", "St. Louis, MO", "")
    private fun feed(name: String) = Feed(name, name, null, "")

    @Test fun identifiesStationWithoutMatchingNationalFeeds() {
        val results = rank(kmov, listOf("CBS Sports", "Saint Louis CBS 4", "|US| CBS 4 (KMOV) St. Louis HD", "CBS Dallas").map(::feed))
        assertEquals(listOf("|US| CBS 4 (KMOV) St. Louis HD", "Saint Louis CBS 4"), results.map { it.name })
    }

    @Test fun keepsMainAndSubchannelsSeparate() {
        val sub = kmov.copy(number = "4.3", network = "Cozi TV", sub = true)
        assertTrue(rank(sub, listOf(feed("KMOV CBS"), feed("Cozi TV"))).isEmpty())
        assertEquals(1, rank(sub, listOf(feed("KMOVDT3"))).size)
        assertTrue(rank(kmov, listOf(feed("KMOVDT3"))).isEmpty())
    }

    @Test fun preservesLeadingZerosAndDistinctSubchannels() {
        val market = decodeMarket("""{"zip":"02108","stations":[{"callsign":"WCVB","network":"ABC","channel":"5","subchannels":[{"channel":"5.1","network":"ABC"},{"channel":"5.2","network":"MeTV"}]}]}""")
        assertEquals("02108", market.zip)
        assertEquals(listOf("5", "5.2"), market.stations.map { it.number })
    }
}

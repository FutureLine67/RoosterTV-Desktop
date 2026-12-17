package com.nuvio.app.features.sports

import com.nuvio.app.easternDaysForLocalDay
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SportsDayAlignmentTest {
    @Test
    fun aPacificDayCoversTwoEasternDays() {
        assertEquals(
            listOf("2026-12-11", "2026-12-12"),
            easternDaysForLocalDay("2026-12-11", ZoneId.of("America/Los_Angeles")),
        )
    }

    @Test
    fun aTokyoDayCoversTheDayBeforeAndTheDay() {
        assertEquals(
            listOf("2026-12-10", "2026-12-11"),
            easternDaysForLocalDay("2026-12-11", ZoneId.of("Asia/Tokyo")),
        )
    }

    @Test
    fun anEasternDayCoversOneEasternDay() {
        assertEquals(
            listOf("2026-12-11"),
            easternDaysForLocalDay("2026-12-11", ZoneId.of("America/New_York")),
        )
    }

    @Test
    fun aLateGameIsKeptOnlyOnItsLocalDay() {
        val oldIsoOf = SportsTime.isoOf
        try {
            SportsTime.isoOf = { "2026-12-11" }
            assertTrue(isOnLocalDay(1_000L, "2026-12-11"))
            assertFalse(isOnLocalDay(1_000L, "2026-12-12"))
        } finally {
            SportsTime.isoOf = oldIsoOf
        }
    }
}

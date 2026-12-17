package com.nuvio.app.features.sports

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SportsCatalogTest {
    @Test
    fun catalogHasEspnTeamSportsBeyondTheOldTwentyNine() {
        listOf(
            "soccer/uefa.europa",
            "soccer/eng.fa",
            "soccer/eng.5",
            "rugby/267979",
            "cricket/8044",
            "australian-football/afl",
            "volleyball/womens-college-volleyball",
            "lacrosse/pll",
        ).forEach { id -> assertNotNull(SportsCatalog.league(id), id) }
    }

    @Test
    fun thePackTeamSportCatalogIsComplete() {
        listOf(
            "hockeytech/ahl",
            "hockeytech/pwhl",
            "hockeytech/echl",
            "hockeytech/ohl",
            "hockeytech/whl",
            "hockeytech/lhjmq",
            "hockeytech/ushl",
            "milb/11",
            "milb/12",
            "milb/13",
            "milb/14",
            "cricket/panel",
        ).forEach { id -> assertNotNull(SportsCatalog.league(id), id) }
        assertEquals(230, sportsLeagues.size)
        assertEquals(12, sportsLeagues.count { it.guideOnly })
        assertEquals(sportsLeagues.size, sportsLeagues.distinctBy { it.id }.size)
        assertEquals(203, sportsLeagues.count { it.teamSport })
    }

    @Test
    fun aHockeyFollowOutsideTheOldSetIsInTheFastPlan() {
        val plan = SportsCatalog.fetchPlan(
            follows = listOf(
                SportsFollow(
                    teamKey = "chi|chicago wolves",
                    leagueId = "hockeytech/ahl",
                    name = "Chicago Wolves",
                    abbr = "CHI",
                    teamId = "330",
                ),
            ),
        )
        assertTrue(plan.priority.any { it.id == "hockeytech/ahl" })
    }

    @Test
    fun aFollowInANewLeagueIsInTheFastPlan() {
        val plan = SportsCatalog.fetchPlan(
            follows = listOf(
                SportsFollow(
                    teamKey = "liverpool|liverpool",
                    leagueId = "soccer/uefa.europa",
                    name = "Liverpool",
                    abbr = "LIV",
                    teamId = "364",
                ),
            ),
        )
        assertTrue(plan.priority.any { it.id == "soccer/uefa.europa" })
        assertTrue(plan.priority.any { it.id == "soccer/eng.1" })
        assertTrue(plan.others.any { it.id == "soccer/eng.fa" })
    }

    @Test
    fun relatedCompetitionsFollowThePackRules() {
        assertTrue(SportsCatalog.relatedLeagues("soccer/eng.1").contains("soccer/eng.fa"))
        assertTrue(SportsCatalog.relatedLeagues("soccer/eng.1").contains("soccer/uefa.champions"))
        assertTrue(SportsCatalog.relatedLeagues("soccer/fifa.world").contains("soccer/uefa.euro"))
        assertTrue(SportsCatalog.relatedLeagues("rugby/267979").contains("rugby/271937"))
    }

    @Test
    fun collegeFeedsKeepTheirGroupQuery() {
        assertEquals("&groups=80", SportsCatalog.league("football/college-football")?.espnQuery)
        assertEquals("&groups=50", SportsCatalog.league("basketball/mens-college-basketball")?.espnQuery)
    }

    @Test
    fun anExtraShownLeagueJoinsThePlan() {
        val plan = SportsCatalog.fetchPlan(
            follows = emptyList(),
            extraLeagueIds = listOf("cricket/8044"),
        )
        assertTrue(plan.priority.any { it.id == "cricket/8044" })
    }
}

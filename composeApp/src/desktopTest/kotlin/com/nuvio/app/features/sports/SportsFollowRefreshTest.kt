package com.nuvio.app.features.sports

import kotlin.test.Test
import kotlin.test.assertTrue

class SportsFollowRefreshTest {
    @Test
    fun aNewAccountFollowFetchesItsLeagueWithoutAManualRefresh() {
        val oldLoader = SportsRepository.scoreboardLoader
        val oldTeamSchedule = SportsRepository.teamScheduleLoader
        val oldMonth = SportsRepository.monthLoader
        val oldNow = SportsTime.nowMs
        val oldToday = SportsTime.todayIso
        val oldIsoOf = SportsTime.isoOf
        val league = SportsCatalog.league("soccer/uefa.europa") ?: error("Europa League missing")
        val home = SportsTeam(
            id = "1", name = "Roma", short = "Roma", abbr = "ROM",
            logo = "", color = null, score = "", record = "", winner = false, home = true,
        )
        val away = SportsTeam(
            id = "364", name = "Liverpool", short = "Liverpool", abbr = "LIV",
            logo = "", color = null, score = "", record = "", winner = false, home = false,
        )
        val game = SportsGame(
            id = "europa-follow-check",
            league = league,
            name = "Liverpool at Roma",
            shortName = "LIV at ROM",
            startMs = 1_000L,
            state = "pre",
            statusDetail = "",
            statusShort = "",
            home = home,
            away = away,
            broadcasts = "",
        )
        try {
            SportsStorage.loadFollows = { null }
            SportsStorage.saveFollows = {}
            SportsTime.nowMs = { 1_000_000L }
            SportsTime.todayIso = { "2026-12-11" }
            SportsTime.isoOf = { "2026-12-11" }
            SportsRepository.scoreboardLoader = { requested, _ ->
                if (requested.id == league.id) listOf(game) else emptyList()
            }
            SportsRepository.teamScheduleLoader = { _, _ -> emptyList() }
            SportsRepository.monthLoader = { _, _ -> emptyList() }
            SportsRepository.applyAccountSetup(
                """{"follows":[{"teamKey":"liv|liverpool","leagueId":"soccer/uefa.europa","name":"Liverpool","abbr":"LIV","teamId":"364"}],"picks":[],"hiddenLeagues":[]}""",
            )
            val deadline = System.currentTimeMillis() + 15_000L
            while (
                SportsRepository.uiState.value.games.none { it.league.id == league.id } &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(50L)
            }
            assertTrue(
                SportsRepository.uiState.value.games.any { it.league.id == league.id },
                "The followed league did not load",
            )
        } finally {
            SportsRepository.applyAccountSetup(
                """{"follows":[],"picks":[],"hiddenLeagues":[]}""",
            )
            Thread.sleep(300L)
            SportsRepository.scoreboardLoader = oldLoader
            SportsRepository.teamScheduleLoader = oldTeamSchedule
            SportsRepository.monthLoader = oldMonth
            SportsTime.nowMs = oldNow
            SportsTime.todayIso = oldToday
            SportsTime.isoOf = oldIsoOf
            SportsStorage.loadFollows = { null }
            SportsStorage.saveFollows = {}
        }
    }
}

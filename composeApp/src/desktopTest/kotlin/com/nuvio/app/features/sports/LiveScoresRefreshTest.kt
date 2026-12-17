package com.nuvio.app.features.sports

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class LiveScoresRefreshTest {
    @Test fun refreshRetainsFailedLeagueAndUpdatesTheOtherScore() = runBlocking {
        val repo = SportsRepository
        val original = repo.scoreboardLoader
        val originalMonth = repo.monthLoader
        val originalSchedule = repo.teamScheduleLoader
        val originalDay = SportsTime.todayIso
        val originalSelection = repo.uiState.value.day
        val day = "2045-02-18"
        try {
            SportsTime.todayIso = { day }
            repo.monthLoader = { _, _ -> emptyList() }
            repo.teamScheduleLoader = { _, _ -> emptyList() }
            fun score(league: SportsLeague, status: String) =
                SportsGame(league.id, league, "Fixture", "Fixture", 10L, "in", status, status, null, null, "")
            val ids = setOf("basketball/nba", "hockey/nhl")
            repo.scoreboardLoader = { league, _ ->
                if (league.id in ids) listOf(score(league, "First")) else emptyList()
            }
            repo.ensureLoaded()
            repo.selectDay(day)
            withTimeout(5000) { repo.uiState.first { it.day == day && !it.loading && it.games.size == 2 } }
            repo.scoreboardLoader = { league, _ ->
                if (league.id == "hockey/nhl") error("offline")
                listOf(score(league, "Second"))
            }
            repo.refreshLiveScores(ProfileRepository.activeProfileId, day)
            val latest = repo.uiState.value.games.associate { it.id to it.statusShort }
            assertEquals("First", latest["hockey/nhl"])
            assertEquals("Second", latest["basketball/nba"])
        } finally {
            SportsTime.todayIso = originalDay
            val previous = originalSelection.ifBlank { originalDay().ifBlank { "2026-01-01" } }
            repo.scoreboardLoader = { _, _ -> emptyList() }
            repo.selectDay(previous)
            withTimeout(5000) { repo.uiState.first { !it.loading && !it.schedulesLoading } }
            repo.scoreboardLoader = original
            repo.monthLoader = originalMonth
            repo.teamScheduleLoader = originalSchedule
        }
    }
}

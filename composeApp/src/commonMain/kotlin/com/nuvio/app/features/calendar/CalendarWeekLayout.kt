package com.nuvio.app.features.calendar

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.time.isoDateFromEpochDay
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_empty_week
import nuvio.composeapp.generated.resources.calendar_next_week
import nuvio.composeapp.generated.resources.calendar_previous_week
import nuvio.composeapp.generated.resources.calendar_today
import org.jetbrains.compose.resources.stringResource

internal fun startOfCalendarWeek(day: Long, firstDay: Int): Long =
    day - (isoDayOfWeek(day) - firstDay).mod(7)

@Composable
internal fun CalendarWeekLayout(
    state: CalendarUiState,
    selectedDay: Long,
    firstDayOfWeek: Int,
    onDaySelected: (Long) -> Unit,
    onViewModeChange: (CalendarViewMode) -> Unit,
    onEntryClick: (CalendarEntry) -> Unit,
    onBack: () -> Unit,
) {
    val start = startOfCalendarWeek(selectedDay, firstDayOfWeek)
    val days = (start until start + 7).mapNotNull(state.daysByDate::get)
    val today = isoDateFromEpochDay(state.today)
    val tokens = MaterialTheme.nuvio
    val padding = tokens.spacing.screenHorizontal
    val first = state.firstMonth.firstDay
    val last = CalendarMonth.fromIndex(state.lastMonth.index + 1).firstDay - 1
    CalendarPage(
        state = state,
        showWhenEmpty = true,
        header = { CalendarHeader(CalendarViewMode.WEEK, onViewModeChange, onBack) },
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = padding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = { onDaySelected(start - 7) }, enabled = start > first) {
                Text(stringResource(Res.string.calendar_previous_week))
            }
            TextButton(onClick = { onDaySelected(state.today) }) { Text(stringResource(Res.string.calendar_today)) }
            TextButton(onClick = { onDaySelected(start + 7) }, enabled = start + 7 <= last) {
                Text(stringResource(Res.string.calendar_next_week))
            }
            Text(
                "${rememberDateText(start, "MMMd")} – ${rememberDateText(start + 6, "MMMd")}",
                color = tokens.colors.textSecondary,
            )
        }
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = padding, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (days.isEmpty()) item {
                Text(stringResource(Res.string.calendar_empty_week), color = tokens.colors.textMuted)
            }
            for (day in days) {
                item(key = "day:${day.epochDay}") {
                    Text(rememberDateText(day.epochDay, "EEEE MMMd"), style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary)
                }
                items(day.entries, key = { "${day.epochDay}:${it.key}" }) { entry ->
                    CalendarEpisodeRow(
                        entry = entry,
                        todayIso = today,
                        blurUnwatched = state.blurUnwatchedEpisodes && entry.key !in state.watchedKeys,
                        useEpisodeThumbnails = state.useEpisodeThumbnails,
                        onClick = { onEntryClick(entry) },
                    )
                }
            }
        }
    }
}

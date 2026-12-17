package com.nuvio.app

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The US Eastern days (yyyy-MM-dd) that cover one local calendar day.
 *
 * ESPN and MLB group games by US Eastern days. A local day can span two Eastern
 * days, for example a 10 pm Pacific game is after midnight Eastern. The sports
 * feed asks for every day in this list, then keeps the games that start on the
 * user's local day.
 */
internal fun easternDaysForLocalDay(isoDate: String, localZone: ZoneId): List<String> {
    val formatter = DateTimeFormatter.ISO_LOCAL_DATE
    val day = runCatching { LocalDate.parse(isoDate, formatter) }.getOrNull()
        ?: return listOf(isoDate)
    val eastern = ZoneId.of("America/New_York")
    val start = day.atStartOfDay(localZone).toInstant()
    val end = day.plusDays(1).atStartOfDay(localZone).toInstant().minusMillis(1L)
    return listOf(start, end)
        .map { instant -> instant.atZone(eastern).toLocalDate().format(formatter) }
        .distinct()
}

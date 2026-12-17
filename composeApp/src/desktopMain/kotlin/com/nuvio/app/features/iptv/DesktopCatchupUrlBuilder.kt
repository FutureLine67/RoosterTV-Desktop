package com.nuvio.app.features.iptv

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Builds archive (catch-up) URLs for the common provider formats:
 * default / append (template in catchup-source), shift, flussonic and xtream codes.
 */
internal object DesktopCatchupUrlBuilder {

    fun build(
        liveUrl: String,
        catchup: IptvCatchup,
        startMs: Long,
        stopMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        /** Xtream: ask for HLS (.m3u8) instead of TS. */
        preferHls: Boolean = false,
        /** Xtream: the server's time zone (catch-up times are in server time). */
        serverTimezone: String? = null
    ): String? {
        // "catchup-correction": the playlist's own time fix for this channel, in hours.
        val correctionMs = (catchup.correctionHours * 3_600_000).toLong()
        val startMsC = startMs + correctionMs
        val start = startMsC / 1000
        val end = (stopMs + correctionMs) / 1000
        val now = nowMs / 1000
        val duration = (end - start).coerceAtLeast(60)
        // Xtream-style links (server/user/pass/id) whose playlist doesn't say which kind of
        // catch-up: they use Xtream's /timeshift/ links, like TiviMate assumes.
        val xtreamGuess = { xtream(liveUrl, startMsC, duration, preferHls, serverTimezone) }
        // Playlists with their own catch-up link (catchup-source): the times written in it go
        // by the server's clock when it's known, like the links built here (before, they always
        // went by this TV's clock, so a server in another time zone replayed a show hours off).
        val zone = serverTimezone?.takeIf { it.isNotBlank() }?.let { TimeZone.getTimeZone(it) }
        val fillIn = { t: String -> fill(t, start, end, now, duration, zone) }
        return when (catchup.type) {
            "append" -> catchup.source?.let { liveUrl + fillIn(it) }
            "default" -> {
                val src = catchup.source
                when {
                    src.isNullOrBlank() -> xtreamGuess() ?: shift(liveUrl, start, now)
                    src.startsWith("http", ignoreCase = true) -> fillIn(src)
                    else -> liveUrl + fillIn(src)
                }
            }
            "shift", "timeshift" -> if (catchup.source.isNullOrBlank()) xtreamGuess() ?: shift(liveUrl, start, now) else shift(liveUrl, start, now)
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> flussonic(liveUrl, start, duration)
            "xc", "xtream" -> xtream(liveUrl, startMsC, duration, preferHls, serverTimezone)
            else -> catchup.source?.let { fillIn(it) }
        }
    }

    private fun shift(url: String, start: Long, now: Long): String {
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}utc=$start&lutc=$now"
    }

    private fun flussonic(url: String, start: Long, duration: Long): String? {
        val m = Regex("""^(https?://[^/]+)/(.*)/([^/?]*)(\?.*)?$""").find(url) ?: return null
        val host = m.groupValues[1]
        val stream = m.groupValues[2]
        val file = m.groupValues[3]
        val query = m.groupValues[4]
        return if (file.endsWith(".m3u8") || file.isEmpty()) {
            val base = file.removeSuffix(".m3u8").ifEmpty { "index" }
            "$host/$stream/$base-$start-$duration.m3u8$query"
        } else {
            "$host/$stream/timeshift_abs-$start.ts$query"
        }
    }

    private fun xtream(url: String, startMs: Long, duration: Long, preferHls: Boolean, serverTimezone: String?): String? {
        // http://host:port/(live/)?user/pass/id(.ext)
        val m = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(\.[a-z0-9]+)?(\?.*)?$""", RegexOption.IGNORE_CASE)
            .find(url) ?: return null
        val query = m.groupValues[6]
        val (host, user, pass, id) = m.destructured
        // HLS (.m3u8) replays come with a length, so the seek bar and skipping work properly.
        val ext = if (preferHls) ".m3u8" else m.groupValues[5].ifEmpty { ".ts" }
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US)
        serverTimezone?.takeIf { it.isNotBlank() }?.let { fmt.timeZone = java.util.TimeZone.getTimeZone(it) }
        val minutes = (duration / 60).coerceAtLeast(1)
        return "$host/timeshift/$user/$pass/$minutes/${fmt.format(Date(startMs))}/$id$ext$query"
    }

    internal fun fill(
        template: String, start: Long, end: Long, now: Long, duration: Long,
        /** The server's time zone, when known (Xtream servers). */
        serverZone: TimeZone? = null
    ): String {
        var out = template
        // Xtream replay links (/timeshift/…, timeshift.php) name the start in the server's own
        // time, so their formatted dates are written in it. Other links keep UTC, as before.
        val xtreamLink = template.contains("/timeshift/", ignoreCase = true) || template.contains("timeshift.php", ignoreCase = true)
        val formatZone = if (serverZone != null && xtreamLink) serverZone else TimeZone.getTimeZone("UTC")
        // {utc:YmdHMS} / ${start:Y-m-d} style formatted dates. (Every "}" escaped: Android's regex
        // engine rejects a bare one, which closed the app, though desktop Java accepts it.)
        out = Regex("""\$?\{(utc|start|utcend|end|lutc|now|timestamp):([^}]+)\}""").replace(out) { m ->
            val epoch = when (m.groupValues[1]) {
                "utcend", "end" -> end
                "lutc", "now", "timestamp" -> now
                else -> start
            }
            formatPattern(m.groupValues[2], epoch, formatZone)
        }
        out = Regex("""\$?\{duration:(\d+)\}""").replace(out) { m ->
            val divisor = m.groupValues[1].toLongOrNull()?.coerceAtLeast(1) ?: 1
            (duration / divisor).toString()
        }
        out = Regex("""\$?\{offset:(\d+)\}""").replace(out) { m ->
            val divisor = m.groupValues[1].toLongOrNull()?.coerceAtLeast(1) ?: 1
            ((now - start) / divisor).toString()
        }
        val simple = mapOf(
            "utc" to start, "start" to start, "timestamp" to now,
            "utcend" to end, "end" to end,
            "lutc" to now, "now" to now,
            "duration" to duration, "offset" to (now - start)
        )
        simple.forEach { (k, v) ->
            out = out.replace("\${$k}", v.toString()).replace("{$k}", v.toString())
        }
        // Bare {Y}{m}{d}{H}{M}{S} refer to the program start in local time: the server's, when
        // known (that's the clock the server reads them in), otherwise this TV's.
        val cal = java.util.Calendar.getInstance(serverZone ?: TimeZone.getDefault()).apply { timeInMillis = start * 1000 }
        out = out
            .replace("{Y}", "%04d".format(cal.get(java.util.Calendar.YEAR)))
            .replace("{m}", "%02d".format(cal.get(java.util.Calendar.MONTH) + 1))
            .replace("{d}", "%02d".format(cal.get(java.util.Calendar.DAY_OF_MONTH)))
            .replace("{H}", "%02d".format(cal.get(java.util.Calendar.HOUR_OF_DAY)))
            .replace("{M}", "%02d".format(cal.get(java.util.Calendar.MINUTE)))
            .replace("{S}", "%02d".format(cal.get(java.util.Calendar.SECOND)))
        return out
    }

    private fun formatPattern(pattern: String, epochSec: Long, zone: TimeZone): String {
        val javaPattern = buildString {
            pattern.forEach { c ->
                append(
                    when (c) {
                        'Y' -> "yyyy"; 'm' -> "MM"; 'd' -> "dd"
                        'H' -> "HH"; 'M' -> "mm"; 'S' -> "ss"
                        else -> if (c.isLetter()) "'$c'" else c.toString()
                    }
                )
            }
        }
        return runCatching {
            SimpleDateFormat(javaPattern, Locale.US).apply { timeZone = zone }
                .format(Date(epochSec * 1000))
        }.getOrDefault(epochSec.toString())
    }
}

package com.nuvio.app.features.iptv

import io.ktor.http.URLProtocol
import io.ktor.http.Url

internal object IptvArchive {
    var format: ((String, IptvCatchup, Long, Long, Long, Boolean, String?) -> String?)? = null

    fun address(
        liveUrl: String,
        archive: IptvCatchup,
        programme: IptvProgramme,
        nowMs: Long,
        preferHls: Boolean,
    ): String? {
        val start = programme.startMs
        if (archive.days <= 0 || start >= nowMs || programme.stopMs <= start) return null
        if (start < nowMs - archive.days.toLong() * 86_400_000L) return null
        val address = format?.invoke(liveUrl, archive, start, minOf(programme.stopMs, nowMs), nowMs,
            preferHls, archive.serverTimezone) ?: return null
        if (!address.startsWith("http://", true) && !address.startsWith("https://", true)) return null
        return runCatching { Url(address) }.getOrNull()
            ?.takeIf { it.protocol in setOf(URLProtocol.HTTP, URLProtocol.HTTPS) && it.host.isNotBlank() }
            ?.let { address }
    }
}

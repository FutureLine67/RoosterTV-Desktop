package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopCatchupTest {
    @Test
    fun playlistArchiveDefaultsRespectChannelOverrides() {
        val source = IptvPlaylist("fixture", "Fixture", kind = IptvSourceKind.M3U)
        val channels = IptvApi.parseM3u(source, """
            #EXTM3U catchup="append" catchup-days="3" catchup-source="?archive={utc}"
            #EXTINF:-1 tvg-id="news",News
            https://fixture.invalid/live/1.ts
            #EXTINF:-1 tvg-id="sports" catchup="disabled",Sports
            https://fixture.invalid/live/2.ts
        """.trimIndent()).channels

        assertEquals(IptvCatchup("append", "?archive={utc}", 3), channels.first().catchup)
        assertNull(channels.last().catchup)
    }

    @Test
    fun archiveLinkUsesAndroidTemplateAndRejectsOutOfWindowListings() {
        val start = 1_800_000_000_000L
        val now = start + 15 * 60_000L
        val show = IptvProgramme(start, start + 30 * 60_000L, "News", null)
        val archive = IptvCatchup("append", "?archive={utc}&length={duration}", 2)
        val source = "https://fixture.invalid/live/1.ts"
        val previousFormatter = IptvArchive.format
        try {
            IptvArchive.format = DesktopCatchupUrlBuilder::build
            assertEquals("$source?archive=1800000000&length=900",
                IptvArchive.address(source, archive, show, now, false))
            assertNull(IptvArchive.address(source, archive, show, start - 1, false))
            assertNull(IptvArchive.address(source, archive, show, start + 3 * 86_400_000L, false))
        } finally {
            IptvArchive.format = previousFormatter
        }
    }
}

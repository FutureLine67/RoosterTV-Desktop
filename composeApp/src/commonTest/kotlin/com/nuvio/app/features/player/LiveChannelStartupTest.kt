package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveChannelStartupTest {
    @Test fun backSupersedesPendingSwitchAndDuplicateCallbacksAreIgnored() {
        val release = PlayerReleaseSurfaceRetention()
        val switching = release.begin()
        val leaving = release.begin()
        assertFalse(release.finish(switching))
        assertTrue(release.inFlight)
        assertTrue(release.finish(leaving))
        assertFalse(release.finish(leaving))
    }

    @Test fun onlyAnUnstartedLiveChannelTimesOut() {
        assertTrue(liveChannelStartupPending("channel", "iptv", false, null, false))
        assertFalse(liveChannelStartupPending("channel", "iptv", true, null, false))
        assertFalse(liveChannelStartupPending("channel", "iptv", false, "Offline", false))
        assertFalse(liveChannelStartupPending("channel", "iptv", false, null, true))
        assertFalse(liveChannelStartupPending("channel", null, false, null, false))
        assertFalse(liveChannelStartupPending("movie", "iptv", false, null, false))
        assertFalse(liveChannelStartupPending("iptv", "iptv", false, null, false))
    }
}

package com.nuvio.app.connect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class ConnectAdvanceSnapshotTest {
    @Test
    fun tvSourceRemoteDoesNotReleaseUnrelatedDesktopPlayback() {
        assertTrue(connectRequiresCutover("handoff"))
        assertFalse(connectRequiresCutover("local"))
    }

    @Test
    fun cutoverUsesLatestSameItemPositionAndNeverPreviousItemOrLivePosition() {
        val content = ConnectContent(kind = "movie", catalogId = "movie", videoId = "movie")
        val released = ConnectLocalPlayback(content = content, positionMs = 45_000L, staged = false)
        assertEquals(45_000L, connectCutoverPosition(content, 23_000L, released))
        assertEquals(23_000L, connectCutoverPosition(content.copy(videoId = "other"), 23_000L, released))
        assertEquals(23_000L, connectCutoverPosition(content, 23_000L, released.copy(staged = true)))
        assertEquals(0L, connectCutoverPosition(ConnectContent(kind = "live", stationId = "channel"), 23_000L, released))
    }

    @Test
    fun guestPersonalHandoffUsesControllerConfirmationButHostSourcesRequireLocalConsent() {
        assertFalse(com.nuvio.app.connect.receiver.ConnectNextRules.requiresLocalConsent("phone", isGuest = true))
        assertTrue(com.nuvio.app.connect.receiver.ConnectNextRules.requiresLocalConsent("host", isGuest = true))
        assertFalse(com.nuvio.app.connect.receiver.ConnectNextRules.requiresLocalConsent("tv", isGuest = false))
    }

    @Test
    fun missingAutoplayAuthorityFailsClosed() {
        val snapshot = ConnectJson.decodeFromString(ConnectSnapshot.serializer(), """{"current":{"sessionId":"s","itemId":"i"}}""")
        assertTrue(snapshot.current!!.autoplaySuspended)
    }

    @Test
    fun decodesBoundSuccessorAndFreshAdvanceChallenge() {
        val snapshot = ConnectJson.decodeFromString(ConnectSnapshot.serializer(), """{
          "generation":"g",
          "current":{
            "sessionId":"s","itemId":"i","state":"ended","autoplaySuspended":false,
            "next":{"ref":"n","content":{"kind":"episode","catalogId":"series","videoId":"episode-2","season":1,"episode":2}},
            "advanceIntent":{"intentId":"intent","itemId":"i","nextRef":"n","leaseId":"lease","expiresAtMs":5000,"confirmed":false}
          }
        }""")
        val current = snapshot.current!!
        assertFalse(current.autoplaySuspended)
        assertEquals(2, current.next!!.content.episode)
        assertEquals(current.next!!.ref, current.advanceIntent!!.nextRef)
        assertEquals(current.itemId, current.advanceIntent!!.itemId)
        assertEquals("lease", current.advanceIntent!!.leaseId)
    }
}

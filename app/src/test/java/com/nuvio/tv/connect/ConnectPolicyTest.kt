package com.nuvio.tv.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectPolicyTest {
    private val capabilities = ConnectCapabilities()

    private fun prompt(
        purpose: String = "replacePlayback",
        nonce: String = "prn_ok",
        occupancy: Long = 7L,
        expiresAtMs: Long = 200_000L
    ) = ConnectPrompt(
        promptId = "pnd_1:$purpose",
        pendingId = "pnd_1",
        purpose = purpose,
        promptNonce = nonce,
        expiresAtMs = expiresAtMs,
        occupancyRevision = occupancy,
        title = "Episode 4",
        subtitle = null,
        scope = if (purpose == "hostSource") "tv_source" else null,
        historyDestination = if (purpose == "hostSource") "guest" else null,
        requesterKind = "guest",
        requesterLabel = "Cara",
        hasCurrentPlayback = purpose == "replacePlayback"
    )

    @Test fun `pair code accepts spaces and preserves leading zeroes`() {
        assertEquals("0042 9137", ConnectPolicy.formatPairCode(" 0042-9137 "))
        assertEquals("00429137", ConnectPolicy.normalizePairCode("0042 9137"))
        assertEquals(listOf("0042", "9137"), ConnectPolicy.groupPairCode("00429137"))
        assertNull(ConnectPolicy.normalizePairCode("0042913"))
        assertNull(ConnectPolicy.normalizePairCode("0042abcd"))
        assertNull(ConnectPolicy.normalizePairCode(""))
    }

    @Test fun `expired codes and countdown never go negative`() {
        assertEquals(120_000L, ConnectPolicy.remainingMs(120_000L, 0L))
        assertEquals(0L, ConnectPolicy.remainingMs(100L, 900L))
        assertTrue(ConnectPolicy.commandExpired(1000L, 1000L))
        assertFalse(ConnectPolicy.commandExpired(1001L, 1000L))
    }

    @Test fun `generation guard rejects retired receiver instances`() {
        assertTrue(ConnectPolicy.generationMatches("gen_2", "gen_2"))
        assertFalse(ConnectPolicy.generationMatches("gen_2", "gen_1"))
        assertFalse(ConnectPolicy.generationMatches(null, "gen_2"))
        assertTrue(ConnectPolicy.isStaleGeneration("gen_2", "gen_1"))
        assertFalse(ConnectPolicy.isStaleGeneration("gen_2", "gen_2"))
        assertTrue(ConnectPolicy.isStaleGeneration("gen_2", null))
    }

    @Test fun `stale session or item targets are rejected`() {
        assertFalse(ConnectPolicy.isStaleItem("s1", "item1", "s1", "item1"))
        assertTrue(ConnectPolicy.isStaleItem("s1", "item1", "s2", "item1"))
        assertTrue(ConnectPolicy.isStaleItem("s1", "item1", "s1", "item2"))
        assertFalse(ConnectPolicy.isStaleItem(null, null, "s1", "item1"))
    }

    @Test fun `prompt decision requires exact nonce occupancy and fresh local input`() {
        val active = prompt()
        assertEquals(
            DecisionCheck.Ok,
            ConnectPolicy.validateDecisionInput(active, "pnd_1", "replacePlayback", "prn_ok", 7L, true, "gen_1", "gen_1")
        )
        assertEquals(
            DecisionCheck.RemoteOrStaleInput,
            ConnectPolicy.validateDecisionInput(active, "pnd_1", "replacePlayback", "prn_ok", 7L, false, "gen_1", "gen_1")
        )
        assertEquals(
            DecisionCheck.WrongNonce,
            ConnectPolicy.validateDecisionInput(active, "pnd_1", "replacePlayback", "prn_no", 7L, true, "gen_1", "gen_1")
        )
        assertEquals(
            DecisionCheck.StaleOccupancy,
            ConnectPolicy.validateDecisionInput(active, "pnd_1", "replacePlayback", "prn_ok", 8L, true, "gen_1", "gen_1")
        )
        assertEquals(
            DecisionCheck.WrongPrompt,
            ConnectPolicy.validateDecisionInput(active, "pnd_2", "replacePlayback", "prn_ok", 7L, true, "gen_1", "gen_1")
        )
        assertEquals(
            DecisionCheck.StaleGeneration,
            ConnectPolicy.validateDecisionInput(active, "pnd_1", "replacePlayback", "prn_ok", 7L, true, "gen_2", "gen_1")
        )
        assertEquals(
            DecisionCheck.NoActivePrompt,
            ConnectPolicy.validateDecisionInput(null, "pnd_1", "replacePlayback", "prn_ok", 7L, true, "gen_1", "gen_1")
        )
    }

    @Test fun `host source approval is scoped and separate from replacement`() {
        val source = prompt(purpose = "hostSource")
        assertEquals("tv_source", source.scope)
        assertEquals("guest", source.historyDestination)
        assertEquals(DecisionCheck.Ok, ConnectPolicy.validateDecisionInput(source, "pnd_1", "hostSource", "prn_ok", 7L, true, "gen_1", "gen_1"))
        assertEquals(
            DecisionCheck.WrongPrompt,
            ConnectPolicy.validateDecisionInput(source, "pnd_1", "replacePlayback", "prn_ok", 7L, true, "gen_1", "gen_1")
        )
    }

    @Test fun `guest gate blocks host restore until explicit profile selection`() {
        assertTrue(ConnectPolicy.blocksHostRestore(guestGate = true, isGuestSessionActive = false))
        assertTrue(ConnectPolicy.blocksHostRestore(guestGate = false, isGuestSessionActive = true))
        assertFalse(ConnectPolicy.blocksHostRestore(guestGate = false, isGuestSessionActive = false))
    }

    @Test fun `guests can use playback controls but not host navigation`() {
        assertTrue(ConnectPolicy.canApplyCommand("setPlaying", isGuest = false, capabilities))
        assertTrue(ConnectPolicy.canApplyCommand("seekTo", isGuest = true, capabilities))
        assertTrue(ConnectPolicy.canApplyCommand("up", isGuest = false, capabilities))
        assertFalse(ConnectPolicy.canApplyCommand("up", isGuest = true, capabilities))
        assertFalse(ConnectPolicy.canApplyCommand("select", isGuest = true, capabilities))
        assertFalse(ConnectPolicy.canApplyCommand("launchSettings", isGuest = false, capabilities))
        val limited = ConnectCapabilities(actions = listOf("setPlaying"), navigation = listOf("back"))
        assertTrue(ConnectPolicy.canApplyCommand("setPlaying", isGuest = false, limited))
        assertFalse(ConnectPolicy.canApplyCommand("seekTo", isGuest = false, limited))
        assertTrue(ConnectPolicy.canApplyCommand("back", isGuest = false, limited))
        assertFalse(ConnectPolicy.canApplyCommand("up", isGuest = false, limited))
    }

    @Test fun `command lifetimes match the shared limits`() {
        assertEquals(2_000L, ConnectPolicy.commandLifetimeMs("up"))
        assertEquals(10_000L, ConnectPolicy.commandLifetimeMs("seekTo"))
        assertEquals(5_000L, ConnectPolicy.commandLifetimeMs("setPlaying"))
        assertEquals(5_000L, ConnectPolicy.commandLifetimeMs("stop"))
    }

    @Test fun `acknowledgement cursors reject backwards and ahead positions`() {
        assertEquals(AckCheck.Ok, ConnectPolicy.validateAcknowledgement(4, 0, 5))
        assertTrue(ConnectPolicy.validateAcknowledgement(3, 4, 5) is AckCheck.Rejected)
        assertTrue(ConnectPolicy.validateAcknowledgement(5, 0, 5) is AckCheck.Rejected)
        val ordered = ConnectPolicy.orderedAckResults(4, mapOf("a" to 1, "b" to 4), mapOf("b" to "applied", "a" to "applied"))
        assertEquals(listOf("a", "b"), ordered)
        assertNull(ConnectPolicy.orderedAckResults(2, mapOf("a" to 1, "b" to 4), mapOf("b" to "applied")))
    }

    @Test fun `seek clamps to the reported timeline`() {
        assertEquals(0L, ConnectPolicy.clampSeek(-50L, 100_000L))
        assertEquals(100_000L, ConnectPolicy.clampSeek(120_000L, 100_000L))
        assertEquals(42_000L, ConnectPolicy.clampSeek(42_000L, null))
        assertEquals(28_000L, ConnectPolicy.relativeSeek(38_000L, -10_000L, 100_000L))
        assertEquals(0L, ConnectPolicy.relativeSeek(2_000L, -10_000L, 100_000L))
    }

    @Test fun `media policy blocks credentials and guest credential headers`() {
        assertTrue(ConnectPolicy.isAllowedMediaUrl("https://media.example.test/master.m3u8?ref=abc"))
        assertFalse(ConnectPolicy.isAllowedMediaUrl("http://media.example.test/master.m3u8"))
        assertFalse(ConnectPolicy.isAllowedMediaUrl("https://user:pass@media.example.test/master.m3u8"))
        assertFalse(ConnectPolicy.isAllowedMediaUrl("https://media.example.test/a b"))
        assertFalse(ConnectPolicy.isAllowedMediaUrl(""))
        assertTrue(ConnectPolicy.isAllowedMediaHeader("X-Playback-Token", isGuest = false))
        assertFalse(ConnectPolicy.isAllowedMediaHeader("Authorization", isGuest = true))
        assertTrue(ConnectPolicy.isAllowedMediaHeader("Authorization", isGuest = false))
        assertFalse(ConnectPolicy.isAllowedMediaHeader("Cookie", isGuest = false))
    }

    @Test fun `backoff grows to thirty seconds and stays bounded`() {
        assertEquals(1_000L, ConnectPolicy.backoffMs(0))
        assertEquals(2_000L, ConnectPolicy.backoffMs(1))
        assertEquals(4_000L, ConnectPolicy.backoffMs(2))
        assertEquals(8_000L, ConnectPolicy.backoffMs(3))
        assertEquals(16_000L, ConnectPolicy.backoffMs(4))
        assertEquals(30_000L, ConnectPolicy.backoffMs(5))
        assertEquals(30_000L, ConnectPolicy.backoffMs(50))
        val jittered = ConnectPolicy.backoffMs(3, 0.2)
        assertTrue(jittered in 6_400L..9_600L)
    }

    @Test fun `event validation rejects stale items and malformed first frame`() {
        val active = ConnectActiveSession(
            sessionId = "s1", itemId = "i1", mode = "handoff", sourceMode = "phone", title = "Episode 4",
            state = "opening", positionMs = 0L, durationMs = null, isGuest = false, watchConfirmed = false
        )
        val firstFrame = ConnectPlaybackEvent("s1", "i1", "playing", "firstFrame", 1122000L, 2700000L)
        assertTrue(ConnectEventValidation.shouldAcceptEvent(active, firstFrame))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, firstFrame.copy(sessionId = "s2")))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, firstFrame.copy(itemId = "i2")))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, firstFrame.copy(event = "firstFrame", state = "paused")))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, firstFrame.copy(event = "unknownAction")))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, firstFrame.copy(positionMs = -1L)))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(null, firstFrame))
    }

    @Test fun `tokens are redacted in messages and ids are opaque`() {
        assertEquals("rcv_…", ConnectPolicy.redactToken("rcv_abcdefghijklmnop"))
        assertEquals("", ConnectPolicy.redactToken(null))
        val id = ConnectPolicy.newRequestId("rq")
        assertTrue(id.startsWith("rq_"))
        assertTrue(id.length > 12)
        assertFalse(id.contains(" "))
        assertEquals(64, ConnectPolicy.sha256Hex("rooster").length)
        assertEquals("Ready to play", ConnectPolicy.connectionStatusLabel(ConnectPresence.READY))
    }
}

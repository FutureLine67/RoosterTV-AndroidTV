package com.nuvio.tv.connect

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LanConnectPlaybackCommandsTest {
    @Test
    fun stopFromPreviousEpisodeDoesNotInterruptCurrentPlayback() {
        val player = mockk<ConnectPlayerControls>()
        every { player.sessionId } returns "session"
        every { player.itemId } returns "episode-2"
        every { player.stop() } returns true

        assertEquals("stale_item", stop("session", "episode-1", player))
        assertEquals("stale_item", stop("old-session", "episode-2", player))
        verify(exactly = 0) { player.stop() }

        assertEquals("applied", stop("session", "episode-2", player))
        verify(exactly = 1) { player.stop() }
    }

    private fun stop(sessionId: String, itemId: String, player: ConnectPlayerControls): String {
        val request = JSONObject()
            .put("type", "stop")
            .put("body", JSONObject().put("sessionId", sessionId).put("itemId", itemId))
        return JSONObject(dispatchLanPlaybackCommand(request.toString(), player)).getString("status")
    }
}

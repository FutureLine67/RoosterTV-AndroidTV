package com.nuvio.tv.connect

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.net.URI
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

    @Test
    fun cleartextMediaRequiresAnExplicitPrivateLanAddress() {
        assertTrue(isLanPlaybackStreamUri(URI("http://192.168.1.4:8000/movie.mp4")))
        assertTrue(isLanPlaybackStreamUri(URI("http://10.0.2.2:8000/episode.mp4")))
        assertTrue(isLanPlaybackStreamUri(URI("https://media.example.com/episode.mp4")))
        assertFalse(isLanPlaybackStreamUri(URI("http://media.example.com/episode.mp4")))
        assertFalse(isLanPlaybackStreamUri(URI("http://8.8.8.8/episode.mp4")))
        assertFalse(isLanPlaybackStreamUri(URI("http://127.0.0.1/episode.mp4")))
        assertFalse(isLanPlaybackStreamUri(URI("http://user@192.168.1.4/episode.mp4")))
    }

    private fun stop(sessionId: String, itemId: String, player: ConnectPlayerControls): String {
        val request = JSONObject()
            .put("type", "stop")
            .put("body", JSONObject().put("sessionId", sessionId).put("itemId", itemId))
        return JSONObject(dispatchLanPlaybackCommand(request.toString(), player)).getString("status")
    }
}

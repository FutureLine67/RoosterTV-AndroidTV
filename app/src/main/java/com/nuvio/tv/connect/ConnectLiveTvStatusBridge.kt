package com.nuvio.tv.connect

import com.nuvio.tv.livetv.player.LiveTvPlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Exposes channels started in the TV guide to the same-account Connect remote. */
@Singleton
class ConnectLiveTvStatusBridge @Inject constructor(
    private val playback: LiveTvPlaybackController,
    private val coordinatorProvider: Provider<ConnectCoordinator>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val publisherId = ConnectPolicy.secureId("live")
    private var started = false
    private var controls: ConnectPlayerControls? = null
    private var lastItemId: String? = null
    private var lastSignature = ""
    private var lastPublishMs = 0L

    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (true) {
                delay(1000)
                val channel = playback.playingChannel
                val state = playback.state.value
                val current = ConnectPlaybackBridge.activeControls
                if (channel == null || !state.hasRenderedVideoFrame ||
                    (current != null && current !== controls)) {
                    clear()
                    continue
                }
                if (playback.player == null) continue
                val channelItemId = "item_${ConnectPolicy.sha256Hex(channel.key).take(32)}"
                if (lastItemId != channelItemId || controls == null) {
                    controls = object : ConnectPlayerControls {
                        override val sessionId = publisherId
                        override val itemId = channelItemId
                        override fun setPaused(paused: Boolean) = true.also { playback.setPaused(paused) }
                        override fun seekTo(positionMs: Long) = false
                        override fun setAudioTrack(trackId: String) = false
                        override fun setSubtitleTrack(trackId: String?) = false
                        override fun goLive() = true.also { playback.goLive() }
                        override fun showInfo(show: Boolean) = false
                        override fun cancelNext() = false
                        override fun setRate(rate: Float) = false
                        override fun navigate(action: String) = false
                        override fun stop() = true.also { playback.stop() }
                    }
                    lastItemId = channelItemId
                }
                ConnectPlaybackBridge.activeControls = controls
                val now = System.currentTimeMillis()
                val status = if (state.isPlaying) "playing" else "paused"
                val title = (state.catchupTitle ?: channel.name).trim().take(180).ifBlank { "Live TV" }
                val signature = "$channelItemId|$status|$title"
                if (signature != lastSignature || now - lastPublishMs >= 5000L) {
                    val preview = JSONObject().put("title", title)
                    channel.logo?.takeIf { it.startsWith("https://") && !it.contains('?') && !it.contains('#') }
                        ?.let { preview.put("artworkUrl", it) }
                    val payload = JSONObject()
                        .put("sessionId", publisherId).put("itemId", channelItemId)
                        .put("content", JSONObject().put("kind", "live")
                            .put("stationId", ConnectPolicy.sha256Hex(channel.key)))
                        .put("preview", preview).put("state", status)
                        .put("positionMs", 0).put("durationMs", JSONObject.NULL)
                        .put("seekable", false)
                        .put("tracks", JSONObject().put("audio", JSONArray()).put("subtitles", JSONArray()))
                    coordinatorProvider.get().publishLocalPlayback(publisherId, payload)
                    lastSignature = signature
                    lastPublishMs = now
                }
            }
        }
    }

    private suspend fun clear() {
        if (ConnectPlaybackBridge.activeControls === controls) ConnectPlaybackBridge.activeControls = null
        if (controls != null) coordinatorProvider.get().publishLocalPlayback(publisherId, null)
        controls = null
        lastItemId = null
        lastSignature = ""
    }
}

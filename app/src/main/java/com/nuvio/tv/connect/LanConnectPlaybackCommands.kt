package com.nuvio.tv.connect

import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI

internal class LanConnectPlayerSession {
    private var armedPlayer: ConnectPlayerControls? = null

    suspend fun command(frame: String): String = withContext(Dispatchers.Main.immediate) {
        val controls = ConnectPlaybackBridge.activeControls
        val snapshot = controls?.localPlaybackSnapshot()
        val message = JSONObject(frame)
        if (message.optString("type") == "state") {
            return@withContext JSONObject().put("current", snapshot ?: JSONObject.NULL).toString()
        }
        if (message.optString("type") == "openItem") {
            // A local pairing cannot access or replace a legacy guest or member session.
            if (controls != null && snapshot == null) {
                return@withContext JSONObject().put("status", "receiver_busy").toString()
            }
            return@withContext openLanItem(message.getJSONObject("body"), controls).toString()
        }
        if (snapshot == null) return@withContext JSONObject().put("status", "stale_item").toString()
        val result = dispatchLanPlaybackCommand(frame, controls)
        if (JSONObject(result).optString("status") == "applied") {
            when (message.optString("type")) {
                "armNext" -> armedPlayer = controls
                "cancelNext" -> if (armedPlayer === controls) armedPlayer = null
            }
        }
        result
    }

    fun disconnect() {
        val controls = armedPlayer
        armedPlayer = null
        if (controls != null && ConnectPlaybackBridge.activeControls === controls) {
            controls.setLanAutoplayArmed(false)
        }
    }
}

internal object LanConnectApproval {
    data class Prompt(val title: String, val answer: CompletableDeferred<Boolean> = CompletableDeferred())
    private val current = MutableStateFlow<Prompt?>(null)
    val prompt = current.asStateFlow()

    suspend fun request(title: String): Boolean {
        val request = Prompt(title)
        if (!current.compareAndSet(null, request)) return false
        return try {
            withTimeoutOrNull(15_000) { request.answer.await() } == true
        } finally {
            current.compareAndSet(request, null)
        }
    }
}

private suspend fun openLanItem(body: JSONObject, controls: ConnectPlayerControls?): JSONObject {
    val url = body.getString("streamUrl")
    val uri = runCatching { URI(url) }.getOrNull()
    val type = body.getString("contentType")
    val contentId = body.getString("contentId")
    val title = body.getString("title")
    val position = body.getLong("positionMs")
    if (uri == null || uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null ||
        type !in setOf("movie", "series", "live") || contentId.isBlank() || contentId.length > 256 ||
        title.isBlank() || title.length > 256 || position < 0L || (type == "live" && position != 0L)
    ) return JSONObject().put("status", "unsupported_media")

    val season = body.optInt("season", -1).takeIf { it >= 0 }
    val episode = body.optInt("episode", -1).takeIf { it > 0 }
    val videoId = body.optString("videoId").takeIf { it.isNotBlank() && it.length <= 256 }
    if (type == "series" && (season == null || episode == null || videoId == null)) {
        return JSONObject().put("status", "missing_episode")
    }
    if (controls != null && (!LanConnectApproval.request(title) ||
            ConnectPlaybackBridge.activeControls !== controls)
    ) return JSONObject().put("status", "receiver_busy")
    val sessionId = ConnectPolicy.secureId("lan")
    val itemId = ConnectPolicy.secureId("item")
    val opened = ConnectPlaybackBridge.requestOpen(ConnectLaunchSpec(
        sessionId = sessionId,
        itemId = itemId,
        title = title,
        streamUrl = url,
        headers = emptyMap(),
        contentType = type,
        contentId = contentId,
        videoId = videoId,
        season = season,
        episode = episode,
        startPositionMs = position,
        loadSavedProgress = false,
        isGuest = false,
        isLocal = true,
        profileId = null,
        nextRef = null,
        nextContentJson = null,
        useLocalControl = true
    ))
    return JSONObject().put("status", if (opened) "opening" else "unavailable")
        .put("sessionId", sessionId).put("itemId", itemId)
}

/** Apply on the player dispatcher after the listener authorizes the controller. */
internal fun dispatchLanPlaybackCommand(frame: String, controls: ConnectPlayerControls?): String {
    val message = JSONObject(frame)
    val body = message.getJSONObject("body")
    if (controls == null || body.optString("sessionId") != controls.sessionId ||
        body.optString("itemId") != controls.itemId
    ) return JSONObject().put("status", "stale_item").toString()

    val applied = when (message.optString("type")) {
        "setPaused" -> controls.setPaused(body.getBoolean("paused"))
        "seekTo" -> body.getLong("positionMs").let { it >= 0 && controls.seekTo(it) }
        "setAudioTrack" -> controls.setAudioTrack(body.getString("trackId"))
        "setSubtitleTrack" -> controls.setSubtitleTrack(
            if (body.isNull("trackId")) null else body.getString("trackId")
        )
        "goLive" -> controls.goLive()
        "armNext" -> controls.setLanAutoplayArmed(true)
        "cancelNext" -> controls.setLanAutoplayArmed(false) || controls.cancelNext()
        "stop" -> controls.stop()
        else -> return JSONObject().put("status", "unsupported_command").toString()
    }
    return JSONObject().put("status", if (applied) "applied" else "rejected").toString()
}

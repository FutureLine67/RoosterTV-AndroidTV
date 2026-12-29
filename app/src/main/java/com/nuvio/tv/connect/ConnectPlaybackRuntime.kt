package com.nuvio.tv.connect

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.repository.StreamRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Launch parameters handed from the Connect sink to the real player screen. */
data class ConnectLaunchSpec(
    val sessionId: String,
    val itemId: String,
    val title: String,
    val streamUrl: String,
    val headers: Map<String, String>,
    val contentType: String?,
    val contentId: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val startPositionMs: Long?,
    val loadSavedProgress: Boolean,
    val isGuest: Boolean,
    val isLocal: Boolean,
    val profileId: Int?,
    val nextRef: String?,
    val nextContentJson: String?,
    val nextPreviewTitle: String? = null,
    val useLocalControl: Boolean = false
)

/** Real player controls registered by PlayerViewModel while a Connect item is on screen. */
interface ConnectPlayerControls {
    val sessionId: String
    val itemId: String
    fun localPlaybackSnapshot(): org.json.JSONObject? = null
    fun setLanAutoplayArmed(armed: Boolean): Boolean = false
    fun setPaused(paused: Boolean): Boolean
    fun seekTo(positionMs: Long): Boolean
    fun setAudioTrack(trackId: String): Boolean
    fun setSubtitleTrack(trackId: String?): Boolean
    fun goLive(): Boolean
    fun showInfo(show: Boolean): Boolean
    fun cancelNext(): Boolean
    fun setRate(rate: Float): Boolean
    fun navigate(action: String): Boolean
    fun stop(): Boolean
}

/** Narrow UI bridge; the coordinator itself keeps no Activity or NavController. */
object ConnectPlaybackBridge {
    @Volatile var openHandler: ((ConnectLaunchSpec) -> Boolean)? = null
    @Volatile var closeHandler: (() -> Boolean)? = null
    @Volatile var navigationHandler: ((String) -> Boolean)? = null
    @Volatile var navigationAllowed: (() -> Boolean)? = null
    @Volatile var activeControls: ConnectPlayerControls? = null
    @Volatile private var pendingNext: ConnectNextMeta? = null
    private val _upNext = MutableStateFlow<ConnectNextOffer?>(null)
    val upNext: StateFlow<ConnectNextOffer?> = _upNext

    fun requestOpen(spec: ConnectLaunchSpec): Boolean = openHandler?.invoke(spec) ?: false
    fun requestClose(): Boolean = closeHandler?.invoke() ?: false
    fun dispatchNavigation(action: String): Boolean = navigationHandler?.invoke(action) ?: false

    /** Routes keys inside a Connect-managed player without depending on Compose focus. */
    fun dispatchPlayerNavigation(action: String): Boolean {
        if (navigationAllowed?.invoke() == false) return false
        return activeControls?.navigate(action) ?: false
    }

    fun setPendingNext(meta: ConnectNextMeta?) {
        pendingNext = meta
    }

    fun consumePendingNext(sessionId: String, itemId: String): ConnectNextMeta? {
        val meta = pendingNext ?: return null
        if (meta.sessionId != sessionId || meta.itemId != itemId) return null
        pendingNext = null
        return meta
    }

    fun showUpNext(offer: ConnectNextOffer) {
        _upNext.value = offer
    }

    fun clearUpNext() {
        _upNext.value = null
    }
}

data class ConnectResolvedSource(
    val url: String,
    val headers: Map<String, String>,
    val label: String?,
    val contentType: String,
    val contentId: String?,
    val videoId: String,
    val season: Int?,
    val episode: Int?
)

/**
 * Exact lookup for local ("Play using TV") requests.
 * Real provider lookups use exact indexed identities only. When no provider copy matches, the
 * recent-search cache of configured add-ons may supply an exact-videoId stream. No playlist walk.
 */
@Singleton
class ConnectExactLookup @Inject constructor(
    private val streamRepository: StreamRepository,
    private val localResolver: ConnectExactResolver? = null
) {
    suspend fun resolve(request: ConnectPlaybackRequest): ConnectResolvedSource? {
        if (request.mode != "local") return null
        val content = request.content
        val kind = content.kind.lowercase()
        // A station match is not a verified catch-up program or broadcast asset.
        if (kind == "catchup") return null
        if (kind == "live") {
            return localResolver?.resolveLive(request)
        }
        val type = when (kind) {
            "movie" -> "movie"
            "episode", "series" -> "series"
            else -> return null
        }
        localResolver?.resolveVod(request)?.let { return it }
        val videoId = content.videoId ?: content.catalogId ?: return null
        val cached = runCatching {
            streamRepository.getCachedStreamsFromAllAddons(
                type = type,
                videoId = videoId,
                season = content.season,
                episode = content.episode
            )
        }.getOrNull() ?: return null
        val stream = cached.asSequence()
            .flatMap { it.streams.asSequence() }
            .firstOrNull { candidate ->
                val url = candidate.getStreamUrl()?.trim().orEmpty()
                (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) &&
                    url.none { it.isWhitespace() || it.code < 0x20 }
            } ?: return null
        val url = stream.getStreamUrl()!!.trim()
        val headers = buildMap {
            stream.behaviorHints?.proxyHeaders?.request?.forEach { (key, value) ->
                if (ConnectPolicy.isAllowedMediaHeader(key, request.isGuest) && value.none { it.code < 0x20 }) {
                    put(key, value)
                }
            }
        }
        return ConnectResolvedSource(
            url = url,
            headers = headers,
            label = stream.getDisplayNameOrNull()?.take(120),
            contentType = type,
            contentId = content.catalogId ?: content.videoId,
            videoId = content.videoId ?: content.catalogId ?: videoId,
            season = content.season,
            episode = content.episode
        )
    }
}

/** Connects the coordinator to the real Android TV player screen and controls. */
@Singleton
class ConnectPlaybackSinkImpl @Inject constructor(
    private val exactLookup: ConnectExactLookup,
    private val profileManager: ProfileManager
) : ConnectPlaybackSink {

    /** Navigation and player launch must run on the main thread. */
    private suspend fun openOnMain(spec: ConnectLaunchSpec): String = withContext(Dispatchers.Main.immediate) {
        try {
            if (ConnectPlaybackBridge.requestOpen(spec)) "applied" else "rejected"
        } catch (error: Throwable) {
            Log.e("RoosterConnect", "Connect player open failed for session ${spec.sessionId}", error)
            "rejected"
        }
    }

    override suspend fun openItem(request: ConnectPlaybackRequest): String {
        if (request.mode == "local") {
            val resolved = exactLookup.resolve(request) ?: return "no_exact_match"
            val spec = ConnectLaunchSpec(
                sessionId = request.sessionId,
                itemId = request.itemId,
                title = request.content.title ?: resolved.label ?: "TV item",
                streamUrl = resolved.url,
                headers = resolved.headers,
                contentType = resolved.contentType,
                contentId = resolved.contentId,
                videoId = resolved.videoId,
                season = resolved.season,
                episode = resolved.episode,
                startPositionMs = null,
                loadSavedProgress = !request.isGuest,
                isGuest = request.isGuest,
                isLocal = true,
                profileId = ConnectOwnershipRules.eventProfileId(
                    isGuest = request.isGuest,
                    ownerKind = request.ownerKind,
                    effectiveProfileId = profileManager.activeProfileId.value
                ),
                nextRef = null,
                nextContentJson = null,
                nextPreviewTitle = null
            )
            return openOnMain(spec)
        }

        val descriptor = request.descriptor ?: return "unsupported_media"
        if (!ConnectPolicy.isAllowedMediaUrl(descriptor.url)) return "unsupported_media"
        // Profile activation is staged here and committed by the player only after the
        // first confirmed frame. A failed open or redeem leaves the prior TV profile active.
        val content = request.content
        val contentType = when (content.kind.lowercase()) {
            "episode", "series" -> "series"
            "movie" -> "movie"
            "live" -> "live"
            else -> content.kind
        }
        val spec = ConnectLaunchSpec(
            sessionId = request.sessionId,
            itemId = request.itemId,
            title = content.title ?: request.previewTitle ?: "TV item",
            streamUrl = descriptor.url,
            headers = descriptor.headers,
            contentType = contentType,
            contentId = content.catalogId ?: content.videoId,
            videoId = content.videoId ?: content.catalogId,
            season = content.season,
            episode = content.episode,
            startPositionMs = request.positionMs.coerceAtLeast(0L),
            loadSavedProgress = false,
            isGuest = request.isGuest,
            isLocal = false,
            profileId = ConnectOwnershipRules.eventProfileId(
                isGuest = request.isGuest,
                ownerKind = request.ownerKind,
                effectiveProfileId = request.profileId
            ),
            nextRef = request.nextRef,
                nextContentJson = request.nextContentJson,
                nextPreviewTitle = request.nextPreviewTitle
            )
        return openOnMain(spec)
    }

    override suspend fun applyCommand(command: ConnectCommand): String {
        val intent = ConnectCommandRules.parse(command.action, command.argsJson)
        if (intent is ConnectCommandIntent.Stop) return closeForStop(command)
        return when (intent) {
            is ConnectCommandIntent.Navigate -> withContext(Dispatchers.Main.immediate) {
                try {
                    val handled = ConnectPlaybackBridge.dispatchPlayerNavigation(intent.action) ||
                        ConnectPlaybackBridge.dispatchNavigation(intent.action)
                    if (handled) "applied" else "skipped"
                } catch (error: Throwable) {
                    Log.e("RoosterConnect", "Connect navigation '${intent.action}' failed", error)
                    "rejected"
                }
            }
            ConnectCommandIntent.Rejected -> "rejected"
            is ConnectCommandIntent.Skipped -> "skipped"
            // Player controls touch the player, so they must run on the main thread like
            // navigation and stop above (the coordinator loop is on IO).
            else -> withContext(Dispatchers.Main.immediate) {
                val controls = ConnectPlaybackBridge.activeControls ?: return@withContext "rejected"
                if (command.expectedSessionId != null && controls.sessionId != command.expectedSessionId) return@withContext "rejected"
                if (command.expectedItemId != null && controls.itemId != command.expectedItemId) return@withContext "rejected"
                val applied = when (intent) {
                    is ConnectCommandIntent.SetPaused -> controls.setPaused(intent.paused)
                    is ConnectCommandIntent.SeekTo -> controls.seekTo(intent.positionMs)
                    ConnectCommandIntent.GoLive -> controls.goLive()
                    is ConnectCommandIntent.SetAudioTrack -> controls.setAudioTrack(intent.trackId)
                    is ConnectCommandIntent.SetSubtitleTrack -> controls.setSubtitleTrack(intent.trackId)
                    is ConnectCommandIntent.ShowInfo -> controls.showInfo(intent.show)
                    ConnectCommandIntent.CancelNext -> controls.cancelNext()
                    is ConnectCommandIntent.SetRate -> controls.setRate(intent.rate)
                    else -> false
                }
                if (applied) "applied" else "skipped"
            }
        }
    }

    /**
     * A stop can arrive while the player is still opening, before it registers its controls.
     * Player access and navigation run on the main thread (the coordinator loop is on IO).
     * Close the player view in every case so the stream cannot keep playing behind the gate.
     */
    private suspend fun closeForStop(command: ConnectCommand): String = withContext(Dispatchers.Main.immediate) {
        val controls = ConnectPlaybackBridge.activeControls
        if (controls != null) {
            if (command.expectedSessionId != null && controls.sessionId != command.expectedSessionId) return@withContext "rejected"
            if (command.expectedItemId != null && controls.itemId != command.expectedItemId) return@withContext "rejected"
        }
        val stopped = if (controls != null) {
            try {
                controls.stop()
            } catch (error: Throwable) {
                Log.e("RoosterConnect", "Connect player stop failed", error)
                false
            }
        } else false
        val closed = if (stopped) false else try {
            ConnectPlaybackBridge.requestClose()
        } catch (error: Throwable) {
            Log.e("RoosterConnect", "Connect player close failed", error)
            false
        }
        if (stopped || closed) "applied" else "skipped"
    }
}

sealed interface ConnectCommandIntent {
    data class Navigate(val action: String) : ConnectCommandIntent
    data class SetPaused(val paused: Boolean) : ConnectCommandIntent
    data class SeekTo(val positionMs: Long) : ConnectCommandIntent
    data object GoLive : ConnectCommandIntent
    data class SetAudioTrack(val trackId: String) : ConnectCommandIntent
    data class SetSubtitleTrack(val trackId: String?) : ConnectCommandIntent
    data class ShowInfo(val show: Boolean) : ConnectCommandIntent
    data object CancelNext : ConnectCommandIntent
    data class SetRate(val rate: Float) : ConnectCommandIntent
    data object Stop : ConnectCommandIntent
    data class Skipped(val reason: String) : ConnectCommandIntent
    data object Rejected : ConnectCommandIntent
}

/** Pure parsing rules for remote command args; tested without an Android player. */
object ConnectCommandRules {
    fun parse(action: String, argsJson: String): ConnectCommandIntent {
        val args = runCatching { org.json.JSONObject(argsJson) }.getOrDefault(org.json.JSONObject())
        if (action in ConnectPolicy.NAVIGATION_ACTIONS) return ConnectCommandIntent.Navigate(action)
        return when (action) {
            "setPlaying" -> {
                if (!args.has("playing") || args.isNull("playing")) ConnectCommandIntent.Rejected
                else ConnectCommandIntent.SetPaused(!args.optBoolean("playing", false))
            }
            "seekTo" -> {
                if (!args.has("positionMs") || args.isNull("positionMs")) {
                    ConnectCommandIntent.Rejected
                } else {
                    val position = args.optLong("positionMs", Long.MIN_VALUE)
                    if (position < 0L) ConnectCommandIntent.Rejected
                    else ConnectCommandIntent.SeekTo(position)
                }
            }
            "goLive" -> ConnectCommandIntent.GoLive
            "setAudioTrack" -> {
                val trackId = args.optString("trackId").takeIf { it.isNotBlank() }
                if (trackId == null) ConnectCommandIntent.Rejected
                else ConnectCommandIntent.SetAudioTrack(trackId)
            }
            "setSubtitleTrack" -> {
                if (!args.has("trackId") || args.isNull("trackId")) {
                    ConnectCommandIntent.SetSubtitleTrack(null)
                } else {
                    val raw = args.optString("trackId")
                    if (raw.isBlank() || raw.equals("off", ignoreCase = true)) {
                        ConnectCommandIntent.SetSubtitleTrack(null)
                    } else {
                        ConnectCommandIntent.SetSubtitleTrack(raw)
                    }
                }
            }
            "showInfo" -> ConnectCommandIntent.ShowInfo(true)
            "dismissInfo" -> ConnectCommandIntent.ShowInfo(false)
            "cancelNext" -> ConnectCommandIntent.CancelNext
            "setRate" -> {
                if (!args.has("rate") || args.isNull("rate")) return ConnectCommandIntent.Rejected
                val rate = args.optDouble("rate", Double.NaN).toFloat()
                if (!rate.isFinite() || rate <= 0f) ConnectCommandIntent.Rejected
                else ConnectCommandIntent.SetRate(rate.coerceIn(0.25f, 2.0f))
            }
            "stop" -> ConnectCommandIntent.Stop
            "setQuality", "slow" -> ConnectCommandIntent.Skipped("unsupported")
            else -> ConnectCommandIntent.Skipped("unsupported")
        }
    }

    fun seekTarget(requestMs: Long, durationMs: Long?): Long? {
        if (requestMs < 0L) return null
        return ConnectPolicy.clampSeek(requestMs, durationMs)
    }
}

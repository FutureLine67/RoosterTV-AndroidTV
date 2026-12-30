package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.repository.AddonEventDispatcher
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackSessionStore
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackProgressStore
import com.nuvio.tv.core.cloud.CloudLibraryRepository
import com.nuvio.tv.core.party.PartyMedia
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.torrent.TorrentService
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.data.local.AudioDelayRouteDataStore
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.repository.ParentalGuideRepository
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.repository.SkipIntroRepository
import com.nuvio.tv.data.repository.TraktEpisodeMappingService
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.repository.TraktRelatedService
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.connect.ConnectCoordinator
import com.nuvio.tv.connect.ConnectNextOffer
import com.nuvio.tv.connect.ConnectNextRules
import com.nuvio.tv.connect.ConnectPlaybackBridge
import com.nuvio.tv.connect.ConnectPlaybackEvent
import com.nuvio.tv.connect.ConnectPlayerControls
import com.nuvio.tv.connect.ConnectPolicy
import com.nuvio.tv.connect.ConnectTrackItem
import com.nuvio.tv.connect.ConnectTrackSet
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

private const val CONNECT_ERROR_GRACE_MS = 4_000L

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val watchProgressRepository: WatchProgressRepository,
    private val metaRepository: MetaRepository,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val pluginManager: PluginManager,
    private val subtitleRepository: com.nuvio.tv.domain.repository.SubtitleRepository,
    private val parentalGuideRepository: ParentalGuideRepository,
    private val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    private val addonEventDispatcher: AddonEventDispatcher,
    private val traktEpisodeMappingService: TraktEpisodeMappingService,
    private val skipIntroRepository: SkipIntroRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: com.nuvio.tv.data.local.BingeGroupCacheDataStore,
    private val layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
    private val episodeShufflePlayback: com.nuvio.tv.core.player.EpisodeShufflePlayback,
    private val watchedItemsPreferences: com.nuvio.tv.data.local.WatchedItemsPreferences,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val trackPreferenceDataStore: com.nuvio.tv.data.local.TrackPreferenceDataStore,
    private val audioDelayRouteDataStore: AudioDelayRouteDataStore,
    private val torrentService: TorrentService,
    private val torrentSettings: TorrentSettings,
    private val tmdbService: TmdbService,
    private val tmdbMetadataService: TmdbMetadataService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val mdbListRepository: MDBListRepository,
    private val mdbListSettingsDataStore: MDBListSettingsDataStore,
    private val trailerPlayerPool: com.nuvio.tv.core.player.TrailerPlayerPool,
    private val trailerService: TrailerService,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val traktRelatedService: TraktRelatedService,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val simklRelatedService: com.nuvio.tv.data.simkl.SimklRelatedService,
    private val simklAuthRepository: com.nuvio.tv.data.simkl.SimklAuthRepository,
    private val directDebridResolver: DirectDebridResolver,
    private val youTubeStreamResolver: com.nuvio.tv.core.streams.YouTubeStreamResolver,
    private val directDebridStreamPreparer: DirectDebridStreamPreparer,
    private val cloudLibraryRepository: CloudLibraryRepository,
    private val cloudPlaybackProgressStore: CloudLibraryPlaybackProgressStore,
    private val cloudPlaybackSessionStore: CloudLibraryPlaybackSessionStore,
    private val streamBadgePresentation: com.nuvio.tv.core.streams.StreamBadgePresentation,
    private val playbackIssueReportRepository: com.nuvio.tv.data.repository.PlaybackIssueReportRepository,
    private val externalPlaybackTracker: com.nuvio.tv.core.player.ExternalPlaybackTracker,
    private val subtitleFileCache: com.nuvio.tv.core.player.SubtitleFileCache,
    private val tvRecommendationManager: com.nuvio.tv.core.recommendations.TvRecommendationManager,
    private val serverPlayback: com.nuvio.tv.data.mediaserver.ServerPlayback,
    private val serverStreams: com.nuvio.tv.data.mediaserver.ServerStreams,
    private val usenetSourceSettings: com.nuvio.tv.core.usenet.UsenetSourceSettings,
    watchStatsRepository: com.nuvio.tv.data.watchstats.WatchStatsRepository,
    partyRepository: com.nuvio.tv.core.party.PartyRepository,
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager,
    private val connectCoordinator: ConnectCoordinator,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    init {
        // Release trailer player codec resources so the full-screen player can
        // claim hardware decoders without contention (prevents black screen).
        trailerPlayerPool.yield()
    }

    internal val controller = PlayerRuntimeController(
        context = context,
        watchProgressRepository = watchProgressRepository,
        metaRepository = metaRepository,
        streamRepository = streamRepository,
        addonRepository = addonRepository,
        pluginManager = pluginManager,
        subtitleRepository = subtitleRepository,
        parentalGuideRepository = parentalGuideRepository,
        trackingScrobbleCoordinator = trackingScrobbleCoordinator,
        addonEventDispatcher = addonEventDispatcher,
        traktEpisodeMappingService = traktEpisodeMappingService,
        skipIntroRepository = skipIntroRepository,
        playerSettingsDataStore = playerSettingsDataStore,
        deviceLocalPlayerPreferences = deviceLocalPlayerPreferences,
        streamLinkCacheDataStore = streamLinkCacheDataStore,
        streamBadgeSettingsDataStore = streamBadgeSettingsDataStore,
        bingeGroupCacheDataStore = bingeGroupCacheDataStore,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        watchedItemsPreferences = watchedItemsPreferences,
        episodeShufflePlayback = episodeShufflePlayback,
        trackPreferenceDataStore = trackPreferenceDataStore,
        audioDelayRouteDataStore = audioDelayRouteDataStore,
        torrentService = torrentService,
        torrentSettings = torrentSettings,
        tmdbService = tmdbService,
        tmdbMetadataService = tmdbMetadataService,
        tmdbSettingsDataStore = tmdbSettingsDataStore,
        directDebridResolver = directDebridResolver,
        youTubeStreamResolver = youTubeStreamResolver,
        directDebridStreamPreparer = directDebridStreamPreparer,
        cloudLibraryRepository = cloudLibraryRepository,
        cloudPlaybackProgressStore = cloudPlaybackProgressStore,
        cloudPlaybackSessionStore = cloudPlaybackSessionStore,
        streamBadgePresentation = streamBadgePresentation,
        playbackIssueReportRepository = playbackIssueReportRepository,
        tvRecommendationManager = tvRecommendationManager,
        serverPlayback = serverPlayback,
        serverStreams = serverStreams,
        usenetSourceSettings = usenetSourceSettings,
        party = partyRepository,
        watchStatsRepository = watchStatsRepository,
        profileId = savedStateHandle.get<String>("profileId")?.toIntOrNull()
            ?: profileManager.activeProfileId.value,
        savedStateHandle = savedStateHandle,
        scope = viewModelScope
    )

    init {
        controller.bindParty()
        initConnectPlaybackBridge()
    }

    private var connectEnded = false
    private var connectFirstFrame = false
    private var connectTrackRevision = 0
    private var connectTrackSignature = ""
    private var connectLastState = ""
    private var connectLastPos = 0L
    private var connectLastTickMs = 0L
    private var connectLastSampleMs = 0L
    private var connectLastTrackChangeMs = 0L
    private var connectNextRef: String? = null
    private var connectNextContentJson: String? = null
    private var connectNextTitle: String? = null
    private var connectNextRequiresConsent = false
    private var connectNextOffered = false
    private var connectNextDismissed = false
    private var connectNextCountdownEndMs = 0L
    private var connectNextLastCountdown = -1
    private var connectAdvanceInFlight = false
    private var connectNextAdvanceAttempted = false
    private var connectNextAdvanceSucceeded = false
    private var connectProfileId: Int? = null
    private var connectProfileCommitRequested = false

    val party: com.nuvio.tv.core.party.PartyRepository
        get() = controller.party

    val canUseParty: Boolean
        get() = controller.canUseParty

    val partyKey: String
        get() = controller.partyKey

    fun startParty() = controller.startParty()

    fun catchUpParty() = controller.catchUpParty()

    val partyMedia: PartyMedia
        get() = controller.currentPartyMedia()

    fun switchParty() = controller.party.publishMedia(controller.currentPartyMedia(), controller.currentPlaybackPositionMs() ?: 0L)

    fun currentPartyStream() = controller.currentPartyStream()

    private val postPlayRecommendationController = PostPlayRecommendationController(
        playbackController = controller,
        playerSettingsDataStore = playerSettingsDataStore,
        metaRepository = metaRepository,
        tmdbService = tmdbService,
        tmdbMetadataService = tmdbMetadataService,
        tmdbSettingsDataStore = tmdbSettingsDataStore,
        mdbListRepository = mdbListRepository,
        mdbListSettingsDataStore = mdbListSettingsDataStore,
        traktRelatedService = traktRelatedService,
        traktAuthDataStore = traktAuthDataStore,
        traktSettingsDataStore = traktSettingsDataStore,
        simklRelatedService = simklRelatedService,
        simklAuthRepository = simklAuthRepository,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        watchProgressRepository = watchProgressRepository,
        watchedSeriesStateHolder = watchedSeriesStateHolder,
        trailerService = trailerService,
        trailerSettingsDataStore = trailerSettingsDataStore,
        trailerPlayerPool = trailerPlayerPool,
        scope = viewModelScope
    )

    val uiState: StateFlow<PlayerUiState>
        get() = controller.uiState

    val playbackTimeline: StateFlow<PlaybackTimelineState>
        get() = controller.playbackTimeline

    val postPlayRecommendationUiState: StateFlow<PostPlayRecommendationUiState>
        get() = postPlayRecommendationController.uiState

    val effectiveAutoplayEnabled = playerSettingsDataStore.playerSettings
        .map(StreamAutoPlayPolicy::isEffectivelyEnabled)
        .distinctUntilChanged()

    val exoPlayer: ExoPlayer?
        get() = controller.exoPlayer

    fun getCurrentStreamUrl(): String = controller.getCurrentStreamUrl()

    fun getCurrentHeaders(): Map<String, String> = controller.getCurrentHeaders()

    internal fun getStreamTypeLabel(): String =
        streamTypeLabel(controller.currentStreamType(), uiState.value.currentStreamAddonName)

    fun getCurrentFileSizeBytes(): Long? = controller.currentVideoSize

    internal fun getPlaybackMemorySnapshot(): PlaybackMemorySnapshot =
        controller.capturePlaybackMemorySnapshot()

    internal val isLanHandoffPlayback: Boolean
        get() = controller.lanHandoffPlayback

    fun stopAndRelease() {
        finishConnectPlaybackIfNeeded()
        postPlayRecommendationController.stop()
        // Let go of the picture before the player is shut down. On some boxes (Xiaomi and
        // other Amlogic ones) a video view still tied to a shut-down player keeps its picture
        // layer on screen, so the next page stays black or grey until the app is restarted.
        controller.exoPlayerView?.let { view ->
            runCatching { view.player = null }
            runCatching { view.visibility = android.view.View.GONE }
        }
        controller.stopAndRelease()
    }

    fun playPostPlayTrailer() {
        postPlayRecommendationController.playTrailer()
    }

    fun onPostPlayTrailerEnded() {
        postPlayRecommendationController.onTrailerEnded()
    }

    fun showPreviousPostPlayRecommendation() {
        postPlayRecommendationController.showPreviousRecommendation()
    }

    fun showNextPostPlayRecommendation() {
        postPlayRecommendationController.showNextRecommendation()
    }

    fun returnToPlayerFromPostPlay() {
        postPlayRecommendationController.returnToPlayer()
    }

    fun scheduleHideControls() {
        controller.scheduleHideControls()
    }

    fun onUserInteraction() {
        controller.onUserInteraction()
    }

    fun hideControls() {
        controller.hideControls()
    }

    fun attachHostActivity(activity: android.app.Activity?) {
        controller.attachHostActivity(activity)
    }

    fun attachMpvView(view: NuvioMpvSurfaceView?) {
        controller.attachMpvView(view)
    }

    fun pauseForLifecycle() {
        controller.pauseForLifecycle()
    }

    fun releaseForBackground() {
        controller.releaseForBackground()
    }

    fun resumeForLifecycle() {
        controller.resumeForLifecycle()
    }

    fun startInitialPlaybackIfNeeded() {
        controller.startInitialPlaybackIfNeeded()
    }

    fun onEvent(event: PlayerEvent) {
        controller.onEvent(event)
    }

    fun setRemotePaused(paused: Boolean) = controller.setRemotePaused(paused)

    fun cancelRemoteNativeGesture() = controller.cancelRemoteNativeGesture()

    fun playerMediaInfo(): PlayerMediaInfo = controller.playerMediaInfo()

    fun playerStreamFilename(): String? = controller.currentFilename

    fun bindExoSubtitleView(subtitleView: androidx.media3.ui.SubtitleView?) {
        controller.bindExoSubtitleView(subtitleView)
    }

    fun consumePendingExitReason() {
        controller.consumePendingExitReason()
    }

    override fun onCleared() {
        finishConnectPlaybackIfNeeded()
        postPlayRecommendationController.stop()
        controller.onCleared()
        // Allow the trailer player to be re-created when returning to home screen.
        trailerPlayerPool.reclaim()
        super.onCleared()
    }

    /**
     * Save watch progress returned by an external player after "Open in External Player".
     * Uses the controller's current content metadata (contentId, season, episode, etc.)
     * which are still available since the controller hasn't been cleared yet.
     */
    fun saveExternalPlayerProgress(positionMs: Long, durationMs: Long?) {
        val effectiveDuration = durationMs ?: controller.playbackTimeline.value.duration
        controller.saveWatchProgressInternal(
            position = positionMs,
            duration = effectiveDuration
        )
    }

    /**
     * Launch the current stream in an external player via the centralized tracker.
     *
     * Keep the ViewModel alive until the external intent has been handed to the launcher.
     * This lets the caller navigate away only after a successful handoff, while failures
     * remain visible on the current player screen (#2560).
     */
    fun launchInExternalPlayer(
        activityContext: Context,
        resumePositionMs: Long,
        onResult: (Boolean) -> Unit
    ) {
        val url = controller.getCurrentStreamUrl()
        if (com.nuvio.tv.core.player.isStalkerPlaybackAddress(url)) {
            android.widget.Toast.makeText(activityContext,
                com.nuvio.tv.core.player.STALKER_EXTERNAL_PLAYBACK_UNAVAILABLE,
                android.widget.Toast.LENGTH_LONG).show()
            onResult(false)
            return
        }
        if (url.isBlank()) {
            onResult(false)
            return
        }
        val contentId = controller.contentId
            ?: controller.cloudPlaybackContext?.item?.stableKey
            ?: run {
            onResult(false)
            return
        }
        val videoId = controller.currentVideoId ?: contentId
        val metadata = com.nuvio.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = controller.contentType ?: "movie",
            contentName = controller.contentName ?: controller.title,
            poster = controller.poster,
            backdrop = controller.backdrop,
            logo = controller.logo,
            videoId = videoId,
            season = controller.currentSeason,
            episode = controller.currentEpisode,
            episodeTitle = controller.currentEpisodeTitle,
            year = controller.year,
            profileId = controller.profileId
        )
        val headers = controller.getCurrentHeaders()
        // Capture already-loaded addon subtitles before handing off. Preparation stays in the
        // ViewModel scope because the player screen remains alive until the intent is sent.
        val subtitleInputs = if (controller.uiState.value.subtitleStyle.preferredLanguage.trim().lowercase() != "none") {
            val addonSubtitles = controller.uiState.value.addonSubtitles
            if (addonSubtitles.isNotEmpty()) {
                addonSubtitles.map {
                    com.nuvio.tv.core.player.SubtitleInput(
                        url = it.url,
                        name = "${it.getDisplayLanguage()} - ${it.addonName}",
                        lang = it.lang
                    )
                }
            } else null
        } else null

        viewModelScope.launch {
            val cachedSubtitles = subtitleInputs?.let { inputs ->
                try {
                    withTimeoutOrNull(10_000L) {
                        subtitleFileCache.cacheSubtitles(inputs, controller.playingSubtitleEpisode())
                    }
                } catch (_: Exception) {
                    // Subtitle forwarding is best-effort; the external launch must still proceed.
                    null
                }
            }

            // Stop the internal player only after preparation has completed and immediately
            // before sending the external intent.
            val nextEpisodeSnapshot = controller.metaVideos.takeIf { it.isNotEmpty() }?.let {
                externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, it)
            }
            controller.stopAndRelease()
            val launched = try {
                externalPlaybackTracker.launchPlayer(
                    metadata = metadata,
                    url = url,
                    title = metadata.buildPlayerTitle(),
                    headers = headers,
                    resumePositionMs = resumePositionMs,
                    subtitles = cachedSubtitles,
                    nextEpisodeSnapshot = nextEpisodeSnapshot,
                    cloudSessionToken = controller.cloudSessionToken,
                    context = activityContext
                )
            } catch (_: Exception) {
                false
            }
            onResult(launched)
        }
    }

    // ---- Rooster TV Connect real playback bridge -------------------------

    private fun connectTracks(state: PlayerUiState): ConnectTrackSet {
        val audio = state.audioTracks.mapIndexed { index, track ->
            ConnectTrackItem(
                id = "a-$index",
                label = track.name.trim().takeIf { it.isNotEmpty() }?.take(64),
                language = track.language?.trim()?.takeIf { it.isNotEmpty() }?.take(32),
                selected = state.selectedAudioTrackIndex == index ||
                    (state.selectedAudioTrackIndex < 0 && track.isSelected)
            )
        }
        val subtitlesOn = state.selectedAddonSubtitle == null
        val subtitles = state.subtitleTracks.mapIndexed { index, track ->
            ConnectTrackItem(
                id = "s-$index",
                label = track.name.trim().takeIf { it.isNotEmpty() }?.take(64),
                language = track.language?.trim()?.takeIf { it.isNotEmpty() }?.take(32),
                selected = subtitlesOn && (state.selectedSubtitleTrackIndex == index ||
                    (state.selectedSubtitleTrackIndex < 0 && track.isSelected))
            )
        }
        return ConnectTrackSet(audio = audio, subtitles = subtitles)
    }

    private fun connectTrackSignature(tracks: ConnectTrackSet, state: PlayerUiState): String =
        buildString {
            append(state.selectedAudioTrackIndex).append('|')
            append(state.selectedSubtitleTrackIndex).append('|')
            append(state.selectedAddonSubtitle?.id ?: "").append('|')
            tracks.audio.forEach { append(it.id).append(if (it.selected) '+' else '-') }
            append('|')
            tracks.subtitles.forEach { append(it.id).append(if (it.selected) '+' else '-') }
        }

    private fun initConnectPlaybackBridge() {
        val managed = controller.connectManagedPlayback
        val localHandoff = controller.lanHandoffPlayback
        val connectSession = controller.connectSessionId ?: if (managed) return else ConnectPolicy.secureId("local")
        val connectItem = controller.connectItemId ?: if (managed) return else ConnectPolicy.secureId("item")
        val controls = object : ConnectPlayerControls {
            override val sessionId: String = connectSession
            private var localItem = connectItem
            private var localEpisode = localEpisodeIdentity()

            override val itemId: String
                get() {
                    if (managed || (!localHandoff && !com.nuvio.tv.BuildConfig.CONNECT_LAN_ONLY)) return connectItem
                    val episode = localEpisodeIdentity()
                    if (episode != localEpisode) {
                        localEpisode = episode
                        localItem = ConnectPolicy.secureId("item")
                    }
                    return localItem
                }

            private fun localEpisodeIdentity() =
                Triple(controller.currentVideoId, controller.currentSeason, controller.currentEpisode)

            override fun localPlaybackSnapshot(): org.json.JSONObject? {
                if (managed) return null
                val state = controller.uiState.value
                val timeline = controller.playbackTimeline.value
                val playbackState = when {
                    !state.error.isNullOrBlank() -> "error"
                    state.playbackEnded -> "ended"
                    state.isBuffering -> "buffering"
                    state.isPlaying -> "playing"
                    else -> "paused"
                }
                return org.json.JSONObject()
                    .put("sessionId", sessionId)
                    .put("itemId", itemId)
                    .put("state", playbackState)
                    .put("firstFrame", controller.hasRenderedFirstFrame)
                    .put("positionMs", timeline.currentPosition.coerceAtLeast(0L))
                    .put("durationMs", timeline.duration.takeIf { it > 0L })
                    .put("live", timeline.isLive)
                    .put("videoId", state.currentVideoId)
                    .put("season", state.currentSeason)
                    .put("episode", state.currentEpisode)
            }

            override fun setPaused(paused: Boolean): Boolean {
                val state = controller.uiState.value
                if (state.playbackEnded) return false
                if (state.isPlaying == !paused && !state.isBuffering) return true
                controller.onEvent(PlayerEvent.OnSetPlaybackPaused(paused), showPlaybackControls = false)
                return true
            }

            override fun seekTo(positionMs: Long): Boolean {
                if (positionMs < 0L) return false
                val timeline = controller.playbackTimeline.value
                val target = ConnectPolicy.clampSeek(
                    positionMs,
                    timeline.duration.takeIf { it > 0L }
                )
                controller.onEvent(PlayerEvent.OnSeekTo(target), showPlaybackControls = false)
                return true
            }

            override fun setAudioTrack(trackId: String): Boolean {
                val state = controller.uiState.value
                val index = state.audioTracks.indices.firstOrNull { "a-$it" == trackId } ?: return false
                controller.onEvent(PlayerEvent.OnSelectAudioTrack(index), showPlaybackControls = false)
                return true
            }

            override fun setSubtitleTrack(trackId: String?): Boolean {
                if (trackId == null || trackId == "off") {
                    controller.onEvent(PlayerEvent.OnDisableSubtitles, showPlaybackControls = false)
                    return true
                }
                val state = controller.uiState.value
                val index = state.subtitleTracks.indices.firstOrNull { "s-$it" == trackId } ?: return false
                controller.onEvent(PlayerEvent.OnSelectSubtitleTrack(index), showPlaybackControls = false)
                return true
            }

            override fun goLive(): Boolean {
                val timeline = controller.playbackTimeline.value
                if (!timeline.isLive) return false
                if (timeline.duration > 0L) {
                    controller.onEvent(PlayerEvent.OnSeekTo(timeline.duration), showPlaybackControls = false)
                }
                return true
            }

            override fun showInfo(show: Boolean): Boolean {
                controller.onEvent(
                    if (show) PlayerEvent.OnShowStreamInfo else PlayerEvent.OnDismissStreamInfo,
                    showPlaybackControls = false
                )
                return true
            }

            override fun setLanAutoplayArmed(armed: Boolean): Boolean {
                if (!localHandoff || !controller.contentType.equals("series", ignoreCase = true)) return false
                if (controller.lanAutoplayArmed == armed) return true
                controller.updateLanAutoplayArmed(armed)
                if (!armed) {
                    controller.onEvent(PlayerEvent.OnDismissNextEpisodeCard, showPlaybackControls = false)
                }
                return true
            }

            override fun cancelNext(): Boolean {
                controller.onEvent(PlayerEvent.OnDismissNextEpisodeCard, showPlaybackControls = false)
                return dismissConnectNext()
            }

            override fun setRate(rate: Float): Boolean {
                if (!rate.isFinite() || rate <= 0f) return false
                val clamped = rate.coerceIn(0.25f, 2.0f)
                controller.onEvent(PlayerEvent.OnSetPlaybackSpeed(clamped), showPlaybackControls = false)
                return true
            }

            override fun navigate(action: String): Boolean {
                val state = controller.uiState.value
                if (state.playbackEnded || state.error != null) return false
                if (state.showPauseOverlay) {
                    return if (action == "select") {
                        controller.onEvent(PlayerEvent.OnSetPlaybackPaused(paused = false), showPlaybackControls = false)
                        true
                    } else false
                }
                val panelOpen = state.showEpisodesPanel || state.showSourcesPanel || state.showPartyPanel ||
                    state.showChaptersPanel || state.showAudioOverlay || state.showSubtitleOverlay ||
                    state.showSubtitleStylePanel || state.showSubtitleDelayOverlay ||
                    state.showSubtitleTimingDialog || state.showSpeedDialog || state.showDiscTitlesDialog ||
                    state.showMoreDialog || state.showStreamInfoOverlay
                if (panelOpen) return false
                return when (action) {
                    "left", "right" -> {
                        if (controller.playbackTimeline.value.isLive) return false
                        val delta = if (action == "left") -PlayerScrubRates.STEP_SHORT_MS else PlayerScrubRates.STEP_SHORT_MS
                        controller.onEvent(PlayerEvent.OnSeekBy(delta), showPlaybackControls = false)
                        true
                    }
                    "select" -> {
                        if (!state.showControls) {
                            controller.onEvent(PlayerEvent.OnPlayPause, showPlaybackControls = false)
                            true
                        } else false
                    }
                    "up", "down" -> {
                        if (!state.showControls) {
                            controller.onEvent(PlayerEvent.OnToggleControls, showPlaybackControls = false)
                            true
                        } else false
                    }
                    else -> false
                }
            }

            override fun stop(): Boolean {
                stopAndRelease()
                ConnectPlaybackBridge.requestClose()
                return true
            }
        }
        val nextMeta = if (managed) ConnectPlaybackBridge.consumePendingNext(connectSession, connectItem) else null
        connectNextRef = nextMeta?.ref?.takeIf { it.isNotBlank() }
        connectNextContentJson = nextMeta?.contentJson?.takeIf { it.isNotBlank() }
        connectNextTitle = nextMeta?.previewTitle?.takeIf { it.isNotBlank() }
        connectNextAdvanceAttempted = false
        connectNextAdvanceSucceeded = false
        val activeConnectSession = connectCoordinator.state.value.activeSession
            ?.takeIf { it.sessionId == connectSession && it.itemId == connectItem }
        val connectIsGuest = controller.connectGuestPlayback || activeConnectSession?.isGuest == true
        connectProfileId = com.nuvio.tv.connect.ConnectOwnershipRules.eventProfileId(
            isGuest = connectIsGuest,
            ownerKind = if (connectIsGuest) "guest" else "member",
            effectiveProfileId = if (connectIsGuest) null else controller.profileId.takeIf { it > 0 }
        )
        connectNextRequiresConsent = ConnectNextRules.requiresLocalConsent(
            activeConnectSession?.sourceMode.orEmpty(),
            connectIsGuest
        )
        ConnectPlaybackBridge.activeControls = controls
        viewModelScope.launch {
            try {
                if (managed) monitorConnectPlayback(connectSession, connectItem)
                else if (localHandoff) kotlinx.coroutines.awaitCancellation()
                else monitorLocalPlayback(connectSession, connectItem)
            } finally {
                if (ConnectPlaybackBridge.activeControls === controls) {
                    ConnectPlaybackBridge.activeControls = null
                    if (!managed && !localHandoff) withContext(NonCancellable) {
                        connectCoordinator.publishLocalPlayback(connectSession, null)
                    }
                }
            }
        }
    }

    /** Shares TV-started playback with paired account phones without creating a Connect handoff. */
    private suspend fun monitorLocalPlayback(sessionId: String, itemId: String) {
        val id = ConnectPolicy.sha256Hex(controller.initialStreamUrl.ifBlank { controller.title })
        val kind = when {
            controller.contentType.equals("live", true) -> "live"
            controller.contentType.equals("series", true) && controller.initialSeason != null && controller.initialEpisode != null -> "episode"
            else -> "movie"
        }
        val content = org.json.JSONObject().put("kind", kind)
        if (kind == "live") content.put("stationId", id)
        else {
            content.put("catalogId", id).put("videoId", id)
            if (kind == "episode") content.put("season", controller.initialSeason).put("episode", controller.initialEpisode)
        }
        val preview = org.json.JSONObject().put("title", controller.title.trim().take(180).ifBlank { "TV item" })
        controller.poster?.takeIf { it.startsWith("https://") && !it.contains('?') && !it.contains('#') }
            ?.let { preview.put("artworkUrl", it) }
        var lastPayload = ""
        var lastPublishMs = 0L
        while (true) {
            delay(1000)
            val state = controller.uiState.value
            if (state.playbackEnded) return
            if (state.error != null) continue
            if (!controller.hasRenderedFirstFrame) continue
            val timeline = controller.playbackTimeline.value
            val now = System.currentTimeMillis()
            val position = (controller.currentPlaybackPositionMs() ?: timeline.currentPosition)
                .coerceIn(0L, 7L * 24 * 60 * 60_000)
            val duration = (controller.currentPlaybackDurationMs() ?: timeline.duration)
                .takeIf { it > 0L }?.coerceAtMost(7L * 24 * 60 * 60_000)
            val status = if (state.isPlaying) "playing" else "paused"
            val payload = org.json.JSONObject()
                .put("sessionId", sessionId).put("itemId", itemId)
                .put("content", content).put("preview", preview)
                .put("state", status).put("positionMs", position)
                .put("durationMs", duration ?: org.json.JSONObject.NULL)
                .put("seekable", !timeline.isLive)
                .put("tracks", org.json.JSONObject().put("audio", org.json.JSONArray()).put("subtitles", org.json.JSONArray()))
            val signature = "$status|${position / 5000}|$duration|${timeline.isLive}"
            if (signature != lastPayload || now - lastPublishMs >= 5000L) {
                connectCoordinator.publishLocalPlayback(sessionId, payload)
                lastPayload = signature
                lastPublishMs = now
            }
        }
    }

    private fun reportConnectNextEvent(eventName: String) {
        val sessionId = controller.connectSessionId ?: return
        val itemId = controller.connectItemId ?: return
        val state = controller.uiState.value
        val timeline = controller.playbackTimeline.value
        val pos = (controller.currentPlaybackPositionMs() ?: timeline.currentPosition).coerceAtLeast(0L)
        val duration = controller.currentPlaybackDurationMs()?.takeIf { it > 0L }
            ?: timeline.duration.takeIf { it > 0L }
            ?: controller.lastKnownDuration.takeIf { it > 0L }
        val eventState = if (connectLastState == "paused") "paused" else "playing"
        connectCoordinator.report(
            ConnectPlaybackEvent(
                sessionId = sessionId, itemId = itemId, state = eventState, event = eventName,
                positionMs = pos, durationMs = duration, seekable = !timeline.isLive,
                trackRevision = connectTrackRevision.coerceAtLeast(1), tracks = connectTracks(state),
                profileId = connectProfileId
            )
        )
    }

    /** Local "Keep watching" or remote cancelNext hides Up Next and reports the dismissal. */
    private fun dismissConnectNext(): Boolean {
        if (connectNextRef == null && !connectNextOffered && ConnectPlaybackBridge.upNext.value == null) {
            return false
        }
        val hadOffer = connectNextOffered || ConnectPlaybackBridge.upNext.value != null
        connectNextDismissed = true
        connectNextOffered = false
        connectNextCountdownEndMs = 0L
        ConnectPlaybackBridge.clearUpNext()
        if (hadOffer) reportConnectNextEvent("nextDismissed")
        return true
    }

    /** Explicit local Play next press. This is the fresh consent for guest/host sessions. */
    fun dismissConnectNextOffer() {
        dismissConnectNext()
    }

    /** D-pad Play next from the Connect Up Next card. */
    fun advanceConnectNext() = advanceConnectNext(automatic = false)

    private fun advanceConnectNext(automatic: Boolean) {
        if (connectAdvanceInFlight) return
        if (connectNextRef.isNullOrBlank() || connectNextContentJson.isNullOrBlank()) return
        connectAdvanceInFlight = true
        connectNextAdvanceAttempted = true
        connectNextAdvanceSucceeded = false
        connectNextOffered = false
        connectNextCountdownEndMs = 0L
        ConnectPlaybackBridge.clearUpNext()
        viewModelScope.launch {
            val advanced = connectCoordinator.advanceToNext(localConsent = !automatic)
            connectAdvanceInFlight = false
            if (advanced) {
                connectNextAdvanceSucceeded = true
            } else {
                connectNextOffered = false
                connectNextDismissed = false
            }
        }
    }

    private fun clearConnectNextLocal() {
        connectNextOffered = false
        connectNextCountdownEndMs = 0L
        ConnectPlaybackBridge.clearUpNext()
    }

    private suspend fun monitorConnectPlayback(sessionId: String, itemId: String) {
        var naturalEndReported = false
        var pendingSeekTarget: Long? = null
        var pendingSeekAtMs = 0L
        var errorSinceMs: Long? = null
        while (true) {
            delay(200)
            if (connectEnded) return
            val state = controller.uiState.value
            val timeline = controller.playbackTimeline.value
            val now = System.currentTimeMillis()
            val pos = (controller.currentPlaybackPositionMs() ?: timeline.currentPosition).coerceAtLeast(0L)
            val duration = controller.currentPlaybackDurationMs()?.takeIf { it > 0L }
                ?: timeline.duration.takeIf { it > 0L }
                ?: controller.lastKnownDuration.takeIf { it > 0L }
            val seekable = !timeline.isLive
            val tracks = connectTracks(state)
            val signature = connectTrackSignature(tracks, state)

            connectCoordinator.state.value.activeSession?.takeIf { it.sessionId == sessionId && it.itemId == itemId }?.let { session ->
                if (session.autoplaySuspended) dismissConnectNext()
                if (!session.nextRef.isNullOrBlank()) { connectNextRef = session.nextRef; connectNextContentJson = session.nextContentJson; connectNextTitle = session.nextPreviewTitle }
            }
            if (state.playbackEnded && !connectEnded) {
                // The final player sample can lag the natural EOF. Completion has already
                // passed the player's first-frame and placeholder guards here.
                val completedPosition = duration?.let { maxOf(pos, it) } ?: pos
                if (connectNextAdvanceSucceeded) return
                if (connectAdvanceInFlight) continue
                if (!connectNextAdvanceAttempted &&
                    !connectNextRequiresConsent &&
                    !connectNextDismissed &&
                    !connectNextRef.isNullOrBlank() &&
                    !connectNextContentJson.isNullOrBlank()
                ) {
                    if (connectNextCountdownEndMs == 0L) connectNextCountdownEndMs = now + ConnectNextRules.COUNTDOWN_MS
                    if (now < connectNextCountdownEndMs) {
                        ConnectPlaybackBridge.showUpNext(ConnectNextOffer(sessionId, itemId, connectNextTitle ?: "Next episode", ((connectNextCountdownEndMs - now + 999L) / 1000L).toInt(), false))
                        continue
                    }
                    if (!naturalEndReported && connectFirstFrame) {
                    connectCoordinator.report(ConnectPlaybackEvent(sessionId = sessionId, itemId = itemId, state = "ended", event = "ended", positionMs = completedPosition, durationMs = duration, seekable = seekable, profileId = connectProfileId))
                        naturalEndReported = true
                    }
                    advanceConnectNext(automatic = true)
                    continue
                }
                connectEnded = true
                clearConnectNextLocal()
                if (connectFirstFrame && !naturalEndReported) {
                    connectCoordinator.report(
                        ConnectPlaybackEvent(
                            sessionId = sessionId, itemId = itemId, state = "ended", event = "ended",
                            positionMs = completedPosition, durationMs = duration, seekable = seekable,
                            trackRevision = connectTrackRevision.coerceAtLeast(1), tracks = tracks,
                            profileId = connectProfileId
                        )
                    )
                }
                connectCoordinator.endPlayback(sessionId, itemId, "ended", completedPosition, duration, "ended")
                return
            }
            val errorText = state.error
            if (!errorText.isNullOrBlank() && !connectEnded) {
                // Player recovery and stream fallback can set a transient error while the TV is
                // reconnecting. End the Connect session only when the error does not clear.
                val since = errorSinceMs ?: now.also { errorSinceMs = it }
                if (now - since >= CONNECT_ERROR_GRACE_MS) {
                    connectEnded = true
                    clearConnectNextLocal()
                    if (connectFirstFrame) {
                        connectCoordinator.report(
                            ConnectPlaybackEvent(
                                sessionId = sessionId, itemId = itemId, state = "ended", event = "error",
                                positionMs = pos, durationMs = duration, seekable = seekable,
                                trackRevision = connectTrackRevision.coerceAtLeast(1), tracks = tracks,
                                profileId = connectProfileId
                            )
                        )
                    }
                    connectCoordinator.endPlayback(sessionId, itemId, "error", pos, duration, "ended")
                    return
                }
            } else if (errorText.isNullOrBlank()) {
                errorSinceMs = null
            }

            if (!connectFirstFrame) {
                if (controller.hasRenderedFirstFrame && state.isPlaying) {
                    connectFirstFrame = true
                    connectTrackRevision = 1
                    connectTrackSignature = signature
                    connectLastState = "playing"
                    connectLastPos = pos
                    connectLastTickMs = now
                    connectLastSampleMs = now
                    connectCoordinator.report(
                        ConnectPlaybackEvent(
                            sessionId = sessionId, itemId = itemId, state = "playing", event = "firstFrame",
                            positionMs = pos, durationMs = duration, seekable = seekable,
                            trackRevision = 1, tracks = tracks, profileId = connectProfileId
                        )
                    )
                    if (!connectProfileCommitRequested) {
                        val profileToCommit = connectProfileId
                        if (profileToCommit != null) {
                            connectProfileCommitRequested = true
                            viewModelScope.launch {
                                runCatching { profileManager.ensureActiveProfile(profileToCommit) }
                            }
                        }
                    }
                }
                continue
            }

            if (connectNextRef != null) {
                if (!connectNextOffered && !connectNextDismissed && ConnectNextRules.shouldOfferNext(
                        hasNext = true,
                        watchConfirmed = connectFirstFrame,
                        isLive = timeline.isLive,
                        durationMs = duration,
                        positionMs = pos,
                        alreadyOffered = connectNextOffered,
                        dismissed = connectNextDismissed
                    )
                ) {
                    connectNextOffered = true
                    connectNextDismissed = false
                    connectNextCountdownEndMs = 0L
                    connectNextLastCountdown = -1
                    ConnectPlaybackBridge.showUpNext(
                        ConnectNextOffer(
                            sessionId = sessionId,
                            itemId = itemId,
                            title = connectNextTitle?.takeIf { it.isNotBlank() } ?: "Next episode",
                            countdownSec = 0,
                            requiresLocalConsent = connectNextRequiresConsent
                        )
                    )
                    reportConnectNextEvent("nextOffered")
                }
            }

            if (signature != connectTrackSignature) {
                connectTrackSignature = signature
                connectTrackRevision += 1
                connectCoordinator.report(
                    ConnectPlaybackEvent(
                        sessionId = sessionId, itemId = itemId,
                        state = when { state.isPlaying -> "playing"; state.isBuffering -> "buffering"; else -> "paused" },
                        event = "trackChanged", positionMs = pos, durationMs = duration,
                        seekable = seekable, trackRevision = connectTrackRevision, tracks = tracks,
                        profileId = connectProfileId
                    )
                )
            }

            val desired = when {
                state.playbackEnded || !state.error.isNullOrBlank() -> "ended"
                state.isBuffering && connectLastState != "paused" -> "buffering"
                state.isPlaying -> "playing"
                else -> "paused"
            }
            if (desired != connectLastState && !(desired == "buffering" && connectLastState == "paused")) {
                val eventName = when (desired) {
                    "playing" -> "playing"
                    "paused" -> "paused"
                    "buffering" -> "buffering"
                    else -> "ended"
                }
                connectLastState = desired
                connectCoordinator.report(
                    ConnectPlaybackEvent(
                        sessionId = sessionId, itemId = itemId, state = desired, event = eventName,
                        positionMs = pos, durationMs = duration, seekable = seekable,
                        trackRevision = connectTrackRevision, tracks = tracks,
                        profileId = connectProfileId
                    )
                )
                connectLastSampleMs = now
            }

            val expected = connectLastPos +
                if (connectLastState == "playing") (now - connectLastTickMs).coerceAtLeast(0L) else 0L
            if (pendingSeekTarget == null &&
                kotlin.math.abs(pos - connectLastPos) > 1800L &&
                kotlin.math.abs(pos - expected) > 1800L &&
                now - connectLastTickMs < 2000L
            ) {
                pendingSeekTarget = pos
                pendingSeekAtMs = now
            } else if (pendingSeekTarget != null) {
                val target = pendingSeekTarget
                if (kotlin.math.abs(pos - target) <= 180L && now - pendingSeekAtMs >= 450L) {
                    pendingSeekTarget = null
                    connectCoordinator.report(
                        ConnectPlaybackEvent(
                            sessionId = sessionId, itemId = itemId,
                            state = if (connectLastState == "ended") "paused" else connectLastState,
                            event = "seekSettled", positionMs = pos, durationMs = duration,
                            seekable = seekable, trackRevision = connectTrackRevision, tracks = tracks,
                            profileId = connectProfileId
                        )
                    )
                    connectLastSampleMs = now
                } else if (now - pendingSeekAtMs > 2500L) {
                    pendingSeekTarget = pos
                    pendingSeekAtMs = now
                }
            }

            if (now - connectLastSampleMs >= 5000L && connectLastState == "playing") {
                connectLastSampleMs = now
                connectCoordinator.report(
                    ConnectPlaybackEvent(
                        sessionId = sessionId, itemId = itemId, state = "playing", event = "playing",
                        positionMs = pos, durationMs = duration, seekable = seekable,
                        trackRevision = connectTrackRevision, tracks = tracks,
                        profileId = connectProfileId
                    )
                )
            }
            connectLastPos = pos
            connectLastTickMs = now
        }
    }

    private fun finishConnectPlaybackIfNeeded() {
        val sessionId = controller.connectSessionId ?: return
        val itemId = controller.connectItemId ?: return
        if (!controller.connectManagedPlayback || connectEnded) return
        connectEnded = true
        val state = controller.uiState.value
        val timeline = controller.playbackTimeline.value
        val pos = (controller.currentPlaybackPositionMs() ?: timeline.currentPosition).coerceAtLeast(0L)
        val duration = controller.currentPlaybackDurationMs()?.takeIf { it > 0L }
            ?: timeline.duration.takeIf { it > 0L }
            ?: controller.lastKnownDuration.takeIf { it > 0L }
        val reason = if (state.playbackEnded) "ended" else "stopped"
        val stateName = if (state.playbackEnded) "ended" else "paused"
        if (controller.hasRenderedFirstFrame) {
            connectCoordinator.report(
                ConnectPlaybackEvent(
                    sessionId = sessionId, itemId = itemId, state = stateName, event = reason,
                    positionMs = pos, durationMs = duration, seekable = !timeline.isLive,
                    trackRevision = connectTrackRevision.coerceAtLeast(1), tracks = connectTracks(state),
                    profileId = connectProfileId
                )
            )
        }
        connectCoordinator.endPlayback(sessionId, itemId, reason, pos, duration, stateName)
    }
}

package com.nuvio.tv.connect

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.ProxyHeaders
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.repository.StreamRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectPlaybackRulesTest {

    private class FakeStreamRepository(
        private val cached: List<AddonStreams>?
    ) : StreamRepository {
        var fullSearches = 0
        override val sourceNetworkRecovery: Flow<Long> = emptyFlow()
        override suspend fun needsSourceRecovery(
            type: String, videoId: String, season: Int?, episode: Int?, priorityBingeGroup: String?
        ): Boolean = false
        override fun setLocalPluginSearchPaused(paused: Boolean) = Unit
        override fun getStreamsFromAllAddons(
            type: String, videoId: String, season: Int?, episode: Int?, forceRefresh: Boolean,
            priorityBingeGroup: String?, preferredPluginOnly: Boolean, continuePluginOnly: Boolean,
            contentId: String?
        ): Flow<NetworkResult<List<AddonStreams>>> {
            fullSearches++
            error("Full playlist walk is not allowed for Connect local lookup")
        }
        override suspend fun getCachedStreamsFromAllAddons(
            type: String, videoId: String, season: Int?, episode: Int?
        ): List<AddonStreams>? = cached
        override suspend fun getStreamsFromAddon(
            addon: Addon, type: String, videoId: String
        ): NetworkResult<List<Stream>> = error("unused")
    }

    private fun localRequest(isGuest: Boolean = false, kind: String = "episode") = ConnectPlaybackRequest(
        sessionId = "s-1",
        itemId = "i-1",
        mode = "local",
        sourceMode = "tv",
        content = ConnectContentRef(
            kind = kind,
            catalogId = "fixture:series-9",
            videoId = "fixture:series-9:s1e4",
            stationId = null,
            season = 1,
            episode = 4,
            title = "Episode 4",
            rawJson = "{}"
        ),
        descriptor = null,
        transferRef = null,
        positionMs = 0L,
        audioLanguage = null,
        captionsJson = null,
        isGuest = isGuest,
        nextRef = null
    )

    @Test
    fun `catchup never falls back to a live station or addon stream`() = runBlocking {
        val repository = FakeStreamRepository(cachedStream())
        assertNull(ConnectExactLookup(repository).resolve(localRequest(kind = "catchup")))
        assertEquals(0, repository.fullSearches)
    }

    private fun cachedStream(url: String? = "https://media.example.test/live/master.m3u8"): List<AddonStreams> {
        val headers = ProxyHeaders(
            request = mapOf("Authorization" to "Bearer host-secret", "User-Agent" to "RoosterTV"),
            response = null
        )
        val hints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = headers
        )
        val stream = Stream(
            name = "1080p",
            title = "Exact source",
            description = null,
            url = url,
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = hints,
            addonName = "House Addon",
            addonLogo = null
        )
        return listOf(AddonStreams("House Addon", null, listOf(stream)))
    }

    @Test
    fun `local exact lookup uses cached TV source and strips guest credentials`() = runBlocking {
        val repo = FakeStreamRepository(cachedStream())
        val lookup = ConnectExactLookup(repo)

        val member = lookup.resolve(localRequest(isGuest = false))
        assertNotNull(member)
        assertEquals("https://media.example.test/live/master.m3u8", member!!.url)
        assertEquals("series", member.contentType)
        assertEquals("fixture:series-9", member.contentId)
        assertEquals("Bearer host-secret", member.headers["Authorization"])
        assertEquals("RoosterTV", member.headers["User-Agent"])

        val guest = lookup.resolve(localRequest(isGuest = true))
        assertNotNull(guest)
        assertNull(guest!!.headers["Authorization"])
        assertEquals("RoosterTV", guest.headers["User-Agent"])
        assertEquals(0, repo.fullSearches)
    }

    @Test
    fun `local exact lookup returns no match instead of walking playlists`() = runBlocking {
        val emptyRepo = FakeStreamRepository(null)
        val empty = ConnectExactLookup(emptyRepo)
        assertNull(empty.resolve(localRequest()))
        assertEquals(0, emptyRepo.fullSearches)

        val live = ConnectExactLookup(FakeStreamRepository(cachedStream()))
        assertNull(live.resolve(localRequest(kind = "live")))

        val insecure = ConnectExactLookup(FakeStreamRepository(cachedStream("javascript:alert(1)")))
        assertNull(insecure.resolve(localRequest()))
    }

    @Test
    fun `remote command args map to idempotent player intents`() {
        assertEquals(ConnectCommandIntent.SetPaused(false), ConnectCommandRules.parse("setPlaying", """{"playing":true}"""))
        assertEquals(ConnectCommandIntent.SetPaused(true), ConnectCommandRules.parse("setPlaying", """{"playing":false}"""))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("setPlaying", """{}"""))

        assertEquals(ConnectCommandIntent.SeekTo(1_440_000L), ConnectCommandRules.parse("seekTo", """{"positionMs":1440000}"""))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("seekTo", """{"positionMs":-1}"""))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("seekTo", """{}"""))
        assertEquals(100_000L, ConnectCommandRules.seekTarget(120_000L, 100_000L))
        assertNull(ConnectCommandRules.seekTarget(-5L, 100_000L))

        assertEquals(ConnectCommandIntent.GoLive, ConnectCommandRules.parse("goLive", "{}"))
        assertEquals(ConnectCommandIntent.SetAudioTrack("a-2"), ConnectCommandRules.parse("setAudioTrack", """{"trackId":"a-2"}"""))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("setAudioTrack", "{}"))

        assertEquals(ConnectCommandIntent.SetSubtitleTrack("s-1"), ConnectCommandRules.parse("setSubtitleTrack", """{"trackId":"s-1"}"""))
        assertEquals(ConnectCommandIntent.SetSubtitleTrack(null), ConnectCommandRules.parse("setSubtitleTrack", """{"trackId":"off"}"""))
        assertEquals(ConnectCommandIntent.SetSubtitleTrack(null), ConnectCommandRules.parse("setSubtitleTrack", """{}"""))

        assertEquals(ConnectCommandIntent.ShowInfo(true), ConnectCommandRules.parse("showInfo", "{}"))
        assertEquals(ConnectCommandIntent.ShowInfo(false), ConnectCommandRules.parse("dismissInfo", "{}"))
        assertEquals(ConnectCommandIntent.CancelNext, ConnectCommandRules.parse("cancelNext", "{}"))
        assertEquals(ConnectCommandIntent.SetRate(1.5f), ConnectCommandRules.parse("setRate", """{"rate":1.5}"""))
        assertEquals(ConnectCommandIntent.SetRate(2.0f), ConnectCommandRules.parse("setRate", """{"rate":9}"""))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("setRate", "{}"))
        assertEquals(ConnectCommandIntent.Rejected, ConnectCommandRules.parse("setRate", """{"rate":0}"""))
        assertEquals(ConnectCommandIntent.Stop, ConnectCommandRules.parse("stop", "{}"))
        assertEquals(ConnectCommandIntent.Navigate("up"), ConnectCommandRules.parse("up", "{}"))
        assertEquals(ConnectCommandIntent.Skipped("unsupported"), ConnectCommandRules.parse("setQuality", "{}"))
        assertEquals(ConnectCommandIntent.Skipped("unsupported"), ConnectCommandRules.parse("slow", "{}"))
    }

    @Test
    fun `next offer requires confirmed episode near the end and local consent rules hold`() {
        assertFalse(ConnectNextRules.shouldOfferNext(false, true, false, 2_400_000L, 2_350_000L, false, false))
        assertFalse(ConnectNextRules.shouldOfferNext(true, false, false, 2_400_000L, 2_350_000L, false, false))
        assertFalse(ConnectNextRules.shouldOfferNext(true, true, false, 2_400_000L, 2_200_000L, false, false))
        assertTrue(ConnectNextRules.shouldOfferNext(true, true, false, 2_400_000L, 2_360_000L, false, false))
        assertFalse(ConnectNextRules.shouldOfferNext(true, true, false, 2_400_000L, 2_360_000L, true, false))
        assertFalse(ConnectNextRules.shouldOfferNext(true, true, false, 2_400_000L, 2_360_000L, false, true))
        assertFalse(ConnectNextRules.shouldOfferNext(true, true, true, 2_400_000L, 2_360_000L, false, false))
        assertFalse(ConnectNextRules.shouldOfferNext(true, true, false, 30_000L, 25_000L, false, false))

        assertTrue(ConnectNextRules.requiresLocalConsent("host", true))
        assertFalse(ConnectNextRules.requiresLocalConsent("phone", true))
        assertTrue(ConnectNextRules.requiresLocalConsent("host", false))
        assertFalse(ConnectNextRules.requiresLocalConsent("phone", false))
        assertFalse(ConnectNextRules.requiresLocalConsent("tv", false))
    }

    @Test
    fun `member local playback reports profile index and only members reach third-party trackers`() {
        assertTrue(ConnectOwnershipRules.shouldBindMemberProfile(isGuest = false, ownerKind = "member"))
        assertFalse(ConnectOwnershipRules.shouldBindMemberProfile(isGuest = true, ownerKind = "member"))
        assertFalse(ConnectOwnershipRules.shouldBindMemberProfile(isGuest = false, ownerKind = "guest"))

        assertEquals(2, ConnectOwnershipRules.eventProfileId(false, "member", 2))
        assertNull(ConnectOwnershipRules.eventProfileId(false, "member", 0))
        assertNull(ConnectOwnershipRules.eventProfileId(false, "member", null))
        assertNull(ConnectOwnershipRules.eventProfileId(true, "guest", 2))
        assertNull(ConnectOwnershipRules.eventProfileId(true, "member", 2))

        assertTrue(ConnectOwnershipRules.allowsThirdPartyTracking(isGuest = false))
        assertFalse(ConnectOwnershipRules.allowsThirdPartyTracking(isGuest = true))
        val event = ConnectPlaybackEvent(
            sessionId = "s-1", itemId = "i-1", state = "playing", event = "firstFrame",
            positionMs = 0L, durationMs = 1_000L, profileId = 2
        )
        assertEquals(2, event.profileId)
    }

    @Test
    fun `guest gate blocks host routes during and after a guest session`() {
        assertTrue(ConnectNextRules.shouldShowGuestGate(guestGate = true, guestSessionActive = false, onConnectPlayerRoute = true))
        assertTrue(ConnectNextRules.shouldShowGuestGate(guestGate = true, guestSessionActive = true, onConnectPlayerRoute = false))
        assertTrue(ConnectNextRules.shouldShowGuestGate(guestGate = false, guestSessionActive = true, onConnectPlayerRoute = false))
        assertFalse(ConnectNextRules.shouldShowGuestGate(guestGate = false, guestSessionActive = true, onConnectPlayerRoute = true))
        assertFalse(ConnectNextRules.shouldShowGuestGate(guestGate = false, guestSessionActive = false, onConnectPlayerRoute = false))
    }

    @Test
    fun `exact VOD identity uses only typed ids and filters episode and edition`() {
        val episode = ConnectContentRef(
            kind = "episode", catalogId = "tmdb:1234", videoId = "tt1234567:1:4",
            stationId = null, season = 1, episode = 4, title = "Episode 4", rawJson = "{}",
            edition = "1080p"
        )
        val identity = ConnectExactRules.contentIdentity(episode)
        assertNotNull(identity)
        assertEquals("series", identity!!.kind)
        assertEquals(1234, identity.tmdbId)
        assertEquals("tt1234567", identity.imdbId)
        assertEquals(1, identity.season)
        assertEquals(4, identity.episode)

        val candidate = ConnectVodCandidate(season = 1, episode = 4, editionText = "Provider 1080p H264", url = "https://media.example.test/a.m3u8")
        assertTrue(ConnectExactRules.matchesVodCandidate(candidate, identity))
        assertFalse(ConnectExactRules.matchesVodCandidate(candidate.copy(episode = 5), identity))
        assertFalse(ConnectExactRules.matchesVodCandidate(candidate.copy(season = 2), identity))
        assertFalse(ConnectExactRules.matchesVodCandidate(candidate.copy(editionText = "Provider 4K HDR"), identity))
        assertFalse(ConnectExactRules.matchesVodCandidate(candidate.copy(season = 1, episode = 4), identity.copy(edition = "4K")))

        val movie = ConnectContentRef(
            kind = "movie", catalogId = "fixture:free-text", videoId = "free-text-id",
            stationId = null, season = null, episode = null, title = "Some Movie", rawJson = "{}"
        )
        assertNull(ConnectExactRules.contentIdentity(movie))
        val missingEpisode = episode.copy(kind = "episode", season = null, episode = 4)
        assertNull(ConnectExactRules.contentIdentity(missingEpisode))

        val first = candidate.copy(url = "https://media.example.test/one.m3u8")
        val second = candidate.copy(url = "https://media.example.test/two.m3u8")
        assertNotNull(ConnectExactRules.chooseUniqueVodCandidate(listOf(first, first)))
        assertNull(ConnectExactRules.chooseUniqueVodCandidate(listOf(first, second)))
    }

    @Test
    fun `exact live lookup enforces stable key hidden locked adult and enabled playlist rules`() {
        fun allowed(
            requested: String = "key-1", base: String = "key-1",
            hiddenChannels: Set<String> = emptySet(), hiddenGroups: Set<String> = emptySet(),
            hiddenPlaylists: Set<String> = emptySet(), groupId: String = "g1", sourceId: String = "p1",
            locked: Boolean = false, adult: Boolean = false,
            playlistPresent: Boolean = true, playlistEnabled: Boolean = true
        ) = ConnectExactRules.isChannelAllowed(
            requested, base, hiddenChannels, hiddenGroups, hiddenPlaylists,
            groupId, sourceId, locked, adult, playlistPresent, playlistEnabled
        )

        assertTrue(allowed())
        assertTrue(allowed(playlistPresent = false))
        assertFalse(allowed(requested = ""))
        assertFalse(allowed(hiddenChannels = setOf("key-1")))
        assertFalse(allowed(base = "key-1", hiddenChannels = setOf("key-1")))
        assertFalse(allowed(hiddenGroups = setOf("g1")))
        assertFalse(allowed(hiddenPlaylists = setOf("p1")))
        assertFalse(allowed(locked = true))
        assertFalse(allowed(adult = true))
        assertFalse(allowed(playlistEnabled = false))
    }

    @Test
    fun `live recents only accept confirmed member live or catchup sessions for allowed channels`() {
        assertTrue(ConnectExactRules.shouldRecordLiveRecent(false, "member", "live", "channel-key", true, true))
        assertTrue(ConnectExactRules.shouldRecordLiveRecent(false, "member", "catchup", "channel-key", true, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(true, "member", "live", "channel-key", true, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(false, "guest", "live", "channel-key", true, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(false, "member", "movie", "channel-key", true, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(false, "member", "live", "", true, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(false, "member", "live", "channel-key", false, true))
        assertFalse(ConnectExactRules.shouldRecordLiveRecent(false, "member", "live", "channel-key", true, false))
    }

    @Test
    fun `station ids map to the wire pattern and still match the channel`() {
        assertEquals("pl_1_tvg_News_HD", ConnectExactRules.safeStationId("pl_1|tvg|News HD"))
        assertEquals("x-9", ConnectExactRules.safeStationId("__-9"))
        assertNull(ConnectExactRules.safeStationId("  |  "))
        val rawKey = "pl_1|tvg|Türkiye Haber"
        val safe = ConnectExactRules.safeStationId(rawKey)
        assertNotNull(safe)
        assertTrue(ConnectExactRules.matchesStationId(safe, rawKey, rawKey))
        assertTrue(ConnectExactRules.matchesStationId(rawKey, rawKey, rawKey))
        assertFalse(ConnectExactRules.matchesStationId(safe, "pl_2|tvg|Other", "pl_2|tvg|Other"))
        assertFalse(ConnectExactRules.matchesStationId("", rawKey, rawKey))
    }

    @Test
    fun `event validation bounds advertised track lists`() {
        val active = ConnectActiveSession(
            sessionId = "s1", itemId = "i1", mode = "handoff", sourceMode = "phone", title = "Episode 4",
            state = "opening", positionMs = 0L, durationMs = null, isGuest = false, watchConfirmed = false
        )
        val audio = (0 until 32).map { ConnectTrackItem("a-$it", label = "Track $it") }
        val ok = ConnectPlaybackEvent(
            sessionId = "s1", itemId = "i1", state = "playing", event = "firstFrame",
            positionMs = 10_000L, durationMs = 100_000L,
            trackRevision = 1, tracks = ConnectTrackSet(audio = audio, subtitles = emptyList())
        )
        assertTrue(ConnectEventValidation.shouldAcceptEvent(active, ok))
        val tooMany = ok.copy(tracks = ConnectTrackSet(audio = audio + ConnectTrackItem("a-32"), subtitles = emptyList()))
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, tooMany))
        val tooManySubtitles = ok.copy(
            tracks = ConnectTrackSet(audio = emptyList(), subtitles = (0 until 33).map { ConnectTrackItem("s-$it") })
        )
        assertFalse(ConnectEventValidation.shouldAcceptEvent(active, tooManySubtitles))
    }
}

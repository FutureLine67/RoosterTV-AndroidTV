package com.nuvio.tv.connect

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.livetv.data.AddonChannels
import com.nuvio.tv.livetv.data.LiveTvChannelStore
import com.nuvio.tv.livetv.data.LiveTvPreferences
import com.nuvio.tv.livetv.model.ChannelPlacement
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.livetv.ondemand.OnDemandRepository
import com.nuvio.tv.livetv.parental.ParentalControls
import com.nuvio.tv.livetv.stalker.StalkerGateway
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Typed exact identity for Connect's "Play using TV" lookup. No free-text query is accepted. */
data class ConnectContentIdentity(
    val kind: String,
    val tmdbId: Int?,
    val imdbId: String?,
    val season: Int?,
    val episode: Int?,
    val edition: String?
)

data class ConnectVodCandidate(
    val season: Int?,
    val episode: Int?,
    val editionText: String,
    val url: String
)

/** Pure exact-lookup and recent-eligibility rules, tested without Android or network services. */
object ConnectExactRules {
    private const val MAX_WIRE_ID = 96
    private val TMDB_ID = Regex("""(?i)^tmdb:(\d+)(?:$|[:/])""")
    private val IMDB_ID = Regex("""(?i)^(tt\d{7,10})(?:$|[:/\-])""")

    fun tmdbIdOf(value: String?): Int? {
        val match = TMDB_ID.find(value?.trim().orEmpty()) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
    }

    fun imdbIdOf(value: String?): String? {
        val match = IMDB_ID.find(value?.trim().orEmpty()) ?: return null
        return match.groupValues[1].lowercase()
    }

    fun contentIdentity(content: ConnectContentRef): ConnectContentIdentity? {
        val kind = when (content.kind.lowercase()) {
            "movie" -> "movie"
            "episode", "series" -> "series"
            else -> return null
        }
        val season = content.season
        val episode = content.episode
        if (kind == "series" && (season == null || episode == null)) return null
        if (kind == "movie" && (season != null || episode != null)) return null
        val ids = listOfNotNull(content.videoId, content.catalogId)
        val tmdbId = ids.firstNotNullOfOrNull(::tmdbIdOf)
        val imdbId = ids.firstNotNullOfOrNull(::imdbIdOf)
        if (tmdbId == null && imdbId == null) return null
        return ConnectContentIdentity(
            kind = kind,
            tmdbId = tmdbId,
            imdbId = imdbId,
            season = season,
            episode = episode,
            edition = content.edition?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    /** Filters an On Demand provider copy to the exact episode and requested edition. */
    fun matchesVodCandidate(candidate: ConnectVodCandidate, identity: ConnectContentIdentity): Boolean {
        if (identity.kind == "series") {
            if (candidate.season != identity.season || candidate.episode != identity.episode) return false
        } else if (candidate.season != null || candidate.episode != null) {
            return false
        }
        if (!identity.edition.isNullOrBlank()) {
            val wanted = identity.edition.lowercase().replace(Regex("\\s+"), " ").trim()
            val available = candidate.editionText.lowercase().replace(Regex("\\s+"), " ")
            if (!available.contains(wanted)) return false
        }
        return true
    }

    /** Multiple provider copies are ambiguous without a local chooser: fail closed. */
    fun chooseUniqueVodCandidate(candidates: List<ConnectVodCandidate>): ConnectVodCandidate? =
        candidates.distinctBy { it.url }.singleOrNull()

    fun isChannelAllowed(
        requestedKey: String,
        baseKey: String,
        hiddenChannels: Set<String>,
        hiddenGroups: Set<String>,
        hiddenPlaylists: Set<String>,
        groupId: String,
        sourceId: String,
        locked: Boolean,
        adult: Boolean,
        playlistPresent: Boolean,
        playlistEnabled: Boolean
    ): Boolean {
        if (requestedKey.isBlank() || baseKey.isBlank()) return false
        if (requestedKey in hiddenChannels || baseKey in hiddenChannels) return false
        if (groupId in hiddenGroups) return false
        if (sourceId in hiddenPlaylists) return false
        if (playlistPresent && !playlistEnabled) return false
        if (locked || adult) return false
        return true
    }

    /**
     * Maps any raw id to the Connect wire id pattern `^[A-Za-z0-9][A-Za-z0-9._:-]{0,95}$`.
     * The phone applies the same mapping to live channel keys, so the TV recomputes it here
     * to match a "Play using TV" request. Pure and deterministic.
     */
    fun safeStationId(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val mapped = buildString {
            var replaced = false
            for (char in value) {
                val ok = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                    char == '.' || char == '_' || char == ':' || char == '-'
                if (ok) {
                    append(char)
                    replaced = false
                } else if (!replaced) {
                    append('_')
                    replaced = true
                }
            }
        }.trimStart('_').take(MAX_WIRE_ID)
        if (mapped.isEmpty()) return null
        val first = mapped.first()
        val startsAlnum = first in 'A'..'Z' || first in 'a'..'z' || first in '0'..'9'
        return (if (startsAlnum) mapped else "x$mapped").take(MAX_WIRE_ID)
    }

    /** True when a wire station id names this channel (raw key or the phone's safe mapping of it). */
    fun matchesStationId(stationId: String?, channelKey: String, baseKey: String): Boolean {
        val wanted = stationId?.trim().orEmpty()
        if (wanted.isEmpty() || channelKey.isBlank()) return false
        if (wanted == channelKey || wanted == baseKey) return true
        val safeWanted = safeStationId(wanted) ?: return false
        return safeWanted == safeStationId(channelKey) || safeWanted == safeStationId(baseKey)
    }

    /** Member live/catch-up only, after confirmed playback, for a real channel in the TV lineup. */
    fun shouldRecordLiveRecent(
        isGuest: Boolean,
        ownerKind: String,
        kind: String,
        stationKey: String?,
        channelPresent: Boolean,
        channelAllowed: Boolean
    ): Boolean {
        if (isGuest || !ownerKind.equals("member", ignoreCase = true)) return false
        if (kind.lowercase() !in setOf("live", "catchup")) return false
        if (stationKey.isNullOrBlank() || !channelPresent || !channelAllowed) return false
        return true
    }
}

/**
 * Bounded exact lookup for "Play using TV".
 *
 * - Movies/episodes read the already indexed On Demand catalog by exact TMDB/IMDb identity and
 *   ask the provider only for that matched item's link.
 * - Live channels match one exact stable channel key in the TV's current allowed lineup and use
 *   the provider's own narrow link resolver (direct URL, add-on link, or Stalker prepare).
 *
 * It never starts a playlist import, walks a full playlist, or runs a broad title search.
 */
@Singleton
class ConnectExactResolver @Inject constructor(
    private val onDemand: OnDemandRepository,
    private val channelStore: LiveTvChannelStore,
    private val prefs: LiveTvPreferences,
    private val stalker: StalkerGateway,
    private val tmdb: TmdbService
) {
    suspend fun resolveVod(request: ConnectPlaybackRequest): ConnectResolvedSource? {
        val identity = ConnectExactRules.contentIdentity(request.content) ?: return null
        val tmdbId = identity.tmdbId ?: identity.imdbId?.let { imdbId ->
            runCatching {
                tmdb.imdbToTmdb(imdbId, if (identity.kind == "movie") "movie" else "tv")
            }.getOrNull()
        } ?: return null
        if (!runCatching { onDemand.contentReady() }.getOrDefault(false)) return null
        val sources = runCatching {
            onDemand.sourcesFor(
                type = identity.kind,
                tmdbId = tmdbId.toString(),
                title = "",
                year = null,
                season = identity.season,
                episode = identity.episode
            )
        }.getOrDefault(emptyList())
        if (sources.isEmpty()) return null
        val candidates = sources.mapNotNull { source ->
            val text = listOfNotNull(
                source.label, source.title, source.providerName, source.ext,
                source.tech?.quality, source.tech?.hdr, source.tech?.audioLanguageCode,
                source.tech?.videoCodec, source.episodeTag
            ).joinToString(" ")
            val candidate = ConnectVodCandidate(
                season = source.season,
                episode = source.episode,
                editionText = text,
                url = source.url.trim()
            )
            val exact = ConnectExactRules.matchesVodCandidate(candidate, identity) &&
                ConnectPolicy.isAllowedMediaUrl(candidate.url)
            if (!exact) null else source to candidate
        }
        val chosen = ConnectExactRules.chooseUniqueVodCandidate(candidates.map { it.second })
            ?: return null
        val source = candidates.first { it.second.url == chosen.url }.first
        val headers = sanitizeHeaders(source.headers, request.isGuest)
        val content = request.content
        return ConnectResolvedSource(
            url = chosen.url,
            headers = headers,
            label = source.label.take(120).takeIf { it.isNotBlank() },
            contentType = identity.kind,
            contentId = content.catalogId ?: content.videoId,
            videoId = content.videoId ?: content.catalogId ?: tmdbId.toString(),
            season = identity.season,
            episode = identity.episode
        )
    }

    suspend fun resolveLive(request: ConnectPlaybackRequest): ConnectResolvedSource? {
        if (!request.content.kind.equals("live", ignoreCase = true)) return null
        val stationId = request.content.stationId?.trim().orEmpty()
        if (stationId.isEmpty()) return null
        // The phone sends a wire-safe mapping of its channel key, so match raw, base or safe id.
        val channel = channelStore.displayChannels.value.firstOrNull {
            ConnectExactRules.matchesStationId(stationId, it.key, ChannelPlacement.baseKeyOf(it.key))
        } ?: return null
        val baseKey = ChannelPlacement.baseKeyOf(channel.key)
        val user = prefs.userState.first()
        val settings = prefs.settings.first()
        val playlists = prefs.currentPlaylists()
        val playlist = playlists.firstOrNull { it.id == channel.sourceId }
        val allowed = ConnectExactRules.isChannelAllowed(
            requestedKey = channel.key,
            baseKey = baseKey,
            hiddenChannels = user.hiddenChannels,
            hiddenGroups = user.hiddenGroups,
            hiddenPlaylists = user.hiddenPlaylists,
            groupId = channel.groupId,
            sourceId = channel.sourceId,
            locked = ParentalControls.isLocked(channel.groupId, channel.group, settings, user.lockedGroups),
            adult = ParentalControls.isAdult(channel.group) || ParentalControls.isAdult(channel.name),
            playlistPresent = playlist != null,
            playlistEnabled = playlist?.enabled ?: true
        )
        if (!allowed) return null
        if (channel.drm != null) return null
        val resolved = resolveLiveMedia(channel, request.isGuest) ?: return null
        return ConnectResolvedSource(
            url = resolved.first,
            headers = resolved.second,
            label = channel.name.take(120).takeIf { it.isNotBlank() },
            contentType = "live",
            contentId = channel.key,
            videoId = channel.key,
            season = null,
            episode = null
        )
    }

    private suspend fun resolveLiveMedia(
        channel: LiveChannel,
        isGuest: Boolean
    ): Pair<String, Map<String, String>>? {
        val raw: Pair<String, Map<String, String>> = when {
            channel.stalkerRef != null -> runCatching {
                stalker.prepare(channel, probeMimeType = false)
            }.getOrNull()?.let { it.url to it.headers } ?: return null
            AddonChannels.isRef(channel.url) -> runCatching {
                AddonChannels.pick(channel, 0)
            }.getOrNull()?.let { it.url to it.headers } ?: return null
            else -> channel.url to channel.headers
        }
        val url = raw.first.trim()
        if (!ConnectPolicy.isAllowedMediaUrl(url)) return null
        return url to sanitizeHeaders(raw.second, isGuest)
    }

    private fun sanitizeHeaders(headers: Map<String, String>, isGuest: Boolean): Map<String, String> =
        buildMap {
            headers.forEach { (key, value) ->
                if (
                    ConnectPolicy.isAllowedMediaHeader(key, isGuest) &&
                    value.isNotBlank() &&
                    value.length <= 2048 &&
                    value.none { it.code < 0x20 }
                ) {
                    put(key, value)
                }
            }
        }
}

/**
 * Records a same-account live/catch-up recent only after the receiver confirms first frame.
 * Guest and anonymous sessions never write host live preferences.
 */
@Singleton
class ConnectLiveRecents @Inject constructor(
    private val prefs: LiveTvPreferences,
    private val channelStore: LiveTvChannelStore
) {
    private val recorded = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 64
    }

    suspend fun recordConfirmed(session: ConnectActiveSession) {
        val kind = session.contentKind.orEmpty().lowercase()
        val stationId = session.stationKey?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val channel = channelStore.displayChannels.value.firstOrNull {
            ConnectExactRules.matchesStationId(stationId, it.key, ChannelPlacement.baseKeyOf(it.key))
        } ?: return
        val baseKey = ChannelPlacement.baseKeyOf(channel.key)
        var allowed = false
        if (channel != null) {
            allowed = runCatching {
                val user = prefs.userState.first()
                val settings = prefs.settings.first()
                val playlist = prefs.currentPlaylists().firstOrNull { it.id == channel.sourceId }
                ConnectExactRules.isChannelAllowed(
                    requestedKey = baseKey,
                    baseKey = baseKey,
                    hiddenChannels = user.hiddenChannels,
                    hiddenGroups = user.hiddenGroups,
                    hiddenPlaylists = user.hiddenPlaylists,
                    groupId = channel.groupId,
                    sourceId = channel.sourceId,
                    locked = ParentalControls.isLocked(channel.groupId, channel.group, settings, user.lockedGroups),
                    adult = ParentalControls.isAdult(channel.group) || ParentalControls.isAdult(channel.name),
                    playlistPresent = playlist != null,
                    playlistEnabled = playlist?.enabled ?: true
                )
            }.getOrDefault(false)
        }
        val eligible = ConnectExactRules.shouldRecordLiveRecent(
            isGuest = session.isGuest,
            ownerKind = if (session.isGuest) "guest" else "member",
            kind = kind,
            stationKey = baseKey,
            channelPresent = channel != null,
            channelAllowed = allowed
        )
        if (!eligible) return
        val key = "${session.sessionId}:${session.itemId}"
        synchronized(recorded) {
            if (recorded.containsKey(key)) return
            recorded[key] = true
        }
        val ownerProfile = session.profileId?.takeIf { it > 0 }
        val ok = runCatching {
            prefs.recordWatched(baseKey, addToRecent = true, profileId = ownerProfile)
        }.isSuccess
        if (!ok) synchronized(recorded) { recorded.remove(key) }
    }
}

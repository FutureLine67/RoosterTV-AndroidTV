package com.nuvio.tv.connect

/**
 * Playback boundary for the Connect receiver.
 *
 * The player host that owns the decoder registers a sink. Handoff requests already contain a
 * validated direct media descriptor; they must open without a TV playlist, guide or source search.
 * The implementation keeps no Activity, surface or NavController in the coordinator.
 */
interface ConnectPlaybackSink {
    /** Open one committed item. Return "applied" once the player accepted it, or "rejected". */
    suspend fun openItem(request: ConnectPlaybackRequest): String

    /** Apply a playback, track, seek or navigation command. Return "applied", "rejected" or "skipped". */
    suspend fun applyCommand(command: ConnectCommand): String

    /** Local player closed or failed; the coordinator settles the session and watch boundary. */
    fun onSessionClosed(reason: String) {}
}

/** Optional observer for UI state changes from the sink (first frame, pause, seek settle, end). */
interface ConnectPlaybackReporter {
    fun report(event: ConnectPlaybackEvent)
    fun endPlayback(sessionId: String, itemId: String, reason: String, positionMs: Long, durationMs: Long?, state: String)
}

/** Pure Up Next and guest-gate rules for the Android TV receiver. */
object ConnectNextRules {
    const val OFFER_BEFORE_END_MS = 60_000L
    const val COUNTDOWN_MS = 10_000L
    const val MIN_NEXT_DURATION_MS = 60_000L

    /** Offer the prepared next item only after confirmed playback and near the end. */
    fun shouldOfferNext(
        hasNext: Boolean,
        watchConfirmed: Boolean,
        isLive: Boolean,
        durationMs: Long?,
        positionMs: Long,
        alreadyOffered: Boolean,
        dismissed: Boolean
    ): Boolean {
        if (!hasNext || !watchConfirmed || isLive) return false
        if (alreadyOffered || dismissed) return false
        if (durationMs == null || durationMs < MIN_NEXT_DURATION_MS) return false
        val remaining = durationMs - positionMs.coerceAtLeast(0L)
        return remaining in 0..OFFER_BEFORE_END_MS
    }

    /** Guest use of TV sources needs fresh local approval for each successor. */
    fun requiresLocalConsent(sourceMode: String, isGuest: Boolean): Boolean =
        sourceMode.equals("host", ignoreCase = true) || (isGuest && !sourceMode.equals("phone", ignoreCase = true))

    /**
     * A guest inside its playback route may see the Connect player. Every other route, and every
     * host screen while the guest gate is set, is blocked by the neutral gate.
     */
    fun shouldShowGuestGate(
        guestGate: Boolean,
        guestSessionActive: Boolean,
        onConnectPlayerRoute: Boolean
    ): Boolean {
        if (guestSessionActive) return !onConnectPlayerRoute
        return guestGate
    }
}

/** Ownership rules shared by profile binding, telemetry and third-party trackers. */
object ConnectOwnershipRules {
    fun shouldBindMemberProfile(isGuest: Boolean, ownerKind: String): Boolean =
        !isGuest && ownerKind.equals("member", ignoreCase = true)

    /** Only same-account member playback carries a TV profile index. Guests never send one. */
    fun eventProfileId(isGuest: Boolean, ownerKind: String, effectiveProfileId: Int?): Int? =
        if (shouldBindMemberProfile(isGuest, ownerKind)) effectiveProfileId?.takeIf { it > 0 } else null

    /** Third-party trackers receive same-account member playback only. Guests stay isolated. */
    fun allowsThirdPartyTracking(isGuest: Boolean): Boolean = !isGuest
}

object ConnectEventValidation {
    fun shouldAcceptEvent(activeSession: ConnectActiveSession?, event: ConnectPlaybackEvent): Boolean {
        val session = activeSession ?: return false
        if (event.sessionId != session.sessionId || event.itemId != session.itemId) return false
        if (event.event !in setOf(
                "ready", "buffering", "firstFrame", "playing", "paused", "seekSettled", "trackChanged",
                "nextOffered", "nextDismissed", "advance", "ended", "stopped", "error"
            )) return false
        if (event.event == "firstFrame" && event.state != "playing") return false
        if (event.positionMs < 0L) return false
        if (event.durationMs != null && event.durationMs < 0L) return false
        if (event.tracks != null && (event.tracks.audio.size > 32 || event.tracks.subtitles.size > 32)) return false
        return true
    }
}

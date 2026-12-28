package com.nuvio.tv.connect

import java.security.MessageDigest
import java.security.SecureRandom

/** Pure, testable rules for the Rooster TV Connect v1 receiver contract. */
object ConnectPolicy {
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_BASE_URL = "https://api.roostertv.app"
    const val BASE_PATH = "/api/connect/v1"

    const val PAIR_CODE_TTL_MS = 120_000L
    const val LONG_POLL_MS = 20_000L
    const val STALE_MS = 30_000L
    const val OFFLINE_MS = 60_000L
    const val LEASE_MS = 45_000L
    const val LEASE_RENEW_MS = 15_000L
    const val DECISION_MS = 30_000L
    const val PENDING_TOTAL_MS = 120_000L
    const val NAV_COMMAND_MS = 2_000L
    const val TRANSPORT_COMMAND_MS = 5_000L
    const val SEEK_COMMAND_MS = 10_000L
    const val MAX_QUEUED_COMMANDS = 32
    const val MAX_COMMANDS_PER_RESPONSE = 16
    const val PROMPT_ARM_DELAY_MS = 450L

    val NAVIGATION_ACTIONS = setOf("up", "down", "left", "right", "select", "back", "appHome")
    val PLAYBACK_ACTIONS = setOf(
        "setPlaying", "seekTo", "goLive", "setAudioTrack", "setSubtitleTrack", "stop",
        "showInfo", "dismissInfo", "cancelNext", "slow", "setQuality", "setRate"
    )
    val SUPPORTED_ACTIONS = NAVIGATION_ACTIONS + PLAYBACK_ACTIONS
    val APPROVAL_PURPOSES = setOf("hostSource", "replacePlayback", "profileUnlock", "transferControl")

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    fun secureId(prefix: String, length: Int = 24, random: SecureRandom = SecureRandom()): String {
        val builder = StringBuilder(prefix.length + 1 + length)
        if (prefix.isNotEmpty()) builder.append(prefix).append('_')
        repeat(length) { builder.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return builder.toString()
    }

    fun newRequestId(prefix: String = "rq"): String = secureId(prefix, 20)
    fun newCommandId(): String = secureId("cmd", 16)

    fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Canonical digest for idempotency checks and receipt validation. */
    fun canonicalDigest(route: String, canonicalBody: String): String =
        sha256Hex("$route\n${canonicalBody.trim()}")

    /** Returns the eight digits without spaces, or null when the input is not a complete code. */
    fun normalizePairCode(input: String): String? {
        val digits = input.filter { !it.isWhitespace() && it != '-' }
        return digits.takeIf { it.length == 8 && it.all(Char::isDigit) }
    }

    fun groupPairCode(code: String): List<String> {
        val clean = code.filter(Char::isDigit)
        if (clean.length != 8) return emptyList()
        return listOf(clean.substring(0, 4), clean.substring(4, 8))
    }

    fun formatPairCode(code: String): String = groupPairCode(code).joinToString(" ")

    /** Pairing countdown never goes below zero and uses only server time differences. */
    fun remainingMs(expiresAtMs: Long, serverNowMs: Long): Long =
        (expiresAtMs - serverNowMs).coerceAtLeast(0L)

    /** A receiver token is valid only for the generation that issued it. */
    fun generationMatches(currentGeneration: String?, tokenGeneration: String?): Boolean =
        !currentGeneration.isNullOrBlank() && !tokenGeneration.isNullOrBlank() && currentGeneration == tokenGeneration

    /** Reject any callback, command or event stamped with a retired generation. */
    fun isStaleGeneration(activeGeneration: String?, eventGeneration: String?): Boolean =
        activeGeneration == null || eventGeneration == null || activeGeneration != eventGeneration

    fun isStaleItem(expectedSessionId: String?, expectedItemId: String?, sessionId: String?, itemId: String?): Boolean {
        if (expectedSessionId != null && expectedSessionId != sessionId) return true
        if (expectedItemId != null && expectedItemId != itemId) return true
        return false
    }

    /** Guest gate persists until a local profile selection. It blocks automatic host restore. */
    fun blocksHostRestore(guestGate: Boolean, isGuestSessionActive: Boolean): Boolean =
        guestGate || isGuestSessionActive

    fun canApplyCommand(action: String, isGuest: Boolean, capabilities: ConnectCapabilities): Boolean {
        if (action !in SUPPORTED_ACTIONS) return false
        if (isGuest && action in NAVIGATION_ACTIONS) return false
        if (action in NAVIGATION_ACTIONS) {
            return capabilities.navigation.isEmpty() || action in capabilities.navigation
        }
        return capabilities.actions.isEmpty() || action in capabilities.actions
    }

    fun commandLifetimeMs(action: String): Long = when (action) {
        in NAVIGATION_ACTIONS -> NAV_COMMAND_MS
        "seekTo" -> SEEK_COMMAND_MS
        else -> TRANSPORT_COMMAND_MS
    }

    fun commandExpired(expiresAtMs: Long, serverNowMs: Long): Boolean = expiresAtMs <= serverNowMs

    /** Clamp an absolute seek to the timeline the engine reported; unknown duration keeps it non-negative. */
    fun clampSeek(positionMs: Long, durationMs: Long?): Long {
        if (positionMs < 0L) return 0L
        if (durationMs != null && durationMs > 0L) return positionMs.coerceAtMost(durationMs)
        return positionMs
    }

    fun relativeSeek(basePositionMs: Long, deltaMs: Long, durationMs: Long?): Long =
        clampSeek(basePositionMs + deltaMs, durationMs)

    fun validateAcknowledgement(cursor: Int, lastCursor: Int, nextSeq: Int): AckCheck {
        if (cursor < lastCursor) return AckCheck.Rejected("Cursor moved backwards.")
        if (cursor >= nextSeq) return AckCheck.Rejected("Cursor is ahead of the oldest pending sequence.")
        return AckCheck.Ok
    }

    fun orderedAckResults(cursor: Int, knownSeqs: Map<String, Int>, results: Map<String, String>): List<String>? {
        val delivered = results.keys.sortedBy { knownSeqs[it] ?: Int.MAX_VALUE }
        if (delivered.any { (knownSeqs[it] ?: Int.MAX_VALUE) > cursor }) return null
        return delivered
    }

    /**
     * A prompt decision is accepted only for the active prompt, the exact pending id/purpose/nonce,
     * the current occupancy revision and an explicit local TV input.
     */
    fun validateDecisionInput(
        prompt: ConnectPrompt?,
        pendingId: String,
        purpose: String,
        promptNonce: String,
        occupancyRevision: Long,
        localInputFresh: Boolean,
        activeGeneration: String?,
        receiverGeneration: String?
    ): DecisionCheck {
        if (!localInputFresh) return DecisionCheck.RemoteOrStaleInput
        if (isStaleGeneration(activeGeneration, receiverGeneration)) return DecisionCheck.StaleGeneration
        if (prompt == null) return DecisionCheck.NoActivePrompt
        if (prompt.pendingId != pendingId || prompt.purpose != purpose) return DecisionCheck.WrongPrompt
        if (prompt.promptNonce != promptNonce) return DecisionCheck.WrongNonce
        if (prompt.occupancyRevision != occupancyRevision) return DecisionCheck.StaleOccupancy
        if (purpose !in APPROVAL_PURPOSES) return DecisionCheck.WrongPrompt
        return DecisionCheck.Ok
    }

    /** Media URLs never carry credentials and must use HTTPS. */
    fun isAllowedMediaUrl(url: String?): Boolean {
        val value = url?.trim().orEmpty()
        if (!value.startsWith("https://", ignoreCase = true)) return false
        if (value.any { it.isWhitespace() || it.code < 0x20 }) return false
        val authority = value.substringAfter("https://").substringBefore('/')
        if (authority.contains('@')) return false
        return authority.isNotBlank()
    }

    fun isAllowedMediaHeader(name: String, isGuest: Boolean): Boolean {
        val lower = name.trim().lowercase()
        if (lower.isEmpty()) return false
        if (lower == "host" || lower == "cookie" || lower == "set-cookie") return false
        if (isGuest && (lower == "authorization" || lower == "proxy-authorization")) return false
        return true
    }

    /** Backoff in milliseconds: 1, 2, 4, 8, 16, 30 seconds, with optional bounded jitter. */
    fun backoffMs(attempt: Int, jitterFraction: Double = 0.0): Long {
        val base = when (attempt.coerceAtLeast(0)) {
            0 -> 1_000L
            1 -> 2_000L
            2 -> 4_000L
            3 -> 8_000L
            4 -> 16_000L
            else -> 30_000L
        }
        val jitter = jitterFraction.coerceIn(0.0, 0.5) * base
        return base + (jitter * (attempt % 3 - 1)).toLong()
    }

    fun redactToken(token: String?): String {
        val value = token?.trim().orEmpty()
        if (value.isEmpty()) return ""
        return "${value.take(4)}…"
    }

    fun connectionStatusLabel(presence: ConnectPresence): String = when (presence) {
        ConnectPresence.READY -> "Ready to play"
        ConnectPresence.CONNECTING -> "Connecting…"
        ConnectPresence.STALE -> "Connection is stale"
        ConnectPresence.OFFLINE -> "Offline"
        ConnectPresence.BACKGROUND -> "Unavailable in background"
        ConnectPresence.ERROR -> "Could not reach the service"
    }
}

sealed interface AckCheck {
    data object Ok : AckCheck
    data class Rejected(val reason: String) : AckCheck
}

sealed interface DecisionCheck {
    data object Ok : DecisionCheck
    data object RemoteOrStaleInput : DecisionCheck
    data object StaleGeneration : DecisionCheck
    data object NoActivePrompt : DecisionCheck
    data object WrongPrompt : DecisionCheck
    data object WrongNonce : DecisionCheck
    data object StaleOccupancy : DecisionCheck
}

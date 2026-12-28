package com.nuvio.tv.connect

enum class ConnectPresence { READY, CONNECTING, STALE, OFFLINE, BACKGROUND, ERROR }

data class ConnectCapabilities(
    val actions: List<String> = ConnectPolicy.PLAYBACK_ACTIONS.toList(),
    val navigation: List<String> = ConnectPolicy.NAVIGATION_ACTIONS.toList(),
    val platform: String = "android",
    val product: String = "androidtv",
    val edition: String = "full"
)

data class ConnectReceiverRegistration(
    val receiverId: String,
    val generation: String,
    val receiverToken: String,
    val expiresAtMs: Long,
    val guestGate: Boolean,
    val ownerId: String?
)

data class ConnectChallenge(
    val challengeId: String,
    val code: String,
    val qrHandle: String?,
    val expiresAtMs: Long,
    val ttlMs: Long,
    val issuedAtServerMs: Long,
    /** Local monotonic deadline of the code. Keeps the countdown right when the screen is re-entered. */
    val localExpiresAtElapsedMs: Long = 0L
) {
    val codeGroups: List<String> get() = ConnectPolicy.groupPairCode(code)
    val qrPayload: String? get() = qrHandle?.let { "roostertv://connect/pair?challenge=$challengeId&handle=$it" }
}

data class ConnectPrompt(
    val promptId: String,
    val pendingId: String,
    val purpose: String,
    val promptNonce: String,
    val expiresAtMs: Long,
    val occupancyRevision: Long,
    val title: String?,
    val subtitle: String?,
    val profileId: Int? = null,
    val scope: String?,
    val historyDestination: String?,
    val requesterKind: String?,
    val requesterLabel: String?,
    val hasCurrentPlayback: Boolean
) {
    val purposeLabel: String
        get() = when (purpose) {
            "hostSource" -> "Allow this guest to use your TV source for this item?"
            "replacePlayback" -> "Replace what’s playing?"
            "profileUnlock" -> "Unlock this profile on the TV"
            "transferControl" -> "Give TV control to this phone?"
            else -> "Approve this request?"
        }
}

data class ConnectCommand(
    val seq: Int,
    val commandId: String,
    val action: String,
    val argsJson: String,
    val expectedSessionId: String?,
    val expectedItemId: String?,
    val expiresAtMs: Long
)

data class ConnectInboxResult(
    val commands: List<ConnectCommand>,
    val prompts: List<ConnectPrompt>,
    val cursor: Int,
    val stateRevision: Long,
    val unchanged: Boolean,
    val serverTimeMs: Long,
    /** Devices the TV shows as connected; null when the response has no device list. */
    val devices: List<ConnectDeviceEntry>? = null
)

data class ConnectDescriptor(
    val mediaAccessId: String,
    val kind: String,
    val url: String,
    val headers: Map<String, String>,
    val expiresAtMs: Long,
    val refreshAfterMs: Long
)

data class ConnectActiveSession(
    val sessionId: String,
    val itemId: String,
    val mode: String,
    val sourceMode: String,
    val title: String,
    val state: String,
    val positionMs: Long,
    val durationMs: Long?,
    val isGuest: Boolean,
    val watchConfirmed: Boolean,
    val profileId: Int? = null,
    val autoplaySuspended: Boolean = false,
    val nextRef: String? = null,
    val nextContentJson: String? = null,
    val nextPreviewTitle: String? = null,
    val nextPreviewArtworkUrl: String? = null,
    val contentKind: String? = null,
    val artworkUrl: String? = null,
    val stationKey: String? = null
)

data class ConnectDeviceEntry(
    val receiverId: String,
    val name: String,
    val platform: String,
    val presence: String,
    val status: String
)

data class ConnectApprovalState(
    val prompt: ConnectPrompt? = null,
    val promptShownAtMs: Long = 0L,
    val armedAtMs: Long = 0L
)

data class ConnectUiState(
    val presence: ConnectPresence = ConnectPresence.OFFLINE,
    val receiverName: String = "Living Room TV",
    val receiverId: String? = null,
    val generation: String? = null,
    val accountConnected: Boolean = false,
    val guestGate: Boolean = false,
    val guestName: String? = null,
    val guestPairingActive: Boolean = false,
    val challenge: ConnectChallenge? = null,
    val prompt: ConnectPrompt? = null,
    val promptArmed: Boolean = false,
    val activeSession: ConnectActiveSession? = null,
    val pendingHandoffTitle: String? = null,
    val connectedDevices: List<ConnectDeviceEntry> = emptyList(),
    val lastError: String? = null,
    val updateRequired: Boolean = false
)

data class ConnectContentRef(
    val kind: String,
    val catalogId: String?,
    val videoId: String?,
    val stationId: String?,
    val season: Int?,
    val episode: Int?,
    val title: String?,
    val rawJson: String,
    val edition: String? = null
)

data class ConnectPlaybackRequest(
    val sessionId: String,
    val itemId: String,
    val mode: String,
    val sourceMode: String,
    val content: ConnectContentRef,
    val descriptor: ConnectDescriptor?,
    val transferRef: String?,
    val positionMs: Long,
    val audioLanguage: String?,
    val captionsJson: String?,
    val isGuest: Boolean,
    val nextRef: String?,
    val nextContentJson: String? = null,
    val nextPreviewTitle: String? = null,
    val previewTitle: String? = null,
    val ownerKind: String = if (isGuest) "guest" else "member",
    val profileId: Int? = null
)

data class ConnectNextMeta(
    val sessionId: String,
    val itemId: String,
    val ref: String,
    val contentJson: String?,
    val previewTitle: String? = null
)

data class ConnectNextOffer(
    val sessionId: String,
    val itemId: String,
    val title: String,
    val countdownSec: Int,
    val requiresLocalConsent: Boolean
)

data class ConnectPlaybackEvent(
    val sessionId: String,
    val itemId: String,
    val state: String,
    val event: String,
    val positionMs: Long,
    val durationMs: Long?,
    val appliedCommandId: String? = null,
    val audioTrackId: String? = null,
    val subtitleTrackId: String? = null,
    val seekable: Boolean? = null,
    val trackRevision: Int? = null,
    val tracks: ConnectTrackSet? = null,
    val profileId: Int? = null
)

data class ConnectTrackItem(
    val id: String,
    val label: String? = null,
    val language: String? = null,
    val selected: Boolean = false
)

data class ConnectTrackSet(
    val audio: List<ConnectTrackItem> = emptyList(),
    val subtitles: List<ConnectTrackItem> = emptyList()
)

class ConnectApiException(
    val code: String,
    override val message: String,
    val httpStatus: Int,
    val retryable: Boolean = false,
    val retryAfterMs: Long? = null,
    val operationId: String? = null
) : Exception(message) {
    val updateRequired: Boolean get() = code == "UPDATE_REQUIRED"
    val authLost: Boolean get() = code == "AUTH_REQUIRED"
}

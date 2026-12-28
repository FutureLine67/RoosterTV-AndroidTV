package com.nuvio.tv.connect

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.domain.model.AuthState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "RoosterConnect"
private const val FOREGROUND_RESYNC_MS = 15_000L

/**
 * Process-scoped Connect receiver coordinator.
 *
 * Owns the receiver identity, one long-poll loop, prompt state and command ordering. Holds no
 * Activity, surface or NavController. The active player host registers a [ConnectPlaybackSink].
 */
@Singleton
class ConnectCoordinator @Inject constructor(
    @ApplicationContext context: Context,
    private val authManager: AuthManager,
    okHttpClient: OkHttpClient,
    private val playbackSink: ConnectPlaybackSinkImpl,
    private val liveRecents: ConnectLiveRecents,
    private val exactLookup: ConnectExactLookup
) : ConnectPlaybackReporter {
    private val store = ConnectIdentityStore(context)
    private val api = ConnectApi(
        okHttpClient,
        BuildConfig.CONNECT_BASE_URL.ifBlank { ConnectPolicy.DEFAULT_BASE_URL + ConnectPolicy.BASE_PATH }
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sinks = CopyOnWriteArrayList<ConnectPlaybackSink>()
    private val eventMutex = Mutex()
    private val advanceMutex = Mutex()
    private var promptArmJob: Job? = null
    private val handledCommands = LinkedHashMap<String, JSONObject>()
    private val handledCommandsLock = Any()

    init {
        registerPlaybackSink(playbackSink)
    }

    private val _state = MutableStateFlow(
        ConnectUiState(
            receiverName = deviceName(),
            guestGate = store.loadRegistration()?.guestGate == true
        )
    )
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

    @Volatile private var foreground = false
    private var loopJob: Job? = null
    private val capabilities = ConnectCapabilities()
    private val heartbeatMutex = Mutex()
    private val localPlaybackMutex = Mutex()
    private var localPlaybackPublisherId: String? = null
    @Volatile private var localPlaybackTarget: Pair<String, String>? = null
    @Volatile private var foregroundPushedAtElapsedMs = 0L
    @Volatile private var foregroundPushedValue: Boolean? = null

    // ---- Lifecycle -------------------------------------------------------

    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (active) {
            _state.update { it.copy(presence = ConnectPresence.CONNECTING, lastError = null) }
            // Tell the service the TV is in front again; a stored registration is reused here,
            // so without this the service still sees the TV as backgrounded and refuses pairing.
            launchForegroundPush()
            startLoop()
        } else {
            stopLoop()
            _state.update { it.copy(presence = ConnectPresence.BACKGROUND) }
            launchForegroundPush()
        }
    }

    private fun launchForegroundPush() {
        scope.launch { pushForeground() }
    }

    fun retry() {
        if (!foreground) return
        _state.update { it.copy(presence = ConnectPresence.CONNECTING, lastError = null, updateRequired = false) }
        startLoop()
    }

    fun registerPlaybackSink(sink: ConnectPlaybackSink) {
        if (!sinks.contains(sink)) sinks.add(sink)
    }

    fun unregisterPlaybackSink(sink: ConnectPlaybackSink) {
        sinks.remove(sink)
    }

    /** Publishes status for a player started from the TV's own menus. This never writes history. */
    suspend fun publishLocalPlayback(publisherId: String, playback: JSONObject?) = localPlaybackMutex.withLock {
        if (playback == null && localPlaybackPublisherId != publisherId) return@withLock
        val registration = store.loadRegistration() ?: return@withLock
        if (registration.ownerId == null || registration.expiresAtMs <= System.currentTimeMillis()) return@withLock
        if (playback != null && (_state.value.guestGate || _state.value.activeSession != null)) return@withLock
        try {
            api.post(
                "receivers/local-playback", registration.receiverToken,
                JSONObject()
                    .put("v", ConnectPolicy.PROTOCOL_VERSION)
                    .put("requestId", ConnectPolicy.newRequestId("local"))
                    .put("receiverId", registration.receiverId)
                    .put("generation", registration.generation)
                    .put("playback", playback ?: JSONObject.NULL)
            )
            localPlaybackPublisherId = if (playback == null) null else publisherId
            localPlaybackTarget = playback?.let {
                it.optString("sessionId") to it.optString("itemId")
            }
        } catch (_: Exception) {
            // The player keeps running if status sharing is temporarily unavailable.
        }
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch { runReceiverLoop() }
    }

    private fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
    }

    private fun deviceName(): String {
        val model = Build.MODEL.orEmpty().filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim()
        return (model.ifBlank { "Android TV" }).take(48)
    }

    // ---- Receiver loop ---------------------------------------------------

    private suspend fun runReceiverLoop() {
        var attempt = 0
        while (scope.isActive && foreground) {
            try {
                val registration = ensureRegistration()
                _state.update {
                    it.copy(
                        presence = ConnectPresence.READY,
                        receiverId = registration.receiverId,
                        generation = registration.generation,
                        guestGate = registration.guestGate,
                        accountConnected = authManager.isAuthenticated,
                        lastError = null,
                        updateRequired = false
                    )
                }
                // Re-assert the foreground flag while the loop runs. A heartbeat lost on a
                // flaky network or a fast pause/resume would otherwise leave the service
                // thinking the TV is in the background, which blocks pairing and phone control.
                val stalePush = foregroundPushedValue != true ||
                    SystemClock.elapsedRealtime() - foregroundPushedAtElapsedMs >= FOREGROUND_RESYNC_MS
                if (foreground && stalePush) pushForeground()
                val body = JSONObject()
                    .put("v", ConnectPolicy.PROTOCOL_VERSION)
                    .put("receiverId", registration.receiverId)
                    .put("generation", registration.generation)
                    .put("cursor", store.loadCursor())
                    .put("waitMs", ConnectPolicy.LONG_POLL_MS)
                val response = api.post("inbox/wait", registration.receiverToken, body)
                attempt = 0
                val inbox = parseInbox(response.result, response.serverTimeMs)
                updatePrompt(inbox.prompts)
                inbox.devices?.let { devices ->
                    val previous = _state.value
                    val knownGuests = previous.connectedDevices
                        .filter { it.platform == "guest" }
                        .map { it.receiverId }
                        .toSet()
                    val guestJoined = devices.any { it.platform == "guest" && it.receiverId !in knownGuests }
                    if (previous.connectedDevices != devices || (guestJoined && previous.challenge != null)) {
                        _state.update { current ->
                            current.copy(
                                connectedDevices = devices,
                                // A guest code is single-use; once a guest is connected it is dead.
                                challenge = if (guestJoined) null else current.challenge,
                                guestPairingActive = if (guestJoined) false else current.guestPairingActive
                            )
                        }
                    }
                }
                _state.value.activeSession?.let { active -> resyncActiveSession(registration, active.sessionId, active.itemId) }
                if (inbox.commands.isNotEmpty()) {
                    handleCommands(registration, inbox)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ConnectApiException) {
                if (error.code == "OCCUPIED") {
                    // A long poll cancelled by a quick move to the background can stay active on
                    // the service for a moment. Wait quietly for it to end; show no error.
                    delay((error.retryAfterMs ?: 1_000L).coerceIn(250L, 2_500L))
                } else {
                    handleLoopError(error)
                    if (error.updateRequired) {
                        _state.update { it.copy(updateRequired = true, presence = ConnectPresence.ERROR) }
                    }
                    if (error.authLost || error.code == "STALE_STATE") store.clearRegistration()
                    delay(error.retryAfterMs?.coerceAtLeast(500L) ?: ConnectPolicy.backoffMs(attempt++, 0.2))
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(presence = ConnectPresence.ERROR, lastError = "The TV could not reach the service. Retrying…")
                }
                delay(ConnectPolicy.backoffMs(attempt++, 0.2))
            }
        }
    }

    private fun handleLoopError(error: ConnectApiException) {
        val presence = when (error.code) {
            "AUTH_REQUIRED", "STALE_STATE" -> ConnectPresence.CONNECTING
            else -> ConnectPresence.ERROR
        }
        _state.update { it.copy(presence = presence, lastError = error.message) }
    }

    private suspend fun ensureRegistration(force: Boolean = false): ConnectReceiverRegistration {
        val authState = authManager.authState.value
        val ownerId = (authState as? AuthState.FullAccount)?.userId
        val stored = store.loadRegistration()
        val storedFresh = stored != null && stored.expiresAtMs > System.currentTimeMillis() + 60_000L
        if (!force && stored != null && storedFresh) {
            // Auth can pass through Loading during a token refresh. Reopening then would create
            // a new room generation and close the active playback session as superseded.
            if (authState is AuthState.Loading || stored.ownerId == ownerId) {
                return stored
            }
        }
        val (installationId, installationSecret) = store.ensureInstallation()
        val bearer = authManager.accessTokenOrNull()
        fun openBody(): JSONObject = JSONObject()
            .put("v", ConnectPolicy.PROTOCOL_VERSION)
            .put("requestId", ConnectPolicy.newRequestId("open"))
            .put("installationId", installationId)
            .put("installationSecret", installationSecret)
            .put("buildId", BuildConfig.VERSION_NAME)
            .put("platform", "android")
            .put("product", "androidtv")
            .put("edition", "full")
            .put("name", deviceName())
            .put("foreground", foreground)
            .put("capabilities", JSONObject()
                .put("actions", JSONArray(ConnectPolicy.PLAYBACK_ACTIONS.toList()))
                .put("navigation", JSONArray(ConnectPolicy.NAVIGATION_ACTIONS.toList())))

        val response = try {
            api.post("receivers/open", bearer, openBody())
        } catch (error: ConnectApiException) {
            if (error.authLost && bearer != null) api.post("receivers/open", null, openBody()) else throw error
        }
        val result = response.result
        val registration = ConnectReceiverRegistration(
            receiverId = result.getString("receiverId"),
            generation = result.getString("generation"),
            receiverToken = result.getString("receiverToken"),
            expiresAtMs = result.optLong("receiverTokenExpiresAtMs", response.serverTimeMs + 24 * 60 * 60_000L),
            guestGate = result.optBoolean("guestGate", false),
            ownerId = authManager.currentUserId
        )
        val previous = store.loadRegistration()
        store.saveRegistration(registration)
        if (previous?.generation != registration.generation) store.saveCursor(0)
        return registration
    }

    /**
     * Tells the service whether the TV is in front. The flag is read inside the lock, so a
     * fast pause/resume pair cannot reach the service out of order and leave it seeing
     * background while the app is in front.
     */
    private suspend fun pushForeground(): Boolean = heartbeatMutex.withLock {
        val registration = store.loadRegistration() ?: return@withLock false
        if (registration.expiresAtMs <= System.currentTimeMillis()) return@withLock false
        val active = foreground
        try {
            api.post(
                "receivers/heartbeat",
                registration.receiverToken,
                JSONObject()
                    .put("v", ConnectPolicy.PROTOCOL_VERSION)
                    .put("requestId", ConnectPolicy.newRequestId("hb"))
                    .put("receiverId", registration.receiverId)
                    .put("generation", registration.generation)
                    .put("foreground", active)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock false
        }
        foregroundPushedAtElapsedMs = SystemClock.elapsedRealtime()
        foregroundPushedValue = active
        true
    }

    // ---- Pairing and guest flow -----------------------------------------

    fun requestPairingCode() {
        scope.launch {
            val registration = try {
                ensureRegistration()
            } catch (error: ConnectApiException) {
                if (error.authLost || error.code == "STALE_STATE") store.clearRegistration()
                _state.update { it.copy(lastError = error.message) }
                return@launch
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "Could not make a pairing code. Try again.") }
                return@launch
            }
            try {
                val response = api.post(
                    "challenges",
                    registration.receiverToken,
                    JSONObject()
                        .put("v", ConnectPolicy.PROTOCOL_VERSION)
                        .put("requestId", ConnectPolicy.newRequestId("ch"))
                        .put("receiverId", registration.receiverId)
                        .put("generation", registration.generation)
                )
                val result = response.result
                val code = ConnectPolicy.normalizePairCode(result.optString("code")) ?: return@launch
                val ttlMs = result.optLong("ttlMs", ConnectPolicy.PAIR_CODE_TTL_MS)
                val expiresAtMs = result.optLong("expiresAtMs", response.serverTimeMs + ttlMs)
                // Fix the local deadline now. A screen re-entry must not restart the countdown.
                val localDeadlineMs = SystemClock.elapsedRealtime() +
                    (expiresAtMs - response.serverTimeMs).coerceAtLeast(0L)
                val challenge = ConnectChallenge(
                    challengeId = result.optString("challengeId"),
                    code = code,
                    qrHandle = result.optString("qrHandle").takeIf { it.isNotBlank() },
                    expiresAtMs = expiresAtMs,
                    ttlMs = ttlMs,
                    issuedAtServerMs = response.serverTimeMs,
                    localExpiresAtElapsedMs = localDeadlineMs
                )
                _state.update {
                    it.copy(
                        challenge = challenge,
                        guestPairingActive = true,
                        lastError = null
                    )
                }
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "Could not make a pairing code. Try again.") }
            }
        }
    }

    fun cancelPairingCode() {
        val registration = store.loadRegistration()
        _state.update { it.copy(challenge = null, guestPairingActive = false) }
        if (registration == null) return
        scope.launch {
            runCatching {
                api.post(
                    "challenges/cancel",
                    registration.receiverToken,
                    JSONObject()
                        .put("v", ConnectPolicy.PROTOCOL_VERSION)
                        .put("requestId", ConnectPolicy.newRequestId("cancel"))
                        .put("receiverId", registration.receiverId)
                        .put("generation", registration.generation)
                )
            }
        }
    }

    fun armPrompt(promptId: String) {
        _state.update { current ->
            if (current.prompt?.promptId == promptId) current.copy(promptArmed = true) else current
        }
    }

    fun approvePrompt(prompt: ConnectPrompt, localInputFresh: Boolean) = decidePrompt(prompt, "approve", localInputFresh)
    fun declinePrompt(prompt: ConnectPrompt, localInputFresh: Boolean) = decidePrompt(prompt, "decline", localInputFresh)

    private fun decidePrompt(prompt: ConnectPrompt, decision: String, localInputFresh: Boolean) {
        scope.launch {
            val registration = store.loadRegistration() ?: return@launch
            val current = _state.value
            val check = ConnectPolicy.validateDecisionInput(
                prompt = current.prompt,
                pendingId = prompt.pendingId,
                purpose = prompt.purpose,
                promptNonce = prompt.promptNonce,
                occupancyRevision = prompt.occupancyRevision,
                localInputFresh = localInputFresh && current.promptArmed,
                activeGeneration = registration.generation,
                receiverGeneration = registration.generation
            )
            if (check !is DecisionCheck.Ok) {
                _state.update { it.copy(lastError = "This prompt is no longer active.") }
                return@launch
            }
            try {
                val response = api.post(
                    "decisions",
                    registration.receiverToken,
                    JSONObject()
                        .put("v", ConnectPolicy.PROTOCOL_VERSION)
                        .put("requestId", ConnectPolicy.newRequestId("dec"))
                        .put("receiverId", registration.receiverId)
                        .put("generation", registration.generation)
                        .put("pendingId", prompt.pendingId)
                        .put("purpose", prompt.purpose)
                        .put("decision", decision)
                        .put("promptNonce", prompt.promptNonce)
                        .put("occupancyRevision", prompt.occupancyRevision)
                )
                val status = response.result.optString("status")
                _state.update {
                    it.copy(
                        prompt = null,
                        promptArmed = false,
                        guestName = if (prompt.purpose == "hostSource" && decision == "decline") null else it.guestName,
                        lastError = null,
                        activeSession = if (status == "declined") it.activeSession else it.activeSession
                    )
                }
            } catch (error: ConnectApiException) {
                _state.update {
                    it.copy(
                        prompt = if (error.code == "EXPIRED" || error.code == "STALE_STATE") null else it.prompt,
                        promptArmed = false,
                        lastError = error.message
                    )
                }
            }
        }
    }

    fun endGuestSession() {
        val session = _state.value.activeSession
        scope.launch {
            runCatching {
                endPlaybackInternal(
                    sessionId = session?.sessionId,
                    itemId = session?.itemId,
                    reason = "guestExited",
                    positionMs = session?.positionMs ?: 0L,
                    durationMs = session?.durationMs,
                    state = session?.state ?: "playing",
                    forceGate = true
                )
            }
            store.saveGuestGate(true)
            _state.update {
                it.copy(guestGate = true, guestName = null, prompt = null, promptArmed = false)
            }
        }
    }

    fun chooseProfile() {
        scope.launch {
            val registration = store.loadRegistration() ?: return@launch
            try {
                val response = api.post(
                    "sessions/end",
                    registration.receiverToken,
                    JSONObject()
                        .put("v", ConnectPolicy.PROTOCOL_VERSION)
                        .put("requestId", ConnectPolicy.newRequestId("profile"))
                        .put("receiverId", registration.receiverId)
                        .put("generation", registration.generation)
                        .put("reason", "profileSelected")
                )
                val gate = response.result.optBoolean("guestGate", false)
                store.saveGuestGate(gate)
                _state.update {
                    it.copy(guestGate = gate, guestName = null, activeSession = null, pendingHandoffTitle = null)
                }
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
            }
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(lastError = null) }
    }

    // ---- Inbox -----------------------------------------------------------

    private fun parseInbox(root: JSONObject, serverTimeMs: Long): ConnectInboxResult {
        val commands = mutableListOf<ConnectCommand>()
        val cmdArray = root.optJSONArray("commands") ?: JSONArray()
        for (i in 0 until cmdArray.length()) {
            val item = cmdArray.optJSONObject(i) ?: continue
            commands.add(
                ConnectCommand(
                    seq = item.optInt("seq"),
                    commandId = item.optString("commandId"),
                    action = item.optString("action"),
                    argsJson = (item.optJSONObject("args") ?: JSONObject()).toString(),
                    expectedSessionId = item.optString("expectedSessionId").takeIf { it.isNotBlank() && it != "null" },
                    expectedItemId = item.optString("expectedItemId").takeIf { it.isNotBlank() && it != "null" },
                    expiresAtMs = item.optLong("expiresAtMs", 0L)
                )
            )
        }
        val prompts = mutableListOf<ConnectPrompt>()
        val promptArray = root.optJSONArray("prompts") ?: JSONArray()
        for (i in 0 until promptArray.length()) {
            val item = promptArray.optJSONObject(i) ?: continue
            val requester = item.optJSONObject("requester")
            prompts.add(
                ConnectPrompt(
                    promptId = item.optString("promptId"),
                    pendingId = item.optString("pendingId"),
                    purpose = item.optString("purpose"),
                    promptNonce = item.optString("promptNonce"),
                    expiresAtMs = item.optLong("expiresAtMs", 0L),
                    occupancyRevision = item.optLong("occupancyRevision", 0L),
                    title = item.optString("title").takeIf { it.isNotBlank() && it != "null" },
                    subtitle = item.optString("subtitle").takeIf { it.isNotBlank() && it != "null" },
                    profileId = if (item.has("profileId") && !item.isNull("profileId")) item.optInt("profileId") else null,
                    scope = item.optString("scope").takeIf { it.isNotBlank() && it != "null" },
                    historyDestination = item.optString("historyDestination").takeIf { it.isNotBlank() && it != "null" },
                    requesterKind = requester?.optString("kind")?.takeIf { it.isNotBlank() },
                    requesterLabel = requester?.optString("label")?.takeIf { it.isNotBlank() && it != "null" },
                    hasCurrentPlayback = item.optBoolean("hasCurrentPlayback", false)
                )
            )
        }
        val devices = if (root.has("devices")) {
            val list = mutableListOf<ConnectDeviceEntry>()
            val deviceArray = root.optJSONArray("devices") ?: JSONArray()
            for (i in 0 until deviceArray.length()) {
                val item = deviceArray.optJSONObject(i) ?: continue
                val name = item.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: "Device"
                list.add(
                    ConnectDeviceEntry(
                        receiverId = item.optString("key"),
                        name = name,
                        platform = item.optString("platform").ifBlank { "phone" },
                        presence = "online",
                        status = item.optString("status").ifBlank { "connected" }
                    )
                )
            }
            list
        } else null
        return ConnectInboxResult(
            commands = commands,
            prompts = prompts,
            cursor = root.optInt("cursor", store.loadCursor()),
            stateRevision = root.optLong("stateRevision", 0L),
            unchanged = root.optBoolean("unchanged", false),
            serverTimeMs = serverTimeMs,
            devices = devices
        )
    }

    /** Runs one sink call and logs the failure instead of hiding it. */
    private suspend fun runSinkCall(label: String, block: suspend () -> String): String =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.e(TAG, "Connect $label failed", error)
            "rejected"
        }

    private fun updatePrompt(prompts: List<ConnectPrompt>) {
        val current = _state.value.prompt
        val next = prompts.firstOrNull()
        if (next == null) {
            promptArmJob?.cancel()
            if (current != null) _state.update { it.copy(prompt = null, promptArmed = false) }
            return
        }
        if (current?.promptId == next.promptId) {
            if (current.copy(expiresAtMs = next.expiresAtMs) != current) {
                _state.update { it.copy(prompt = next) }
            }
            return
        }
        promptArmJob?.cancel()
        _state.update {
            it.copy(
                prompt = next,
                promptArmed = false,
                guestName = if (next.purpose == "hostSource") next.requesterLabel ?: it.guestName else it.guestName
            )
        }
        // Only the TV owner's local key press can approve; arm after a short release delay.
        promptArmJob = scope.launch {
            delay(ConnectPolicy.PROMPT_ARM_DELAY_MS)
            _state.update { latest ->
                if (latest.prompt?.promptId == next.promptId) {
                    latest.copy(promptArmed = true)
                } else latest
            }
        }
    }

    private fun cachedReceipt(command: ConnectCommand): JSONObject? = synchronized(handledCommandsLock) {
        handledCommands[command.commandId]
    }

    private fun cacheReceipt(command: ConnectCommand, receipt: JSONObject) {
        if (command.commandId.isBlank()) return
        synchronized(handledCommandsLock) {
            handledCommands[command.commandId] = receipt
            if (handledCommands.size > 128) {
                val oldest = handledCommands.keys.firstOrNull()
                if (oldest != null) handledCommands.remove(oldest)
            }
        }
    }

    private suspend fun handleCommands(registration: ConnectReceiverRegistration, inbox: ConnectInboxResult) {
        val results = JSONArray()
        val savedCursor = store.loadCursor()
        // The cursor to acknowledge is the last local command sequence, not the server's cursor
        // field: after a room reset that field can be ahead of the new generation's commands.
        var highestSeq = savedCursor
        for (command in inbox.commands) {
            highestSeq = maxOf(highestSeq, command.seq)
            val receipt = if (command.commandId.isNotBlank() && command.seq <= savedCursor) {
                // An ack lost on a flaky network must not replay an already handled openItem.
                cachedReceipt(command) ?: skippedReceipt(command, "already_processed")
            } else if (command.commandId.isNotBlank()) {
                cachedReceipt(command) ?: executeCommand(registration, command).also {
                    cacheReceipt(command, it)
                }
            } else {
                executeCommand(registration, command)
            }
            results.put(receipt)
        }
        // Save only after the service accepts the ack. Saving before lets a failed or cancelled
        // ack leave the local cursor ahead of the service, so the next ack is rejected and a
        // new registration closes the playing session as superseded.
        val ackBody = JSONObject()
            .put("v", ConnectPolicy.PROTOCOL_VERSION)
            .put("requestId", ConnectPolicy.newRequestId("ack"))
            .put("receiverId", registration.receiverId)
            .put("generation", registration.generation)
            .put("cursor", highestSeq)
            .put("results", results)
        try {
            api.post("inbox/ack", registration.receiverToken, ackBody)
            store.saveCursor(highestSeq)
        } catch (error: ConnectApiException) {
            // A bad ack must not drop the registration: reopening creates a new room generation
            // and closes the playing session. The next inbox poll detects a real stale token.
            if (error.authLost) store.clearRegistration()
        }
    }

    private fun failedReceipt(command: ConnectCommand, code: String, message: String): JSONObject =
        JSONObject()
            .put("commandId", command.commandId)
            .put("status", "failed")
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun skippedReceipt(command: ConnectCommand, reason: String): JSONObject =
        JSONObject()
            .put("commandId", command.commandId)
            .put("status", "skipped")
            .put("result", JSONObject().put("reason", reason))

    private fun appliedReceipt(command: ConnectCommand, result: JSONObject? = null): JSONObject {
        val receipt = JSONObject().put("commandId", command.commandId).put("status", "applied")
        if (result != null) receipt.put("result", result)
        return receipt
    }

    private suspend fun executeCommand(registration: ConnectReceiverRegistration, command: ConnectCommand): JSONObject {
        val args = runCatching { JSONObject(command.argsJson) }.getOrDefault(JSONObject())
        val current = _state.value
        if (command.action == "openItem") return handleOpenItem(registration, command, args)
        if (command.action !in ConnectPolicy.SUPPORTED_ACTIONS) {
            return failedReceipt(command, "INVALID_REQUEST", "This action is not supported.")
        }
        if (command.action !in ConnectPolicy.NAVIGATION_ACTIONS) {
            val session = current.activeSession
            val localTarget = if (session == null) localPlaybackTarget else null
            if (session == null && localTarget == null) return failedReceipt(command, "STALE_STATE", "Nothing is playing on the TV.")
            val sessionId = session?.sessionId ?: localTarget?.first
            val itemId = session?.itemId ?: localTarget?.second
            if (ConnectPolicy.isStaleItem(command.expectedSessionId, command.expectedItemId, sessionId, itemId)) {
                return failedReceipt(command, "STALE_STATE", "The TV moved to another item.")
            }
            if (!ConnectPolicy.canApplyCommand(command.action, session?.isGuest == true, capabilities)) {
                return failedReceipt(command, "NOT_ALLOWED", "This action is not allowed.")
            }
        }
        return when (command.action) {
            "stop" -> handleStopCommand(registration, command, args)
            else -> {
                val sink = sinks.firstOrNull()
                    ?: return failedReceipt(command, "UNAVAILABLE", "No player is ready on the TV.")
                val status = runSinkCall("command ${command.action}") { sink.applyCommand(command) }
                if (status == "rejected") Log.w(TAG, "Connect command ${command.action} was rejected")
                when (status) {
                    "applied" -> appliedReceipt(command)
                    "skipped" -> skippedReceipt(command, "unsupported_or_not_ready")
                    else -> failedReceipt(command, "UNAVAILABLE", "The TV could not do that.")
                }
            }
        }
    }

    private suspend fun handleOpenItem(
        registration: ConnectReceiverRegistration,
        command: ConnectCommand,
        args: JSONObject
    ): JSONObject {
        val sessionId = args.optString("sessionId")
        val itemId = args.optString("itemId")
        if (sessionId.isBlank() || itemId.isBlank()) {
            return failedReceipt(command, "INVALID_REQUEST", "The item reference is not valid.")
        }
        val openActive = _state.value.activeSession
        if (openActive != null && openActive.sessionId == sessionId && openActive.itemId == itemId) {
            // Duplicate openItem for the item already on screen: do not reopen or restart it.
            return appliedReceipt(command)
        }
        val contentJson = args.optJSONObject("content") ?: JSONObject()
        val content = parseContent(contentJson)
        val mode = args.optString("mode", "handoff")
        val sourceMode = args.optString("sourceMode", if (mode == "handoff") "phone" else "tv")
        val ownerKind = args.optString("ownerKind").takeIf { it.isNotBlank() && it != "null" }
            ?: if (sourceMode == "host") "guest" else "member"
        val isGuest = ownerKind == "guest"
        val profileId = if (!isGuest && args.has("profileId") && !args.isNull("profileId")) {
            args.optInt("profileId").takeIf { it > 0 }
        } else null
        val transferRef = args.optString("transferRef").takeIf { it.isNotBlank() && it != "null" }
        val preview = args.optJSONObject("preview")
        val next = args.optJSONObject("next")
        val nextRef = next?.optString("ref")?.takeIf { it.isNotBlank() && it != "null" }
            ?: args.optString("nextRef").takeIf { it.isNotBlank() && it != "null" }
        val nextContentJson = next?.optJSONObject("content")?.toString()
        val nextPreviewObject = next?.optJSONObject("preview")
        val nextPreviewTitle = nextPreviewObject?.optString("title")?.takeIf { it.isNotBlank() && it != "null" }
            ?: nextPreviewObject?.optString("subtitle")?.takeIf { it.isNotBlank() && it != "null" }
        val nextPreviewArtworkUrl = nextPreviewObject?.optString("artworkUrl")?.takeIf { it.startsWith("https://") }
        val previewTitle = preview?.optString("title")?.takeIf { it.isNotBlank() && it != "null" }
        val previewArtworkUrl = preview?.optString("artworkUrl")?.takeIf { it.startsWith("https://") }
        val title = previewTitle ?: content.title ?: content.videoId ?: content.catalogId ?: content.stationId ?: "TV item"
        val positionMs = args.optLong("positionMs", 0L).coerceAtLeast(0L)
        var descriptor: ConnectDescriptor? = null
        if (mode == "handoff") {
            if (transferRef == null) {
                return failedReceipt(command, "INVALID_REQUEST", "The handoff has no media reference.")
            }
            try {
                descriptor = redeemMedia(registration, sessionId, itemId, transferRef, isGuest)
            } catch (error: ConnectApiException) {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                return failedReceipt(command, error.code, error.message)
            } catch (_: Exception) {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                return failedReceipt(command, "UNSUPPORTED_MEDIA", "This stream is not compatible with the TV.")
            }
        }
        val request = ConnectPlaybackRequest(
            sessionId = sessionId,
            itemId = itemId,
            mode = mode,
            sourceMode = sourceMode,
            content = content,
            descriptor = descriptor,
            transferRef = transferRef,
            positionMs = positionMs,
            audioLanguage = args.optString("audioLanguage").takeIf { it.isNotBlank() && it != "null" },
            captionsJson = args.optJSONObject("captions")?.toString(),
            isGuest = isGuest,
            nextRef = nextRef,
            nextContentJson = nextContentJson,
            nextPreviewTitle = nextPreviewTitle,
            previewTitle = previewTitle,
            ownerKind = ownerKind,
            profileId = profileId
        )
        val session = ConnectActiveSession(
            sessionId = sessionId,
            itemId = itemId,
            mode = mode,
            sourceMode = sourceMode,
            title = title,
            state = "opening",
            positionMs = positionMs,
            durationMs = null,
            isGuest = isGuest,
            watchConfirmed = false,
            profileId = profileId,
            nextRef = nextRef,
            nextContentJson = nextContentJson,
            nextPreviewTitle = nextPreviewTitle,
            nextPreviewArtworkUrl = nextPreviewArtworkUrl,
            contentKind = content.kind,
            artworkUrl = previewArtworkUrl,
            stationKey = content.stationId
        )
        ConnectPlaybackBridge.clearUpNext()
        ConnectPlaybackBridge.setPendingNext(
            if (nextRef != null && nextContentJson != null) {
                ConnectNextMeta(sessionId, itemId, nextRef, nextContentJson, nextPreviewTitle)
            } else null
        )
        _state.update { it.copy(activeSession = session, pendingHandoffTitle = null, prompt = null, promptArmed = false) }
        val sink = sinks.firstOrNull()
        if (sink == null) {
            ConnectPlaybackBridge.setPendingNext(null)
            endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
            return failedReceipt(command, "UNAVAILABLE", "No player is ready on the TV.")
        }
        val status = runSinkCall("openItem") { sink.openItem(request) }
        if (status != "applied") {
            Log.w(TAG, "Connect openItem gave '$status' for session $sessionId item $itemId")
            ConnectPlaybackBridge.setPendingNext(null)
        }
        return when (status) {
            "applied" -> appliedReceipt(command)
            "no_exact_match" -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "NO_EXACT_MATCH", "The TV has no exact source for this item.")
            }
            "unsupported_media" -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "UNSUPPORTED_MEDIA", "This stream is not compatible with the TV.")
            }
            else -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "UNAVAILABLE", "The TV player could not open the item.")
            }
        }
    }

    /**
     * Advance one Connect episode to the prepared next item after a local TV request.
     * Guest and host-source sessions require a fresh local consent press by the caller.
     */
    private suspend fun confirmAutomaticAdvance(registration: ConnectReceiverRegistration, session: ConnectActiveSession, nextRef: String): String? {
        try {
            var ended = false
            for (attempt in 0 until 12) {
                val current = api.get("state/${registration.receiverId}", registration.receiverToken).result.optJSONObject("snapshot")?.optJSONObject("current") ?: return null
                if (current.optString("sessionId") != session.sessionId || current.optString("itemId") != session.itemId || current.optBoolean("autoplaySuspended", true)) return null
                if (current.optBoolean("naturalEnded", false)) { ended = true; break }
                kotlinx.coroutines.delay(250L)
            }
            if (!ended) return null
            val body = JSONObject().put("v", ConnectPolicy.PROTOCOL_VERSION).put("receiverId", registration.receiverId).put("generation", registration.generation).put("sessionId", session.sessionId).put("itemId", session.itemId).put("nextRef", nextRef)
            val intent = api.post("sessions/advance-intent", registration.receiverToken, body).result
            val id = intent.optString("intentId").takeIf { it.isNotBlank() } ?: return null
            val deadline = intent.optLong("expiresAtMs", 0L)
            while (System.currentTimeMillis() < deadline) {
                val current = api.get("state/${registration.receiverId}", registration.receiverToken).result.optJSONObject("snapshot")?.optJSONObject("current") ?: return null
                if (current.optString("itemId") != session.itemId || current.optBoolean("autoplaySuspended", true)) return null
                val confirmed = current.optJSONObject("advanceIntent")
                if (confirmed?.optString("intentId") == id && confirmed.optBoolean("confirmed", false)) return id
                kotlinx.coroutines.delay(200L)
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
        return null
    }

    suspend fun advanceToNext(localConsent: Boolean): Boolean = advanceMutex.withLock {
        val registration = store.loadRegistration() ?: return@withLock false
        val session = _state.value.activeSession ?: return@withLock false
        val nextRef = session.nextRef ?: return@withLock false
        val nextContentJson = session.nextContentJson ?: return@withLock false
        if (ConnectNextRules.requiresLocalConsent(session.sourceMode, session.isGuest) && !localConsent) {
            _state.update { it.copy(lastError = "Someone on the TV must approve the next item.") }
            return@withLock false
        }
        val successor = runCatching { JSONObject(nextContentJson) }.getOrNull() ?: return@withLock false
        if (successor.optString("kind").isBlank()) return@withLock false
        if (session.mode == "local") {
            val probe = ConnectPlaybackRequest(session.sessionId, session.itemId, "local", session.sourceMode, parseContent(successor), null, null, 0L, null, null, session.isGuest, null, profileId = session.profileId)
            val ready = try { exactLookup.resolve(probe) != null } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
            if (!ready) { _state.update { it.copy(lastError = "No compatible exact next item is available from this TV source.") }; return@withLock false }
        }
        val automaticIntent = if (!localConsent) confirmAutomaticAdvance(registration, session, nextRef) ?: return@withLock false else null
        // The service expects successor = { content, preview? }; never add fields to the content.
        val successorBody = JSONObject().put("content", successor)
        session.nextPreviewTitle?.takeIf { it.isNotBlank() }?.let { title ->
            successorBody.put("preview", JSONObject().put("title", title.take(256)))
        }
        val body = JSONObject()
            .put("v", ConnectPolicy.PROTOCOL_VERSION)
            .put("requestId", ConnectPolicy.newRequestId("adv"))
            .put("receiverId", registration.receiverId)
            .put("generation", registration.generation)
            .put("sessionId", session.sessionId)
            .put("itemId", session.itemId)
            .put("nextRef", nextRef)
            .put("successor", successorBody)
            .put("localConsent", localConsent)
        if (automaticIntent != null) body.put("intentId", automaticIntent)
        val result = try {
            api.post("sessions/advance", registration.receiverToken, body).result
        } catch (error: ConnectApiException) {
            _state.update { it.copy(lastError = error.message) }
            if (error.authLost) store.clearRegistration()
            return@withLock false
        }
        val newItemId = result.optString("itemId").takeIf { it.isNotBlank() } ?: return@withLock false
        val newSessionId = result.optString("sessionId").takeIf { it.isNotBlank() } ?: session.sessionId
        val transferRef = result.optString("transferRef").takeIf { it.isNotBlank() && it != "null" }
        val content = parseContent(successor)
        var descriptor: ConnectDescriptor? = null
        if (session.mode == "handoff") {
            if (transferRef == null) {
                _state.update { it.copy(lastError = "The next stream is not ready.") }
                return@withLock false
            }
            descriptor = try {
                redeemMedia(registration, newSessionId, newItemId, transferRef, session.isGuest)
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
                try {
                    endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
                } catch (_: Exception) {
                    // The advance failed after redemption; keep the local error visible.
                }
                return@withLock false
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "This stream is not compatible with the TV.") }
                return@withLock false
            }
        }
        val newTitle = session.nextPreviewTitle
            ?: content.title ?: content.videoId ?: content.catalogId ?: session.title
        val nextSession = ConnectActiveSession(
            sessionId = newSessionId,
            itemId = newItemId,
            mode = session.mode,
            sourceMode = session.sourceMode,
            title = newTitle,
            state = "opening",
            positionMs = 0L,
            durationMs = null,
            isGuest = session.isGuest,
            watchConfirmed = false,
            profileId = session.profileId,
            nextRef = null,
            nextContentJson = null,
            nextPreviewTitle = null,
            nextPreviewArtworkUrl = null,
            contentKind = content.kind,
            artworkUrl = session.nextPreviewArtworkUrl,
            stationKey = content.stationId
        )
        ConnectPlaybackBridge.clearUpNext()
        ConnectPlaybackBridge.setPendingNext(null)
        _state.update { it.copy(activeSession = nextSession, lastError = null) }
        val request = ConnectPlaybackRequest(
            sessionId = newSessionId,
            itemId = newItemId,
            mode = session.mode,
            sourceMode = session.sourceMode,
            content = content,
            descriptor = descriptor,
            transferRef = transferRef,
            positionMs = 0L,
            audioLanguage = null,
            captionsJson = null,
            isGuest = session.isGuest,
            nextRef = null,
            nextContentJson = null,
            nextPreviewTitle = null,
            previewTitle = newTitle,
            ownerKind = if (session.isGuest) "guest" else "member",
            profileId = session.profileId
        )
        val sink = sinks.firstOrNull()
        if (sink == null) {
            endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
            return@withLock false
        }
        val status = runSinkCall("openItem(next)") { sink.openItem(request) }
        if (status == "applied") return@withLock true
        Log.w(TAG, "Connect next openItem gave '$status' for session $newSessionId")
        endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
        _state.update { it.copy(lastError = "The TV player could not open the next item.") }
        false
    }

    private suspend fun handleStopCommand(
        registration: ConnectReceiverRegistration,
        command: ConnectCommand,
        args: JSONObject
    ): JSONObject {
        val session = _state.value.activeSession
        if (session == null && localPlaybackTarget == null) return appliedReceipt(command, JSONObject().put("alreadyClosed", true))
        val sink = sinks.firstOrNull()
        if (session == null) {
            val status = if (sink != null) runSinkCall("local stop") { sink.applyCommand(command) } else null
            return if (status == "applied") appliedReceipt(command)
            else failedReceipt(command, "UNAVAILABLE", "The TV player could not stop playback.")
        }
        val status = if (sink != null) runCatching { sink.applyCommand(command) }.getOrNull() else null
        if (status != "applied") {
            // The player can still be loading and have no controls yet. Close its screen so it
            // cannot keep playing behind the guest gate after the session ends.
            withContext(Dispatchers.Main.immediate) {
                runCatching { ConnectPlaybackBridge.requestClose() }
            }
        }
        val position = session.positionMs
        endPlaybackInternal(session.sessionId, session.itemId, "stopped", position, session.durationMs, "paused", forceGate = false)
        return appliedReceipt(command)
    }

    private fun parseContent(json: JSONObject): ConnectContentRef = ConnectContentRef(
        kind = json.optString("kind", "movie"),
        catalogId = json.optString("catalogId").takeIf { it.isNotBlank() && it != "null" },
        videoId = json.optString("videoId").takeIf { it.isNotBlank() && it != "null" },
        stationId = json.optString("stationId").takeIf { it.isNotBlank() && it != "null" },
        season = if (json.has("season")) json.optInt("season") else null,
        episode = if (json.has("episode")) json.optInt("episode") else null,
        title = json.optString("title").takeIf { it.isNotBlank() && it != "null" },
        rawJson = json.toString(),
        edition = json.optString("edition").takeIf { it.isNotBlank() && it != "null" }
    )

    private suspend fun redeemMedia(
        registration: ConnectReceiverRegistration,
        sessionId: String,
        itemId: String,
        transferRef: String,
        isGuest: Boolean
    ): ConnectDescriptor {
        val response = api.post(
            "media/redeem",
            registration.receiverToken,
            JSONObject()
                .put("v", ConnectPolicy.PROTOCOL_VERSION)
                .put("requestId", ConnectPolicy.newRequestId("redeem"))
                .put("receiverId", registration.receiverId)
                .put("generation", registration.generation)
                .put("sessionId", sessionId)
                .put("itemId", itemId)
                .put("transferRef", transferRef)
        )
        val result = response.result
        val descriptor = result.optJSONObject("descriptor")
            ?: throw ConnectApiException("UNSUPPORTED_MEDIA", "The stream link is not valid.", 422)
        val url = descriptor.optString("url")
        if (!ConnectPolicy.isAllowedMediaUrl(url)) {
            throw ConnectApiException("UNSUPPORTED_MEDIA", "This stream link is not safe for the TV.", 422)
        }
        val headers = mutableMapOf<String, String>()
        descriptor.optJSONObject("headers")?.let { map ->
            val keys = map.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                if (!ConnectPolicy.isAllowedMediaHeader(name, isGuest)) continue
                headers[name] = map.optString(name)
            }
        }
        return ConnectDescriptor(
            mediaAccessId = result.optString("mediaAccessId"),
            kind = descriptor.optString("kind", "hls"),
            url = url,
            headers = headers,
            expiresAtMs = descriptor.optLong("expiresAtMs", result.optLong("expiresAtMs", 0L)),
            refreshAfterMs = result.optLong("refreshAfterMs", 0L)
        )
    }

    // ---- Playback observations and finalization -------------------------

    override fun report(event: ConnectPlaybackEvent) {
        if (!ConnectEventValidation.shouldAcceptEvent(_state.value.activeSession, event)) return
        scope.launch {
            eventMutex.withLock {
                val registration = store.loadRegistration() ?: return@withLock
                try {
                    val activeBefore = _state.value.activeSession?.takeIf {
                        it.sessionId == event.sessionId && it.itemId == event.itemId
                    }
                    val reportProfileId = activeBefore?.let { session ->
                        ConnectOwnershipRules.eventProfileId(
                            isGuest = session.isGuest,
                            ownerKind = if (session.isGuest) "guest" else "member",
                            effectiveProfileId = event.profileId ?: session.profileId
                        )
                    }
                    val nextSeq = store.loadEventSeq(event.sessionId, event.itemId) + 1
                    val body = JSONObject()
                        .put("v", ConnectPolicy.PROTOCOL_VERSION)
                        .put("requestId", ConnectPolicy.newRequestId("ev"))
                        .put("receiverId", registration.receiverId)
                        .put("generation", registration.generation)
                        .put("sessionId", event.sessionId)
                        .put("itemId", event.itemId)
                        .put("eventSeq", nextSeq)
                        .put("state", event.state)
                        .put("event", event.event)
                        .put("observedAtMs", System.currentTimeMillis())
                        .put("positionMs", event.positionMs.coerceAtLeast(0L))
                    if (event.durationMs != null) body.put("durationMs", event.durationMs)
                    if (event.appliedCommandId != null) body.put("appliedCommandId", event.appliedCommandId)
                    if (event.seekable != null) body.put("seekable", event.seekable)
                    if (reportProfileId != null) body.put("profileId", reportProfileId)
                    body.put("audioTrackId", event.audioTrackId ?: JSONObject.NULL)
                    body.put("subtitleTrackId", event.subtitleTrackId ?: JSONObject.NULL)
                    if (event.trackRevision != null) body.put("trackRevision", event.trackRevision)
                    event.tracks?.let { tracks ->
                        fun array(items: List<ConnectTrackItem>): JSONArray {
                            val arr = JSONArray()
                            items.take(32).forEach { item ->
                                val entry = JSONObject().put("id", item.id)
                                item.label?.takeIf { it.isNotBlank() }?.let { entry.put("label", it.take(64)) }
                                item.language?.takeIf { it.isNotBlank() }?.let { entry.put("language", it.take(32)) }
                                entry.put("selected", item.selected)
                                arr.put(entry)
                            }
                            return arr
                        }
                        body.put("tracks", JSONObject()
                            .put("audio", array(tracks.audio))
                            .put("subtitles", array(tracks.subtitles)))
                    }
                    val response = api.post("events", registration.receiverToken, body)
                    store.saveEventSeq(event.sessionId, event.itemId, nextSeq)
                    val confirmed = response.result.optBoolean("watchConfirmed",
                        _state.value.activeSession?.watchConfirmed == true || event.event == "firstFrame")
                    _state.update { current ->
                        val session = current.activeSession
                        if (session == null || session.sessionId != event.sessionId || session.itemId != event.itemId) current
                        else current.copy(
                            activeSession = session.copy(
                                state = event.state,
                                positionMs = event.positionMs.coerceAtLeast(0L),
                                durationMs = event.durationMs ?: session.durationMs,
                                watchConfirmed = confirmed,
                                profileId = if (session.isGuest) null else (reportProfileId ?: session.profileId)
                            )
                        )
                    }
                    if (event.event == "firstFrame" && confirmed) {
                        val confirmedSession = _state.value.activeSession?.takeIf {
                            it.sessionId == event.sessionId && it.itemId == event.itemId
                        }
                        if (confirmedSession != null) liveRecents.recordConfirmed(confirmedSession)
                    }
                } catch (error: ConnectApiException) {
                    if (error.code == "STALE_STATE") {
                        // The POST may have committed while its response was lost, so the next
                        // report reuses the same sequence and is refused. Move the local sequence
                        // past it, then re-read the snapshot instead of dropping a session that
                        // may still be playing.
                        val attemptedSeq = store.loadEventSeq(event.sessionId, event.itemId) + 1
                        store.saveEventSeq(event.sessionId, event.itemId, attemptedSeq)
                        resyncActiveSession(registration, event.sessionId, event.itemId)
                    }
                } catch (_: Exception) {
                    // A failed telemetry call never interrupts local playback or input.
                }
            }
        }
    }

    /** Re-reads the TV snapshot after an ambiguous event reply and keeps or clears the session. */
    private suspend fun resyncActiveSession(
        registration: ConnectReceiverRegistration,
        sessionId: String,
        itemId: String
    ) {
        val result = try {
            api.get("state/${registration.receiverId}", registration.receiverToken).result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The service did not answer; keep the local session so controls keep working.
            return
        }
        val snapshot = result.optJSONObject("snapshot")
        val current = snapshot?.optJSONObject("current")
        val matches = current != null &&
            current.optString("sessionId") == sessionId &&
            current.optString("itemId") == itemId
        if (!matches) {
            _state.update { state ->
                val active = state.activeSession
                if (active != null && active.sessionId == sessionId && active.itemId == itemId) {
                    state.copy(activeSession = null, pendingHandoffTitle = null)
                } else state
            }
            return
        }
        val live = current ?: return
        _state.update { state ->
            val active = state.activeSession
            if (active == null || active.sessionId != sessionId || active.itemId != itemId) state
            else state.copy(
                activeSession = active.copy(
                    state = live.optString("state").takeIf { it.isNotBlank() } ?: active.state,
                    positionMs = live.optLong("positionMs", active.positionMs),
                    watchConfirmed = active.watchConfirmed || live.optBoolean("watchConfirmed", false),
                    autoplaySuspended = active.autoplaySuspended || live.optBoolean("autoplaySuspended", false),
                    nextRef = live.optJSONObject("next")?.optString("ref")?.takeIf { it.isNotBlank() } ?: active.nextRef,
                    nextContentJson = live.optJSONObject("next")?.optJSONObject("content")?.toString() ?: active.nextContentJson,
                    nextPreviewTitle = live.optJSONObject("next")?.optJSONObject("preview")?.optString("title") ?: active.nextPreviewTitle
                )
            )
        }
    }

    override fun endPlayback(
        sessionId: String,
        itemId: String,
        reason: String,
        positionMs: Long,
        durationMs: Long?,
        state: String
    ) {
        scope.launch {
            endPlaybackInternal(sessionId, itemId, reason, positionMs, durationMs, state, forceGate = false)
        }
    }

    private suspend fun endPlaybackInternal(
        sessionId: String?,
        itemId: String?,
        reason: String,
        positionMs: Long,
        durationMs: Long?,
        state: String,
        forceGate: Boolean
    ) {
        val registration = store.loadRegistration() ?: return
        val active = _state.value.activeSession
        if (
            active != null &&
            sessionId != null && itemId != null &&
            (active.sessionId != sessionId || active.itemId != itemId)
        ) {
            // A late callback from an old player cannot close the current session or item.
            return
        }
        val body = JSONObject()
            .put("v", ConnectPolicy.PROTOCOL_VERSION)
            .put("requestId", ConnectPolicy.newRequestId("end"))
            .put("receiverId", registration.receiverId)
            .put("generation", registration.generation)
            .put("reason", reason)
        if (!sessionId.isNullOrBlank()) body.put("sessionId", sessionId)
        if (!itemId.isNullOrBlank()) body.put("itemId", itemId)
        if (positionMs >= 0L && reason != "profileSelected") {
            val finalJson = JSONObject()
                .put("positionMs", positionMs.coerceAtLeast(0L))
                .put("observedAtMs", System.currentTimeMillis())
                .put("state", if (state in setOf("playing", "paused", "buffering", "ended", "recovering")) state else "paused")
            if (durationMs != null && durationMs >= 0L) finalJson.put("durationMs", durationMs)
            body.put("final", finalJson)
        }
        try {
            val response = api.post("sessions/end", registration.receiverToken, body)
            val gate = if (forceGate) true else response.result.optBoolean("guestGate", false)
            if (reason != "profileSelected" || !gate) store.saveGuestGate(gate)
            ConnectPlaybackBridge.clearUpNext()
            ConnectPlaybackBridge.setPendingNext(null)
            _state.update {
                it.copy(
                    guestGate = gate,
                    guestName = if (gate) it.guestName else null,
                    activeSession = null,
                    pendingHandoffTitle = null
                )
            }
        } catch (error: ConnectApiException) {
            if (forceGate) {
                store.saveGuestGate(true)
                ConnectPlaybackBridge.clearUpNext()
                ConnectPlaybackBridge.setPendingNext(null)
                _state.update { it.copy(guestGate = true, activeSession = null) }
            } else {
                _state.update { it.copy(lastError = error.message) }
            }
        }
    }
}

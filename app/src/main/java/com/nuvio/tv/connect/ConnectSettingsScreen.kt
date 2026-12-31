@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.connect

import android.os.SystemClock
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec

@Composable
fun ConnectSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: ConnectViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 48.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        LaunchedEffect(state.receiverName) {
            LanPairingPreview.startIfEnabled(context = LocalContext.current.applicationContext, receiverName = state.receiverName)
        }
        if (com.nuvio.tv.BuildConfig.CONNECT_LAN_ONLY) Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.rooster_connect_logo),
                    contentDescription = "RoosterTV Connect",
                    modifier = Modifier.size(56.dp)
                )
                Column {
                    Text(
                        text = "RoosterTV Connect",
                        style = MaterialTheme.typography.headlineMedium,
                        color = NuvioTheme.colors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${state.receiverName} · Local network",
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }
            }
            ConnectButton(label = "Back", onClick = onBack)
        }
        LanPairingSection(state.receiverName)
        if (com.nuvio.tv.BuildConfig.CONNECT_LAN_ONLY) {
            return@Column
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.rooster_connect_logo),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp)
                )
                Column {
                    Text(
                        text = "Rooster TV Connect",
                        style = MaterialTheme.typography.headlineMedium,
                        color = NuvioTheme.colors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${state.receiverName} Ã‚Â· ${ConnectPolicy.connectionStatusLabel(state.presence)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }
            }
            ConnectButton(label = "Back", onClick = onBack)
        }

        if (state.updateRequired) {
            ConnectCard {
                Text("Update Rooster TV to use this TV.", color = NuvioTheme.colors.TextPrimary)
            }
        }

        if (state.lastError != null) {
            ConnectCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.lastError.orEmpty(), color = NuvioTheme.colors.TextPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConnectButton(label = "Retry", onClick = viewModel::retry)
                        ConnectButton(label = "Dismiss", onClick = viewModel::dismissMessage)
                    }
                }
            }
        }

        // Neutral guest screen until local profile selection clears the gate.
        if (state.guestGate) {
            ConnectCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Guest",
                        style = MaterialTheme.typography.headlineSmall,
                        color = NuvioTheme.colors.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Choose a profile on this TV to return to household viewing.",
                        color = NuvioTheme.colors.TextSecondary
                    )
                    ConnectButton(label = "Choose profile", onClick = viewModel::chooseProfile)
                }
            }
        }

        state.activeSession?.let { session ->
            ConnectCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("NOW PLAYING", color = Color(0xFFFF8A32), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(
                            modifier = Modifier.size(56.dp)
                                .background(Color(0xFF363943), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (session.contentKind == "live") "TV" else "Ã¢â€“Â¶",
                                color = Color(0xFFFF8A32),
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp
                            )
                            if (session.artworkUrl != null) {
                                AsyncImage(
                                    model = session.artworkUrl,
                                    contentDescription = session.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                        Column {
                            Text(session.title, style = MaterialTheme.typography.titleLarge, color = NuvioTheme.colors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (session.sourceMode == "phone") "Playing from phone" else "Playing from this TV's sources",
                                color = NuvioTheme.colors.TextSecondary
                            )
                        }
                    }
                    session.durationMs?.takeIf { it > 0L }?.let { duration ->
                        val progress = (session.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                        Box(
                            modifier = Modifier.fillMaxWidth().height(8.dp)
                                .background(NuvioTheme.colors.TextSecondary.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth(progress).height(8.dp)
                                    .background(Color(0xFFFF8A32), RoundedCornerShape(8.dp))
                            )
                        }
                    }
                    Text(
                        text = "${session.state.replaceFirstChar { it.uppercase() }} Ã‚Â· ${formatPosition(session.positionMs)}" +
                            (session.durationMs?.takeIf { it > 0L }?.let { " / ${formatPosition(it)}" } ?: ""),
                        color = NuvioTheme.colors.TextSecondary
                    )
                    if (session.isGuest) {
                        Text(
                            text = state.guestName?.let { "Guest: $it" } ?: "Guest session",
                            color = NuvioTheme.colors.TextPrimary
                        )
                        ConnectButton(label = "End guest session", onClick = viewModel::endGuestSession)
                    }
                    ConnectButton(label = "Stop playback", onClick = viewModel::stopPlayback)
                }
            }
        }

        if (state.activeSession?.isGuest != true && state.guestName != null) {
            ConnectCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Guest: ${state.guestName}", color = NuvioTheme.colors.TextPrimary, modifier = Modifier.weight(1f))
                    ConnectButton(label = "End guest session", onClick = viewModel::endGuestSession)
                }
            }
        }

        ConnectCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (state.accountConnected) "Signed in Ã‚Â· this TV appears on account phones" else "Guest access only Ã‚Â· sign in on the TV to appear on account phones",
                    color = NuvioTheme.colors.TextSecondary
                )
                ChallengeSection(state = state, viewModel = viewModel)
            }
        }

        ConnectCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Connected devices", color = NuvioTheme.colors.TextPrimary, fontWeight = FontWeight.Medium)
                if (state.connectedDevices.isEmpty()) {
                    Text(
                        "Phones on the same account appear here automatically. Guests use the code above.",
                        color = NuvioTheme.colors.TextSecondary
                    )
                } else {
                    state.connectedDevices.forEach { device ->
                        Text("${device.name} Ã‚Â· ${device.platform} Ã‚Â· ${device.status}", color = NuvioTheme.colors.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChallengeSection(state: ConnectUiState, viewModel: ConnectViewModel) {
    val challenge = state.challenge
    // Show a fresh 8-digit code as soon as this screen opens, so a phone or remote that tries
    // to connect for the first time can read the code on the TV.
    LaunchedEffect(challenge?.challengeId) {
        if (challenge == null) viewModel.requestPairingCode()
    }
    if (challenge == null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Connect a phone or remote", color = NuvioTheme.colors.TextPrimary, fontWeight = FontWeight.Medium)
            Text(
                "Show the 8-digit code on this TV. Enter it on the phone or remote the first time it connects.",
                color = NuvioTheme.colors.TextSecondary
            )
            ConnectButton(label = "Show pairing code", onClick = viewModel::requestPairingCode)
        }
        return
    }
    // The deadline is fixed when the code arrives (monotonic clock). Leaving and re-entering
    // this screen shows the true time left or the expired state, not a fresh countdown.
    var nowTick by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(challenge.challengeId) {
        while (true) {
            delay(250)
            nowTick = SystemClock.elapsedRealtime()
        }
    }
    val remaining = if (challenge.localExpiresAtElapsedMs > 0L) {
        (challenge.localExpiresAtElapsedMs - nowTick).coerceAtLeast(0L)
    } else {
        ConnectPolicy.remainingMs(challenge.expiresAtMs, challenge.issuedAtServerMs)
    }
    val expired = remaining <= 0L
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Pair a guest", color = NuvioTheme.colors.TextPrimary, fontWeight = FontWeight.Medium)
        if (expired) {
            Text("This code expired. Make a fresh code.", color = NuvioTheme.colors.TextSecondary)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                challenge.codeGroups.forEach { group ->
                    Box(
                        modifier = Modifier
                            .background(NuvioTheme.colors.BackgroundCard, RoundedCornerShape(10.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = group,
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = NuvioTheme.colors.TextPrimary
                        )
                    }
                }
                Text("Expires in ${formatCountdown(remaining)}", color = NuvioTheme.colors.TextSecondary)
            }
            challenge.qrPayload?.let { payload ->
                Text("Or scan with the Rooster TV phone app", color = NuvioTheme.colors.TextSecondary)
                QrCode(payload)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConnectButton(label = "New code", onClick = viewModel::requestPairingCode)
            ConnectButton(label = "Cancel", onClick = viewModel::cancelPairingCode)
        }
    }
}

@Composable
internal fun PromptCard(prompt: ConnectPrompt, armed: Boolean, viewModel: ConnectViewModel) {
    val declineFocus = remember(prompt.promptId) { FocusRequester() }
    LaunchedEffect(prompt.promptId) {
        runCatching { declineFocus.requestFocus() }
    }
    var pin by remember(prompt.promptId) { mutableStateOf("") }
    var pinError by remember(prompt.promptId) { mutableStateOf<String?>(null) }
    var verifying by remember(prompt.promptId) { mutableStateOf(false) }
    ConnectCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = prompt.purposeLabel,
                style = MaterialTheme.typography.titleLarge,
                color = NuvioTheme.colors.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
            prompt.title?.let { Text(it, color = NuvioTheme.colors.TextPrimary) }
            prompt.requesterLabel?.let { label ->
                Text("From: $label${if (prompt.hasCurrentPlayback) " Ã‚Â· current program keeps playing" else ""}", color = NuvioTheme.colors.TextSecondary)
            }
            if (prompt.purpose == "hostSource") {
                Text(
                    "Access is for this item only. Viewing history stays with the guest.",
                    color = NuvioTheme.colors.TextSecondary
                )
                prompt.scope?.let { Text("Scope: ${if (it == "tv_source") "TV source" else "Stream"}", color = NuvioTheme.colors.TextSecondary) }
            }
            if (prompt.purpose == "profileUnlock") {
                val profileId = prompt.profileId
                Text(
                    "Enter this profile's PIN on the TV. PIN digits are never sent to the phone.",
                    color = NuvioTheme.colors.TextSecondary
                )
                if (profileId == null) {
                    Text(
                        "This TV cannot verify that profile. Decline this request.",
                        color = NuvioTheme.colors.TextSecondary
                    )
                } else {
                    PinDots(pin.length)
                    pinError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (verifying) {
                        Text("Checking PINÃ¢â‚¬Â¦", color = NuvioTheme.colors.TextSecondary, fontSize = 12.sp)
                    }
                    if (!armed) {
                        Text("Preparing local confirmationÃ¢â‚¬Â¦", color = NuvioTheme.colors.TextSecondary, fontSize = 12.sp)
                    }
                    ConnectPinPad(
                        onDigit = { digit ->
                            if (armed && !verifying && pin.length < 4) {
                                val next = pin + digit
                                pin = next
                                pinError = null
                                if (next.length == 4) {
                                    verifying = true
                                    viewModel.approveProfileUnlock(prompt, next) { error ->
                                        verifying = false
                                        if (error != null) {
                                            pinError = error
                                            pin = ""
                                        }
                                    }
                                }
                            }
                        },
                        onBackspace = { if (!verifying && pin.isNotEmpty()) pin = pin.dropLast(1) },
                        onCancel = { viewModel.decline(prompt, localInputFresh = true) }
                    )
                }
            }
            if (!armed) {
                Text("Preparing local confirmationÃ¢â‚¬Â¦", color = NuvioTheme.colors.TextSecondary, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectButton(
                    label = if (prompt.purpose == "replacePlayback") "Keep watching" else "Decline",
                    enabled = armed,
                    modifier = Modifier.focusRequester(declineFocus),
                    onClick = { viewModel.decline(prompt, localInputFresh = true) }
                )
                if (prompt.purpose != "profileUnlock") {
                    ConnectButton(
                        label = if (prompt.purpose == "hostSource") "Allow for this item" else "Allow",
                        enabled = armed,
                        onClick = { viewModel.approve(prompt, localInputFresh = true) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LanPairingSection(receiverName: String) {
    val context = LocalContext.current.applicationContext
    ConnectButton(label = if (LanPairingPreview.enabled) "Stop local pairing" else "Start local pairing", onClick = {
        LanPairingPreview.toggle(context, receiverName)
    })
    if (LanPairingPreview.enabled) {
        ConnectButton(label = "New guest code", onClick = LanPairingPreview::renewQr)
    }
    ConnectButton(label = "Forget all local controllers", onClick = {
        LanPairingPreview.forgetControllers(context, receiverName)
    })
    LanPairingPreview.localEndpoint?.let { Text("TV local address: $it") }
    LanPairingPreview.error?.let { Text(it) }
    if (LanPairingPreview.enabled) {
        ConnectCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Guest pairing", color = NuvioTheme.colors.TextPrimary, fontWeight = FontWeight.SemiBold)
                Text("Scan the RoosterTV barcode or enter this code on a guest remote.", color = NuvioTheme.colors.TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    LanPairingPreview.guestCode?.let { code ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Guest code", color = NuvioTheme.colors.TextSecondary)
                            Text(code, fontFamily = FontFamily.Monospace, fontSize = 24.sp, color = NuvioTheme.colors.TextPrimary)
                        }
                    }
                    LanPairingPreview.qr?.let { QrCode(it) }
                }
            }
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface LanConnectAuthEntryPoint {
    fun authManager(): AuthManager
}

internal object LanPairingPreview {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listener: Job? = null
    private var networkCallbackRegistered = false
    private var playerSession: LanConnectPlayerSession? = null
    private var revoking = false
    private var issueQr: (() -> Unit)? = null
    private var qrExpiry: Job? = null
    var enabled by mutableStateOf(false)
        private set
    var localEndpoint by mutableStateOf<String?>(null)
        private set
    var guestCode by mutableStateOf<String?>(null)
        private set
    var qr by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun renewQr() { issueQr?.invoke() }

    private fun stopListener() {
        playerSession?.stopReceiver()
        listener?.cancel()
    }

    fun forgetControllers(context: Context, receiverName: String) {
        if (revoking) return
        revoking = true
        stopListener()
        scope.launch {
            try {
                val pairings = LanConnectPairings(context.getSharedPreferences("connect_lan_pairings", Context.MODE_PRIVATE))
                val cleared = kotlinx.coroutines.withContext(Dispatchers.IO) { pairings.revokeAll() }
                error = if (cleared) null else "Local controllers could not be removed."
            } finally {
                listener?.join()
                revoking = false
                startIfEnabled(context, receiverName)
            }
        }
    }

    fun startIfEnabled(context: Context, receiverName: String) {
        watchForLocalNetwork(context, receiverName)
        if (receiverPreferences(context).getBoolean("receiver_enabled", true)) start(context, receiverName)
    }

    private fun watchForLocalNetwork(context: Context, receiverName: String) {
        if (networkCallbackRegistered || android.os.Build.VERSION.SDK_INT < 24) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: android.net.Network, properties: android.net.LinkProperties) {
                scope.launch {
                    if (network == connectivity.activeNetwork &&
                        receiverPreferences(context).getBoolean("receiver_enabled", true)
                    ) start(context, receiverName)
                }
            }
        }
        networkCallbackRegistered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
    }

    fun toggle(context: Context, receiverName: String) {
        val enable = !enabled
        receiverPreferences(context).edit().putBoolean("receiver_enabled", enable).apply()
        if (enable) start(context, receiverName) else stopListener()
    }

    private fun receiverPreferences(context: Context) =
        context.getSharedPreferences("connect_lan_pairings", Context.MODE_PRIVATE)

    private fun start(context: Context, receiverName: String) {
        if (enabled || revoking) return
        error = null
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(network)
        val address = connectivity.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
        if (address == null || capabilities == null ||
            !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) {
            error = "Connect the TV to a local Wi-Fi or Ethernet network."
            return
        }
        enabled = true
        val pairings = LanConnectPairings(context.getSharedPreferences("connect_lan_pairings", Context.MODE_PRIVATE))
        val playback = LanConnectPlayerSession()
        playerSession = playback
        listener = scope.launch {
            var networkChanged = false
            val networkWatch = launch {
                while (true) {
                    delay(1000)
                    if (connectivity.activeNetwork != network ||
                        connectivity.getLinkProperties(network)?.linkAddresses?.none { it.address == address } != false
                    ) {
                        networkChanged = true
                        stopListener()
                    }
                }
            }
            var cachedAccount: LanConnectAccountIdentity? = null
            var cachedExpiresAt = 0L
            try {
                listenForLanConnect(
                    context.getSystemService(NsdManager::class.java), address, receiverName,
                    pairings, { port, pin ->
                        localEndpoint = "${address.hostAddress}:$port"
                        issueQr = {
                            qrExpiry?.cancel()
                            val secret = pairings.beginPairing()
                            val keyPin = checkNotNull(LanConnectAccountCredential.decode(pin))
                            val secretBytes = checkNotNull(LanConnectAccountCredential.decode(secret))
                            val endpoint = address.address + byteArrayOf((port ushr 8).toByte(), port.toByte())
                            guestCode = "RT1-" + LanConnectAccountCredential.encode(endpoint + keyPin + secretBytes)
                            qr = JSONObject().put("v", 1).put("host", address.hostAddress)
                                .put("port", port).put("pin", pin).put("secret", secret).toString()
                            qrExpiry = launch {
                                delay(120_000)
                                qr = null
                                guestCode = null
                                pairings.cancelPairing()
                            }
                        }
                    }, playback,
                    accountIdentity = accountCredential@{ identity ->
                        val now = System.currentTimeMillis() / 1000L
                        cachedAccount?.takeIf { it.stillSignedIn() && cachedExpiresAt > now + 15 }
                            ?.let { return@accountCredential it }
                        val issuerBytes = LanConnectAccountCredential.decode(BuildConfig.ACCOUNT_DEVICE_ISSUER_SPKI)
                        if (issuerBytes == null) null else {
                            val auth = EntryPointAccessors.fromApplication(
                                context.applicationContext, LanConnectAuthEntryPoint::class.java
                            ).authManager()
                            val owner = auth.currentUserId
                            if (owner == null) null else {
                                val issuer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(issuerBytes))
                                val point = identity.publicKey.w
                                val x = LanConnectAccountCredential.encode(LanConnectAccountCredential.coordinate(point.affineX))
                                val y = LanConnectAccountCredential.encode(LanConnectAccountCredential.coordinate(point.affineY))
                                val encoded = auth.requestLocalDeviceCredential(owner, x, y)
                                val verified = encoded?.let { LanConnectAccountCredential.verify(it, issuer, now) }
                                if (encoded == null || verified == null || verified.deviceKey.w != point) null else {
                                    LanConnectAccountIdentity(encoded, issuer) { auth.currentUserId == owner }.also {
                                        cachedAccount = it
                                        cachedExpiresAt = verified.expiresAt
                                    }
                                }
                            }
                        }
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Local pairing could not start."
            } finally {
                playerSession = null
                networkWatch.cancel()
                qrExpiry?.cancel()
                qrExpiry = null
                issueQr = null
                localEndpoint = null
                pairings.cancelPairing()
                qr = null
                guestCode = null
                enabled = false
                if (networkChanged) scope.launch { startIfEnabled(context, receiverName) }
            }
        }
    }
}

@Composable
private fun QrCode(payload: String) {
    val matrix = remember(payload) {
        runCatching {
            QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 29, 29)
        }.getOrNull()
    } ?: return
    val size = matrix.width
    Canvas(modifier = Modifier.size(160.dp).background(Color.White, RoundedCornerShape(6.dp)).padding(6.dp)) {
        val cell = this.size.width / size
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * cell, y * cell),
                        size = Size(cell, cell)
                    )
                }
            }
        }
    }
}

@Composable
internal fun ConnectCard(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(NuvioTheme.colors.BackgroundCard, RoundedCornerShape(12.dp))
            .padding(18.dp)
    ) { content() }
}

@Composable
internal fun ConnectButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier,
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        shape = CardDefaults.shape(shape = RoundedCornerShape(10.dp))
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            color = if (enabled) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatCountdown(remainingMs: Long): String {
    val totalSeconds = (remainingMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}

private fun formatPosition(positionMs: Long): String {
    val totalSeconds = (positionMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

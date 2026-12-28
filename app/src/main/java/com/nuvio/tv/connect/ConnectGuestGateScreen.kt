@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.ui.theme.NuvioTheme

/**
 * Neutral landing shown after guest playback ends. It carries no guest or host content and
 * stays until a person deliberately selects a local profile on the TV.
 */
@Composable
fun ConnectGuestGateScreen(
    viewModel: ConnectViewModel = hiltViewModel(),
    onSignIn: (() -> Unit)? = null
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val locks by viewModel.profileLocks.collectAsStateWithLifecycle()
    var pickingProfile by remember { mutableStateOf(false) }
    var pinTarget by remember { mutableStateOf<Int?>(null) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val primaryFocus = remember { FocusRequester() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NuvioTheme.colors.Background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Guest",
                style = MaterialTheme.typography.headlineLarge,
                color = NuvioTheme.colors.TextPrimary,
                fontWeight = FontWeight.Bold
            )
            state.lastError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            when {
                pinTarget != null -> {
                    val pid = pinTarget!!
                    Text(
                        "Enter the profile PIN on this TV",
                        style = MaterialTheme.typography.titleMedium,
                        color = NuvioTheme.colors.TextPrimary
                    )
                    PinDots(pin.length)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    ConnectPinPad(
                        onDigit = { digit ->
                            if (pin.length < 4) pin += digit
                            error = null
                            if (pin.length == 4) {
                                val entered = pin
                                if (locks[pid] == true) {
                                    viewModel.selectLocalProfile(pid, entered) { message ->
                                        if (message == null) {
                                            pinTarget = null
                                            pin = ""
                                        } else {
                                            error = message
                                            pin = ""
                                        }
                                    }
                                } else {
                                    pinTarget = null
                                    pin = ""
                                }
                            }
                        },
                        onBackspace = {
                            if (pin.isNotEmpty()) pin = pin.dropLast(1)
                        },
                        onCancel = {
                            pinTarget = null
                            pin = ""
                            error = null
                        }
                    )
                }
                pickingProfile -> {
                    Text(
                        "Choose a profile",
                        style = MaterialTheme.typography.titleLarge,
                        color = NuvioTheme.colors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (profiles.isEmpty()) {
                        Text(
                            "Sign in or pair a guest to continue.",
                            color = NuvioTheme.colors.TextSecondary
                        )
                    }
                    profiles.forEach { profile ->
                        Button(
                            onClick = {
                                error = null
                                if (locks[profile.id] == true) {
                                    pinTarget = profile.id
                                    pin = ""
                                } else {
                                    viewModel.selectLocalProfile(profile.id, null) { message -> error = message }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(profile.name)
                        }
                    }
                    Button(onClick = { pickingProfile = false }) {
                        Text("Back")
                    }
                }
                else -> {
                    Text(
                        "Choose a profile on this TV to return to household viewing.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.colors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { pickingProfile = true },
                        modifier = Modifier.focusRequester(primaryFocus)
                    ) {
                        Text("Choose profile")
                    }
                    // The gate must still allow the next visitor to pair a code, and a household
                    // member to sign in, without leaving the guest screen.
                    if (state.challenge == null) {
                        Button(onClick = viewModel::requestPairingCode) {
                            Text("Pair a guest")
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            ChallengeSection(state = state, viewModel = viewModel)
                        }
                    }
                    if (onSignIn != null && !state.accountConnected) {
                        Button(onClick = onSignIn) {
                            Text("Sign in on this TV")
                        }
                    }
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        runCatching { primaryFocus.requestFocus() }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PinDots(length: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(4) { index ->
            Box(
                modifier = Modifier
                    .background(
                        if (index < length) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.BackgroundCard,
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    text = if (index < length) "●" else "○",
                    color = if (index < length) NuvioTheme.colors.Background else NuvioTheme.colors.TextSecondary
                )
            }
        }
    }
}

/** D-pad-friendly numeric PIN pad. PIN digits are used locally only and never sent over Connect. */
@Composable
internal fun ConnectPinPad(
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { digit ->
                    Button(onClick = { onDigit(digit) }) {
                        Text(digit, modifier = Modifier.padding(horizontal = 10.dp))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { onDigit("0") }) {
                Text("0", modifier = Modifier.padding(horizontal = 10.dp))
            }
            Button(onClick = onBackspace) { Text("Delete") }
            Button(onClick = onCancel) { Text("Cancel") }
        }
    }
}

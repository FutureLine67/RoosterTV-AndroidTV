@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.nuvio.tv.connect.ConnectNextOffer
import com.nuvio.tv.ui.theme.NuvioTheme

/**
 * Local Up Next card for Connect playback. Advancing always needs a deliberate local press, so
 * guest and host-source sessions satisfy the backend's fresh-consent rule.
 */
@Composable
fun ConnectUpNextOverlay(
    offer: ConnectNextOffer,
    onPlayNext: () -> Unit,
    onKeepWatching: () -> Unit,
    modifier: Modifier = Modifier
) {
    val playFocus = remember(offer.sessionId, offer.itemId) { FocusRequester() }
    LaunchedEffect(offer.sessionId, offer.itemId) {
        runCatching { playFocus.requestFocus() }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .padding(32.dp),
        contentAlignment = Alignment.BottomEnd
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 6.dp,
            colors = SurfaceDefaults.colors(containerColor = NuvioTheme.colors.BackgroundCard),
            modifier = Modifier.widthIn(max = 460.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Up next",
                    style = MaterialTheme.typography.labelLarge,
                    color = NuvioTheme.colors.TextSecondary
                )
                Text(
                    text = offer.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = NuvioTheme.colors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (offer.countdownSec > 0) "Ready in ${offer.countdownSec}s" else "Ready to play next",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextSecondary
                )
                if (offer.requiresLocalConsent) {
                    Text(
                        text = "Choose Play next on this TV to continue.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onPlayNext,
                        modifier = Modifier.focusRequester(playFocus)
                    ) {
                        Text("Play next")
                    }
                    Button(onClick = onKeepWatching) {
                        Text("Keep watching")
                    }
                }
            }
        }
    }
}

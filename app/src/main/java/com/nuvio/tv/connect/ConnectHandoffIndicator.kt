package com.nuvio.tv.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** Persistent, non-focusable receiver status above Home and playback. */
@Composable
fun ConnectHandoffIndicator(state: ConnectUiState) {
    if (state.receiverId == null && state.presence == ConnectPresence.OFFLINE) return
    val label = when (state.presence) {
        ConnectPresence.READY -> "Rooster TV Connect · Handoff on"
        ConnectPresence.CONNECTING, ConnectPresence.STALE -> "Rooster TV Connect · Reconnecting"
        ConnectPresence.BACKGROUND -> "Rooster TV Connect · In background"
        ConnectPresence.OFFLINE, ConnectPresence.ERROR -> "Rooster TV Connect · Offline"
    }
    Box(
        modifier = Modifier
            .background(Color(0xFFB35600), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

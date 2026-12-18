package com.nuvio.tv.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R

@Composable
internal fun RoosterState(message: String, playback: Boolean = false) {
    val detail = message.lowercase()
    val expression = when {
        "maintenance" in detail || "503" in detail -> R.drawable.rooster_sleepy
        "network" in detail || "timeout" in detail || "timed out" in detail ||
            "connect" in detail || "offline" in detail || "resolve host" in detail -> R.drawable.rooster_nervous
        playback -> R.drawable.rooster_shocked
        "not found" in detail || "404" in detail || "no streams" in detail -> R.drawable.rooster_confused
        else -> R.drawable.rooster_dizzy
    }
    Image(painterResource(expression), contentDescription = null, modifier = Modifier.size(82.dp))
}

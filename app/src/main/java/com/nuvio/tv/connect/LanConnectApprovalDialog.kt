package com.nuvio.tv.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
internal fun LanConnectApprovalDialog() {
    val pending by LanConnectApproval.prompt.collectAsState()
    val request = pending ?: return
    Dialog(onDismissRequest = { request.answer.complete(false) }) {
        Surface {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Replace current playback?")
                Text(request.title)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectButton(label = "Keep watching", onClick = { request.answer.complete(false) })
                    ConnectButton(label = "Play on TV", onClick = { request.answer.complete(true) })
                }
            }
        }
    }
}

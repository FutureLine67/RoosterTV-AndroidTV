package com.nuvio.tv.livetv.sports

import androidx.compose.runtime.*
import androidx.hilt.navigation.compose.hiltViewModel
import com.roostertv.local.*

@Composable
fun LocalTvPage(
    onLive: () -> Unit,
    player: SportsViewModel = hiltViewModel(),
    access: SportsWatchViewModel = hiltViewModel(),
) {
    val profile by access.currentProfile.collectAsState()
    val channels by access.allowedChannels.collectAsState()
    val feeds = remember(channels) { channels.filter { it.sourceId != SportsAddonSource.SOURCE_ID }.map {
        Feed(it, it.name, it.logo, listOfNotNull(it.tvgId, it.tvgName, it.group).joinToString(" "))
    } }
    LocalPanel(profile, feeds, request = { zip -> loadLocal(profile, zip, player.localToken()) },
        play = { if (profile == access.currentProfile.value && access.mayPlay(it)) {
            player.watchChannel(it)
            onLive()
        } }, tv = true)
}

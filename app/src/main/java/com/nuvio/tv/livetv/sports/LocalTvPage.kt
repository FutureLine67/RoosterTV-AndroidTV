package com.nuvio.tv.livetv.sports

import androidx.compose.runtime.*
import androidx.hilt.navigation.compose.hiltViewModel
import com.roostertv.local.*

@Composable
fun LocalTvPage(
    onLive: () -> Unit,
    player: SportsViewModel = hiltViewModel(),
    access: SportsWatchViewModel = hiltViewModel(),
    guide: com.nuvio.tv.livetv.ui.LiveTvViewModel = hiltViewModel(),
    settings: com.nuvio.tv.livetv.ui.LiveTvSettingsViewModel = hiltViewModel(),
) {
    val profile by access.currentProfile.collectAsState()
    LaunchedEffect(profile) {
        // Refresh shared IPTV sources before resolving the backend's starred
        // local stations against the available main Live TV lineup.
        settings.cloudSync.syncNow()
    }
    val channels by access.allowedLocalChannels.collectAsState()
    val feeds = remember(channels) { channels.filter {
        it.sourceId != SportsAddonSource.SOURCE_ID
    }.map {
        Feed(it, it.name, it.logo, listOfNotNull(it.tvgId, it.tvgName, it.group).joinToString(" "))
    } }
    LocalPanel(profile, feeds, request = { zip -> loadLocal(profile, zip, player.localToken()) },
        guideNow = { channel, now ->
            listOfNotNull(
                guide.currentProgram(channel.key, now)?.title?.let { "Now $it" },
                guide.nextProgram(channel.key, now)?.title?.let { "Next $it" },
            ).joinToString(" · ").takeIf { it.isNotBlank() }
        },
        play = { if (profile == access.currentProfile.value && access.mayPlayLocal(it)) {
            player.watchChannel(it)
            onLive()
        } }, tv = true)
}

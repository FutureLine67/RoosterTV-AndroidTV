@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Power
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Reorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun ContentDiscoverySettingsContent(
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToHomeRows: () -> Unit,
    showPlugins: Boolean,
    showHomeRows: Boolean,
    initialFocusRequester: FocusRequester?,
    onSkip: (() -> Unit)? = null,
    showAddons: Boolean = com.nuvio.tv.core.build.AppFeaturePolicy.pluginsEnabled
) {
    val jump = LocalSettingsSearchJump.current
    var pageId by rememberSaveable(jump) { mutableStateOf(if (jump?.destination?.livePage != null) IPTV_PAGE else null) }
    var returnFocus by rememberSaveable { mutableStateOf(FOCUS_TOP) }
    val fallbackIptvRequester = remember { FocusRequester() }
    val iptvRequester = initialFocusRequester ?: fallbackIptvRequester
    val hubServersRequester = remember { FocusRequester() }
    val serversRequester = remember { FocusRequester() }
    val serverRequester = remember { FocusRequester() }
    var returningToHub by remember { mutableStateOf(false) }

    BackHandler(enabled = pageId != null && jump == null) {
        pageId = if (pageId == SERVERS_PAGE || pageId == IPTV_PAGE) null else SERVERS_PAGE
        if (pageId == null) returningToHub = true
    }

    LaunchedEffect(pageId) {
        val requester = when (pageId) {
            null -> when {
                returningToHub && returnFocus == FOCUS_SERVERS -> hubServersRequester
                returningToHub || onSkip != null -> initialFocusRequester
                else -> null
            }
            IPTV_PAGE -> iptvRequester.takeIf { jump?.destination?.livePage == null }
            SERVERS_PAGE -> serversRequester
            else -> serverRequester
        } ?: return@LaunchedEffect
        returningToHub = false
        runCatching { requester.requestFocus() }
    }

    when (val page = pageId) {
        IPTV_PAGE -> LiveTvSettingsContent(
            page = LiveTvPage.HUB,
            initialFocusRequester = iptvRequester,
            onOpenSharing = if (onSkip != null) null else ({
                com.nuvio.tv.settings.sharing.SharingLaunch.pending.value =
                    com.nuvio.tv.settings.sharing.SharingLaunch.Mode.SYNC
            })
        )
        null -> ContentDiscoveryHub(
            onSkip = onSkip,
            showAddons = showAddons,
            onNavigateToIptv = {
                returnFocus = FOCUS_TOP
                pageId = IPTV_PAGE
            },
            onNavigateToAddons = {
                returnFocus = FOCUS_ADDONS
                onNavigateToAddons()
            },
            onNavigateToPlugins = {
                returnFocus = FOCUS_PLUGINS
                onNavigateToPlugins()
            },
            onNavigateToHomeRows = {
                returnFocus = FOCUS_ROWS
                onNavigateToHomeRows()
            },
            onNavigateToServers = {
                returnFocus = FOCUS_SERVERS
                pageId = SERVERS_PAGE
            },
            showPlugins = showPlugins,
            showHomeRows = showHomeRows,
            initialFocusRequester = initialFocusRequester,
            returnFocus = when {
                returnFocus == FOCUS_ROWS && !showHomeRows -> FOCUS_TOP
                returnFocus == FOCUS_PLUGINS && !showPlugins -> FOCUS_TOP
                else -> returnFocus
            },
            serversFocusRequester = hubServersRequester
        )
        SERVERS_PAGE -> MediaServersSettingsContent(
            initialFocusRequester = serversRequester,
            onOpenServer = { pageId = it }
        )
        else -> MediaServerSettingsContent(
            connectionId = page,
            initialFocusRequester = serverRequester,
            onOpenServer = { pageId = it },
            onBack = { pageId = SERVERS_PAGE }
        )
    }
}

@Composable
private fun ContentDiscoveryHub(
    onSkip: (() -> Unit)?,
    showAddons: Boolean,
    onNavigateToIptv: () -> Unit,
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToHomeRows: () -> Unit,
    onNavigateToServers: () -> Unit,
    showPlugins: Boolean,
    showHomeRows: Boolean,
    initialFocusRequester: FocusRequester?,
    returnFocus: String,
    serversFocusRequester: FocusRequester
) {
    // The first row takes focus on entry unless we're coming back from another row's screen.
    fun focusModifier(target: Boolean): Modifier =
        if (initialFocusRequester != null && target) Modifier.focusRequester(initialFocusRequester) else Modifier

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(if (onSkip == null) R.string.settings_content_discovery else R.string.source_setup_title),
            subtitle = stringResource(if (onSkip == null) R.string.settings_content_discovery_subtitle else R.string.source_setup_hint)
        )
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.settings_iptv_title),
                subtitle = stringResource(R.string.iptv_settings_playlists_tv_guide_and_channel_options),
                onClick = onNavigateToIptv,
                leadingIcon = Icons.Default.LiveTv,
                modifier = focusModifier(returnFocus == FOCUS_TOP)
            )
            if (showHomeRows) {
                SettingsActionRow(
                    title = stringResource(R.string.settings_home_screen_rows),
                    subtitle = stringResource(R.string.settings_home_screen_rows_subtitle),
                    onClick = onNavigateToHomeRows,
                    leadingIcon = Icons.Default.Reorder,
                    modifier = focusModifier(returnFocus == FOCUS_ROWS)
                )
            }
            if (showAddons) SettingsActionRow(
                title = stringResource(R.string.addon_title),
                subtitle = stringResource(R.string.settings_content_discovery_addons_subtitle),
                onClick = onNavigateToAddons,
                leadingIcon = Icons.Default.Extension,
                modifier = focusModifier(returnFocus == FOCUS_ADDONS)
            )
            SettingsActionRow(
                title = stringResource(R.string.settings_media_servers),
                subtitle = stringResource(R.string.settings_media_servers_subtitle),
                onClick = onNavigateToServers,
                leadingIcon = Icons.Default.Dns,
                modifier = focusModifier(returnFocus == FOCUS_SERVERS).focusRequester(serversFocusRequester)
            )
            if (showPlugins) {
                SettingsActionRow(
                    title = stringResource(R.string.plugin_title),
                    subtitle = stringResource(R.string.settings_content_discovery_plugins_subtitle),
                    onClick = onNavigateToPlugins,
                    leadingIcon = Icons.Default.Power,
                    modifier = focusModifier(returnFocus == FOCUS_PLUGINS)
                )
            }
            if (onSkip != null) SettingsActionRow(
                title = stringResource(R.string.source_setup_later),
                subtitle = null,
                onClick = onSkip
            )
        }
    }
}

private const val IPTV_PAGE = "iptv"
private const val FOCUS_SERVERS = "servers"
private const val FOCUS_ROWS = "rows"
private const val SERVERS_PAGE = "servers"
private const val FOCUS_TOP = "top"
private const val FOCUS_ADDONS = "addons"
private const val FOCUS_PLUGINS = "plugins"

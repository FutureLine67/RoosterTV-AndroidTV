package com.nuvio.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.ui.screens.addon.AddonManagementAccess
import com.nuvio.tv.ui.screens.addon.EssentialAddonSetupScreen
import com.nuvio.tv.ui.screens.plugin.PluginScreen

/** The same source editors as Settings, with a session-only exit for offline use. */
@Composable
internal fun AddSourceScreen(profile: UserProfile?, essential: Boolean, onSkip: () -> Unit) {
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler { if (editor == null) onSkip() else editor = null }
    when (editor) {
        "addons" -> EssentialAddonSetupScreen(onSkip = { editor = null })
        "plugins" -> PluginScreen(onBackPress = { editor = null })
        else -> SettingsStandaloneScaffold(
            title = stringResource(R.string.source_setup_title),
            subtitle = stringResource(R.string.source_setup_hint)
        ) {
            ContentDiscoverySettingsContent(
                onNavigateToAddons = { editor = "addons" },
                onNavigateToPlugins = { editor = "plugins" },
                onNavigateToHomeRows = {},
                showAddons = AppFeaturePolicy.pluginsEnabled && !AddonManagementAccess.isReadOnly(profile),
                showPlugins = AppFeaturePolicy.pluginsEnabled && !essential && profile?.usesPrimaryPlugins != true,
                showHomeRows = false,
                initialFocusRequester = remember { FocusRequester() },
                onSkip = onSkip
            )
        }
    }
}

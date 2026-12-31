@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.hilt.navigation.compose.hiltViewModel
import com.nuvio.tv.ui.screens.profile.ProfileSelectionViewModel
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R

@Composable
internal fun ProfileSettingsContent(
    onManageProfiles: () -> Unit,
    onSwitchProfile: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null,
    viewModel: ProfileSelectionViewModel = hiltViewModel()
) {
    val active by viewModel.activeProfileId.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val avatars by viewModel.avatarCatalog.collectAsState()
    val profile = profiles.firstOrNull { it.id == active }
    var editing by remember(active) { mutableStateOf(false) }
    if (editing) ActiveProfileDialog { editing = false }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.profile_title),
            subtitle = stringResource(R.string.profile_subtitle)
        )
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(title = profile?.name ?: "Current profile", subtitle = "Edit current profile", onClick = { editing = true }, leadingContent = { profile?.let { current ->
            ProfileAvatarCircle(name = current.name, colorHex = current.avatarColorHex, size = 48.dp, avatarImageUrl = current.avatarUrl?.takeIf { it.isNotBlank() } ?: avatars.firstOrNull { it.id == current.avatarId }?.imageUrl)
        } })
            SettingsActionRow(
                title = stringResource(R.string.profile_manage_button),
                subtitle = null,
                onClick = onManageProfiles,
                modifier = if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                }
            )
            SettingsActionRow(
                title = "Switch profile",
                subtitle = "Choose a different profile",
                onClick = onSwitchProfile
            )
        }
    }
}

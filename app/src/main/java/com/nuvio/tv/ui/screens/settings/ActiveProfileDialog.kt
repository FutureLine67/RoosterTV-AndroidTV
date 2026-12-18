package com.nuvio.tv.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.sync.SetProfilePinResult
import com.nuvio.tv.ui.screens.profile.*
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun ActiveProfileDialog(vm: ProfileSelectionViewModel = hiltViewModel(), close: () -> Unit) {
    val active by vm.activeProfileId.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val profile = profiles.firstOrNull { it.id == active } ?: return
    val owner = vm.accountId
    val locks by vm.profilePinEnabled.collectAsState()
    val working by vm.isPinOperationInProgress.collectAsState()
    val saving by vm.isSaving.collectAsState()
    val avatars by vm.avatarCatalog.collectAsState()
    var editor by remember(active) { mutableStateOf(false) }
    var phone by remember(active) { mutableStateOf(false) }
    var pin by remember(active) { mutableStateOf<ProfilePinOverlayState?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf("") }
    var pickingFor by remember { mutableStateOf<Pair<String?, Int>?>(null) }
    fun finished(ok: Boolean) {
        result = if (ok) "Profile updated" else "Could not save or refresh the profile. Check your connection and try again."
        if (ok) phone = false
        editor = false
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && pickingFor == (owner to active)) {
            vm.changeActiveProfile(profile, profile, owner, uri, done = ::finished)
        }
        pickingFor = null
    }
    val step = pin
    Dialog(onDismissRequest = {
        if (!saving && !working) when {
            step != null -> pin = null
            editor -> editor = false
            phone -> phone = false
            else -> close()
        }
    }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        when {
            step != null -> ProfilePinOverlay(step, working, error, { error = null }, { pin = null }) { value ->
                when (step) {
                    is ProfilePinOverlayState.VerifyCurrentForChange -> vm.verifyProfilePin(active, value) {
                        if (it.getOrNull()?.unlocked == true) {
                            error = null
                            pin = ProfilePinOverlayState.Set(profile, value)
                        } else error = "Could not verify the current PIN. Try again later."
                    }
                    is ProfilePinOverlayState.Set -> vm.setProfilePin(active, value, step.currentPin) {
                        when (it) {
                            SetProfilePinResult.Success -> { result = "PIN saved"; pin = null }
                            SetProfilePinResult.CurrentPinRequired -> pin = ProfilePinOverlayState.VerifyCurrentForChange(profile)
                            else -> error = "Could not save this PIN. Please retry."
                        }
                    }
                    is ProfilePinOverlayState.VerifyCurrentForRemove -> vm.clearProfilePin(active, value) {
                        if (it) { result = "PIN removed"; pin = null } else error = "Could not remove PIN. Check your PIN and try again."
                    }
                    else -> pin = null
                }
            }
            editor -> EditProfileOverlay(profile, avatars, emptyList(), false, saving,
                vm::getAvatarImageUrl, { editor = false }) {
                vm.changeActiveProfile(profile, it, owner, done = ::finished)
            }
            else -> Column(
                Modifier.width(530.dp).background(NuvioTheme.colors.BackgroundElevated)
                    .verticalScroll(rememberScrollState()).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Profile Settings · ${profile.name}", color = NuvioTheme.colors.TextPrimary)
                Text(if (saving) "Syncing…" else result, color = NuvioTheme.colors.TextSecondary)
                if (phone) {
                    val link = "https://roostertv.nolanslab.cc/account/#avatar-$active"
                    Image(remember(link) { QrCodeGenerator.generate(link).asImageBitmap() },
                        "Open profile on phone", Modifier.size(160.dp))
                    Text(link, color = Color.White)
                    SettingsActionRow("Refresh profile", "Use the same account on your phone and save the photo first.", onClick = {
                        vm.changeActiveProfile(profile, profile, owner, refreshOnly = true, done = ::finished)
                    }, enabled = !saving)
                } else {
                    SettingsActionRow("Name and icon", profile.name, onClick = { editor = true }, enabled = !saving)
                    if (owner != null) {
                        SettingsActionRow("Upload picture", "Choose an image on this device", onClick = {
                            pickingFor = owner to active
                            try { picker.launch("image/*") } catch (_: android.content.ActivityNotFoundException) {
                                pickingFor = null
                                phone = true
                            }
                        }, enabled = !saving)
                        SettingsActionRow("Upload from phone", "Scan a QR code", onClick = { phone = true }, enabled = !saving)
                        if (profile.avatarUrl != null || profile.avatarId != null) {
                            SettingsActionRow("Remove picture", null, onClick = {
                                vm.changeActiveProfile(profile, profile.copy(avatarId = null, avatarUrl = null), owner, done = ::finished)
                            }, enabled = !saving)
                        }
                        val hasPin = locks[active] == true
                        SettingsActionRow(if (hasPin) "Change PIN" else "Set PIN", null, onClick = {
                            error = null
                            pin = if (hasPin) ProfilePinOverlayState.VerifyCurrentForChange(profile) else ProfilePinOverlayState.Set(profile)
                        }, enabled = !saving)
                        if (hasPin) SettingsActionRow("Remove PIN", null, onClick = {
                            error = null
                            pin = ProfilePinOverlayState.VerifyCurrentForRemove(profile)
                        }, enabled = !saving)
                    } else Text("Sign in to upload pictures and manage your PIN.", color = NuvioTheme.colors.TextSecondary)
                }
            }
        }
    }
}

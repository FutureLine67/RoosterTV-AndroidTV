package com.nuvio.tv.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.ProfileSyncService
import com.nuvio.tv.data.local.ProfileLockStateDataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectViewModel @Inject constructor(
    private val coordinator: ConnectCoordinator,
    private val profileManager: ProfileManager,
    private val profileSync: ProfileSyncService,
    private val lockStateDataStore: ProfileLockStateDataStore
) : ViewModel() {
    val state: StateFlow<ConnectUiState> = coordinator.state
    val profiles = profileManager.profiles
    val profileLocks: StateFlow<Map<Int, Boolean>> = lockStateDataStore.pinEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun retry() = coordinator.retry()
    fun requestPairingCode() = coordinator.requestPairingCode()
    fun cancelPairingCode() = coordinator.cancelPairingCode()
    fun armPrompt(promptId: String) = coordinator.armPrompt(promptId)
    fun approve(prompt: ConnectPrompt, localInputFresh: Boolean) = coordinator.approvePrompt(prompt, localInputFresh)
    fun decline(prompt: ConnectPrompt, localInputFresh: Boolean) = coordinator.declinePrompt(prompt, localInputFresh)
    fun endGuestSession() = coordinator.endGuestSession()
    fun chooseProfile() = coordinator.chooseProfile()
    fun dismissMessage() = coordinator.dismissMessage()
    fun stopPlayback() {
        val session = state.value.activeSession ?: return
        coordinator.endPlayback(session.sessionId, session.itemId, "stopped", session.positionMs, session.durationMs, "paused")
    }

    /** Verify a host profile PIN locally on the TV, then approve the pending profileUnlock prompt. */
    fun approveProfileUnlock(prompt: ConnectPrompt, pin: String, onError: (String?) -> Unit) {
        val profileId = prompt.profileId
        if (prompt.purpose != "profileUnlock" || profileId == null) {
            onError("This profile cannot be unlocked here.")
            return
        }
        viewModelScope.launch {
            val result = profileSync.verifyProfilePin(profileId, pin).getOrNull()
            if (result?.unlocked == true) {
                onError(null)
                coordinator.approvePrompt(prompt, localInputFresh = true)
            } else {
                onError("PIN not accepted.")
            }
        }
    }

    /** Deliberate local profile selection clears the guest gate after optional PIN verification. */
    fun selectLocalProfile(profileId: Int, pin: String?, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val profile = profiles.value.firstOrNull { it.id == profileId }
            if (profile == null) {
                onResult("That profile is not on this TV.")
                return@launch
            }
            val locked = profileLocks.value[profileId] == true ||
                (runCatching { lockStateDataStore.pinEnabled.first()[profileId] == true }.getOrDefault(false))
            if (locked) {
                if (pin.isNullOrBlank()) {
                    onResult("PIN required.")
                    return@launch
                }
                val check = profileSync.verifyProfilePin(profileId, pin).getOrNull()
                if (check?.unlocked != true) {
                    onResult("PIN not accepted.")
                    return@launch
                }
            }
            runCatching { profileManager.setActiveProfile(profileId) }
            coordinator.chooseProfile()
            onResult(null)
        }
    }
}

package com.nuvio.tv.ui.screens.settings
internal val vpnSectionTitle = com.nuvio.tv.R.string.settings_account
internal fun SettingsSearchGroup.vpnSearchRows() = Unit
@androidx.compose.runtime.Composable
internal fun VpnSettingsContent(initialFocusRequester: androidx.compose.ui.focus.FocusRequester?) = Unit
internal object VpnOpenedFile {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)
    fun offer(context: android.content.Context, intent: android.content.Intent?) = false
}

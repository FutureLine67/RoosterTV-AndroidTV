package com.nuvio.tv.ui.screens.settings

internal enum class SettingsRailGroup {
    YOU,
    LOOK,
    WATCH,
    EXTRAS,
    SERVICES,
    SYSTEM
}

internal enum class SettingsCategory(val group: SettingsRailGroup) {
    SEARCH(SettingsRailGroup.YOU),
    PROFILES(SettingsRailGroup.YOU),
    ACCOUNT(SettingsRailGroup.YOU),
    // Profiles & Sync: Nuvio's profiles, sync to other devices and backups on one page.
    SHARING(SettingsRailGroup.YOU),
    WATCH_PARTY(SettingsRailGroup.YOU),
    CONTENT_DISCOVERY(SettingsRailGroup.YOU),
    CONNECT(SettingsRailGroup.YOU),
    APPEARANCE(SettingsRailGroup.LOOK),
    LAYOUT(SettingsRailGroup.LOOK),
    PLAYBACK(SettingsRailGroup.WATCH),
    SPORTS(SettingsRailGroup.EXTRAS), // Live TV fork
    CALENDAR(SettingsRailGroup.EXTRAS), // Live TV fork
    INTEGRATION(SettingsRailGroup.SERVICES),
    TRACKING(SettingsRailGroup.SERVICES),
    ABOUT(SettingsRailGroup.SYSTEM),
    DEBUG(SettingsRailGroup.SYSTEM),
    REMOTE_BUTTONS(SettingsRailGroup.SYSTEM),
    SIDE_MENU(SettingsRailGroup.SYSTEM),
    ADVANCED(SettingsRailGroup.SYSTEM),
    BACKUPS(SettingsRailGroup.SYSTEM),
    VPN(SettingsRailGroup.SYSTEM),
    EXPERIENCE(SettingsRailGroup.SYSTEM)
}

internal fun visibleSettingsCategories(
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean = false
): List<SettingsCategory> = SettingsCategory.entries.filter { category ->
    when (category) {
        SettingsCategory.BACKUPS -> !isEssentialMode
        SettingsCategory.VPN -> !isEssentialMode && com.nuvio.tv.core.build.AppFeaturePolicy.vpnEnabled
        SettingsCategory.ACCOUNT -> isPrimaryProfile
        // Manage Profiles lives on Profiles & Sync now.
        SettingsCategory.PROFILES -> true
        SettingsCategory.WATCH_PARTY -> isWatchPartyAvailable
        SettingsCategory.DEBUG -> isDebugBuild && !isEssentialMode
        SettingsCategory.EXPERIENCE -> false
        else -> true
    }
}

internal fun List<SettingsCategory>.startsNewGroup(index: Int): Boolean =
    index > 0 && this[index - 1].group != this[index].group

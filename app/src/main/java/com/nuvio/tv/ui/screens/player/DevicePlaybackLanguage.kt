package com.nuvio.tv.ui.screens.player

import android.content.res.Resources

internal fun PlayerRuntimeController.preferredStartupAudioLanguage(configured: String): String =
    if (currentAddonName == com.nuvio.tv.livetv.ondemand.OnDemandStreams.GROUP_NAME) {
        com.nuvio.tv.data.local.AudioLanguageOption.DEVICE
    } else configured

internal object DevicePlaybackLanguage {
    fun code(): String? = Resources.getSystem()?.configuration?.locales?.get(0)?.language
        ?.takeIf { it.isNotBlank() && it != "und" }

    fun matches(language: String?, device: String? = code()): Boolean {
        if (language.isNullOrBlank() || device.isNullOrBlank()) return false
        val normalized = PlayerSubtitleUtils.normalizeLanguageCode(language)
        return normalized.substringBefore('-') == PlayerSubtitleUtils.normalizeLanguageCode(device).substringBefore('-')
    }
}

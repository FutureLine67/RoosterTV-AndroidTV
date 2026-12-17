package com.nuvio.tv.core.sync

internal fun usablePlaylist(
    enabled: Boolean,
    visible: Boolean,
    importsLive: Boolean,
    importsVod: Boolean
): Boolean = enabled && visible && (importsLive || importsVod)

internal fun hasMediaSource(
    playlists: Boolean,
    mediaServers: Boolean,
    usenet: Boolean,
    extensionsEnabled: Boolean,
    repositories: Boolean,
    addons: List<String>,
    builtIns: Set<String>,
    enabledStates: Map<String, Boolean> = emptyMap()
): Boolean {
    if (playlists || mediaServers || usenet) return true
    if (!extensionsEnabled) return false
    // Cinemeta and OpenSubtitles ship with the app. They cannot play anything by themselves.
    return repositories || addons.any { url ->
        val trimmed = url.trim().trimEnd('/')
        val path = trimmed.substringBefore('?').trimEnd('/')
        val base = if (path.endsWith("/manifest.json", ignoreCase = true)) path.dropLast("/manifest.json".length) else path
        val canonical = base + trimmed.removePrefix(trimmed.substringBefore('?'))
        base.isNotEmpty() && enabledStates[canonical] != false && builtIns.none { it.equals(base, ignoreCase = true) }
    }
}

/** Null means a signed-in viewer still has sources to load. */
internal fun sourceSetupDecision(
    configured: Boolean,
    account: String?,
    profile: Int,
    extensionsReady: Boolean,
    serversReady: Pair<String, Int>?,
    setupReady: String?
): Boolean? = when {
    configured -> false
    account == null -> true
    extensionsReady && serversReady == (account to profile) && setupReady == account -> true
    else -> null
}

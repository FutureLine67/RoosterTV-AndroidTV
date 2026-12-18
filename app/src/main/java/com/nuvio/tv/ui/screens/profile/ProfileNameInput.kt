package com.nuvio.tv.ui.screens.profile

private const val MAX_PROFILE_NAME_LENGTH = 32

internal fun editProfileName(current: String, candidate: String): String {
    if (candidate.length <= MAX_PROFILE_NAME_LENGTH) return candidate
    if (candidate.length >= current.length) return current

    // Older accounts can start above the limit. Accept backspace or a selected
    // range deletion without permitting a different oversized name to be pasted.
    val prefix = current.commonPrefixWith(candidate).length
    return if (current.endsWith(candidate.substring(prefix))) candidate else current
}

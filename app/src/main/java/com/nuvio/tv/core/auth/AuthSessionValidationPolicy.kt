package com.nuvio.tv.core.auth

private val EXPIRED_TOKEN_MARKERS = listOf(
    "jwt expired",
    "token is expired"
)

private val INVALID_REMOTE_SESSION_MARKERS = listOf(
    "session not found",
    "session_not_found",
    "invalid session",
    "invalid token",
    "invalid jwt",
    "user not found",
    "user does not exist"
)

internal fun isInvalidRemoteSessionResponse(
    statusCode: Int?,
    message: String
): Boolean {
    val normalizedMessage = message.lowercase()
    // GoTrue reports an expired access token as "invalid JWT: ... token is expired".
    // That needs a refresh, not a sign-out.
    if (EXPIRED_TOKEN_MARKERS.any(normalizedMessage::contains)) return false
    if (statusCode == 401) return true
    return INVALID_REMOTE_SESSION_MARKERS.any(normalizedMessage::contains)
}

internal fun Throwable.isJwtExpiredAuthError(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        val message = current.message?.lowercase()
        if (message != null && EXPIRED_TOKEN_MARKERS.any(message::contains)) return true
        current = current.cause
    }
    return false
}

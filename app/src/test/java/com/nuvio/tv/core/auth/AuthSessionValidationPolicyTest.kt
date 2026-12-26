package com.nuvio.tv.core.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthSessionValidationPolicyTest {

    @Test
    fun `invalidates unauthorized auth responses`() {
        assertTrue(isInvalidRemoteSessionResponse(401, "Unauthorized"))
    }

    @Test
    fun `invalidates explicit revoked session responses`() {
        assertTrue(isInvalidRemoteSessionResponse(400, "session_not_found"))
        assertTrue(isInvalidRemoteSessionResponse(403, "Invalid session"))
        assertTrue(isInvalidRemoteSessionResponse(null, "Invalid JWT"))
        assertTrue(isInvalidRemoteSessionResponse(404, "User does not exist"))
    }

    @Test
    fun `keeps cached session for transient failures`() {
        assertFalse(isInvalidRemoteSessionResponse(403, "Forbidden"))
        assertFalse(isInvalidRemoteSessionResponse(403, "Request blocked by proxy"))
        assertFalse(isInvalidRemoteSessionResponse(429, "Too many requests"))
        assertFalse(isInvalidRemoteSessionResponse(503, "Service unavailable"))
        assertFalse(isInvalidRemoteSessionResponse(null, "Unable to resolve host"))
    }

    @Test
    fun `does not treat an expired token as an invalid session`() {
        val gotrueExpired = "bad_jwt (invalid JWT: unable to parse or verify signature, token is expired)"
        assertFalse(isInvalidRemoteSessionResponse(403, gotrueExpired))
        assertFalse(isInvalidRemoteSessionResponse(401, "JWT expired"))
        assertFalse(isInvalidRemoteSessionResponse(401, "token is expired"))
    }

    @Test
    fun `still invalidates a malformed token that is not expired`() {
        val gotrueInvalid = "bad_jwt (invalid JWT: unable to parse or verify signature, token is malformed)"
        assertTrue(isInvalidRemoteSessionResponse(403, gotrueInvalid))
    }

    @Test
    fun `detects gotrue expired token errors`() {
        val gotrueExpired = "bad_jwt (invalid JWT: unable to parse or verify signature, token is expired)"
        assertTrue(IllegalStateException(gotrueExpired).isJwtExpiredAuthError())
        assertTrue(IllegalStateException("jwt expired").isJwtExpiredAuthError())
        assertTrue(IllegalStateException("TOKEN IS EXPIRED").isJwtExpiredAuthError())
        assertTrue(RuntimeException("request failed", IllegalStateException("token is expired")).isJwtExpiredAuthError())
    }

    @Test
    fun `does not treat a revoked refresh token as an expired access token`() {
        assertFalse(IllegalStateException("Invalid Refresh Token: Session Expired (Revoked by Newer Login)").isJwtExpiredAuthError())
        assertFalse(IllegalStateException("Invalid Refresh Token: Already Used").isJwtExpiredAuthError())
    }
}

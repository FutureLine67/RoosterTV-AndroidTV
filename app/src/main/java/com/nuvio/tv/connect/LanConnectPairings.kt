package com.nuvio.tv.connect

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

internal data class LanConnectCredential(val controllerId: String, val token: String)

internal class LanConnectPairings(private val storage: SharedPreferences) {
    private val random = SecureRandom()
    private var challenge: Pair<ByteArray, Long>? = null

    @Synchronized
    fun beginPairing(): String {
        val secret = randomToken()
        challenge = digest(secret) to (SystemClock.elapsedRealtime() + 120_000L)
        return secret
    }

    @Synchronized
    fun cancelPairing() {
        challenge = null
    }

    @Synchronized
    fun redeem(secret: String): LanConnectCredential? {
        val pending = challenge ?: return null
        if (SystemClock.elapsedRealtime() >= pending.second) {
            challenge = null
            return null
        }
        if (!matches(pending.first, secret)) return null
        val credential = LanConnectCredential(UUID.randomUUID().toString(), randomToken())
        if (!storage.edit().putString(credential.controllerId, encode(digest(credential.token))).commit()) return null
        challenge = null
        return credential
    }

    @Synchronized
    fun accepts(controllerId: String, token: String): Boolean {
        val stored = storage.getString(controllerId, null) ?: return false
        return matches(Base64.decode(stored, FLAGS), token)
    }

    @Synchronized
    fun revoke(controllerId: String): Boolean =
        storage.edit().remove(controllerId).commit()

    @Synchronized
    fun revokeAll(): Boolean {
        challenge = null
        return storage.edit().clear().commit()
    }

    private fun randomToken(): String = encode(ByteArray(32).also(random::nextBytes))

    private fun matches(expected: ByteArray, token: String): Boolean =
        token.length == 43 && MessageDigest.isEqual(expected, digest(token))

    private fun digest(token: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, FLAGS)

    private companion object {
        const val FLAGS = Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE
    }
}

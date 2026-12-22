package com.nuvio.tv.connect

import android.content.Context
import java.security.SecureRandom

/** Private receiver identity and short-lived credentials. Never stores media URLs or guest tokens. */
class ConnectIdentityStore(context: Context) {
    private val prefs = context.getSharedPreferences("roostertv_connect_identity", Context.MODE_PRIVATE)
    private val random = SecureRandom()

    fun ensureInstallation(): Pair<String, String> {
        var installationId = prefs.getString(KEY_INSTALLATION_ID, null)
        var secret = prefs.getString(KEY_INSTALLATION_SECRET, null)
        if (installationId.isNullOrBlank() || secret.isNullOrBlank()) {
            installationId = ConnectPolicy.secureId("install", 24, random)
            secret = ConnectPolicy.secureId("secret", 40, random)
            prefs.edit()
                .putString(KEY_INSTALLATION_ID, installationId)
                .putString(KEY_INSTALLATION_SECRET, secret)
                .apply()
        }
        return installationId to secret
    }

    fun loadRegistration(): ConnectReceiverRegistration? {
        val receiverId = prefs.getString(KEY_RECEIVER_ID, null) ?: return null
        val generation = prefs.getString(KEY_GENERATION, null) ?: return null
        val token = prefs.getString(KEY_RECEIVER_TOKEN, null) ?: return null
        return ConnectReceiverRegistration(
            receiverId = receiverId,
            generation = generation,
            receiverToken = token,
            expiresAtMs = prefs.getLong(KEY_TOKEN_EXPIRES, 0L),
            guestGate = prefs.getBoolean(KEY_GUEST_GATE, false),
            ownerId = prefs.getString(KEY_OWNER_ID, null)
        )
    }

    fun saveRegistration(registration: ConnectReceiverRegistration) {
        prefs.edit()
            .putString(KEY_RECEIVER_ID, registration.receiverId)
            .putString(KEY_GENERATION, registration.generation)
            .putString(KEY_RECEIVER_TOKEN, registration.receiverToken)
            .putLong(KEY_TOKEN_EXPIRES, registration.expiresAtMs)
            .putBoolean(KEY_GUEST_GATE, registration.guestGate)
            .putString(KEY_OWNER_ID, registration.ownerId)
            .apply()
    }

    fun clearRegistration() {
        prefs.edit()
            .remove(KEY_RECEIVER_ID)
            .remove(KEY_GENERATION)
            .remove(KEY_RECEIVER_TOKEN)
            .remove(KEY_TOKEN_EXPIRES)
            .remove(KEY_CURSOR)
            .apply()
    }

    fun saveGuestGate(guestGate: Boolean) {
        prefs.edit().putBoolean(KEY_GUEST_GATE, guestGate).apply()
    }

    fun loadCursor(): Int = prefs.getInt(KEY_CURSOR, 0)
    fun saveCursor(cursor: Int) {
        prefs.edit().putInt(KEY_CURSOR, cursor.coerceAtLeast(0)).apply()
    }

    fun loadEventSeq(sessionId: String, itemId: String): Int =
        prefs.getInt("event_seq_${ConnectPolicy.sha256Hex("$sessionId:$itemId").take(24)}", 0)

    fun saveEventSeq(sessionId: String, itemId: String, seq: Int) {
        prefs.edit().putInt("event_seq_${ConnectPolicy.sha256Hex("$sessionId:$itemId").take(24)}", seq).apply()
    }

    private companion object {
        const val KEY_INSTALLATION_ID = "installation_id"
        const val KEY_INSTALLATION_SECRET = "installation_secret"
        const val KEY_RECEIVER_ID = "receiver_id"
        const val KEY_GENERATION = "generation"
        const val KEY_RECEIVER_TOKEN = "receiver_token"
        const val KEY_TOKEN_EXPIRES = "token_expires_at"
        const val KEY_OWNER_ID = "owner_id"
        const val KEY_GUEST_GATE = "guest_gate"
        const val KEY_CURSOR = "inbox_cursor"
    }
}

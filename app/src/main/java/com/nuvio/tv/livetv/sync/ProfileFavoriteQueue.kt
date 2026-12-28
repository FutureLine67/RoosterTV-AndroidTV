package com.nuvio.tv.livetv.sync

import android.content.Context
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal data class PendingFavoriteEdit(
    val operationId: String,
    val profileIndex: Int,
    val profileUuid: String?,
    val localChannelKey: String,
    val favorite: Boolean,
)

/** Account/profile-bound final intents from direct TV favorite controls. */
@Singleton
class ProfileFavoriteQueue @Inject constructor(
    @ApplicationContext context: Context,
    private val auth: AuthManager,
    private val profiles: ProfileManager,
) {
    private val store = context.applicationContext.getSharedPreferences("livetv_profile_favorites", Context.MODE_PRIVATE)
    private val lock = Any()
    private val limit = 5000
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    fun syncExpected(localProfile: Int): Boolean =
        auth.currentUserId != null && localProfile >= 1 && profiles.activeProfileId.value == localProfile

    private fun reconciliationKey(owner: String, profile: Int, profileUuid: String) =
        "reconciled_${owner}_${profile}_$profileUuid"

    fun isReconciled(scope: Pair<String, Int>): Boolean = synchronized(lock) {
        val (owner, profile) = scope
        val profileUuid = profiles.profiles.value.firstOrNull { it.id == profile }?.serverUuid
            ?.takeIf(uuid::matches) ?: return@synchronized false
        store.getBoolean(reconciliationKey(owner, profile, profileUuid), false)
    }

    fun pendingReadable(scope: Pair<String, Int>): Boolean = synchronized(lock) {
        if (auth.currentUserId != scope.first) return@synchronized false
        read("pending_${scope.first}") != null
    }

    fun markReconciled(scope: Pair<String, Int>, profileUuid: String): Boolean = synchronized(lock) {
        val (owner, profile) = scope
        if (auth.currentUserId != owner ||
            profiles.profiles.value.firstOrNull { it.id == profile }?.serverUuid != profileUuid) return@synchronized false
        store.edit().putBoolean(reconciliationKey(owner, profile, profileUuid), true).commit()
    }

    fun activeScope(localProfile: Int): Pair<String, Int>? {
        val owner = auth.currentUserId ?: return null
        if (profiles.activeProfileId.value != localProfile || localProfile < 1) return null
        if (profiles.profiles.value.firstOrNull { it.id == localProfile }?.serverUuid?.let(uuid::matches) != true) return null
        return owner to localProfile
    }

    suspend fun record(scope: Pair<String, Int>, localKey: String, favorite: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val (owner, profile) = scope
                if (auth.currentUserId != owner || localKey.isBlank()) return@synchronized false
                val profileUuid = profiles.profiles.value.firstOrNull { it.id == profile }?.serverUuid
                    ?.takeIf(uuid::matches) ?: return@synchronized false
                val key = "pending_$owner"
                val existing = (read(key) ?: return@synchronized false).filterNot {
                    it.profileIndex == profile && it.localChannelKey == localKey
                }
                if (existing.size >= limit) return@synchronized false
                write(key, existing + PendingFavoriteEdit(UUID.randomUUID().toString(), profile, profileUuid, localKey, favorite))
            }
        }

    internal suspend fun pending(): List<PendingFavoriteEdit> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val owner = auth.currentUserId ?: return@synchronized emptyList()
            read("pending_$owner").orEmpty()
        }
    }

    suspend fun remove(operationId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val owner = auth.currentUserId ?: return@synchronized false
            val key = "pending_$owner"
            val existing = read(key) ?: return@synchronized false
            write(key, existing.filterNot { it.operationId == operationId })
        }
    }

    /** Prevent a deleted numeric profile slot from replaying edits into its replacement. */
    fun clearProfile(profileIndex: Int): Boolean = synchronized(lock) {
        val owner = auth.currentUserId ?: return@synchronized true
        val key = "pending_$owner"
        val existing = read(key) ?: return@synchronized false
        if (!write(key, existing.filterNot { it.profileIndex == profileIndex })) return@synchronized false
        val prefix = "reconciled_${owner}_${profileIndex}_"
        val editor = store.edit()
        store.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.commit()
    }

    /** Replace a stale operation ID before retrying with a newer server revision. */
    suspend fun rebase(operationId: String): String? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val owner = auth.currentUserId ?: return@synchronized null
            val key = "pending_$owner"
            val existing = read(key) ?: return@synchronized null
            val index = existing.indexOfFirst { it.operationId == operationId }
            if (index < 0) return@synchronized null
            val nextId = UUID.randomUUID().toString()
            val next = existing.toMutableList()
            next[index] = next[index].copy(operationId = nextId)
            if (write(key, next)) nextId else null
        }
    }

    private fun read(key: String): List<PendingFavoriteEdit>? = runCatching {
        val raw = store.getString(key, null) ?: return@runCatching emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).map { index ->
            val row = array.getJSONObject(index)
            PendingFavoriteEdit(
                operationId = row.getString("operationId"),
                profileIndex = row.getInt("profileIndex"),
                profileUuid = row.optString("profileUuid").takeIf(uuid::matches),
                localChannelKey = row.getString("localChannelKey"),
                favorite = row.getBoolean("favorite"),
            )
        }
    }.getOrNull()

    private fun write(key: String, edits: List<PendingFavoriteEdit>): Boolean {
        val array = JSONArray()
        edits.forEach { edit ->
            array.put(JSONObject()
                .put("operationId", edit.operationId)
                .put("profileIndex", edit.profileIndex)
                .put("profileUuid", edit.profileUuid)
                .put("localChannelKey", edit.localChannelKey)
                .put("favorite", edit.favorite))
        }
        return store.edit().putString(key, array.toString()).commit()
    }
}

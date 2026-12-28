package com.nuvio.tv.livetv.sync

import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

internal data class ProfileFavoriteRow(
    val sourceId: String,
    val channelDigest: String,
    val favorite: Boolean,
    val revision: Long,
)

internal data class ProfileFavoritePage(
    val rows: List<ProfileFavoriteRow>,
    val nextCursor: Long,
    val hasMore: Boolean,
)

internal sealed interface ProfileFavoriteWrite {
    data class Saved(val revision: Long) : ProfileFavoriteWrite
    data object Conflict : ProfileFavoriteWrite
    data class Failed(val status: Int) : ProfileFavoriteWrite
}
/** Account-scoped transport for profile favorite edits, separate from whole-setup sync. */
@Singleton
internal class ProfileFavoriteApi @Inject constructor(private val cloud: LiveTvCloudSync) {
    suspend fun resolveProfile(profileIndex: Int): String? {
        if (profileIndex <= 0) return null
        val (status, body) = cloud.favoriteRequest("GET", "/v1/favorite-profile?index=$profileIndex")
        return if (status == 200) body?.optString("profileId")?.takeIf { it.isNotBlank() } else null
    }

    suspend fun registerSource(sourceId: String, displayName: String): Boolean =
        cloud.favoriteRequest("POST", "/v1/favorite-sources",
            JSONObject().put("sourceId", sourceId).put("displayName", displayName.take(120))).first == 200

    suspend fun readState(profileId: String, since: Long = 0): ProfileFavoritePage? =
        read("/v1/favorite-state?profileId=$profileId&since=$since")

    suspend fun readOperations(profileId: String, since: Long = 0): ProfileFavoritePage? =
        read("/v1/favorite-operations?profileId=$profileId&since=$since")

    suspend fun readItem(profileId: String, sourceId: String, channelDigest: String): Pair<Boolean, Long>? {
        val (status, body) = cloud.favoriteRequest("GET",
            "/v1/favorite-state/item?profileId=$profileId&sourceId=$sourceId&channelDigest=$channelDigest")
        if (status != 200 || body == null || !body.has("revision") || !body.has("favorite")) return null
        return body.optBoolean("favorite") to body.optLong("revision")
    }

    private suspend fun read(path: String): ProfileFavoritePage? {
        val (status, body) = cloud.favoriteRequest("GET", path)
        if (status != 200 || body == null) return null
        val raw = body.optJSONArray("items")
        val rows = buildList {
            if (raw != null) for (index in 0 until raw.length()) {
                val item = raw.optJSONObject(index) ?: continue
                val sourceId = item.optString("source_id").takeIf { it.isNotBlank() } ?: continue
                val digest = item.optString("channel_digest").takeIf { it.isNotBlank() } ?: continue
                val revision = item.optLong("revision").takeIf { it > 0 } ?: continue
                add(ProfileFavoriteRow(sourceId, digest, item.optBoolean("favorite"), revision))
            }
        }
        return ProfileFavoritePage(rows, body.optLong("nextCursor"), body.optBoolean("hasMore"))
    }

    suspend fun write(
        profileId: String,
        operationId: String,
        sourceId: String,
        channelDigest: String,
        favorite: Boolean,
        expectedRevision: Long,
    ): ProfileFavoriteWrite {
        val request = JSONObject()
            .put("profileId", profileId).put("operationId", operationId)
            .put("sourceId", sourceId).put("channelDigest", channelDigest)
            .put("favorite", favorite).put("expectedRevision", expectedRevision)
        val (status, body) = cloud.favoriteRequest("POST", "/v1/favorite-operations", request)
        return when (status) {
            200 -> ProfileFavoriteWrite.Saved(body?.optLong("revision")?.takeIf { it > 0 }
                ?: return ProfileFavoriteWrite.Failed(status))
            409 -> ProfileFavoriteWrite.Conflict
            else -> ProfileFavoriteWrite.Failed(status)
        }
    }
}

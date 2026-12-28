package com.nuvio.tv.core.auth

import com.nuvio.tv.core.network.RoosterEndpoints
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64

// supabase-kt 3.2.1 SettingsUtil derives its key from the hostname without the scheme.
internal object RoosterSessionMigration {
    const val LEGACY = "sb-roostertv-api-nolanslab-cc-session"
    const val CURRENT = "sb-api-roostertv-app-session"
    private const val ISSUER = "https://uqdjzfhirvhkyohhgyqf.supabase.co/auth/v1"

    enum class Action { KEEP, MOVE, RETIRE }

    fun decide(backend: String, custom: Boolean, legacy: String?, hasCurrent: Boolean): Action {
        if (custom || backend != RoosterEndpoints.API || legacy == null || legacy.length !in 1..262144) {
            return Action.KEEP
        }
        if (!isRoosterSession(legacy)) return Action.KEEP
        // Never resurrect an older account after the current account signs out.
        return if (hasCurrent) Action.RETIRE else Action.MOVE
    }

    // This identifies the source project only. Supabase still validates and refreshes the token.
    private fun isRoosterSession(raw: String): Boolean = try {
        val session = Json.decodeFromString(UserSession.serializer(), raw)
        val userId = requireNotNull(session.user).id
        require(userId.isNotBlank() && session.refreshToken.isNotBlank())
        require(session.tokenType.equals("bearer", ignoreCase = true))
        val parts = session.accessToken.split('.', limit = 4)
        require(parts.size == 3 && parts.all { it.isNotBlank() })
        val decoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
        val header = Json.parseToJsonElement(decoder.decode(parts[0]).decodeToString()).jsonObject
        val algorithm = header["alg"]?.jsonPrimitive?.content
        require(!algorithm.isNullOrBlank() && !algorithm.equals("none", ignoreCase = true))
        require(decoder.decode(parts[2]).isNotEmpty())
        val claims = Json.parseToJsonElement(decoder.decode(parts[1]).decodeToString()).jsonObject
        claims["iss"]?.jsonPrimitive?.content == ISSUER &&
            claims["aud"]?.jsonPrimitive?.content == "authenticated" &&
            claims["role"]?.jsonPrimitive?.content == "authenticated" &&
            claims["sub"]?.jsonPrimitive?.content == userId
    } catch (_: Exception) {
        false
    }
}

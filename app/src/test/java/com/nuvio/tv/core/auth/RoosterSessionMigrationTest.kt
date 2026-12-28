package com.nuvio.tv.core.auth

import com.nuvio.tv.core.auth.RoosterSessionMigration.Action
import com.nuvio.tv.core.network.RoosterEndpoints
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.io.encoding.Base64

class RoosterSessionMigrationTest {
    private val issuer = "https://uqdjzfhirvhkyohhgyqf.supabase.co/auth/v1"
    private val user = "c080536a-5c10-4159-b1df-b221d8b0fba8"

    private fun session(project: String = issuer, subject: String = user): String {
        val claims = """{"iss":"$project","aud":"authenticated","role":"authenticated","sub":"$subject","exp":1}"""
        val payload = Base64.UrlSafe.encode(claims.encodeToByteArray()).trimEnd('=')
        return """{"access_token":"eyJhbGciOiJIUzI1NiJ9.$payload.AA","refresh_token":"test","token_type":"bearer","expires_in":3600,"user":{"aud":"authenticated","id":"$user"},"expiresAt":"2020-01-01T00:00:00Z"}"""
    }

    private fun action(raw: String?, hasCurrent: Boolean = false, custom: Boolean = false, url: String = RoosterEndpoints.API) =
        RoosterSessionMigration.decide(url, custom, raw, hasCurrent)

    @Test fun expiredAccessTokenStillAllowsRefresh() {
        assertEquals(Action.MOVE, action(session()))
        assertEquals(Action.KEEP, action(null))
    }

    @Test fun neverOverwriteOrRestoreAStaleAccountAfterLogout() {
        assertEquals(Action.RETIRE, action(session(), hasCurrent = true))
        assertEquals(Action.KEEP, action(null, hasCurrent = true))
    }

    @Test fun unrelatedServerOrAccountIsUntouched() {
        assertEquals(Action.KEEP, action(session(), custom = true))
        assertEquals(Action.KEEP, action(session(), url = "https://api.roostertv.app.example.org"))
        assertEquals(Action.KEEP, action(session(project = "https://other.supabase.co/auth/v1")))
        assertEquals(Action.KEEP, action(session(subject = "another-user")))
    }

    @Test fun malformedOrIncompleteSessionsAreUntouched() {
        for (raw in listOf("", "{", "{}", "x".repeat(262145), session().replace("test", ""),
            session().replace(".AA", ".!!"), session().replace("eyJhbGciOiJIUzI1NiJ9", "e30"), session().replace("bearer", "unexpected"))) {
            assertEquals(Action.KEEP, action(raw))
            assertEquals(Action.KEEP, action(raw, hasCurrent = true))
        }
    }
}

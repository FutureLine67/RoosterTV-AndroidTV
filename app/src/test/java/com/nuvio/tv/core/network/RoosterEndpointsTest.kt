package com.nuvio.tv.core.network

import org.junit.Assert.*
import org.junit.Test

class RoosterEndpointsTest {
    private val old = "https://roostertv-api.nolanslab.cc"
    private val api = "https://api.roostertv.app"
    private val link = "https://roostertv.app/link"

    @Test fun migrateOldConfigurationButTrustOnlyNewOrigin() {
        assertEquals(api, RoosterEndpoints.backend("$old/"))
        assertFalse(RoosterEndpoints.isOfficialApi(old))
        assertTrue(RoosterEndpoints.isOfficialApi("$api/"))
        for (other in listOf("http://api.roostertv.app", "$api.evil", "$api@evil", "$api:80", "$api/path", "$old.evil")) {
            assertFalse(RoosterEndpoints.isOfficialApi(other))
            assertEquals(other, RoosterEndpoints.backend(other))
        }
    }

    @Test fun migrateOnlyRoosterStorageObjects() {
        val path = "/storage/v1/object/public/avatars/a%20b.png?v=3"
        assertEquals(api + path, RoosterEndpoints.profileImage(old + path))
        for (other in listOf(null, "$old.evil$path", "$old@evil$path", "$old/playlist", "https://example.org$path")) {
            assertEquals(other, RoosterEndpoints.profileImage(other))
        }
    }

    @Test fun qrUsesSessionCodeAndPreservesTrustedNonce() {
        val qr = "https://roostertv-app.nolanslab.cc/tv-login.html?code=ABC123&nonce=abc-123&next=evil"
        assertEquals("$link?code=ABC123&nonce=abc-123", RoosterEndpoints.approvalUrl(qr, "ABC123"))
        assertEquals("$link?code=ABC123", RoosterEndpoints.approvalUrl("$old.evil/link?code=OTHER&nonce=evil", "ABC123"))
        assertEquals("$link?code=A%2BB%26C", RoosterEndpoints.approvalUrl(link, "A+B&C"))
    }

    @Test fun staleSupportLinksUseDistinctOrigins() {
        val site = "https://roostertv.nolanslab.cc/"
        assertEquals("$api/", RoosterEndpoints.support(site, api = true))
        assertEquals("https://roostertv.app/", RoosterEndpoints.support(site, api = false))
        assertEquals("https://custom/", RoosterEndpoints.support("https://custom/", api = false))
    }
}

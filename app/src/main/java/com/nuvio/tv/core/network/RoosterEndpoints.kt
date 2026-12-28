package com.nuvio.tv.core.network

import java.net.URLEncoder

/** Only migrate exact RoosterTV origins. Never rewrite a playlist or a custom server by substring. */
internal object RoosterEndpoints {
    const val API = "https://api.roostertv.app"
    const val SITE = "https://roostertv.app"
    const val LINK = "$SITE/link"

    private const val OLD_API = "https://roostertv-api.nolanslab.cc"
    private const val OLD_SITE = "https://roostertv.nolanslab.cc"
    private const val OLD_PLAYER = "https://roostertv-app.nolanslab.cc"

    fun isOfficialApi(url: String) = url.trim().trimEnd('/').equals(API, ignoreCase = true)

    fun backend(url: String): String {
        val origin = url.trim().trimEnd('/')
        return if (origin.equals(OLD_API, ignoreCase = true)) API else origin
    }

    fun support(url: String, api: Boolean): String {
        val origin = url.trim().trimEnd('/')
        return if (origin.equals(OLD_SITE, ignoreCase = true)) {
            if (api) "$API/" else "$SITE/"
        } else url
    }

    fun profileImage(url: String?): String? {
        if (url == null || !url.startsWith("$OLD_API/storage/v1/object/", ignoreCase = true)) return url
        return API + url.substring(OLD_API.length)
    }

    // Older RPC versions can return a legacy web URL despite receiving the new redirect base.
    fun approvalUrl(raw: String, userCode: String): String {
        val base = raw.substringBefore('?').substringBefore('#').trimEnd('/')
        val origin = base.substringBeforeLast('/')
        val path = base.substringAfterLast('/')
        val encodedCode = URLEncoder.encode(userCode, "UTF-8")
        val link = "$LINK?code=$encodedCode"
        if (path in setOf("link", "tv-login", "tv-login.html") &&
            listOf(SITE, API, OLD_PLAYER, OLD_SITE, OLD_API).any { it.equals(origin, ignoreCase = true) }
        ) {
            val query = raw.substringBefore('#').substringAfter('?', "")
            val nonce = query.split('&').firstOrNull { it.matches(Regex("nonce=[A-Za-z0-9._~-]+")) }
            if (nonce != null) return "$link&$nonce"
        }
        return link
    }
}

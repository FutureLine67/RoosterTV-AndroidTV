package com.nuvio.tv.connect

import org.json.JSONObject

data class ConnectApiResult(
    val result: JSONObject,
    val serverTimeMs: Long,
    val requestId: String?
)

/** Rejects retired hosted operations. Playback commands arrive through the LAN listener. */
@Suppress("UNUSED_PARAMETER")
class ConnectApi {
    suspend fun post(path: String, bearer: String?, body: JSONObject): ConnectApiResult =
        localNetworkRequired()

    suspend fun get(path: String, bearer: String?): ConnectApiResult =
        localNetworkRequired()

    private fun localNetworkRequired(): Nothing = throw ConnectApiException(
        code = "UPDATE_REQUIRED",
        message = "Pair with this TV on your local network.",
        httpStatus = 410
    )
}

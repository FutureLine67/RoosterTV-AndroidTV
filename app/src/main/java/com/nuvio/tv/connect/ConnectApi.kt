package com.nuvio.tv.connect

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import com.nuvio.tv.BuildConfig
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ConnectApiResult(
    val result: JSONObject,
    val serverTimeMs: Long,
    val requestId: String?
)

/** Minimal outbound HTTPS client for the Connect v1 envelope. No media is relayed. */
class ConnectApi(
    private val client: OkHttpClient,
    private val baseUrl: String = ConnectPolicy.DEFAULT_BASE_URL + ConnectPolicy.BASE_PATH
) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun post(path: String, bearer: String?, body: JSONObject): ConnectApiResult {
        checkLegacyTransport()
        val builder = Request.Builder()
            .url("$baseUrl/${path.trimStart('/')}")
            .post(body.toString().toRequestBody(jsonType))
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
        if (!bearer.isNullOrBlank()) builder.header("Authorization", "Bearer $bearer")
        val response = execute(builder.build())
        return response.use { parse(path, it) }
    }

    suspend fun get(path: String, bearer: String?): ConnectApiResult {
        checkLegacyTransport()
        val builder = Request.Builder()
            .url("$baseUrl/${path.trimStart('/')}")
            .get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
        if (!bearer.isNullOrBlank()) builder.header("Authorization", "Bearer $bearer")
        val response = execute(builder.build())
        return response.use { parse(path, it) }
    }

    private fun checkLegacyTransport() {
        if (BuildConfig.CONNECT_LAN_ONLY) throw ConnectApiException(
            code = "UPDATE_REQUIRED",
            message = "Pair with this TV on your local network.",
            httpStatus = 410
        )
    }

    private suspend fun execute(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }

    private fun parse(path: String, response: Response): ConnectApiResult {
        val text = response.body?.string().orEmpty()
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: throw ConnectApiException(
                code = if (response.code == 503) "UNAVAILABLE" else "INVALID_REQUEST",
                message = "The service returned an invalid response.",
                httpStatus = response.code,
                retryable = response.code >= 500
            )
        val serverTimeMs = root.optLong("serverTimeMs", System.currentTimeMillis())
        val requestId = root.optString("requestId").takeIf { it.isNotBlank() && it != "null" }
        if (root.optBoolean("ok", false)) {
            return ConnectApiResult(root.optJSONObject("result") ?: JSONObject(), serverTimeMs, requestId)
        }
        val error = root.optJSONObject("error") ?: JSONObject()
        val code = error.optString("code").ifBlank { "UNAVAILABLE" }
        throw ConnectApiException(
            code = code,
            message = error.optString("message").ifBlank { "Request failed ($path)." },
            httpStatus = response.code,
            retryable = error.optBoolean("retryable", false),
            retryAfterMs = if (error.has("retryAfterMs") && !error.isNull("retryAfterMs")) error.optLong("retryAfterMs") else null,
            operationId = error.optString("operationId").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}

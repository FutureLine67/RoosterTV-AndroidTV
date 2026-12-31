package com.nuvio.tv.connect

import android.net.nsd.NsdManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import org.json.JSONObject
import org.json.JSONException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.security.PublicKey
import java.security.SecureRandom
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

internal data class LanConnectAccountIdentity(
    val encoded: String,
    val issuer: PublicKey,
    val stillSignedIn: () -> Boolean
)

/** Listens for one controller and authenticates it before dispatching commands. */
internal suspend fun listenForLanConnect(
    manager: NsdManager,
    localAddress: InetAddress,
    label: String,
    pairings: LanConnectPairings,
    onListening: (port: Int, publicKeyPin: String) -> Unit,
    playerSession: LanConnectPlayerSession,
    accountIdentity: suspend (LanConnectIdentity) -> LanConnectAccountIdentity? = { null }
) = coroutineScope {
    require(!localAddress.isAnyLocalAddress && !localAddress.isLoopbackAddress)
    require(localAddress.isSiteLocalAddress || localAddress.isLinkLocalAddress)
    val identity = LanConnectIdentity.load()
    val random = SecureRandom()
    val server = identity.tls.serverSocketFactory.createServerSocket() as SSLServerSocket
    server.use {
        server.enabledProtocols = arrayOf("TLSv1.3")
        // Keep the endpoint stable between listener restarts on the same LAN.
        server.reuseAddress = true
        server.bind(InetSocketAddress(localAddress, 47652), 4)
        server.soTimeout = 500
        onListening(server.localPort, identity.publicKeyPin)
        val advertisement = launch {
            advertiseLanConnect(manager, label, server.localPort, identity.publicKeyPin)
                .retryWhen { cause, _ ->
                    if (cause !is IOException) return@retryWhen false
                    Log.w("LanConnect", "TV discovery unavailable. Retrying LAN advertisement.")
                    delay(5_000)
                    true
                }
                .catch { Log.w("LanConnect", "TV discovery unavailable. Direct connections remain available.") }
                .collect {}
        }
        try {
            while (true) {
                val client = try {
                    runInterruptible(Dispatchers.IO) { server.accept() as SSLSocket }
                } catch (_: SocketTimeoutException) {
                    continue
                }
                try {
                    withContext(Dispatchers.IO) {
                        client.soTimeout = 5000
                        client.startHandshake()
                        val input = DataInputStream(client.inputStream)
                        val output = DataOutputStream(client.outputStream)
                        val hello = JSONObject(LanConnectFraming.read(input))
                        if (hello.optInt("v") != 1 || hello.optLong("seq") != 1L) return@withContext
                        val authorized: () -> Boolean
                        var sequence = 1L
                        when (hello.getString("type")) {
                            "accountIdentity" -> {
                                val account = accountIdentity(identity) ?: return@withContext
                                val now = System.currentTimeMillis() / 1000L
                                val receiver = LanConnectAccountCredential.verify(account.encoded, account.issuer, now)
                                    ?: return@withContext
                                if (receiver.deviceKey.w != identity.publicKey.w || !account.stillSignedIn()) return@withContext
                                val nonce = ByteArray(32).also(random::nextBytes)
                                writeReply(output, hello, 1L, "result", JSONObject()
                                    .put("credential", account.encoded)
                                    .put("nonce", LanConnectAccountCredential.encode(nonce)))
                                val proofFrame = JSONObject(LanConnectFraming.read(input))
                                if (proofFrame.optInt("v") != 1 || proofFrame.optLong("seq") != 2L ||
                                    proofFrame.optString("type") != "authenticateAccount") return@withContext
                                val proof = proofFrame.getJSONObject("body")
                                val controller = LanConnectAccountCredential.verify(
                                    proof.getString("credential"), account.issuer, System.currentTimeMillis() / 1000L
                                ) ?: return@withContext
                                if (controller.subject != receiver.subject) return@withContext
                                val publicPoint = byteArrayOf(0x04) +
                                    LanConnectAccountCredential.coordinate(identity.publicKey.w.affineX) +
                                    LanConnectAccountCredential.coordinate(identity.publicKey.w.affineY)
                                val transcript = "roostertv-connect-account-v1".toByteArray(Charsets.US_ASCII) + nonce + publicPoint
                                val signature = LanConnectAccountCredential.decode(proof.getString("proof")) ?: return@withContext
                                if (!LanConnectAccountCredential.verifySignature(controller.deviceKey, signature, transcript)) return@withContext
                                authorized = {
                                    account.stillSignedIn() &&
                                        System.currentTimeMillis() / 1000L < minOf(receiver.expiresAt, controller.expiresAt)
                                }
                                if (!authorized()) return@withContext
                                sequence = 2L
                                writeReply(output, proofFrame, sequence, "result", JSONObject().put("accountAuthenticated", true))
                            }
                            else -> {
                                val body = hello.getJSONObject("body")
                                val pairing = hello.getString("type") == "pair"
                                val credential = when (hello.optString("type")) {
                                    "pair" -> pairings.redeem(body.getString("secret"))
                                    "authenticate" -> LanConnectCredential(body.getString("controllerId"), body.getString("token"))
                                    else -> null
                                } ?: return@withContext
                                authorized = { pairings.accepts(credential.controllerId, credential.token) }
                                if (!authorized()) return@withContext
                                val reply = JSONObject().put("controllerId", credential.controllerId)
                                if (pairing) reply.put("token", credential.token)
                                writeReply(output, hello, sequence, "authenticated", reply)
                            }
                        }
                        client.soTimeout = 15000
                        while (true) {
                            val frame = runInterruptible { LanConnectFraming.read(input) }
                            val message = JSONObject(frame)
                            val expected = ++sequence
                            if (message.optInt("v") != 1 || message.optLong("seq") != expected ||
                                !authorized() ||
                                message.optString("requestId").isBlank()
                            ) break
                            val response = if (message.optString("type") == "ping") JSONObject()
                            else JSONObject(playerSession.command(frame))
                            LanConnectFraming.write(output, JSONObject()
                                .put("v", 1).put("seq", expected).put("type", "result")
                                .put("requestId", message.getString("requestId"))
                                .put("body", response).toString())
                        }
                    }
                } catch (_: IOException) {
                    // Include failures while closing a dropped connection.
                } catch (_: GeneralSecurityException) {
                    // Reject malformed keys and signatures without stopping discovery.
                } catch (_: JSONException) {
                    // Invalid frames cannot reach command dispatch.
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        try { client.close() } catch (_: IOException) {}
                    }
                }
            }
        } finally {
            advertisement.cancel()
        }
    }
}

private fun writeReply(output: DataOutputStream, request: JSONObject, sequence: Long, type: String, body: JSONObject) {
    LanConnectFraming.write(output, JSONObject()
        .put("v", 1).put("seq", sequence).put("type", type)
        .put("requestId", request.getString("requestId"))
        .put("body", body).toString())
}

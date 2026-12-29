package com.nuvio.tv.connect

import android.net.nsd.NsdManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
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
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** Prototype listener for one controller. The first frame must authenticate it. */
internal suspend fun listenForLanConnect(
    manager: NsdManager,
    localAddress: InetAddress,
    label: String,
    pairings: LanConnectPairings,
    onListening: (port: Int, publicKeyPin: String) -> Unit,
    playerSession: LanConnectPlayerSession
) = coroutineScope {
    require(!localAddress.isAnyLocalAddress && !localAddress.isLoopbackAddress)
    require(localAddress.isSiteLocalAddress || localAddress.isLinkLocalAddress)
    val identity = LanConnectIdentity.load()
    val server = identity.tls.serverSocketFactory.createServerSocket() as SSLServerSocket
    server.use {
        server.enabledProtocols = arrayOf("TLSv1.3")
        // Keep the endpoint stable between listener restarts on the same LAN.
        server.reuseAddress = true
        server.bind(InetSocketAddress(localAddress, 47652), 4)
        server.soTimeout = 500
        onListening(server.localPort, identity.publicKeyPin)
        val advertisement = launch {
            advertiseLanConnect(manager, label, server.localPort).collect {}
        }
        try {
            while (true) {
                val client = try {
                    runInterruptible(Dispatchers.IO) { server.accept() as SSLSocket }
                } catch (_: SocketTimeoutException) {
                    continue
                }
                client.use {
                    var authenticated = false
                    try {
                        withContext(Dispatchers.IO) {
                            client.soTimeout = 5000
                            client.startHandshake()
                            val input = DataInputStream(client.inputStream)
                            val output = DataOutputStream(client.outputStream)
                            val hello = JSONObject(LanConnectFraming.read(input))
                            if (hello.optInt("v") != 1 || hello.optLong("seq") != 1L) return@withContext
                            val body = hello.getJSONObject("body")
                            val credential = when (hello.optString("type")) {
                                "pair" -> pairings.redeem(body.getString("secret"))
                                "authenticate" -> LanConnectCredential(body.getString("controllerId"), body.getString("token"))
                                else -> null
                            } ?: return@withContext
                            authenticated = pairings.accepts(credential.controllerId, credential.token)
                            if (!authenticated) return@withContext
                            val reply = JSONObject().put("controllerId", credential.controllerId)
                            if (hello.optString("type") == "pair") reply.put("token", credential.token)
                            LanConnectFraming.write(output, JSONObject()
                                .put("v", 1).put("seq", 1).put("type", "authenticated")
                                .put("requestId", hello.getString("requestId"))
                                .put("body", reply).toString())
                            client.soTimeout = 15000
                            var sequence = 1L
                            while (true) {
                                val frame = runInterruptible { LanConnectFraming.read(input) }
                                val message = JSONObject(frame)
                                val expected = ++sequence
                                if (message.optInt("v") != 1 || message.optLong("seq") != expected ||
                                    !pairings.accepts(credential.controllerId, credential.token) ||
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
                        // A dropped or malformed connection does not stop the listener.
                    } catch (_: JSONException) {
                        // Invalid frames cannot reach command dispatch.
                    } finally {
                        if (authenticated) withContext(NonCancellable + Dispatchers.Main.immediate) {
                            playerSession.disconnect()
                        }
                    }
                }
            }
        } finally {
            advertisement.cancel()
        }
    }
}

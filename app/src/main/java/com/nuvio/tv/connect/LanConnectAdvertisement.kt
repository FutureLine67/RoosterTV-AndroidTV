package com.nuvio.tv.connect

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.io.IOException

/** Collect only while the authenticated listener is accepting connections. */
internal fun advertiseLanConnect(
    manager: NsdManager,
    label: String,
    port: Int,
    publicKeyPin: String
): Flow<String> = callbackFlow {
    require(port in 1..65535)
    require(label.isNotBlank() && label.toByteArray(Charsets.UTF_8).size <= 63)
    val service = NsdServiceInfo().apply {
        serviceName = label
        serviceType = "_roostertv-connect._tcp."
        setPort(port)
        setAttribute("v", "1")
        setAttribute("pin", publicKeyPin)
    }
    val listener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {
            trySend(info.serviceName)
        }

        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            close(IOException("Connect LAN advertisement failed ($errorCode)"))
        }

        override fun onServiceUnregistered(info: NsdServiceInfo) {
            close(IOException("Connect LAN advertisement was removed"))
        }

        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            android.util.Log.w("LanConnect", "Could not unregister Connect advertisement ($errorCode)")
        }
    }
    manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose {
        try {
            manager.unregisterService(listener)
        } catch (_: IllegalArgumentException) {
            // Android already removed a failed registration.
        }
    }
}

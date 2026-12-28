@file:Suppress("UNUSED_PARAMETER")
package com.nuvio.vpn.android

import android.content.Context
import com.nuvio.vpn.core.ProtectionMode
import com.nuvio.vpn.core.StreamRoutePolicy
import okhttp3.Call
import okhttp3.OkHttpClient
import java.net.HttpURLConnection
import java.net.URL

/** Play has only direct networking. No tunnel, service, proxy or configuration dependency. */
class VpnHttpClient private constructor(client: OkHttpClient) : Call.Factory by client {
    companion object {
        @JvmStatic fun wrap(client: OkHttpClient) = VpnHttpClient(client)
        @JvmStatic fun wrapForRefresh(client: OkHttpClient) = wrap(client)
        @JvmStatic fun openConnection(url: URL) = url.openConnection() as HttpURLConnection
        @JvmStatic fun openConnectionWith(url: URL, client: OkHttpClient) = openConnection(url)
    }
}

internal object VpnPlaybackProtection {
    @Volatile private var profile = 0
    @JvmStatic fun activeUserProfile() = profile
    @JvmStatic fun initializeActiveUserProfile(id: Int) { if (profile == 0) profile = id }
    @JvmStatic fun setActiveUserProfile(id: Int) { profile = id }
    @JvmStatic fun removeUserProfile(id: Int) = Unit
    @JvmStatic fun settingsRevision() = 0L
    @JvmStatic fun networkRecoveryRevision() = 0L
    @JvmStatic fun observeConnectionRecovered(listener: Runnable) = AutoCloseable {}
    @JvmStatic fun observeNetworkRecovery(listener: Runnable) = AutoCloseable {}
    @JvmStatic fun observeSettings(listener: Runnable) = AutoCloseable {}
    @JvmStatic fun observeBackupChanges(listener: Runnable) = AutoCloseable {}
    @JvmStatic fun isOn() = false
    @JvmStatic fun beforeRequest(source: String, cancelled: () -> Boolean = { false }) {
        if (cancelled()) throw java.io.InterruptedIOException()
    }
    @JvmStatic fun requireUniformHttpRouting() = "OFF:$profile"
    @JvmStatic fun playbackRoute(uri: java.net.URI, mode: ProtectionMode) = StreamRoutePolicy.Route.DIRECT

    interface NativeProxy : AutoCloseable { fun address(): String }
}

internal object VpnHomeBypass {
    fun fullAppOn(context: Context) = false
    fun hint(context: Context, host: String): String? = null
    fun set(context: Context, hosts: Collection<String>) = Unit
    fun awaitConnected(context: Context, timeout: Long) = true
}

internal object VpnByteBufferDataSources {
    fun <T> observe(factory: T) = factory
}

internal object VpnPlaybackDiagnostics {
    fun appCpuSample() = ""
    fun playbackSample(source: String) = ""
}

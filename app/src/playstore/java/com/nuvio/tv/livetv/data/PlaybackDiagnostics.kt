package com.nuvio.tv.livetv.data
internal fun startPlaybackDiagnostics() = Unit
internal object OutsideVpn {
    val socketFactory: javax.net.SocketFactory = com.nuvio.tv.core.network.NoDelaySocketFactory
}

package com.nuvio.tv.livetv.data

internal fun startPlaybackDiagnostics() {
        // Live TV fork: VPN progress lines go into the start-up report.
        com.nuvio.vpn.android.VpnPlaybackProtection.diagnostics =
            java.util.function.Consumer { line -> com.nuvio.tv.livetv.model.LiveTvLoadReport.add(line) }
        // ...and whether it's on and which profile (at start and whenever it changes).
        com.nuvio.tv.livetv.data.VpnReportLines.start()
        // ...and whether video is playing (the VPN only checks for a stall while something plays).
        com.nuvio.tv.livetv.data.VpnPlaybackSignal.start()
}

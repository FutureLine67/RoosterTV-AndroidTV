@file:Suppress("UNUSED_PARAMETER")
package com.nuvio.tv.core.vpn

import android.content.Context
import com.nuvio.vpn.android.VpnPlaybackProtection
import androidx.media3.datasource.HttpDataSource

internal suspend fun awaitVpnForPlayback(context: Context, source: String) = Unit
internal suspend fun awaitNativeVpnProxy(context: Context): VpnPlaybackProtection.NativeProxy? = null

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun protectHttpFactory(upstream: HttpDataSource.Factory, headers: Map<String, String>, userAgent: String) = upstream

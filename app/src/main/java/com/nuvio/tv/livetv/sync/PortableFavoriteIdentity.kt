package com.nuvio.tv.livetv.sync

import com.nuvio.tv.livetv.model.LiveChannel
import java.security.MessageDigest

/** Safe profile-favorite identity inside an opaque, account-bound source. */
internal object PortableFavoriteIdentity {
    fun sourceId(accountId: String, localSourceId: String): String {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("roostertv-source-v1\n$accountId\n$localSourceId".toByteArray(Charsets.UTF_8))
            .joinToString("") { it.toUByte().toString(16).padStart(2, '0') }
        return "${hash.substring(0, 8)}-${hash.substring(8, 12)}-5${hash.substring(13, 16)}-8${hash.substring(17, 20)}-${hash.substring(20, 32)}"
    }

    private fun normalized(value: String?): String =
        value.orEmpty().trim().lowercase().replace(Regex("\\s+"), " ")

    fun channelDigests(channels: List<LiveChannel>): Map<String, String> {
        val candidates = channels.mapNotNull { channel ->
            val guide = normalized(channel.tvgId)
            val name = normalized(channel.name)
            val identity = when {
                guide.isNotEmpty() -> "guide:$guide"
                name.isNotEmpty() -> "name:$name"
                else -> return@mapNotNull null
            }
            channel to identity
        }
        val counts = candidates.groupingBy { (channel, identity) -> channel.sourceId to identity }.eachCount()
        return candidates.mapNotNull { (channel, identity) ->
            if (counts[channel.sourceId to identity] != 1) return@mapNotNull null
            val bytes = MessageDigest.getInstance("SHA-256")
                .digest("roostertv-channel-v1\n$identity".toByteArray(Charsets.UTF_8))
            channel.key to bytes.joinToString("") { it.toUByte().toString(16).padStart(2, '0') }
        }.toMap()
    }
}

package com.nuvio.tv.livetv.data

import java.io.Reader
import java.io.IOException

/** A wrong endpoint can return an entire JSON catalog or binary file on one line.
 * BufferedReader.readLine() would retain the entire response before validation. */
internal fun Reader.playlistLines(): Sequence<String> = sequence {
    val block = CharArray(8192)
    val line = StringBuilder()
    while (true) {
        val count = read(block)
        if (count < 0) break
        var start = 0
        for (i in 0 until count) {
            if (block[i] != '\r' && block[i] != '\n') continue
            line.append(block, start, i - start)
            if (line.length > 256 * 1024) throw IOException("Playlist line too long. Check the M3U address.")
            if (line.isNotEmpty()) yield(line.toString())
            line.setLength(0)
            start = i + 1
        }
        line.append(block, start, count - start)
        if (line.length > 256 * 1024) throw IOException("Playlist line too long. Check the M3U address.")
    }
    if (line.isNotEmpty()) yield(line.toString())
}

// Many IPTV feeds reuse the same channel name thousands of times. Restarting
// the suffix search at 2 creates O(n²) strings on the TV during one import.
internal fun uniqueChannelKey(base: String, used: MutableSet<String>, suffixes: MutableMap<String, Int>): String {
    if (used.add(base)) return base
    var suffix = suffixes[base] ?: 2
    var candidate: String
    do { candidate = "$base#${suffix++}" } while (!used.add(candidate))
    suffixes[base] = suffix
    return candidate
}

/** Small metadata endpoints only. The stream and program lists have streaming parsers. */
internal fun okhttp3.Response.providerMetadata(): String {
    val limit = 4L * 1024 * 1024
    val preview = peekBody(limit + 1)
    if (preview.contentLength() > limit) throw IOException("Provider metadata exceeded 4 MB. Check the server address.")
    return preview.string()
}

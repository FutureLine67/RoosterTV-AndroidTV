package com.nuvio.tv.connect

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Length-prefixed UTF-8 frames for a single authenticated LAN connection. */
internal object LanConnectFraming {
    private const val MAX_FRAME_BYTES = 64 * 1024

    fun read(input: DataInputStream): String {
        val length = input.readInt()
        validateLength(length)
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }

    // The connection owner serializes writes to keep frames from interleaving.
    fun write(output: DataOutputStream, message: String) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        validateLength(bytes.size)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    private fun validateLength(length: Int) {
        if (length !in 1..MAX_FRAME_BYTES) throw IOException("Invalid Connect LAN frame length")
    }
}

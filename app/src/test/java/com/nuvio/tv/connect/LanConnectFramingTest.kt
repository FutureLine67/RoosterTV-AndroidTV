package com.nuvio.tv.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.charset.CharacterCodingException

class LanConnectFramingTest {
    @Test fun readsConsecutiveUtf8Frames() {
        val buffer = ByteArrayOutputStream()
        val output = DataOutputStream(buffer)
        LanConnectFraming.write(output, """{"title":"日本語"}""")
        LanConnectFraming.write(output, """{"type":"state"}""")
        val input = DataInputStream(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals("""{"title":"日本語"}""", LanConnectFraming.read(input))
        assertEquals("""{"type":"state"}""", LanConnectFraming.read(input))
        assertThrows(EOFException::class.java) { LanConnectFraming.read(input) }
    }

    @Test fun rejectsOversizedAndMalformedFrames() {
        assertThrows(IOException::class.java) { LanConnectFraming.read(input(65_537)) }
        assertThrows(EOFException::class.java) { LanConnectFraming.read(input(2, byteArrayOf(1))) }
        assertThrows(CharacterCodingException::class.java) {
            LanConnectFraming.read(input(2, byteArrayOf(0xc3.toByte(), 0x28)))
        }
    }

    private fun input(length: Int, payload: ByteArray = byteArrayOf()): DataInputStream {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).apply {
            writeInt(length)
            write(payload)
        }
        return DataInputStream(ByteArrayInputStream(buffer.toByteArray()))
    }
}

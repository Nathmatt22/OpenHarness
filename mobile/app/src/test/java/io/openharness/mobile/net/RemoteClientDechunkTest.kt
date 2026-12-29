package io.openharness.mobile.net

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteClientDechunkTest {
    @Test
    fun dechunkCountsBytesNotCharacters() {
        val body = "2\r\né\r\n0\r\n\r\n".toByteArray(Charsets.UTF_8)
        assertEquals("é", String(RemoteClient.dechunk(body), Charsets.UTF_8))
    }

    @Test
    fun dechunkJoinsMultibyteCharacterSplitAcrossChunks() {
        val body = "1\r\n".toByteArray(Charsets.US_ASCII) + byteArrayOf(0xC3.toByte()) +
            "\r\n1\r\n".toByteArray(Charsets.US_ASCII) + byteArrayOf(0xA9.toByte()) +
            "\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals("é", String(RemoteClient.dechunk(body), Charsets.UTF_8))
    }

    @Test
    fun dechunkAcceptsChunkExtensionsAndSeveralChunks() {
        val body = "5;ext=1\r\nHello\r\n6\r\n world\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals("Hello world", String(RemoteClient.dechunk(body), Charsets.UTF_8))
    }
}

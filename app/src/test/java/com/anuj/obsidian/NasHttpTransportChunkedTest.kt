package com.anuj.obsidian

import com.anuj.obsidian.data.remote.nas.LanHttpTransport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/**
 * Regression coverage for the NAS LAN HTTP/1.1 transport's chunked transfer decoding:
 * complete bodies decode exactly; truncated or malformed framing raises instead of silently
 * returning a partial body as if it were complete.
 */
class NasHttpTransportChunkedTest {

    private fun ascii(s: String): ByteArray = s.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun decodeChunked_decodesCompleteBodyWithExtensionsAndTrailers() {
        val body = ascii("5;ext=1\r\nHello\r\n6\r\n World\r\n0\r\nX-Trailer: 1\r\n\r\n")
        assertEquals("Hello World", LanHttpTransport.decodeChunked(body).toString(Charsets.ISO_8859_1))
    }

    @Test
    fun decodeChunked_handlesMultipleChunksAndZeroLengthBody() {
        val body = ascii("1\r\nA\r\n2\r\nBC\r\n0\r\n\r\n")
        assertArrayEquals(ascii("ABC"), LanHttpTransport.decodeChunked(body))
        assertArrayEquals(ByteArray(0), LanHttpTransport.decodeChunked(ascii("0\r\n\r\n")))
    }

    @Test
    fun decodeChunked_rejectsTruncatedChunkInsteadOfReturningPartialData() {
        val truncated = ascii("A\r\n01234")
        assertThrows(IOException::class.java) { LanHttpTransport.decodeChunked(truncated) }
    }

    @Test
    fun decodeChunked_rejectsInvalidChunkSizeAndMissingTerminator() {
        assertThrows(IOException::class.java) {
            LanHttpTransport.decodeChunked(ascii("ZZ\r\npayload\r\n0\r\n\r\n"))
        }
        assertThrows(IOException::class.java) {
            LanHttpTransport.decodeChunked(ascii("3\r\nabcXX0\r\n\r\n"))
        }
        assertThrows(IOException::class.java) {
            LanHttpTransport.decodeChunked(ascii("3"))
        }
    }

    @Test
    fun chunkedInputStream_decodesStreamingBodyWithExtensionsAndTrailers() {
        val body = ascii("5;ext=1\r\nHello\r\n6\r\n World\r\n0\r\nX-Trailer: 1\r\n\r\n")
        val out = java.io.ByteArrayOutputStream()
        LanHttpTransport.ChunkedInputStream(body.inputStream()).use { input ->
            val buf = ByteArray(4)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                out.write(buf, 0, read)
            }
        }
        assertEquals("Hello World", out.toString("ISO-8859-1"))
    }

    @Test
    fun chunkedInputStream_rejectsTruncatedBodyAndInvalidSize() {
        assertThrows(IOException::class.java) {
            val input = LanHttpTransport.ChunkedInputStream(ascii("A\r\n01234").inputStream())
            val buf = ByteArray(64)
            while (input.read(buf) > 0) { /* drain */ }
        }
        assertThrows(IOException::class.java) {
            val input = LanHttpTransport.ChunkedInputStream(ascii("ZZ\r\npayload\r\n0\r\n\r\n").inputStream())
            input.read(ByteArray(16))
        }
    }
}

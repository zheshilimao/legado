package io.legado.app.help.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class InputStreamDataSourceTest {
    private val uri: Uri = mock(Uri::class.java)

    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
        DataSpec.Builder()
            .setUri(uri)
            .setPosition(position)
            .setLength(length)
            .build()

    private fun readAll(source: InputStreamDataSource): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(3)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    @Test
    fun reopenAfterCloseUsesFreshStreamAndSkipsToRequestedPosition() {
        val payload = "0123456789".toByteArray()
        val supplierCalls = AtomicInteger()
        val streams = mutableListOf<PushbackInputStream>()
        val closed = mutableListOf<Boolean>()
        val source = InputStreamDataSource {
            supplierCalls.incrementAndGet()
            val input = ByteArrayInputStream(payload)
            val tracked = object : InputStream() {
                override fun read(): Int = input.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)

                override fun skip(n: Long): Long = input.skip(n)

                override fun close() {
                    closed += true
                    input.close()
                }
            }
            PushbackInputStream(tracked, 1).also { streams += it }
        }

        assertEquals(3L, source.open(spec(position = 2, length = 3)))
        assertArrayEquals(payload.copyOfRange(2, 5), readAll(source))
        source.close()
        assertTrue(closed.single())
        source.close()
        assertEquals(1, closed.size)

        assertEquals(C.LENGTH_UNSET.toLong(), source.open(spec(position = 7)))
        assertArrayEquals(payload.copyOfRange(7, 10), readAll(source))
        source.close()

        assertEquals(2, supplierCalls.get())
        assertEquals(2, closed.size)
        assertEquals(2, streams.size)
    }

    @Test
    fun openSkipsFullyWhenStreamSkipReturnsZero() {
        val payload = "abcdef".toByteArray()
        val source = InputStreamDataSource {
            object : InputStream() {
                private var index = 0

                override fun read(): Int =
                    if (index >= payload.size) -1 else payload[index++].toInt() and 0xff

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (index >= payload.size) return -1
                    val count = minOf(len, payload.size - index)
                    System.arraycopy(payload, index, b, off, count)
                    index += count
                    return count
                }

                override fun skip(n: Long): Long = 0
            }
        }

        assertEquals(C.LENGTH_UNSET.toLong(), source.open(spec(position = 4)))
        assertArrayEquals(payload.copyOfRange(4, 6), readAll(source))
        source.close()
    }

    @Test
    fun openPastEndClosesStreamAndKeepsDataSourceReusable() {
        val payload = "abc".toByteArray()
        val closedCount = AtomicInteger()
        val supplierCalls = AtomicInteger()
        val source = InputStreamDataSource {
            supplierCalls.incrementAndGet()
            val input = ByteArrayInputStream(payload)
            object : InputStream() {
                override fun read(): Int = input.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)

                override fun skip(n: Long): Long = input.skip(n)

                override fun close() {
                    closedCount.incrementAndGet()
                    input.close()
                }
            }
        }

        try {
            source.open(spec(position = 5))
            fail("Expected EOFException")
        } catch (_: EOFException) {
        }
        assertEquals(1, closedCount.get())
        assertEquals(1, supplierCalls.get())

        try {
            source.read(ByteArray(1), 0, 1)
            fail("Expected IOException")
        } catch (_: IOException) {
            // The failed open must not leave a half-open source.
        }

        assertEquals(C.LENGTH_UNSET.toLong(), source.open(spec(position = 1)))
        assertArrayEquals(payload.copyOfRange(1, 3), readAll(source))
        source.close()
        assertEquals(2, supplierCalls.get())
        assertEquals(2, closedCount.get())
    }

    @Test
    fun knownLengthChecksTruncatedStream() {
        val closed = AtomicReference(false)
        val payload = "ab".toByteArray()
        val source = InputStreamDataSource {
            object : InputStream() {
                private val delegate = ByteArrayInputStream(payload)

                override fun read(): Int = delegate.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)

                override fun close() {
                    closed.set(true)
                    delegate.close()
                }
            }
        }

        assertEquals(4L, source.open(spec(position = 0, length = 4)))
        val buffer = ByteArray(4)
        assertEquals(2, source.read(buffer, 0, 4))
        try {
            source.read(buffer, 0, 4)
            fail("Expected EOFException for truncated known-length stream")
        } catch (_: EOFException) {
        } finally {
            source.close()
        }
        assertTrue(closed.get())
    }
}

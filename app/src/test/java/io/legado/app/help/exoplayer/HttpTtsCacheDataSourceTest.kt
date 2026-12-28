package io.legado.app.help.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.IOException

class HttpTtsCacheDataSourceTest {
    private val uri: Uri = mock(Uri::class.java).also {
        `when`(it.toString()).thenReturn("tts-key")
    }

    private fun dataSpec(position: Long = 0): DataSpec =
        DataSpec.Builder()
            .setUri(uri)
            .setPosition(position)
            .build()

    private fun metadata(length: Long): ContentMetadata =
        mock(ContentMetadata::class.java).also {
            `when`(it.get(ContentMetadata.KEY_CONTENT_LENGTH, -1L)).thenReturn(length)
        }

    @Test
    fun `only a fully cached entry with known length is reusable`() {
        val cache = mock(Cache::class.java)
        val metadata = metadata(100)
        `when`(cache.getContentMetadata("tts-key")).thenReturn(metadata)
        `when`(cache.isCached("tts-key", 0L, 100L)).thenReturn(false)

        assertFalse(isCompleteCachedAudio(cache, "tts-key"))

        `when`(cache.isCached("tts-key", 0L, 100L)).thenReturn(true)
        assertTrue(isCompleteCachedAudio(cache, "tts-key"))
    }

    @Test
    fun `missing content length is never treated as complete`() {
        val cache = mock(Cache::class.java)
        doReturn(metadata(-1L)).`when`(cache).getContentMetadata("tts-key")
        `when`(cache.isCached("tts-key", 0L, 0L)).thenReturn(true)

        assertFalse(isCompleteCachedAudio(cache, "tts-key"))
    }

    @Test
    fun `incomplete cache is cleared before reuse but complete cache is kept`() {
        val cache = mock(Cache::class.java)
        val metadata = metadata(100)
        `when`(cache.getContentMetadata("tts-key")).thenReturn(metadata)
        `when`(cache.isCached("tts-key", 0L, 100L)).thenReturn(false)

        clearIncompleteCachedAudio(cache, "tts-key")
        verify(cache).removeResource("tts-key")

        val completeCache = mock(Cache::class.java)
        `when`(completeCache.getContentMetadata("tts-key")).thenReturn(metadata)
        `when`(completeCache.isCached("tts-key", 0L, 100L)).thenReturn(true)

        clearIncompleteCachedAudio(completeCache, "tts-key")
        verify(completeCache, never()).removeResource("tts-key")
    }

    @Test
    fun `partial cache is bypassed and upstream is opened directly`() {
        val cache = mock(Cache::class.java)
        doReturn(metadata(-1L)).`when`(cache).getContentMetadata("tts-key")
        `when`(cache.isCached("tts-key", 0L, 0L)).thenReturn(false)
        val cacheUpstream = RecordingDataSource()
        val freshUpstream = RecordingDataSource()
        val created = ArrayDeque(listOf(cacheUpstream, freshUpstream))
        val source = CompleteCacheDataSource(cache) { created.removeFirst() }

        val spec = dataSpec(position = 0)
        source.open(spec)

        assertFalse(cacheUpstream.opened)
        assertTrue(freshUpstream.opened)
        assertEquals(spec, freshUpstream.lastSpec)
        verify(cache, never()).startReadWriteNonBlocking("tts-key", 0L, C.LENGTH_UNSET.toLong())

        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(4), 0, 4))
        source.close()
        assertTrue(freshUpstream.closed)
    }

    @Test
    fun `upstream end of input marks stream complete only when reached`() {
        val completion = StreamCacheCompletion()
        val source = CompletingDataSource(
            object : DataSource {
                var reads = 0

                override fun addTransferListener(transferListener: TransferListener) = Unit

                override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong()

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (reads++ == 0) {
                        buffer[offset] = 42
                        return 1
                    }
                    return C.RESULT_END_OF_INPUT
                }

                override fun getUri(): Uri = uri

                override fun close() = Unit
            },
            completion,
        )

        source.open(dataSpec())
        val buffer = ByteArray(4)
        assertEquals(1, source.read(buffer, 0, buffer.size))
        assertFalse(completion.reachedEnd)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, buffer.size))
        assertTrue(completion.reachedEnd)
        source.close()
    }

    @Test
    fun `cancelled download removes partially committed span`() {
        val cache = mock(Cache::class.java)
        doReturn(metadata(-1L)).`when`(cache).getContentMetadata("tts-key")
        `when`(cache.isCached("tts-key", 0L, 0L)).thenReturn(false)
        var closed = false
        val delegate = object : DataSink {
            override fun open(dataSpec: DataSpec) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
            override fun close() {
                closed = true
            }
        }
        val sink = CompletingCacheDataSink(delegate, StreamCacheCompletion(), cache, "tts-key")

        sink.open(dataSpec())
        sink.close()

        assertTrue(closed)
        verify(cache).removeResource("tts-key")
    }

    @Test
    fun `completed download and newer complete entry are not removed`() {
        val completeCache = mock(Cache::class.java)
        doReturn(metadata(10L)).`when`(completeCache).getContentMetadata("tts-key")
        `when`(completeCache.isCached("tts-key", 0L, 10L)).thenReturn(true)
        val completed = StreamCacheCompletion().also { it.reachedEnd = true }
        val sink = CompletingCacheDataSink(NoOpSink(), completed, completeCache, "tts-key")

        sink.open(dataSpec())
        sink.close()
        verify(completeCache, never()).removeResource("tts-key")

        val newerCompleteCache = mock(Cache::class.java)
        doReturn(metadata(10L)).`when`(newerCompleteCache).getContentMetadata("tts-key")
        `when`(newerCompleteCache.isCached("tts-key", 0L, 10L)).thenReturn(true)
        val cancelledSink = CompletingCacheDataSink(
            NoOpSink(),
            StreamCacheCompletion(),
            newerCompleteCache,
            "tts-key",
        )
        cancelledSink.open(dataSpec())
        cancelledSink.close()
        verify(newerCompleteCache, never()).removeResource("tts-key")
    }

    @Test
    fun `incomplete cache is removed even if upstream reached end before sink failed`() {
        val cache = mock(Cache::class.java)
        doReturn(metadata(-1L)).`when`(cache).getContentMetadata("tts-key")
        `when`(cache.isCached("tts-key", 0L, 0L)).thenReturn(false)
        val completion = StreamCacheCompletion().also { it.reachedEnd = true }
        val sink = CompletingCacheDataSink(NoOpSink(), completion, cache, "tts-key")

        sink.open(dataSpec())
        sink.close()

        verify(cache).removeResource("tts-key")
    }

    private class NoOpSink : DataSink {
        override fun open(dataSpec: DataSpec) = Unit
        override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
        override fun close() = Unit
    }

    private class RecordingDataSource : DataSource {
        var opened = false
        var closed = false
        var lastSpec: DataSpec? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opened = true
            lastSpec = dataSpec
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = null

        override fun close() {
            closed = true
        }
    }
}

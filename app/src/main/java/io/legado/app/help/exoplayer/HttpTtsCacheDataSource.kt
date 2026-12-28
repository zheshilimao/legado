package io.legado.app.help.exoplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import java.io.IOException

/**
 * TTS streams cannot be resumed at an arbitrary byte offset: every request synthesizes new audio
 * whose length may differ from the previous response. Only a completely written cache entry may be
 * used for playback.
 */
internal fun isCompleteCachedAudio(cache: Cache, key: String): Boolean {
    val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
    return length > 0L && cache.isCached(key, 0L, length)
}

internal fun cachedAudioKey(dataSpec: DataSpec): String =
    dataSpec.key ?: dataSpec.uri.toString()

/** Removes a partial cache entry so a new download starts from byte zero. */
internal fun clearIncompleteCachedAudio(cache: Cache, key: String) {
    synchronized(cache) {
        if (!isCompleteCachedAudio(cache, key)) {
            runCatching { cache.removeResource(key) }
        }
    }
}

/**
 * Plays a complete cache entry when available; otherwise streams a fresh response directly from
 * the upstream source without touching the cache. Incomplete cache entries are never consumed.
 */
internal class CompleteCacheDataSource(
    private val cache: Cache,
    upstreamFactory: DataSource.Factory,
) : DataSource {
    private val completeSource: DataSource = CacheDataSource(
        cache,
        FileDataSource(),
        upstreamFactory.createDataSource(),
        null,
        0,
        null,
        CacheKeyFactory.DEFAULT,
    )
    private val freshSource: DataSource = upstreamFactory.createDataSource()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        completeSource.addTransferListener(transferListener)
        freshSource.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        close()
        val source = if (isCompleteCachedAudio(cache, cachedAudioKey(dataSpec))) {
            completeSource
        } else {
            freshSource
        }
        active = source
        return try {
            source.open(dataSpec)
        } catch (error: Throwable) {
            active = null
            runCatching { source.close() }
            throw error
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = active ?: throw IOException("DataSource is not open")
        return source.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: emptyMap()

    @Throws(IOException::class)
    override fun close() {
        val source = active ?: return
        active = null
        source.close()
    }
}

internal class StreamCacheCompletion {
    @Volatile
    var reachedEnd: Boolean = false
}

/** Marks the stream as complete only when the upstream really returned end of input. */
internal class CompletingDataSource(
    private val delegate: DataSource,
    private val completion: StreamCacheCompletion,
) : DataSource by delegate {
    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = delegate.read(buffer, offset, length)
        if (count == C.RESULT_END_OF_INPUT) {
            completion.reachedEnd = true
        }
        return count
    }
}

/**
 * Discards a partial span committed by [CacheDataSink.close] when the download was cancelled or
 * failed before reaching end of input. Complete entries are kept for reuse.
 */
internal class CompletingCacheDataSink(
    private val delegate: DataSink,
    private val completion: StreamCacheCompletion,
    private val cache: Cache,
    private val key: String,
) : DataSink {
    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec) {
        delegate.open(dataSpec)
    }

    @Throws(IOException::class)
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        delegate.write(buffer, offset, length)
    }

    @Throws(IOException::class)
    override fun close() {
        synchronized(cache) {
            try {
                delegate.close()
            } finally {
                if (!isCompleteCachedAudio(cache, key)) {
                    runCatching { cache.removeResource(key) }
                }
            }
        }
    }
}

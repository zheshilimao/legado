package io.legado.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.script.ScriptException
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.HttpTTS
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.exoplayer.CompleteCacheDataSource
import io.legado.app.help.exoplayer.CompletingCacheDataSink
import io.legado.app.help.exoplayer.CompletingDataSource
import io.legado.app.help.exoplayer.InputStreamDataSource
import io.legado.app.help.exoplayer.StreamCacheCompletion
import io.legado.app.help.exoplayer.clearIncompleteCachedAudio
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.tts.MimoCloudTts
import io.legado.app.help.tts.MimoContext
import io.legado.app.help.tts.MimoTtsException
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.utils.FileUtils
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.observeEvent
import io.legado.app.utils.observeSharedPreferences
import io.legado.app.utils.printOnDebug
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Response
import org.htmlunit.corejs.javascript.WrappedException
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal const val MAX_HTTP_TTS_PAUSE_MS = 10_000
internal const val MAX_HTTP_TTS_PLAYER_QUEUE_SIZE = 12
private const val HTTP_TTS_MEDIA_ID_PREFIX = "http-tts:"
private const val HTTP_TTS_PAUSE_MEDIA_ID_PREFIX = "http-tts-pause:"

internal fun normalizeHttpTtsPauseDuration(durationMs: Int): Int {
    return durationMs.coerceIn(0, MAX_HTTP_TTS_PAUSE_MS)
}

internal fun shouldInsertHttpTtsPause(index: Int, lastIndex: Int, durationMs: Int): Boolean {
    return index < lastIndex && normalizeHttpTtsPauseDuration(durationMs) > 0
}

internal fun isSpeakableHttpTtsText(text: String): Boolean =
    text.isNotEmpty() && !text.matches(AppPattern.notReadAloudRegex)

internal fun filterPunctuationOnlySpeechUnits(
    units: List<ReadAloudSpeechUnit>,
): List<ReadAloudSpeechUnit> = units.filter { isSpeakableHttpTtsText(it.text) }

// A truncated paragraph cannot match the text used for the real HTTP audio cache key.
internal fun httpPrefetchTexts(
    text: String,
    includeTail: Boolean,
    limit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
    splitLimit: Int? = null,
): List<String> {
    val complete = if (includeTail) text else text.substringBeforeLast('\n', "")
    val lines = complete.splitToSequence('\n').filter(::isSpeakableHttpTtsText)
    val segments = if (splitLimit == null) {
        lines
    } else {
        require(splitLimit >= 2)
        lines.flatMap { splitSpeechTextForLimit(it, splitLimit).asSequence() }
    }
    return segments
        .filter(::isSpeakableHttpTtsText)
        .take(limit.coerceAtLeast(0))
        .toList()
}

internal fun resolveMimoContext(
    enabled: Boolean,
    texts: List<String>,
    index: Int,
): MimoContext {
    if (!enabled || texts.isEmpty() || index !in texts.indices) return MimoContext.EMPTY
    fun neighbor(step: Int): String {
        var cursor = index + step
        while (cursor in texts.indices) {
            val candidate = texts[cursor].trim()
            if (candidate.isNotEmpty() && !candidate.matches(AppPattern.notReadAloudRegex)) {
                return candidate
            }
            cursor += step
        }
        return ""
    }
    return MimoContext(previous = neighbor(-1), next = neighbor(1))
}

internal fun shouldInsertParagraphPause(itemId: String, nextItemId: String?, durationMs: Int): Boolean =
    nextItemId != null && nextItemId != itemId && normalizeHttpTtsPauseDuration(durationMs) > 0

internal fun hasHttpTtsQueueCapacity(mediaItemCount: Int, newItemCount: Int): Boolean {
    return newItemCount in 1..MAX_HTTP_TTS_PLAYER_QUEUE_SIZE &&
        mediaItemCount in 0..(MAX_HTTP_TTS_PLAYER_QUEUE_SIZE - newItemCount)
}

internal fun httpTtsMediaSessionId(mediaId: String): Long? {
    val sessionAndIndex = when {
        mediaId.startsWith(HTTP_TTS_PAUSE_MEDIA_ID_PREFIX) ->
            mediaId.removePrefix(HTTP_TTS_PAUSE_MEDIA_ID_PREFIX)

        mediaId.startsWith(HTTP_TTS_MEDIA_ID_PREFIX) ->
            mediaId.removePrefix(HTTP_TTS_MEDIA_ID_PREFIX)

        else -> return null
    }
    if (':' !in sessionAndIndex) return null
    return sessionAndIndex.substringBefore(':').toLongOrNull()
}

internal fun generateSilentWavBytes(durationMs: Int): ByteArray {
    val normalizedDuration = normalizeHttpTtsPauseDuration(durationMs)
    val sampleRate = 24_000
    val channelCount = 1
    val bitsPerSample = 16
    val bytesPerSample = bitsPerSample / 8
    val dataSize = sampleRate * channelCount * bytesPerSample * normalizedDuration / 1000
    return ByteBuffer.allocate(44 + dataSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channelCount.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channelCount * bytesPerSample)
            putShort((channelCount * bytesPerSample).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }
        .array()
}

internal fun buildHttpTtsCacheFileName(
    chapterTitle: String,
    sourceUrl: String?,
    speechRate: Int,
    sourceVariable: String,
    loginHeader: String,
    content: String,
    extraIdentity: String = "",
): String {
    val chapterKey = MD5Utils.md5Encode16(chapterTitle)
    val cacheIdentity = buildString {
        val values = if (extraIdentity.isEmpty()) {
            arrayOf(
                sourceUrl.orEmpty(),
                speechRate.toString(),
                sourceVariable,
                loginHeader,
                content,
            )
        } else {
            arrayOf(
                sourceUrl.orEmpty(),
                speechRate.toString(),
                sourceVariable,
                loginHeader,
                content,
                extraIdentity,
            )
        }
        values.forEach { value ->
            append(value.length).append(':').append(value)
        }
    }
    val audioKey = MD5Utils.md5Encode16(cacheIdentity)
    return "${chapterKey}_$audioKey"
}

internal fun httpTtsCacheIdentity(
    httpTts: HttpTTS?,
    context: MimoContext = MimoContext.EMPTY,
): String = httpTts?.let { MimoCloudTts.cacheIdentity(it, context) }.orEmpty()

internal fun Throwable.isMimoTtsFailure(): Boolean {
    val visited = HashSet<Throwable>()
    var current: Throwable? = this
    while (current != null && visited.add(current)) {
        if (current is MimoTtsException) return true
        if (current.message?.contains("MiMo TTS") == true) return true
        current = current.cause
    }
    return false
}

/**
 * 在线朗读
 */
@SuppressLint("UnsafeOptInUsageError")
class HttpReadAloudService : BaseReadAloudService(),
    Player.Listener {
    private val exoPlayer: ExoPlayer by lazy {
        ExoPlayer.Builder(this).build()
    }
    private val ttsFolderPath: String by lazy {
        cacheDir.absolutePath + File.separator + "httpTTS" + File.separator
    }
    private val cache by lazy {
        SimpleCache(
            File(cacheDir, "httpTTS_cache"),
            LeastRecentlyUsedCacheEvictor(128 * 1024 * 1024),
            StandaloneDatabaseProvider(appCtx)
        )
    }
    private val cacheDataSinkFactory by lazy {
        CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(C.LENGTH_UNSET.toLong())
    }
    private val loadErrorHandlingPolicy by lazy {
        CustomLoadErrorHandlingPolicy()
    }
    private var speechRate: Int = AppConfig.speechRatePlay + 5
    private var downloadTask: Coroutine<*>? = null
    private var playIndexJob: Job? = null
    private var downloadErrorNo: Int = 0
    private var playErrorNo = 0
    private val downloadTaskActiveLock = Mutex()
    private val playbackSessionId = AtomicLong()
    private val activeDownloader = AtomicReference<Downloader?>()
    private val prefetchDownloader = AtomicReference<Downloader?>()
    private val paragraphPrefetchState = ParagraphPrefetchState<ParagraphAudioRequest>()
    private var pendingParagraphPrefetch: ParagraphAudioRequest? = null
    private var pendingParagraphPrefetchTarget: TextChapter? = null
    private var paragraphPrefetchJob: Job? = null
    private var paragraphLookaheadJob: Job? = null
    private var failedPlaybackIndex: Int? = null
    private var pendingAheadFailureIndex: Int? = null
    private var pendingAheadFailure: Throwable? = null

    private data class ParagraphAudioRequest(
        val chapter: TextChapter,
        val httpTts: HttpTTS,
        val rate: Int,
        val sessionId: Long,
        val paragraphSession: Long,
        val stream: Boolean,
        val variable: String,
        val loginHeader: String,
    )

    override fun onCreate() {
        super.onCreate()
        exoPlayer.addListener(this)
        observeEvent<TextChapter>(EventBus.TEXT_CHAPTER_READY) { chapter ->
            pendingParagraphPrefetch?.let { tryStartParagraphPrefetch(it, chapter) }
        }
        observeEvent<Boolean>(EventBus.READ_ALOUD_FOLLOW) { following ->
            if (!following) pendingParagraphPrefetch?.let(::loadParagraphLookahead)
        }
        observeSharedPreferences { _, key ->
            if (key == PreferKey.streamReadAloudAudio && paragraphMode) {
                val wasPaused = pause
                playStop()
                restartParagraphSession()
                if (!paragraphWaitingForChapter) {
                    if (wasPaused) pageChanged = true else play()
                }
            }
        }
    }

    override fun onDestroy() {
        invalidatePlaybackSession()
        cancelDownloadTask()
        super.onDestroy()
        exoPlayer.release()
        cache.release()
        Coroutine.async {
            removeCacheFile()
        }
    }

    internal override fun prepareSpeechUnits(units: List<ReadAloudSpeechUnit>): List<ReadAloudSpeechUnit> {
        val speakable = filterPunctuationOnlySpeechUnits(units)
        val chunkLimit = mimoVoiceCloneSpeechLimit() ?: return speakable
        return speakable.flatMap { splitReadAloudSpeechUnit(it, chunkLimit) }
    }

    private fun mimoVoiceCloneSpeechLimit(): Int? =
        MimoCloudTts.speechChunkLimit(ReadAloud.httpTTS)

    protected override val paragraphSpeechLimit: Int
        get() = mimoVoiceCloneSpeechLimit() ?: super.paragraphSpeechLimit

    protected override val paragraphSpeechSentenceBoundary: Boolean
        get() = mimoVoiceCloneSpeechLimit() != null

    private fun normalizeHttpSpeechStart(): Boolean {
        if (paragraphMode) return true
        while (nowSpeak in contentList.indices) {
            val content = contentList[nowSpeak]
            val start = paragraphStartPos.coerceIn(0, content.length)
            if (isSpeakableHttpTtsText(content.substring(start))) return true
            if (nowSpeak >= contentList.lastIndex) return false
            nowSpeak++
            paragraphStartPos = 0
            readAloudNumber = readAloudUnits.getOrNull(nowSpeak)?.chapterPosition ?: readAloudNumber
            upTtsProgress(readAloudNumber)
        }
        return false
    }

    override fun play() {
        if (paragraphMode && paragraphWaitingForChapter) return
        pageChanged = false
        playStop()
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
        } else if (!normalizeHttpSpeechStart()) {
            nextChapter(auto = true)
        } else {
            super.play()
            if (paragraphMode) {
                downloadAndPlayParagraphAudios(AppConfig.streamReadAloudAudio)
            } else if (AppConfig.streamReadAloudAudio) {
                downloadAndPlayAudiosStream()
            } else {
                downloadAndPlayAudios()
            }
        }
    }

    override fun playStop() {
        failedPlaybackIndex = null
        pendingAheadFailureIndex = null
        pendingAheadFailure = null
        invalidatePlaybackSession()
        cancelDownloadTask()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        playIndexJob?.cancel()
    }

    private fun updateNextPos() {
        if (failedPlaybackIndex != null) return
        if (paragraphMode) {
            paragraphFinished(nowSpeak)
            checkPendingAheadFailureReached()
            return
        }
        paragraphStartPos = 0
        if (nowSpeak < contentList.lastIndex) {
            nowSpeak++
            readAloudNumber = readAloudUnits[nowSpeak].chapterPosition
        } else {
            nextChapter(auto = true)
        }
        checkPendingAheadFailureReached()
    }

    private fun mediaItemSpeechIndex(mediaItem: MediaItem?): Int? {
        if (mediaItem == null || isPauseMediaItem(mediaItem)) return null
        if (!isCurrentSessionMediaItem(mediaItem)) return null
        return mediaItem.mediaId?.substringAfterLast(':')?.toIntOrNull()
    }

    private fun preserveSpeechIndexForRetry(index: Int) {
        if (index !in contentList.indices) return
        nowSpeak = index
        paragraphStartPos = 0
        if (paragraphMode) {
            paragraphSpeechItems.getOrNull(index)?.let { speech ->
                readAloudNumber = speech.item.canonicalPositionAt(speech.textStart)
                textChapter?.let { chapter ->
                    pageIndex = chapter.getPageIndexByCharIndex(readAloudNumber).coerceAtLeast(0)
                }
            }
            paragraphStarted(index)
        } else {
            readAloudUnits.getOrNull(index)?.let { readAloudNumber = it.chapterPosition }
            upTtsProgress(readAloudNumber)
        }
    }

    private fun failureDetail(error: Throwable): String =
        error.localizedMessage ?: error.javaClass.simpleName

    /**
     * Runs on Main. A failed current paragraph pauses playback on that exact paragraph.
     * A failed follow-up paragraph is held until the queue reaches it, so it can never be skipped.
     */
    private fun handlePlaybackFailure(
        index: Int,
        error: Throwable,
        ahead: Boolean = index > nowSpeak,
    ) {
        val targetIndex = index.takeIf { it in contentList.indices }
            ?: nowSpeak.takeIf { it in contentList.indices }
            ?: return
        val detail = failureDetail(error)
        val mimoFailure = error.isMimoTtsFailure()
        if (ahead && targetIndex > nowSpeak) {
            if (pendingAheadFailureIndex == null || targetIndex < pendingAheadFailureIndex!!) {
                pendingAheadFailureIndex = targetIndex
                pendingAheadFailure = error
                AppLog.put(
                    if (mimoFailure) {
                        "MiMo TTS 后续段落合成失败，当前段落继续播放，稍后会自动重试该段。\n$detail"
                    } else {
                        "后续段落朗读失败，当前段落继续播放，稍后会自动重试该段。\n$detail"
                    },
                    error,
                )
            }
            return
        }
        failedPlaybackIndex = targetIndex
        pendingAheadFailureIndex = null
        pendingAheadFailure = null
        preserveSpeechIndexForRetry(targetIndex)
        pageChanged = true
        AppLog.put(
            if (mimoFailure) {
                "MiMo TTS 合成失败，已暂停朗读并保留当前段落，稍后继续会重试该段落。\n$detail"
            } else {
                "朗读失败，已暂停朗读并保留当前段落，稍后继续会重试该段落。\n$detail"
            },
            error,
            true,
        )
        pauseReadAloud()
    }

    private fun checkPendingAheadFailureReached() {
        val failedIndex = pendingAheadFailureIndex ?: return
        if (nowSpeak < failedIndex) return
        val error = pendingAheadFailure
            ?: NoStackTraceException("后续段落朗读失败")
        pendingAheadFailureIndex = null
        pendingAheadFailure = null
        handlePlaybackFailure(failedIndex, error, ahead = false)
    }

    override fun hasPendingSpeechRetry(): Boolean =
        failedPlaybackIndex != null || pendingAheadFailureIndex != null

    private fun isParagraphRequestActive(request: ParagraphAudioRequest): Boolean =
        isSessionActive(request.sessionId) && isRun && paragraphMode &&
                !paragraphWaitingForChapter && paragraphSession == request.paragraphSession &&
                ReadBook.book?.bookUrl == request.chapter.chapter.bookUrl &&
                textChapter?.chapter?.url == request.chapter.chapter.url &&
                textChapter?.chapter?.index == request.chapter.chapter.index &&
                speechRate == request.rate && AppConfig.streamReadAloudAudio == request.stream &&
                ReadAloud.httpTTS?.let { it.id == request.httpTts.id && it.equal(request.httpTts) } == true

    private fun checkParagraphRequest(request: ParagraphAudioRequest) {
        if (!isParagraphRequestActive(request)) {
            throw CancellationException("Paragraph audio request is no longer current")
        }
    }

    private fun paragraphCacheName(
        content: String,
        chapter: TextChapter,
        request: ParagraphAudioRequest,
        context: MimoContext = MimoContext.EMPTY,
    ): String = buildHttpTtsCacheFileName(
        chapter.title, request.httpTts.url, request.rate,
        request.variable, request.loginHeader, content,
        httpTtsCacheIdentity(request.httpTts, context),
    )

    private fun paragraphContextAt(
        texts: List<String>,
        index: Int,
    ): MimoContext = resolveMimoContext(AppConfig.readAloudContext, texts, index)

    private fun paragraphSpeechPage(chapter: TextChapter, speech: ParagraphSpeechItem): Int {
        val position = speech.item.canonicalPositionAt(speech.textStart)
        return chapter.getPageIndexByCharIndex(position).coerceAtLeast(0)
    }

    private fun paragraphCurrentPage(chapter: TextChapter): Int {
        val speech = paragraphSpeechItems.getOrNull(nowSpeak) ?: return pageIndex.coerceAtLeast(0)
        return paragraphSpeechPage(chapter, speech)
    }

    private fun isParagraphPrefetchWindowAllowed(
        request: ParagraphAudioRequest,
        targetIndex: Int,
    ): Boolean {
        val current = paragraphSpeechItems.getOrNull(nowSpeak) ?: return true
        val target = paragraphSpeechItems.getOrNull(targetIndex) ?: return true
        val chapter = request.chapter
        return isWithinPrefetchWindow(
            currentIndex = nowSpeak,
            targetIndex = targetIndex,
            currentPageIndex = paragraphSpeechPage(chapter, current),
            targetPageIndex = paragraphSpeechPage(chapter, target),
        )
    }

    private fun downloadAndPlayParagraphAudios(stream: Boolean) {
        val chapter = textChapter ?: return
        val httpTts = ReadAloud.httpTTS?.copy() ?: return
        val request = ParagraphAudioRequest(
            chapter, httpTts, speechRate, startPlaybackSession(), paragraphSession, stream,
            httpTts.getVariable(), httpTts.getLoginHeader().orEmpty(),
        )
        val speechItems = paragraphSpeechItems
        val speechTexts = speechItems.map { it.text }
        val firstIndex = nowSpeak
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                checkParagraphRequest(request)
                val downloaderChannel = Channel<Downloader>()
                val worker = if (stream) launch {
                    for (downloader in downloaderChannel) {
                        checkParagraphRequest(request)
                        activeDownloader.set(downloader)
                        try {
                            downloadCancellable({ downloader.download(null) }, downloader::cancel)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            checkParagraphRequest(request)
                            AppLog.put("段落朗读下载预缓存失败\n${e.localizedMessage}", e)
                        } finally {
                            activeDownloader.compareAndSet(downloader, null)
                        }
                    }
                } else null
                var failureStopped = false
                try {
                    for (index in firstIndex until speechItems.size) {
                        ensureActive()
                        checkParagraphRequest(request)
                        awaitPrefetchWindow(request.sessionId) {
                            isParagraphRequestActive(request) &&
                                isParagraphPrefetchWindowAllowed(request, index)
                        }
                        ensureActive()
                        checkParagraphRequest(request)
                        val speech = speechItems[index]
                        val context = paragraphContextAt(speechTexts, index)
                        val fileName = paragraphCacheName(speech.text, chapter, request, context)
                        val duration = normalizeHttpTtsPauseDuration(httpTts.pauseDuration)
                        val insertPause = shouldInsertParagraphPause(
                            speech.item.id, speechItems.getOrNull(index + 1)?.item?.id, duration,
                        )
                        if (stream) {
                            val playFactory = createPlaybackDataSourceFactory {
                                checkParagraphRequest(request)
                                getSpeakStream(
                                    request.httpTts, speech.text, request.sessionId,
                                    prefetch = false, requestRate = request.rate, context = context,
                                ) ?: throw NoStackTraceException("TTS returned no audio")
                            }
                            val downloadFactory = createDownloadDataSourceFactory(fileName) {
                                checkParagraphRequest(request)
                                getSpeakStream(
                                    request.httpTts, speech.text, request.sessionId,
                                    prefetch = true, requestRate = request.rate, context = context,
                                ) ?: throw NoStackTraceException("TTS returned no audio")
                            }
                            downloaderChannel.send(createDownloader(downloadFactory, fileName))
                            val source = createMediaSource(playFactory, fileName, index, request.sessionId)
                            val silence = if (insertPause) {
                                createPauseMediaSource(duration, request.sessionId)
                            } else null
                            enqueueMediaSources(request.sessionId, listOfNotNull(source, silence))
                        } else {
                            if (!hasSpeakFile(fileName)) {
                                try {
                                    val input = getSpeakStream(
                                        httpTts, speech.text, request.sessionId,
                                        requestRate = request.rate, context = context,
                                    ) ?: throw NoStackTraceException("TTS returned no audio")
                                    writeParagraphAudio(fileName, input, request)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    checkParagraphRequest(request)
                                    runCatching { getSpeakFileAsMd5(fileName).delete() }
                                    val handled = withContext(Main) {
                                        if (!isParagraphRequestActive(request)) return@withContext false
                                        handlePlaybackFailure(index, e)
                                        true
                                    }
                                    if (handled) {
                                        failureStopped = true
                                        break
                                    }
                                }
                            }
                            if (failureStopped) break
                            val item = createQueueMediaItem(
                                Uri.fromFile(getSpeakFileAsMd5(fileName)), index, request.sessionId,
                            )
                            val silence = if (insertPause) {
                                createPauseMediaItem(
                                    Uri.fromFile(getOrCreatePauseFile(duration)), duration, request.sessionId,
                                )
                            } else null
                            enqueueMediaItems(request.sessionId, listOfNotNull(item, silence))
                        }
                    }
                    if (!failureStopped) withContext(Main) { armParagraphPrefetch(request) }
                } finally {
                    downloaderChannel.close()
                }
                worker?.join()
            }
        }.onError {
            if (it !is CancellationException) {
                lifecycleScope.launch(Main) {
                    if (isParagraphRequestActive(request)) {
                        handlePlaybackFailure(nowSpeak, it, ahead = false)
                    }
                }
            }
        }
    }

    private suspend fun writeParagraphAudio(
        name: String,
        input: InputStream,
        request: ParagraphAudioRequest,
    ) {
        val context = currentCoroutineContext()
        input.use { stream ->
            downloadCancellable(download = {
                HttpTtsFileCache.write(getSpeakFileAsMd5(name), stream) {
                    context.ensureActive()
                    checkParagraphRequest(request)
                }
            }, cancel = stream::close)
        }
    }

    private fun createPlaybackDataSourceFactory(
        openStream: suspend () -> InputStream,
    ): DataSource.Factory {
        val upstreamFactory = DataSource.Factory {
            InputStreamDataSource {
                runBlocking { openStream() }
            }
        }
        return DataSource.Factory {
            CompleteCacheDataSource(cache, upstreamFactory)
        }
    }

    private fun createDownloadDataSourceFactory(
        fileName: String,
        openStream: suspend () -> InputStream,
    ): CacheDataSource.Factory {
        val completion = StreamCacheCompletion()
        val upstreamFactory = DataSource.Factory {
            CompletingDataSource(
                InputStreamDataSource {
                    runBlocking { openStream() }
                },
                completion,
            )
        }
        val sinkFactory = DataSink.Factory {
            CompletingCacheDataSink(
                cacheDataSinkFactory.createDataSink(),
                completion,
                cache,
                fileName,
            )
        }
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(sinkFactory)
    }

    /** Called on Main after the current chapter queue has been prepared. */
    private fun armParagraphPrefetch(request: ParagraphAudioRequest) {
        if (!isParagraphRequestActive(request)) return
        if (request.chapter.chapter.index + 1 >= ReadBook.simulatedChapterSize) return
        pendingParagraphPrefetch = request
        pendingParagraphPrefetchTarget = null
        paragraphPrefetchState.arm(request)
        val target = listOfNotNull(
            ReadBook.prevTextChapter, ReadBook.curTextChapter, ReadBook.nextTextChapter,
        ).firstOrNull { isParagraphPrefetchTarget(request, it) }
        if (target?.isCompleted == true) {
            tryStartParagraphPrefetch(request, target)
        } else if (target == null || !ReadAloud.followReadAloudPosition) {
            loadParagraphLookahead(request)
        }
        // A shared chapter still being laid out will notify TEXT_CHAPTER_READY once.
    }

    private fun isParagraphPrefetchTarget(request: ParagraphAudioRequest, chapter: TextChapter): Boolean =
        chapter.chapter.bookUrl == request.chapter.chapter.bookUrl &&
                chapter.chapter.index == request.chapter.chapter.index + 1

    private fun loadParagraphLookahead(request: ParagraphAudioRequest) {
        if (!isParagraphRequestActive(request) || !paragraphPrefetchState.claimLoad(request)) return
        val book = ReadBook.book?.takeIf { it.bookUrl == request.chapter.chapter.bookUrl } ?: return
        paragraphLookaheadJob = lifecycleScope.launch(IO) {
            try {
                val target = loadParagraphSpeechChapter(book, request.chapter.chapter.index + 1)
                withContext(Main) {
                    if (target != null) tryStartParagraphPrefetch(request, target)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppLog.put("下一章段落预加载失败\n${error.localizedMessage}", error)
            }
        }
    }

    private fun tryStartParagraphPrefetch(request: ParagraphAudioRequest, target: TextChapter) {
        if (!isParagraphRequestActive(request) || !target.isCompleted || !target.hasBodyContent ||
            !isParagraphPrefetchTarget(request, target)
        ) return
        val window = nextChapterPrefetchWindow(
            totalSegments = paragraphSpeechItems.size,
            currentIndex = nowSpeak,
            currentPageIndex = paragraphCurrentPage(request.chapter),
            pageSize = request.chapter.pageSize,
        )
        if (!window.isAvailable) {
            // Keep the ready target; playback progress can open the window later.
            pendingParagraphPrefetchTarget = target
            return
        }
        if (!paragraphPrefetchState.claimAttempt(request)) return
        pendingParagraphPrefetchTarget = target
        paragraphPrefetchJob = lifecycleScope.launch(IO) {
            val sentenceBoundary = paragraphSpeechSentenceBoundary
            val allSpeech = ParagraphSpeechQueue.build(
                target.paragraphItems, paragraphSpeechLimit, sentenceBoundary,
            )
            val pageCutoff = prefetchPageCutoff(target, window.pageLimit)
            val items = ParagraphSpeechQueue.buildPrefetch(
                target.paragraphItems, paragraphSpeechLimit, window.segmentLimit, pageCutoff,
                sentenceBoundary,
            )
            val allTexts = allSpeech.map { it.text }
            val indexByKey = allSpeech.withIndex().associate { (idx, item) ->
                (item.item.id to item.textStart) to idx
            }
            for ((prefetchIndex, speech) in items.withIndex()) {
                ensureActive()
                checkParagraphRequest(request)
                val contextIndex = indexByKey[speech.item.id to speech.textStart] ?: prefetchIndex
                val context = resolveMimoContext(AppConfig.readAloudContext, allTexts, contextIndex)
                try {
                    val name = paragraphCacheName(speech.text, target, request, context)
                    if (request.stream) {
                        val downloader = createDownloader(
                            createDownloadDataSourceFactory(name) {
                                checkParagraphRequest(request)
                                getSpeakStream(
                                    request.httpTts, speech.text, request.sessionId,
                                    prefetch = true, requestRate = request.rate, context = context,
                                ) ?: throw NoStackTraceException("TTS returned no audio")
                            },
                            name,
                        )
                        prefetchDownloader.set(downloader)
                        try {
                            checkParagraphRequest(request)
                            downloadCancellable({ downloader.download(null) }, downloader::cancel)
                        } finally {
                            prefetchDownloader.compareAndSet(downloader, null)
                        }
                    } else if (!hasSpeakFile(name)) {
                        val input = getSpeakStream(
                            request.httpTts, speech.text, request.sessionId,
                            prefetch = true, requestRate = request.rate, context = context,
                        ) ?: continue
                        writeParagraphAudio(name, input, request)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // Speculative failure never changes playback errors or inserts silence.
                    AppLog.put("下一章段落语音预取失败\n${error.localizedMessage}", error)
                }
            }
        }
    }

    private fun tryContinuePendingParagraphPrefetch() {
        val request = pendingParagraphPrefetch ?: return
        val target = pendingParagraphPrefetchTarget ?: return
        tryStartParagraphPrefetch(request, target)
    }

    private fun cancelParagraphPrefetch() {
        pendingParagraphPrefetch = null
        pendingParagraphPrefetchTarget = null
        paragraphPrefetchState.clear()
        paragraphLookaheadJob?.cancel()
        paragraphLookaheadJob = null
        paragraphPrefetchJob?.cancel()
        paragraphPrefetchJob = null
        prefetchDownloader.getAndSet(null)?.cancel()
    }

    private fun downloadAndPlayAudios() {
        val sessionId = startPlaybackSession()
        exoPlayer.clearMediaItems()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                ensureSessionActive(sessionId)
                val httpTts = ReadAloud.httpTTS ?: throw NoStackTraceException("tts is null")
                val currentTexts = contentList
                var failureStopped = false
                for ((index, content) in currentTexts.withIndex()) {
                    ensureActive()
                    ensureSessionActive(sessionId)
                    if (index < nowSpeak) continue
                    awaitPrefetchWindow(sessionId) { isHttpPrefetchWindowAllowed(index) }
                    ensureActive()
                    ensureSessionActive(sessionId)
                    if (index < nowSpeak) continue
                    val context = resolveMimoContext(AppConfig.readAloudContext, currentTexts, index)
                    var text = content
                    if (paragraphStartPos > 0 && index == nowSpeak) {
                        text = text.substring(paragraphStartPos)
                    }
                    val fileName = md5SpeakFileName(text, context = context)
                    val speakText = text.replace(AppPattern.notReadAloudRegex, "")
                    var audioFile = getSpeakFileAsMd5(fileName)
                    if (!hasSpeakFile(fileName)) {
                        try {
                            val inputStream = getSpeakStream(
                                httpTts, speakText, sessionId, context = context,
                            )
                            if (inputStream != null) {
                                createSpeakFile(fileName, inputStream)
                            } else {
                                // Never cache fallback silence under the TTS key: a later replay can retry TTS.
                                audioFile = getOrCreateSilentFallbackFile()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            if (!isSessionActive(sessionId)) return@withLock
                            runCatching { getSpeakFileAsMd5(fileName).delete() }
                            withContext(Main) {
                                if (!isSessionActive(sessionId)) return@withContext
                                handlePlaybackFailure(index, e)
                            }
                            failureStopped = true
                            break
                        }
                    }
                    val mediaItem = createQueueMediaItem(Uri.fromFile(audioFile), index, sessionId)
                    val pauseDuration = normalizeHttpTtsPauseDuration(httpTts.pauseDuration)
                    val nextContinuesSegment =
                        readAloudUnits.getOrNull(index + 1)?.continuesPreviousSegment == true
                    val pauseItem = if (!nextContinuesSegment && shouldInsertHttpTtsPause(
                            index,
                            contentList.lastIndex,
                            pauseDuration
                        )
                    ) {
                        createPauseMediaItem(
                            Uri.fromFile(getOrCreatePauseFile(pauseDuration)),
                            pauseDuration,
                            sessionId
                        )
                    } else {
                        null
                    }
                    enqueueMediaItems(sessionId, listOfNotNull(mediaItem, pauseItem))
                }
                if (!failureStopped) {
                    ensureSessionActive(sessionId)
                    preDownloadAudios(httpTts, sessionId)
                }
            }
        }.onError {
            if (it !is CancellationException) {
                lifecycleScope.launch(Main) {
                    if (isSessionActive(sessionId)) {
                        handlePlaybackFailure(nowSpeak, it, ahead = false)
                    }
                }
            }
        }
    }

    private fun prefetchPageCutoff(chapter: TextChapter, pageLimit: Int): Int? {
        if (pageLimit <= 0) return null
        return if (chapter.pageSize > pageLimit) chapter.getReadLength(pageLimit) else null
    }

    private fun currentNextChapterPrefetchWindow(): NextChapterPrefetchWindow {
        val current = textChapter ?: return NextChapterPrefetchWindow(0, 0)
        val currentPosition = readAloudUnits.getOrNull(nowSpeak)?.chapterPosition
            ?: readAloudNumber
        val currentPage = current.getPageIndexByCharIndex(currentPosition).coerceAtLeast(0)
        return nextChapterPrefetchWindow(
            totalSegments = contentList.size,
            currentIndex = nowSpeak,
            currentPageIndex = currentPage,
            pageSize = current.pageSize,
        )
    }

    private fun isHttpPrefetchWindowAllowed(targetIndex: Int): Boolean {
        val chapter = textChapter ?: return true
        val currentPosition = readAloudUnits.getOrNull(nowSpeak)?.chapterPosition
            ?: readAloudNumber
        val targetPosition = readAloudUnits.getOrNull(targetIndex)?.chapterPosition
            ?: return true
        val currentPage = chapter.getPageIndexByCharIndex(currentPosition).coerceAtLeast(0)
        val targetPage = chapter.getPageIndexByCharIndex(targetPosition).coerceAtLeast(0)
        return isWithinPrefetchWindow(
            currentIndex = nowSpeak,
            targetIndex = targetIndex,
            currentPageIndex = currentPage,
            targetPageIndex = targetPage,
        )
    }

    private fun prefetchTexts(
        chapter: TextChapter,
        limit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
        pageLimit: Int = TTS_PREFETCH_PAGE_LIMIT,
    ): List<String> {
        if (limit <= 0 || pageLimit <= 0) return emptyList()
        val byPage = readAloudByPage
        val pageEnd = pageLimit - 1
        val complete = chapter.isCompleted && chapter.lastIndex <= pageEnd
        return httpPrefetchTexts(
            chapter.getNeedReadAloud(0, byPage, 0, pageEnd),
            complete || byPage,
            limit,
            mimoVoiceCloneSpeechLimit(),
        )
    }

    private data class PrefetchSpeech(
        val content: String,
        val context: MimoContext,
    )

    private fun prefetchSpeechItems(
        chapter: TextChapter,
        limit: Int,
        pageLimit: Int,
    ): List<PrefetchSpeech> {
        val texts = prefetchTexts(chapter, limit, pageLimit)
        if (!AppConfig.readAloudContext) {
            return texts.map { PrefetchSpeech(it, MimoContext.EMPTY) }
        }
        val allTexts = runCatching {
            prepareSpeechUnits(
                buildReadAloudSpeechUnits(chapter, readAloudByPage)
            ).map { it.text }
        }.getOrDefault(emptyList())
        val aligned = allTexts.size >= texts.size &&
            texts.indices.all { allTexts[it] == texts[it] }
        val contextTexts = if (aligned) allTexts else texts
        return texts.mapIndexed { index, content ->
            PrefetchSpeech(
                content,
                resolveMimoContext(true, contextTexts, index),
            )
        }
    }

    private suspend fun awaitNextChapterPrefetchWindow(sessionId: Long): NextChapterPrefetchWindow {
        while (true) {
            currentCoroutineContext().ensureActive()
            ensureSessionActive(sessionId)
            if (pause) {
                delay(1_000L)
                continue
            }
            val window = withContext(Main) {
                if (!isSessionActive(sessionId)) NextChapterPrefetchWindow(0, 0)
                else currentNextChapterPrefetchWindow()
            }
            if (window.isAvailable) return window
            delay(120L)
        }
    }

    private suspend fun preDownloadAudios(httpTts: HttpTTS, sessionId: Long) {
        val initialChapter = ReadBook.nextTextChapter ?: return
        val window = awaitNextChapterPrefetchWindow(sessionId)
        val nextChapter = ReadBook.nextTextChapter ?: initialChapter
        prefetchSpeechItems(nextChapter, window.segmentLimit, window.pageLimit).forEach { speech ->
            currentCoroutineContext().ensureActive()
            val content = speech.content
            if (!isSpeakableHttpTtsText(content)) return@forEach
            val fileName = md5SpeakFileName(content, nextChapter, speech.context)
            val speakText = content.replace(AppPattern.notReadAloudRegex, "")
            if (!hasSpeakFile(fileName)) {
                runCatching {
                    val inputStream = getSpeakStream(
                        httpTts, speakText, sessionId,
                        prefetch = true, context = speech.context,
                    )
                    if (inputStream != null) {
                        createSpeakFile(fileName, inputStream)
                    }
                    // A failed prefetch stays uncached so playback can retry TTS instead of reusing silence.
                }
            }
        }
    }

    private fun downloadAndPlayAudiosStream() {
        val sessionId = startPlaybackSession()
        exoPlayer.clearMediaItems()
        downloadTask = execute {
            downloadTaskActiveLock.withLock {
                ensureActive()
                ensureSessionActive(sessionId)
                val httpTts = ReadAloud.httpTTS ?: throw NoStackTraceException("tts is null")
                val downloaderChannel = Channel<Downloader>()
                launch {
                    for (downloader in downloaderChannel) {
                        activeDownloader.set(downloader)
                        try {
                            runInterruptible { downloader.download(null) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            AppLog.put("TTS下载预缓存失败\n${e.localizedMessage}", e)
                        } finally {
                            activeDownloader.compareAndSet(downloader, null)
                        }
                    }
                }
                try {
                    val currentTexts = contentList
                    currentTexts.forEachIndexed { index, content ->
                        ensureActive()
                        ensureSessionActive(sessionId)
                        if (index < nowSpeak) return@forEachIndexed
                        awaitPrefetchWindow(sessionId) { isHttpPrefetchWindowAllowed(index) }
                        ensureActive()
                        ensureSessionActive(sessionId)
                        if (index < nowSpeak) return@forEachIndexed
                        val context = resolveMimoContext(AppConfig.readAloudContext, currentTexts, index)
                        var text = content
                        if (paragraphStartPos > 0 && index == nowSpeak) {
                            text = text.substring(paragraphStartPos)
                        }
                        val speakText = text.replace(AppPattern.notReadAloudRegex, "")
                        if (speakText.isEmpty()) return@forEachIndexed
                        val fileName = md5SpeakFileName(text, context = context)
                        val playDataSourceFactory = createPlaybackDataSourceFactory {
                            openHttpTtsStream(
                                httpTts, speakText, sessionId, prefetch = false, context = context,
                            )
                        }
                        val downloadDataSourceFactory = createDownloadDataSourceFactory(fileName) {
                            openHttpTtsStream(
                                httpTts, speakText, sessionId, prefetch = true, context = context,
                            )
                        }
                        val downloader = createDownloader(downloadDataSourceFactory, fileName)
                        downloaderChannel.send(downloader)
                        val mediaSource = createMediaSource(
                            playDataSourceFactory,
                            fileName,
                            index,
                            sessionId
                        )
                        val pauseDuration = normalizeHttpTtsPauseDuration(httpTts.pauseDuration)
                        val nextContinuesSegment =
                            readAloudUnits.getOrNull(index + 1)?.continuesPreviousSegment == true
                        val pauseMediaSource = if (!nextContinuesSegment && shouldInsertHttpTtsPause(
                                index,
                                contentList.lastIndex,
                                pauseDuration
                            )
                        ) {
                            createPauseMediaSource(pauseDuration, sessionId)
                        } else {
                            null
                        }
                        enqueueMediaSources(
                            sessionId,
                            listOfNotNull(mediaSource, pauseMediaSource)
                        )
                    }
                    ensureSessionActive(sessionId)
                    preDownloadAudiosStream(httpTts, downloaderChannel, sessionId)
                } finally {
                    downloaderChannel.close()
                }
            }
        }.onError {
            if (it !is CancellationException) {
                lifecycleScope.launch(Main) {
                    if (isSessionActive(sessionId)) {
                        handlePlaybackFailure(nowSpeak, it, ahead = false)
                    }
                }
            }
        }
    }

    private suspend fun preDownloadAudiosStream(
        httpTts: HttpTTS,
        downloaderChannel: Channel<Downloader>,
        sessionId: Long
    ) {
        val initialChapter = ReadBook.nextTextChapter ?: return
        val window = awaitNextChapterPrefetchWindow(sessionId)
        val nextChapter = ReadBook.nextTextChapter ?: initialChapter
        prefetchSpeechItems(nextChapter, window.segmentLimit, window.pageLimit).forEach { speech ->
            currentCoroutineContext().ensureActive()
            val content = speech.content
            if (!isSpeakableHttpTtsText(content)) return@forEach
            val fileName = md5SpeakFileName(content, nextChapter, speech.context)
            val speakText = content.replace(AppPattern.notReadAloudRegex, "")
            val dataSourceFactory = createDownloadDataSourceFactory(fileName) {
                openHttpTtsStream(
                    httpTts, speakText, sessionId, prefetch = true, context = speech.context,
                )
            }
            val downloader = createDownloader(dataSourceFactory, fileName)
            downloaderChannel.send(downloader)
        }
    }

    private suspend fun openHttpTtsStream(
        httpTts: HttpTTS,
        speakText: String,
        sessionId: Long,
        prefetch: Boolean,
        context: MimoContext,
    ): InputStream {
        val stream = if (speakText.isEmpty()) {
            null
        } else {
            // Let failures reach the player's error callback or the downloader. Pausing here
            // from a speculative prefetch thread would skip or stall the current paragraph.
            getSpeakStream(
                httpTts, speakText, sessionId,
                prefetch = prefetch, context = context,
            )
        }
        return stream ?: resources.openRawResource(R.raw.silent_sound)
    }

    private fun createDownloader(factory: CacheDataSource.Factory, fileName: String): Downloader {
        clearIncompleteCachedAudio(cache, fileName)
        val uri = fileName.toUri()
        val request = DownloadRequest.Builder(fileName, uri).build()
        return DefaultDownloaderFactory(factory, okHttpClient.dispatcher.executorService)
            .createDownloader(request)
    }

    private fun createMediaSource(
        factory: DataSource.Factory,
        fileName: String,
        index: Int,
        sessionId: Long
    ): MediaSource {
        return DefaultMediaSourceFactory(this)
            .setDataSourceFactory(factory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .createMediaSource(createQueueMediaItem(fileName.toUri(), index, sessionId))
    }

    private fun createPauseMediaSource(durationMs: Int, sessionId: Long): MediaSource {
        val factory = DataSource.Factory {
            InputStreamDataSource {
                generateSilentWavBytes(durationMs).inputStream()
            }
        }
        return DefaultMediaSourceFactory(this)
            .setDataSourceFactory(factory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .createMediaSource(
                createPauseMediaItem("pause:$durationMs".toUri(), durationMs, sessionId)
            )
    }

    private suspend fun getSpeakStream(
        httpTts: HttpTTS,
        speakText: String,
        sessionId: Long,
        prefetch: Boolean = false,
        requestRate: Int = speechRate,
        context: MimoContext = MimoContext.EMPTY,
    ): InputStream? {
        while (true) {
            ensureSessionActive(sessionId)
            try {
                if (MimoCloudTts.isMimoTts(httpTts)) {
                    val audio = MimoCloudTts.synthesize(
                        httpTts = httpTts,
                        text = speakText,
                        speed = requestRate / 10f,
                        context = context,
                    )
                    currentCoroutineContext().ensureActive()
                    ensureSessionActive(sessionId)
                    val checked = checkedAudioStream(ByteArrayInputStream(audio))
                    if (!prefetch) downloadErrorNo = 0
                    return checked
                }
                val analyzeUrl = AnalyzeUrl(
                    httpTts.url,
                    speakText = speakText,
                    speakSpeed = requestRate,
                    source = httpTts,
                    readTimeout = 300 * 1000L,
                    coroutineContext = currentCoroutineContext()
                )
                val checkJs = httpTts.loginCheckJs
                val response = kotlin.runCatching {
                    analyzeUrl.getResponseAwait().let {
                        currentCoroutineContext().ensureActive()
                        ensureSessionActive(sessionId)
                        if (!checkJs.isNullOrBlank()) {
                            analyzeUrl.evalJS(checkJs, it) as Response
                        } else {
                            it
                        }
                    }
                }.getOrElse { throwable ->
                    currentCoroutineContext().ensureActive()
                    ensureSessionActive(sessionId)
                    if (!checkJs.isNullOrBlank()) {
                        val errResponse = analyzeUrl.getErrResponse(throwable)
                        try {
                            (analyzeUrl.evalJS(checkJs, errResponse) as Response).also {
                                if (it.code == 500) {
                                    throw throwable
                                }
                            }
                        } catch (_: Throwable) {
                            throw throwable
                        }
                    } else {
                        throw throwable
                    }
                }
                ensureSessionActive(sessionId)
                response.headers["Content-Type"]?.let { contentType ->
                    val contentType = contentType.substringBefore(";")
                    val ct = httpTts.contentType
                    if (contentType == "application/json" || contentType.startsWith("text/")) {
                        throw NoStackTraceException(response.body.string())
                    } else if (ct?.isNotBlank() == true) {
                        if (!contentType.matches(ct.toRegex())) {
                            throw NoStackTraceException(
                                "TTS服务器返回错误：" + response.body.string()
                            )
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                ensureSessionActive(sessionId)
                response.body.byteStream().let { stream ->
                    val checked = checkedAudioStream(stream)
                    if (!prefetch) downloadErrorNo = 0
                    return checked
                }
            } catch (e: Exception) {
                ensureSessionActive(sessionId)
                if (e is CancellationException) throw e
                if (prefetch) throw e
                if (MimoCloudTts.isMimoTts(httpTts)) {
                    downloadErrorNo++
                    throw e
                }
                when (e) {
                    is CancellationException -> throw e
                    is ScriptException, is WrappedException -> {
                        AppLog.put("js错误\n${e.localizedMessage}", e, true)
                        e.printOnDebug()
                        throw e
                    }

                    is SocketTimeoutException, is ConnectException -> {
                        downloadErrorNo++
                        if (downloadErrorNo > 5) {
                            val msg = "tts超时或连接错误超过5次\n${e.localizedMessage}"
                            AppLog.put(msg, e, true)
                            throw e
                        }
                    }

                    else -> {
                        downloadErrorNo++
                        val msg = "tts下载错误\n${e.localizedMessage}"
                        AppLog.put(msg, e)
                        e.printOnDebug()
                        if (downloadErrorNo > 5) {
                            val msg1 = "TTS服务器连续5次错误，已暂停阅读。"
                            AppLog.put(msg1, e, true)
                            throw e
                        } else {
                            AppLog.put("TTS下载音频出错，使用无声音频代替。\n朗读文本：$speakText")
                            break
                        }
                    }
                }
            }
        }
        return null
    }

    private fun md5SpeakFileName(
        content: String,
        textChapter: TextChapter? = this.textChapter,
        context: MimoContext = MimoContext.EMPTY,
    ): String {
        val httpTts = ReadAloud.httpTTS
        return buildHttpTtsCacheFileName(
            textChapter?.title.orEmpty(),
            httpTts?.url,
            speechRate,
            httpTts?.getVariable().orEmpty(),
            httpTts?.getLoginHeader().orEmpty(),
            content,
            httpTtsCacheIdentity(httpTts, context),
        )
    }

    private fun getOrCreateSilentFallbackFile(): File {
        val file = File("${ttsFolderPath}silent_fallback.mp3")
        if (!HttpTtsFileCache.isReusable(file)) {
            resources.openRawResource(R.raw.silent_sound).use { input ->
                HttpTtsFileCache.write(file, input) { }
            }
        }
        return file
    }

    private fun hasSpeakFile(name: String): Boolean {
        return HttpTtsFileCache.isReusable(getSpeakFileAsMd5(name))
    }

    private fun getSpeakFileAsMd5(name: String): File {
        return File("${ttsFolderPath}$name.mp3")
    }

    private suspend fun createSpeakFile(name: String, inputStream: InputStream) {
        val context = currentCoroutineContext()
        inputStream.use { input ->
            downloadCancellable(download = {
                HttpTtsFileCache.write(getSpeakFileAsMd5(name), input) {
                    context.ensureActive()
                }
            }, cancel = input::close)
        }
    }

    private fun getOrCreatePauseFile(durationMs: Int): File {
        val file = FileUtils.createFileIfNotExist("${ttsFolderPath}pause_$durationMs.wav")
        if (file.length() == 0L) {
            file.writeBytes(generateSilentWavBytes(durationMs))
        }
        return file
    }

    private fun createQueueMediaItem(uri: Uri, index: Int, sessionId: Long): MediaItem {
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId("$HTTP_TTS_MEDIA_ID_PREFIX$sessionId:$index")
            .build()
    }

    private fun createPauseMediaItem(uri: Uri, durationMs: Int, sessionId: Long): MediaItem {
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId("$HTTP_TTS_PAUSE_MEDIA_ID_PREFIX$sessionId:$durationMs")
            .build()
    }

    private fun isPauseMediaItem(mediaItem: MediaItem?): Boolean {
        return mediaItem?.mediaId?.startsWith(HTTP_TTS_PAUSE_MEDIA_ID_PREFIX) == true
    }

    /**
     * 移除缓存文件
     */
    private fun removeCacheFile() {
        val titleMd5 = MD5Utils.md5Encode16(textChapter?.title ?: "")
        FileUtils.listDirsAndFiles(ttsFolderPath)?.forEach {
            val isSilentSound = it.length() == 2160L
            if ((!it.name.startsWith(titleMd5)
                        && System.currentTimeMillis() - it.lastModified() > 600000)
                || isSilentSound
            ) {
                FileUtils.delete(it.absolutePath)
            }
        }
    }


    override fun pauseReadAloud(abandonFocus: Boolean) {
        super.pauseReadAloud(abandonFocus)
        kotlin.runCatching {
            playIndexJob?.cancel()
            exoPlayer.pause()
        }
    }

    override fun resumeReadAloud() {
        super.resumeReadAloud()
        kotlin.runCatching {
            val retryIndex = failedPlaybackIndex
            if (retryIndex != null && retryIndex in contentList.indices) {
                preserveSpeechIndexForRetry(retryIndex)
                pageChanged = true
            }
            if (pageChanged) {
                play()
            } else {
                exoPlayer.play()
                upPlayPos()
            }
        }
    }

    internal fun updateSpeechPage(position: Int) {
        // The immersive screen writes the exact cursor. Follow the visible page before that write.
        moveToSpeechPage(position)
        upTtsProgress(position)
    }

    private fun upPlayPos() {
        playIndexJob?.cancel()
        if (paragraphMode) {
            val index = exoPlayer.currentMediaItem?.mediaId?.substringAfterLast(':')?.toIntOrNull()
            if (!pause && !isPauseMediaItem(exoPlayer.currentMediaItem) &&
                isCurrentSessionMediaItem(exoPlayer.currentMediaItem) && index != null
            ) {
                paragraphStarted(index)
                tryContinuePendingParagraphPrefetch()
            }
            return
        }
        val textChapter = textChapter ?: return
        playIndexJob = lifecycleScope.launch {
            updateSpeechPage(readAloudNumber)
            if (exoPlayer.duration <= 0) {
                return@launch
            }
            val speakTextLength = contentList[nowSpeak].length - paragraphStartPos
            if (speakTextLength <= 0) {
                return@launch
            }
            val sleep = exoPlayer.duration / speakTextLength
            val start = speakTextLength * exoPlayer.currentPosition / exoPlayer.duration
            for (i in start..speakTextLength) {
                if (pageIndex + 1 < textChapter.pageSize
                    && readAloudNumber + i >= textChapter.getReadLength(pageIndex + 1)
                ) {
                    updateSpeechPage(readAloudNumber + i.toInt())
                }
                delay(sleep)
            }
        }
    }

    /**
     * 更新朗读速度
     */
    override fun upSpeechRate(reset: Boolean) {
        playStop()
        speechRate = AppConfig.speechRatePlay + 5
        if (paragraphMode && paragraphWaitingForChapter) return
        if (paragraphMode) {
            restartParagraphSession()
            downloadAndPlayParagraphAudios(AppConfig.streamReadAloudAudio)
        } else if (AppConfig.streamReadAloudAudio) {
            downloadAndPlayAudiosStream()
        } else {
            downloadAndPlayAudios()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)
        when (playbackState) {
            Player.STATE_IDLE -> {
                // 空闲
            }

            Player.STATE_BUFFERING -> {
                // 缓冲中
            }

            Player.STATE_READY -> {
                // 准备好
                if (pause) return
                if (!isCurrentSessionMediaItem(exoPlayer.currentMediaItem)) return
                exoPlayer.play()
                if (!isPauseMediaItem(exoPlayer.currentMediaItem)) {
                    upPlayPos()
                }
            }

            Player.STATE_ENDED -> {
                // 结束
                if (!isCurrentSessionMediaItem(exoPlayer.currentMediaItem)) return
                playErrorNo = 0
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                updateNextPos()
            }
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        when (reason) {
            Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED -> {
                if (!timeline.isEmpty && exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
            }

            else -> {}
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
        if (!isCurrentSessionMediaItem(mediaItem)) return
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            playErrorNo = 0
        }
        trimPlayedMediaItems()
        if (isPauseMediaItem(mediaItem)) return
        if (!paragraphMode) updateNextPos()
        upPlayPos()
    }

    override fun onPlayerError(error: PlaybackException) {
        super.onPlayerError(error)
        val mediaItem = exoPlayer.currentMediaItem ?: return
        if (!isCurrentSessionMediaItem(mediaItem)) return
        if (isPauseMediaItem(mediaItem)) {
            trimPlayedMediaItems()
            if (exoPlayer.hasNextMediaItem()) {
                exoPlayer.seekToNextMediaItem()
                exoPlayer.prepare()
            }
            return
        }
        // Any source failure from the built-in MiMo engine must keep the failed paragraph:
        // retrying the same index after clearing its cache is always safer than seeking past it.
        if (error.isMimoTtsFailure() || MimoCloudTts.isMimoTts(ReadAloud.httpTTS)) {
            if (AppConfig.streamReadAloudAudio) {
                mediaItem.localConfiguration?.uri?.toString()?.let { key ->
                    runCatching { cache.removeResource(key) }
                }
            } else {
                runCatching { deleteCurrentSpeakFile() }
            }
            val failedIndex = mediaItemSpeechIndex(mediaItem) ?: nowSpeak
            handlePlaybackFailure(failedIndex, error, ahead = false)
            return
        }
        contentList.getOrNull(nowSpeak)?.let {
            AppLog.put("朗读错误\n$it", error)
        } ?: AppLog.put("朗读错误", error)
        deleteCurrentSpeakFile()
        trimPlayedMediaItems()
        playErrorNo++
        if (playErrorNo >= 5) {
            toastOnUi("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})")
            AppLog.put("朗读连续5次错误, 最后一次错误代码(${error.localizedMessage})", error)
            pauseReadAloud()
        } else {
            if (exoPlayer.hasNextMediaItem()) {
                exoPlayer.seekToNextMediaItem()
                exoPlayer.prepare()
            } else {
                exoPlayer.clearMediaItems()
                updateNextPos()
            }
        }
    }

    private fun deleteCurrentSpeakFile() {
        if (AppConfig.streamReadAloudAudio) {
            return
        }
        val mediaItem = exoPlayer.currentMediaItem ?: return
        val filePath = mediaItem.localConfiguration!!.uri.path!!
        File(filePath).delete()
    }

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<HttpReadAloudService>(actionStr)
    }

    private fun trimPlayedMediaItems() {
        val currentIndex = exoPlayer.currentMediaItemIndex
        if (currentIndex > 0) {
            exoPlayer.removeMediaItems(0, currentIndex)
        }
    }

    private suspend fun enqueueMediaItems(sessionId: Long, mediaItems: List<MediaItem>) {
        awaitQueueSlots(sessionId, mediaItems.size)
        withContext(Main) {
            if (!isSessionActive(sessionId)) return@withContext
            mediaItems.forEach(exoPlayer::addMediaItem)
        }
        ensureSessionActive(sessionId)
    }

    private suspend fun enqueueMediaSources(sessionId: Long, mediaSources: List<MediaSource>) {
        awaitQueueSlots(sessionId, mediaSources.size)
        withContext(Main) {
            if (!isSessionActive(sessionId)) return@withContext
            mediaSources.forEach(exoPlayer::addMediaSource)
        }
        ensureSessionActive(sessionId)
    }

    private suspend fun awaitPrefetchWindow(sessionId: Long, allowed: () -> Boolean) {
        while (true) {
            currentCoroutineContext().ensureActive()
            ensureSessionActive(sessionId)
            if (pause) {
                delay(1_000L)
                continue
            }
            val canQueue = withContext(Main) {
                if (!isSessionActive(sessionId)) return@withContext false
                allowed()
            }
            if (canQueue) return
            delay(80L)
        }
    }

    private suspend fun awaitQueueSlots(sessionId: Long, requiredSlots: Int) {
        while (true) {
            currentCoroutineContext().ensureActive()
            ensureSessionActive(sessionId)
            if (pause) {
                delay(1_000L)
                continue
            }
            val hasCapacity = withContext(Main) {
                if (!isSessionActive(sessionId)) return@withContext false
                trimPlayedMediaItems()
                hasHttpTtsQueueCapacity(exoPlayer.mediaItemCount, requiredSlots)
            }
            if (hasCapacity) return
            delay(80L)
        }
    }

    private fun startPlaybackSession(): Long = playbackSessionId.incrementAndGet()

    private fun cancelDownloadTask() {
        activeDownloader.getAndSet(null)?.cancel()
        downloadTask?.cancel()
        downloadTask = null
    }

    private fun invalidatePlaybackSession() {
        playbackSessionId.incrementAndGet()
        cancelParagraphPrefetch()
    }

    private fun isSessionActive(sessionId: Long): Boolean {
        return playbackSessionId.get() == sessionId
    }

    private fun ensureSessionActive(sessionId: Long) {
        if (!isSessionActive(sessionId)) {
            throw CancellationException("playback session changed")
        }
    }

    private fun isCurrentSessionMediaItem(mediaItem: MediaItem?): Boolean {
        mediaItem ?: return false
        return httpTtsMediaSessionId(mediaItem.mediaId)?.let(::isSessionActive) == true
    }

    class CustomLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            return C.TIME_UNSET
        }
    }

}

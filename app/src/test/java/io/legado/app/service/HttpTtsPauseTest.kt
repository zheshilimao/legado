package io.legado.app.service

import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.tts.MimoTtsException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HttpTtsPauseTest {

    @Test
    fun `pause duration is constrained to a safe range`() {
        assertEquals(0, normalizeHttpTtsPauseDuration(-1))
        assertEquals(500, normalizeHttpTtsPauseDuration(500))
        assertEquals(MAX_HTTP_TTS_PAUSE_MS, normalizeHttpTtsPauseDuration(Int.MAX_VALUE))
    }

    @Test
    fun `pause is inserted only between paragraphs`() {
        assertFalse(shouldInsertHttpTtsPause(0, 2, 0))
        assertTrue(shouldInsertHttpTtsPause(0, 2, 300))
        assertTrue(shouldInsertHttpTtsPause(1, 2, 300))
        assertFalse(shouldInsertHttpTtsPause(2, 2, 300))
    }

    @Test
    fun `engine chunks do not add pauses inside one display paragraph`() {
        assertFalse(shouldInsertParagraphPause("paragraph-1", "paragraph-1", 300))
        assertTrue(shouldInsertParagraphPause("paragraph-1", "paragraph-2", 300))
        assertFalse(shouldInsertParagraphPause("paragraph-2", null, 300))
        assertFalse(shouldInsertParagraphPause("paragraph-1", "paragraph-2", 0))
    }

    @Test
    fun `player queue keeps room for a paragraph and its pause`() {
        assertTrue(hasHttpTtsQueueCapacity(10, 2))
        assertFalse(hasHttpTtsQueueCapacity(11, 2))
        assertFalse(hasHttpTtsQueueCapacity(MAX_HTTP_TTS_PLAYER_QUEUE_SIZE, 1))
    }

    @Test
    fun `media ids retain their playback session`() {
        assertEquals(7L, httpTtsMediaSessionId("http-tts:7:3"))
        assertEquals(7L, httpTtsMediaSessionId("http-tts-pause:7:500"))
        assertNull(httpTtsMediaSessionId("7:3"))
        assertNull(httpTtsMediaSessionId("legacy-media-id"))
    }

    @Test
    fun `service keeps playback generation and queue backpressure wired`() {
        val source = listOf(
            File("src/main/java/io/legado/app/service/HttpReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/HttpReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val playStop = source.substringAfter("override fun playStop()")
            .substringBefore("private fun updateNextPos")
        val speechRate = source.substringAfter("override fun upSpeechRate")
            .substringBefore("override fun onPlaybackStateChanged")
        val transition = source.substringAfter("override fun onMediaItemTransition")
            .substringBefore("override fun onPlayerError")
        val cancelDownload = source.substringAfter("private fun cancelDownloadTask()")
            .substringBefore("private fun invalidatePlaybackSession")
        val dataSource = source.substringAfter("private suspend fun openHttpTtsStream(")
            .substringBefore("private fun createDownloader")
        val speakStream = source.substringAfter("private suspend fun getSpeakStream(")
            .substringBefore("private fun md5SpeakFileName")
        val preDownload = source.substringAfter("private suspend fun preDownloadAudios(")
            .substringBefore("private fun downloadAndPlayAudiosStream")
        val downloadAndPlay = source.substringAfter("private fun downloadAndPlayAudios()")
            .substringBefore("private fun prefetchPageCutoff")
        val paragraphDownload = source.substringAfter("private fun downloadAndPlayParagraphAudios(")
            .substringBefore("private suspend fun writeParagraphAudio(")
        val playerError = source.substringAfter("override fun onPlayerError(")
            .substringBefore("private fun deleteCurrentSpeakFile")
        val downloaderLoop = source.substringAfter("for (downloader in downloaderChannel) {")
            .substringBefore("activeDownloader.compareAndSet")
        val createSpeakFile = source.substringAfter("private suspend fun createSpeakFile(")
            .substringBefore("private fun getOrCreatePauseFile")
        val queueWait = source.substringAfter("private suspend fun awaitQueueSlots")
            .substringBefore("private fun startPlaybackSession")
        val baseSource = listOf(
            File("src/main/java/io/legado/app/service/BaseReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val newReadAloud = baseSource.substringAfter("private fun newReadAloud(")
            .substringBefore("@SuppressLint(\"WakelockTimeout\")")
        val ttsSource = listOf(
            File("src/main/java/io/legado/app/service/TTSReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/TTSReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val ttsPlayStop = ttsSource.substringAfter("override fun playStop()")
            .substringBefore("/**")

        assertTrue(source.contains("private val playbackSessionId = AtomicLong()"))
        assertTrue(source.contains("hasHttpTtsQueueCapacity(exoPlayer.mediaItemCount, requiredSlots)"))
        assertTrue(source.contains("nextChapterPrefetchWindow("))
        assertTrue(source.contains("isWithinPrefetchWindow("))
        assertTrue(source.contains("awaitPrefetchWindow(sessionId) { isHttpPrefetchWindowAllowed(index) }"))
        assertTrue(source.contains("pendingParagraphPrefetchTarget"))
        assertTrue(source.contains("getOrCreateSilentFallbackFile()"))
        assertTrue(downloadAndPlay.contains("audioFile = getOrCreateSilentFallbackFile()"))
        assertTrue(downloadAndPlay.contains("handlePlaybackFailure(index, e)"))
        assertTrue(downloadAndPlay.contains("failureStopped = true"))
        assertTrue(downloadAndPlay.contains("getSpeakFileAsMd5(fileName).delete()"))
        assertTrue(paragraphDownload.contains("handlePlaybackFailure(index, e)"))
        assertTrue(paragraphDownload.contains("failureStopped = true"))
        assertTrue(paragraphDownload.contains("getSpeakFileAsMd5(fileName).delete()"))
        val preDownloadFailure = preDownload.substringAfter("} else if (!hasSpeakFile(fileName))")
        assertFalse(preDownloadFailure.contains("createSilentSound(fileName)"))
        assertTrue(preDownloadFailure.contains("prefetch = true"))
        assertTrue(speakStream.contains("if (e is CancellationException) throw e"))
        assertTrue(speakStream.contains("if (MimoCloudTts.isMimoTts(httpTts))"))
        assertTrue(playerError.contains("error.isMimoTtsFailure() || MimoCloudTts.isMimoTts(ReadAloud.httpTTS)"))
        assertTrue(playerError.contains("cache.removeResource(key)"))
        assertTrue(playerError.contains("deleteCurrentSpeakFile()"))
        assertTrue(playerError.contains("handlePlaybackFailure(failedIndex, error, ahead = false)"))
        val mimoErrorBranch = playerError.substringAfter("if (error.isMimoTtsFailure() || MimoCloudTts.isMimoTts(ReadAloud.httpTTS)) {")
            .substringBefore("contentList.getOrNull(nowSpeak)")
        assertFalse(mimoErrorBranch.contains("seekToNextMediaItem()"))
        assertTrue(source.contains("if (!isSessionActive(sessionId)) return@withContext"))
        assertTrue(source.contains("enqueueMediaItems(sessionId, listOfNotNull(mediaItem, pauseItem))"))
        assertTrue(source.contains("downloaderChannel.close()"))
        assertTrue(source.contains("activeDownloader.compareAndSet(downloader, null)"))
        assertTrue(
            downloaderLoop.indexOf("runInterruptible") <
                downloaderLoop.indexOf("downloader.download(null)")
        )
        assertFalse(Regex("""launch\(Main\)\s*\{\s*exoPlayer\.addMedia""").containsMatchIn(source))
        assertTrue(newReadAloud.indexOf("playStop()") < newReadAloud.indexOf("execute("))
        assertTrue(playStop.contains("invalidatePlaybackSession()"))
        assertTrue(
            playStop.indexOf("invalidatePlaybackSession()") <
                playStop.indexOf("cancelDownloadTask()")
        )
        assertTrue(cancelDownload.contains("activeDownloader.getAndSet(null)?.cancel()"))
        assertTrue(
            dataSource.contains("getSpeakStream(") &&
                dataSource.contains("httpTts, speakText, sessionId") &&
                dataSource.contains("context = context")
        )
        assertTrue(dataSource.contains("prefetch = prefetch"))
        assertFalse(dataSource.contains("pauseReadAloud()"))
        assertTrue(speakStream.contains("ensureSessionActive(sessionId)"))
        assertTrue(createSpeakFile.contains("downloadCancellable"))
        assertTrue(createSpeakFile.contains("HttpTtsFileCache.write"))
        assertTrue(createSpeakFile.contains("context.ensureActive()"))
        assertTrue(queueWait.contains("if (pause)"))
        assertTrue(queueWait.contains("delay(1_000L)"))
        assertTrue(ttsPlayStop.contains("speakJob?.cancel()"))
        assertTrue(speechRate.contains("playStop()"))
        assertTrue(transition.contains("isCurrentSessionMediaItem(mediaItem)"))
        assertTrue(transition.contains("trimPlayedMediaItems()"))
        assertTrue(transition.contains("isPauseMediaItem(mediaItem)"))
    }

    @Test
    fun `http playback skips punctuation only units without silent audio`() {
        val source = listOf(
            File("src/main/java/io/legado/app/service/HttpReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/HttpReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val baseSource = listOf(
            File("src/main/java/io/legado/app/service/BaseReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")

        assertTrue(baseSource.contains("internal open fun prepareSpeechUnits("))
        assertTrue(baseSource.contains("prepareSpeechUnits(buildReadAloudSpeechUnits("))
        assertTrue(source.contains("internal override fun prepareSpeechUnits("))
        assertTrue(source.contains("filterPunctuationOnlySpeechUnits(units)"))
        assertTrue(source.contains("private fun normalizeHttpSpeechStart()"))
        assertTrue(source.contains("if (!normalizeHttpSpeechStart())"))
        assertFalse(source.contains("阅读段落内容为空，使用无声音频代替"))
        assertFalse(source.contains("createSilentSound("))
    }

    @Test
    fun `playback failure keeps exact paragraph and manual resume retries it`() {
        val source = listOf(
            File("src/main/java/io/legado/app/service/HttpReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/HttpReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val preserve = source.substringAfter("private fun preserveSpeechIndexForRetry(")
            .substringBefore("private fun failureDetail")
        val handler = source.substringAfter("private fun handlePlaybackFailure(")
            .substringBefore("private fun checkPendingAheadFailureReached")
        val pendingCheck = source.substringAfter("private fun checkPendingAheadFailureReached()")
            .substringBefore("override fun hasPendingSpeechRetry")
        val pendingState = source.substringAfter("override fun hasPendingSpeechRetry()")
            .substringBefore("private fun isParagraphRequestActive")
        val updateNextPos = source.substringAfter("private fun updateNextPos()")
            .substringBefore("private fun mediaItemSpeechIndex")
        val resume = source.substringAfter("override fun resumeReadAloud()")
            .substringBefore("internal fun updateSpeechPage")
        val failureAheadBlock = handler.substringAfter("if (ahead && targetIndex > nowSpeak) {")
            .substringBefore("failedPlaybackIndex = targetIndex")

        assertTrue(preserve.contains("nowSpeak = index"))
        assertTrue(preserve.contains("paragraphStartPos = 0"))
        assertTrue(preserve.contains("paragraphStarted(index)"))
        assertTrue(preserve.contains("upTtsProgress(readAloudNumber)"))

        assertTrue(handlerAheadSetsPending(failureAheadBlock))
        assertTrue(handler.contains("failedPlaybackIndex = targetIndex"))
        assertTrue(handler.contains("preserveSpeechIndexForRetry(targetIndex)"))
        assertTrue(
            handler.indexOf("failedPlaybackIndex = targetIndex") <
                handler.indexOf("preserveSpeechIndexForRetry(targetIndex)")
        )
        assertTrue(
            handler.indexOf("preserveSpeechIndexForRetry(targetIndex)") <
                handler.indexOf("pauseReadAloud()")
        )
        assertTrue(handler.contains("已暂停朗读并保留当前段落"))
        assertTrue(pendingCheck.contains("handlePlaybackFailure(failedIndex, error, ahead = false)"))
        assertTrue(pendingState.contains("failedPlaybackIndex != null"))
        assertTrue(pendingState.contains("pendingAheadFailureIndex != null"))

        assertTrue(updateNextPos.contains("if (failedPlaybackIndex != null) return"))
        assertTrue(
            updateNextPos.indexOf("if (failedPlaybackIndex != null) return") <
                updateNextPos.indexOf("paragraphFinished(nowSpeak)")
        )
        assertTrue(Regex("""checkPendingAheadFailureReached\(\)""").findAll(updateNextPos).count() >= 2)

        assertTrue(resume.contains("val retryIndex = failedPlaybackIndex"))
        assertTrue(resume.contains("preserveSpeechIndexForRetry(retryIndex)"))
        assertTrue(
            resume.indexOf("preserveSpeechIndexForRetry(retryIndex)") <
                resume.indexOf("if (pageChanged)")
        )
        assertTrue(resume.indexOf("if (pageChanged)") < resume.indexOf("play()"))

        val activitySource = listOf(
            File("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt"),
            File("app/src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        val click = activitySource.substringAfter("override fun onClickReadAloud()")
            .substringBefore("override fun showHelp()")
        val scrollBranch = click.substringAfter("BaseReadAloudService.pause -> {")
            .substringBefore("else -> ReadAloud.pause(this)")
        assertTrue(
            scrollBranch.contains("ReadBook.isScroll && pageChanged && !BaseReadAloudService.hasPendingSpeechRetry()")
        )
        assertTrue(scrollBranch.contains("ReadAloud.resume(this)"))

        val baseSource = listOf(
            File("src/main/java/io/legado/app/service/BaseReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        ).first { it.isFile }.readText().replace("\r\n", "\n")
        assertTrue(baseSource.contains("fun hasPendingSpeechRetry(): Boolean"))
        assertTrue(baseSource.contains("internal open fun hasPendingSpeechRetry(): Boolean = false"))
    }

    private fun handlerAheadSetsPending(aheadBlock: String): Boolean =
        aheadBlock.contains("pendingAheadFailureIndex = targetIndex") &&
            aheadBlock.contains("pendingAheadFailure = error") &&
            aheadBlock.contains("return") &&
            !aheadBlock.contains("failedPlaybackIndex = targetIndex")

    @Test
    fun `mimo failure detection walks wrapped playback causes`() {
        val direct = MimoTtsException(retryable = false, message = "MiMo TTS 请求超时")
        assertTrue(direct.isMimoTtsFailure())
        assertTrue(RuntimeException("playback", IllegalStateException("loader", direct)).isMimoTtsFailure())
        assertTrue(java.io.IOException("wrapped MiMo TTS 请求超时").isMimoTtsFailure())
        assertFalse(java.io.IOException("network").isMimoTtsFailure())
    }

    @Test
    fun `silent wav has a valid pcm header and expected duration`() {
        val bytes = generateSilentWavBytes(250)
        assertEquals("RIFF", bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertEquals("WAVE", bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII))
        assertEquals("data", bytes.copyOfRange(36, 40).toString(Charsets.US_ASCII))
        val dataSize = ByteBuffer.wrap(bytes, 40, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int
        assertEquals(24_000 * 2 / 4, dataSize)
        assertEquals(44 + dataSize, bytes.size)
    }

    @Test
    fun `http tts json keeps pause duration compatible with older exports`() {
        val oldConfig = HttpTTS.fromJson("""{"name":"old","url":"https://example.com"}""")
            .getOrThrow()
        val newConfig = HttpTTS.fromJson(
            """{"name":"new","url":"https://example.com","pauseDuration":750}"""
        ).getOrThrow()
        val oversized = HttpTTS.fromJson(
            """{"name":"large","url":"https://example.com","pauseDuration":999999}"""
        ).getOrThrow()

        assertEquals(0, oldConfig.pauseDuration)
        assertEquals(750, newConfig.pauseDuration)
        assertEquals(MAX_HTTP_TTS_PAUSE_MS, oversized.pauseDuration)
        assertFalse(newConfig.equal(newConfig.copy(pauseDuration = 0)))
    }
}

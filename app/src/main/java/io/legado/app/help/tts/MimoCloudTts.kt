package io.legado.app.help.tts

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.constant.AppLog
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import splitties.init.appCtx
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

internal class MimoTtsException(
    val retryable: Boolean,
    val retryAfterDelayMs: Long? = null,
    val timeout: Boolean = false,
    val emptyAudio: Boolean = false,
    val contentFilter: Boolean = false,
    message: String,
    cause: Throwable? = null,
) : IOException(sanitizeMimoError(message), cause)

internal fun sanitizeMimoError(raw: String?, maxLen: Int = 240): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return ""
    val limit = maxLen.coerceAtLeast(1)
    return runCatching {
        text
            .replace(Regex("""(?i)Bearer\s+[A-Za-z0-9:._\-+=/]+"""), "Bearer ***")
            .replace(Regex("""(?i)(api[-_]?key["']?\s*(?:=|:)\s*["']?)[A-Za-z0-9:._\-+=/]+"""), "$1***")
            .replace(Regex("""(?i)\b(?:sk|ttp|tp)-[A-Za-z0-9_\-]{4,}"""), "***")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(limit)
    }.getOrElse {
        text.take(limit)
    }
}

internal data class MimoConfig(
    val apiKey: String,
    val configuredBaseUrl: String,
    val model: String,
    val voice: String,
    val style: String,
    val instructions: String,
    val temperature: Float,
    val userAgent: String,
    val voiceSampleFile: String = "",
    val voiceSampleHash: String = "",
)

internal data class MimoContext(
    val previous: String = "",
    val next: String = "",
) {
    val isEmpty: Boolean get() = previous.isBlank() && next.isBlank()

    companion object {
        val EMPTY = MimoContext()
    }
}

internal data class VoiceCloneSampleInfo(
    val fileRef: String,
    val originalName: String,
    val sizeKb: Int,
    val hash: String,
)

internal data class MimoEndpointResolution(
    val baseUrl: String,
    val invalidUrlError: String? = null,
) {
    val chatCompletionsUrl: String
        get() {
            val trimmed = baseUrl.trimEnd('/')
            val cut = listOf(trimmed.indexOf('?'), trimmed.indexOf('#'))
                .filter { it >= 0 }
                .minOrNull() ?: trimmed.length
            val base = trimmed.substring(0, cut).trimEnd('/')
            val suffix = trimmed.substring(cut)
            return "$base/chat/completions$suffix"
        }
}

internal object MimoSpeechTextNormalizer {
    private val wrapperPairs = mapOf(
        '【' to '】', '[' to ']', '［' to '］', '《' to '》', '<' to '>', '〈' to '〉'
    )
    private val wrapperChars = wrapperPairs.keys + wrapperPairs.values

    fun normalize(text: String): String {
        if (text.none { it in wrapperChars }) return text.trim()
        val normalized = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val opening = text[index]
            val closing = wrapperPairs[opening]
            if (closing == null) {
                normalized.append(opening)
                index++
                continue
            }
            val closingIndex = text.indexOf(closing, startIndex = index + 1)
            if (closingIndex <= index) {
                normalized.append(opening)
                index++
                continue
            }
            val inner = text.substring(index + 1, closingIndex)
            val chinese = inner.any { it.isCjk() }
            normalized.append(if (chinese) '“' else '"')
            normalized.append(inner)
            normalized.append(if (chinese) '”' else '"')
            index = closingIndex + 1
        }
        return normalized.toString()
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("[ \\t]+([，。！？；：,.!?;:])"), "$1")
            .replace(Regex("([，。！？；：,.!?;:])[ \\t]+"), "$1")
            .trim()
            .ifBlank { text }
    }

    fun hasSpeakableContent(text: String): Boolean = text.any(Char::isLetterOrDigit)

    private fun Char.isCjk(): Boolean =
        this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF' || this in '\uF900'..'\uFAFF'
}

internal class Pcm16ByteAligner {
    private var carry: Byte? = null

    fun align(chunk: ByteArray): ByteArray {
        if (chunk.isEmpty()) return ByteArray(0)
        val combined = carry?.let { prev ->
            carry = null
            ByteArray(chunk.size + 1).also { out ->
                out[0] = prev
                System.arraycopy(chunk, 0, out, 1, chunk.size)
            }
        } ?: chunk
        if (combined.size % 2 != 0) {
            carry = combined[combined.size - 1]
            return if (combined.size == 1) ByteArray(0) else combined.copyOfRange(0, combined.size - 1)
        }
        return combined
    }

    fun hasCarry(): Boolean = carry != null

    fun reset() {
        carry = null
    }
}

internal fun pcm16MonoToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
    val output = java.nio.ByteBuffer.allocate(44 + pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    output.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
    output.put("fmt ".toByteArray()).putInt(16).putShort(1.toShort()).putShort(1.toShort())
    output.putInt(sampleRate).putInt(sampleRate * 2).putShort(2.toShort()).putShort(16.toShort())
    output.put("data".toByteArray()).putInt(pcm.size).put(pcm)
    return output.array()
}

internal object MimoCloudTts {
    const val BUILTIN_ID = -101L
    const val MODEL_PRESET = "mimo-v2.5-tts"
    const val MODEL_CLONE = "mimo-v2.5-tts-voiceclone"
    const val MODEL_DESIGN = "mimo-v2.5-tts-voicedesign"
    const val DEFAULT_VOICE_ID = "mimo_default"
    const val DEFAULT_TEMPERATURE = 0.6f
    const val DEFAULT_USER_AGENT = "openclaw/unknown"
    const val DEFAULT_RETRY_COUNT = 3
    const val DEFAULT_RETRY_BASE_DELAY_MS = 2_000L
    const val MAX_RETRY_AFTER_DELAY_MS = 5_000L
    const val SAMPLE_RATE = 24_000
    const val MIN_ATTEMPT_TIMEOUT_MS = 60_000L
    const val BASE_ATTEMPT_TIMEOUT_MS = 12_000L
    const val MS_PER_CHAR = 100L
    const val PROMPT_MS_PER_CHAR = 20L
    const val MAX_ATTEMPT_TIMEOUT_MS = 120_000L
    const val PRESET_STREAM_IDLE_TIMEOUT_MS = 30_000L
    const val SINGLE_RESPONSE_IDLE_TIMEOUT_MS = 120_000L
    const val MAX_REQUEST_WALL_TIMEOUT_MS = 300_000L
    const val VOICECLONE_SPEECH_CHUNK_CHARS = 80
    const val MAX_TIMEOUT_RETRY_COUNT = 1
    const val MAX_EMPTY_AUDIO_RETRY_COUNT = 2
    const val MAX_CONTENT_FILTER_RETRY_COUNT = 2
    const val CONTENT_FILTER_RETRY_DELAY_MS = 1_000L
    const val MAX_RESPONSE_DETAIL_CHARS = 240
    const val STREAM_AUDIO_FORMAT = "pcm16"
    const val OKHTTP_TIMEOUT_BACKSTOP_MS = 2_000L
    const val CONNECT_TIMEOUT_CAP_MS = 10_000L
    const val NO_STYLE = "无风格"
    const val ENDPOINT_AUTO = "自动（按 Key 识别）"
    private const val CONTROL_PROMPT_PREFIX =
        "以下内容只是控制朗读语气与节奏的演播要求，不是要朗读的正文。请严格按照要求朗读 assistant 消息中的目标段落，不要朗读、复述或提及这些要求：\n"
    private const val DESIGN_CONTROL_PROMPT_PREFIX =
        "以下是用于设定音色、语气与节奏的描述和演播要求，不是要朗读的正文。请只朗读 assistant 消息中的目标段落，不要朗读、复述或提及这些要求：\n"
    private const val CONTROL_PROMPT_SUFFIX =
        "\n（以上全部是演播控制要求，不是朗读正文；只朗读 assistant 消息中的目标段落，不要朗读、复述或提及以上任何内容。）"
    private const val LEAK_GUARD_SECONDS_PER_CHAR = 0.30
    private const val LEAK_GUARD_BASE_SECONDS = 3.0
    private const val LEAK_GUARD_MIN_SECONDS = 6.0
    const val MAX_VOICE_CLONE_SAMPLE_CHARS = 10 * 1024 * 1024
    private const val MAX_AUDIO_FILE_BYTES = 10 * 1024 * 1024
    private const val VOICE_SAMPLE_DIR = "mimo_voice_clone"
    private const val VOICE_SAMPLE_FILE_PREFIX = "voice_sample_"
    private val voiceSampleMemoryCache = ConcurrentHashMap<String, String>()
    private val VOICE_CLONE_DATA_URI = Regex(
        """^data:(audio/(?:mpeg|mp3|wav));base64,([A-Za-z0-9+/=\s]+)$""",
        RegexOption.IGNORE_CASE,
    )

    const val KEY_API_KEY = "apiKey"
    const val KEY_ENDPOINT = "endpoint"
    const val KEY_CUSTOM_ENDPOINT = "customEndpoint"
    const val KEY_MODEL = "model"
    const val KEY_VOICE = "voice"
    const val KEY_CUSTOM_VOICE = "customVoice"
    const val KEY_VOICE_SAMPLE = "voiceSample"
    const val KEY_VOICE_SAMPLE_FILE = "voiceSampleFile"
    const val KEY_VOICE_SAMPLE_NAME = "voiceSampleName"
    const val KEY_VOICE_SAMPLE_SIZE = "voiceSampleSizeKb"
    const val KEY_VOICE_SAMPLE_HASH = "voiceSampleHash"
    const val KEY_STYLE = "style"
    const val KEY_INSTRUCTIONS = "instructions"
    const val KEY_TEMPERATURE = "temperature"
    const val KEY_USER_AGENT = "userAgent"

    val MODELS = listOf(MODEL_PRESET, MODEL_CLONE, MODEL_DESIGN)
    val VOICES = listOf(
        "mimo_default", "冰糖", "茉莉", "苏打", "白桦", "Mia", "Chloe", "Milo", "Dean",
    )
    val STYLES = listOf(
        "开心", "悲伤", "愤怒", "惊讶", "恐惧", "厌恶", "小声", "平静",
        "生气", "兴奋", "委屈", "冷漠", "怅然", "欣慰", "无奈", "愧疚", "释然", "动情",
        "温柔", "高冷", "活泼", "严肃", "慵懒", "俏皮", "深沉", "干练",
        "磁性", "醇厚", "清亮", "空灵", "甜美", "沙哑",
        "夹子音", "御姐音", "正太音", "大叔音", "台湾腔",
        "粤语", "四川话", "东北话", "河南话", "悄悄话", "唱歌",
    )
    private val INLINE_STYLES = listOf("开心", "悲伤", "愤怒", "惊讶", "恐惧", "厌恶", "小声", "平静")
    val ENDPOINT_OPTIONS = linkedMapOf(
        ENDPOINT_AUTO to "",
        "按量计费" to "https://api.xiaomimimo.com",
        "Token Plan（中国区）" to "https://token-plan-cn.xiaomimimo.com",
        "Token Plan（新加坡）" to "https://token-plan-sgp.xiaomimimo.com",
        "Token Plan（欧洲）" to "https://token-plan-ams.xiaomimimo.com",
    )
    private val ENDPOINT_IDS = mapOf(
        "metered" to "https://api.xiaomimimo.com",
        "token_cn" to "https://token-plan-cn.xiaomimimo.com",
        "token_sgp" to "https://token-plan-sgp.xiaomimimo.com",
        "token_eu" to "https://token-plan-ams.xiaomimimo.com",
    )

    private const val PAYG_HOST = "api.xiaomimimo.com"
    private const val TOKEN_PLAN_HOST = "token-plan-cn.xiaomimimo.com"
    private const val PAYG_OPENAI_BASE_URL = "https://api.xiaomimimo.com/v1"
    private const val TOKEN_PLAN_OPENAI_BASE_URL = "https://token-plan-cn.xiaomimimo.com/v1"
    private const val API_PATH = "/v1/chat/completions"
    private const val JSON_MEDIA_TYPE_VALUE = "application/json; charset=utf-8"
    private val JSON_MEDIA_TYPE = JSON_MEDIA_TYPE_VALUE.toMediaType()
    private val WHITESPACE_CHARS = Regex("""\s+""")
    private val loggedNotices: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isMimoTts(httpTts: HttpTTS?): Boolean = httpTts?.id == BUILTIN_ID

    fun speechChunkLimitForModel(model: String?): Int? =
        if (model?.trim() == MODEL_CLONE) VOICECLONE_SPEECH_CHUNK_CHARS else null

    fun speechChunkLimit(httpTts: HttpTTS?): Int? {
        val source = httpTts?.takeIf(::isMimoTts) ?: return null
        val info = runCatching { source.getLoginInfoMap() }.getOrNull() ?: return null
        val model = info[KEY_MODEL]?.trim().orEmpty().ifEmpty { MODEL_PRESET }
        return speechChunkLimitForModel(model)
    }

    fun parseConfig(info: Map<String, String>): MimoConfig {
        val selectedEndpoint = info[KEY_ENDPOINT]?.trim().orEmpty()
        val endpointFromOption = when {
            selectedEndpoint.isEmpty() || selectedEndpoint == ENDPOINT_AUTO -> ""
            ENDPOINT_OPTIONS.containsKey(selectedEndpoint) -> ENDPOINT_OPTIONS.getValue(selectedEndpoint)
            ENDPOINT_IDS.containsKey(selectedEndpoint.lowercase(Locale.ROOT)) ->
                ENDPOINT_IDS.getValue(selectedEndpoint.lowercase(Locale.ROOT))
            else -> selectedEndpoint
        }
        val configuredBaseUrl = info[KEY_CUSTOM_ENDPOINT]?.trim().orEmpty()
            .ifEmpty { endpointFromOption }
        val model = info[KEY_MODEL]?.trim().orEmpty().ifEmpty { MODEL_PRESET }
        val selectedVoice = info[KEY_VOICE]?.trim().orEmpty().ifEmpty { DEFAULT_VOICE_ID }
        val customVoice = info[KEY_CUSTOM_VOICE]?.trim().orEmpty()
        val voiceSample = info[KEY_VOICE_SAMPLE]?.trim().orEmpty()
        val voiceSampleFile = info[KEY_VOICE_SAMPLE_FILE]?.trim().orEmpty()
        val voiceSampleHash = info[KEY_VOICE_SAMPLE_HASH]?.trim().orEmpty()
        val voice = when (model) {
            MODEL_CLONE -> voiceSampleFile.ifEmpty { voiceSample.ifEmpty { customVoice } }
            MODEL_DESIGN -> customVoice
            else -> selectedVoice
        }
        val rawStyle = info[KEY_STYLE]?.trim().orEmpty()
        val style = if (rawStyle == NO_STYLE || rawStyle == "无") "" else rawStyle
        val temperature = info[KEY_TEMPERATURE]?.trim()?.toFloatOrNull()
            ?.takeIf { it.isFinite() }
            ?.coerceIn(0f, 1.5f)
            ?: DEFAULT_TEMPERATURE
        return MimoConfig(
            apiKey = info[KEY_API_KEY]?.trim().orEmpty(),
            configuredBaseUrl = configuredBaseUrl,
            model = model,
            voice = voice,
            style = style,
            instructions = info[KEY_INSTRUCTIONS]?.trim().orEmpty(),
            temperature = temperature,
            userAgent = info[KEY_USER_AGENT]?.trim().orEmpty().ifEmpty { DEFAULT_USER_AGENT },
            voiceSampleFile = if (model == MODEL_CLONE) voiceSampleFile else "",
            voiceSampleHash = if (model == MODEL_CLONE) voiceSampleHash else "",
        )
    }

    fun cacheIdentity(httpTts: HttpTTS, context: MimoContext = MimoContext.EMPTY): String {
        if (!isMimoTts(httpTts)) return ""
        return runCatching {
            cacheIdentity(parseConfig(httpTts.getLoginInfoMap()), context)
        }.getOrElse {
            val fallback = "mimo|" + httpTts.getLoginInfo().orEmpty()
            if (context.isEmpty) fallback else "$fallback|context|${contextCacheKey(context)}"
        }
    }

    internal fun cacheIdentity(config: MimoConfig, context: MimoContext = MimoContext.EMPTY): String {
        val endpoint = resolveEndpoint(
            apiKey = config.apiKey,
            configuredBaseUrl = config.configuredBaseUrl,
            onNotice = {},
        ).let { resolved ->
            resolved.invalidUrlError?.let { "invalid:$it" } ?: resolved.baseUrl
        }
        val voiceIdentity = if (config.model == MODEL_CLONE) {
            config.voiceSampleHash.ifEmpty {
                MD5Utils.md5Encode(config.voice.ifEmpty { config.voiceSampleFile })
            }
        } else {
            config.voice
        }
        val identity = listOf(
            // Bump when request semantics change so cached audio from older prompts is never replayed.
            "mimo-v5",
            endpoint,
            config.apiKey,
            config.model,
            voiceIdentity,
            config.style,
            config.instructions,
            config.temperature.toString(),
            config.userAgent,
        ).joinToString("|")
        return if (context.isEmpty) identity else "$identity|context|${contextCacheKey(context)}"
    }

    private fun contextCacheKey(context: MimoContext): String {
        val previous = context.previous.trim()
        val next = context.next.trim()
        return buildString {
            append(previous.length).append(':').append(previous)
            append('|').append(next.length).append(':').append(next)
        }
    }

    suspend fun synthesize(
        httpTts: HttpTTS,
        text: String,
        speed: Float,
        context: MimoContext = MimoContext.EMPTY,
    ): ByteArray {
        return synthesize(parseConfig(httpTts.getLoginInfoMap()), text, speed, context)
    }

    internal suspend fun synthesize(
        config: MimoConfig,
        text: String,
        speed: Float,
        context: MimoContext = MimoContext.EMPTY,
        clientProvider: () -> OkHttpClient = { okHttpClient },
        attemptTimeoutMs: Long? = null,
        attemptWallTimeoutMs: Long? = null,
        maxRetries: Int? = null,
        retryBaseDelayMs: Long? = null,
        maxRetryAfterDelayMs: Long = MAX_RETRY_AFTER_DELAY_MS,
    ): ByteArray {
        val effectiveConfig = resolveVoiceSample(config)
        validateConfig(effectiveConfig)
        val normalizedText = MimoSpeechTextNormalizer.normalize(text)
        if (!MimoSpeechTextNormalizer.hasSpeakableContent(normalizedText)) {
            throw MimoTtsException(retryable = false, message = "朗读文本不能为空")
        }
        val endpoint = resolveEndpoint(effectiveConfig.apiKey, effectiveConfig.configuredBaseUrl)
        endpoint.invalidUrlError?.let { errorMessage ->
            throw MimoTtsException(
                retryable = false,
                message = sanitizeMimoError(errorMessage),
            )
        }
        val speedFactor = if (speed.isFinite() && speed > 0f) speed else 1f
        val extraPromptLength = effectiveConfig.instructions.trim().length +
            effectiveConfig.style.trim().length +
            (if (effectiveConfig.model == MODEL_DESIGN) effectiveConfig.voice.trim().length else 0) +
            buildContextText(context).length
        val idleTimeoutMs = (attemptTimeoutMs
            ?: computeIdleTimeoutMs(
                effectiveConfig.model,
                normalizedText.length,
                extraPromptLength,
            )).coerceAtLeast(100L)
        val defaultWallTimeoutMs = if (attemptTimeoutMs != null) {
            idleTimeoutMs
        } else {
            MAX_REQUEST_WALL_TIMEOUT_MS
        }
        val wallTimeoutMs = (attemptWallTimeoutMs ?: defaultWallTimeoutMs)
            .coerceAtLeast(idleTimeoutMs)
        val httpRequest = buildHttpRequest(
            effectiveConfig,
            normalizedText,
            STREAM_AUDIO_FORMAT,
            endpoint.chatCompletionsUrl,
            context,
        )
        val rawAudio = executeWithRetry(
            request = httpRequest,
            idleTimeoutMs = idleTimeoutMs,
            wallTimeoutMs = wallTimeoutMs,
            timeoutRetryable = effectiveConfig.model == MODEL_PRESET,
            clientProvider = clientProvider,
            maxRetries = maxRetries,
            retryBaseDelayMs = retryBaseDelayMs,
            maxRetryAfterDelayMs = maxRetryAfterDelayMs,
        )
        val safeAudio = if (isLikelyControlLeak(rawAudio, normalizedText, effectiveConfig, context)) {
            // The service occasionally reads the user control message despite its non-spoken
            // wrapper. Re-synthesize once without user instructions/context so that text can
            // never be spoken; inline style tags and the selected voice are still preserved.
            val fallbackConfig = effectiveConfig.copy(instructions = "")
            val fallbackRequest = buildHttpRequest(
                fallbackConfig,
                normalizedText,
                STREAM_AUDIO_FORMAT,
                endpoint.chatCompletionsUrl,
                MimoContext.EMPTY,
            )
            executeWithRetry(
                request = fallbackRequest,
                idleTimeoutMs = idleTimeoutMs,
                wallTimeoutMs = wallTimeoutMs,
                timeoutRetryable = fallbackConfig.model == MODEL_PRESET,
                clientProvider = clientProvider,
                maxRetries = maxRetries,
                retryBaseDelayMs = retryBaseDelayMs,
                maxRetryAfterDelayMs = maxRetryAfterDelayMs,
            )
        } else {
            rawAudio
        }
        return if (abs(speedFactor - 1f) < 0.01f) {
            safeAudio
        } else {
            WavAudioSpeedProcessor.process(safeAudio, speedFactor)
        }
    }

    private fun sampleRef(sourceId: Long): String = "${VOICE_SAMPLE_FILE_PREFIX}${sourceId}.txt"

    private fun sampleDir(): File = File(appCtx.filesDir, VOICE_SAMPLE_DIR)

    private fun sanitizeSampleRef(ref: String?): String? {
        val name = ref?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')
        return name?.takeIf { it.isNotEmpty() && it.startsWith(VOICE_SAMPLE_FILE_PREFIX) }
    }

    internal fun saveVoiceCloneSample(
        sourceId: Long,
        dataUri: String,
        originalName: String?,
    ): VoiceCloneSampleInfo {
        if (!isVoiceCloneSample(dataUri)) {
            throw MimoTtsException(retryable = false, message = "音频样本不是有效的 mp3/wav base64 data URI")
        }
        val ref = sampleRef(sourceId)
        val dir = sampleDir().apply { mkdirs() }
        val target = File(dir, ref)
        val temp = File(dir, "$ref.tmp")
        temp.writeText(dataUri)
        if (!temp.renameTo(target)) {
            target.writeText(dataUri)
            temp.delete()
        }
        voiceSampleMemoryCache.remove(ref)
        return VoiceCloneSampleInfo(
            fileRef = ref,
            originalName = originalName?.trim()?.takeIf(String::isNotEmpty)?.take(120) ?: "voice-clone-audio",
            sizeKb = voiceCloneSampleSizeKb(dataUri),
            hash = MD5Utils.md5Encode(dataUri),
        )
    }

    internal fun hasVoiceCloneSample(ref: String?): Boolean {
        val safeRef = sanitizeSampleRef(ref) ?: return false
        return voiceSampleMemoryCache.containsKey(safeRef) || File(sampleDir(), safeRef).isFile
    }

    internal fun loadVoiceCloneSample(ref: String?): String? {
        val safeRef = sanitizeSampleRef(ref) ?: return null
        voiceSampleMemoryCache[safeRef]?.let { cached ->
            if (isVoiceCloneSample(cached)) return cached
            voiceSampleMemoryCache.remove(safeRef)
        }
        val file = File(sampleDir(), safeRef)
        if (!file.isFile) return null
        val dataUri = runCatching { file.readText() }.getOrNull()?.trim()
        if (dataUri == null || !isVoiceCloneSample(dataUri)) {
            file.delete()
            return null
        }
        voiceSampleMemoryCache[safeRef] = dataUri
        return dataUri
    }

    internal fun deleteVoiceCloneSample(ref: String?) {
        val safeRef = sanitizeSampleRef(ref) ?: return
        voiceSampleMemoryCache.remove(safeRef)
        File(sampleDir(), safeRef).delete()
    }

    internal fun deleteVoiceCloneSampleForSource(sourceId: Long) {
        deleteVoiceCloneSample(sampleRef(sourceId))
    }

    private fun resolveVoiceSample(config: MimoConfig): MimoConfig {
        if (config.model != MODEL_CLONE) return config
        val ref = sanitizeSampleRef(config.voiceSampleFile)
            ?: sanitizeSampleRef(config.voice.takeIf { it.startsWith(VOICE_SAMPLE_FILE_PREFIX) })
            ?: return config
        val sample = loadVoiceCloneSample(ref) ?: throw MimoTtsException(
            retryable = false,
            message = "未找到已导入的 voiceclone 音频样本，请点击“导入音频（voiceclone 必填）”重新导入",
        )
        return config.copy(voice = sample)
    }

    private fun validateConfig(config: MimoConfig) {
        if (config.apiKey.isBlank()) {
            throw MimoTtsException(
                retryable = false,
                message = "MiMo API Key 不能为空，请重新选择引擎并填写 API Key",
            )
        }
        when (config.model) {
            MODEL_CLONE -> if (config.voice.isBlank()) {
                throw MimoTtsException(
                    retryable = false,
                    message = "MiMo 音色复刻模型需要导入 mp3/wav 音频样本，请点击登录设置中的“导入音频（voiceclone 必填）”按钮",
                )
            } else if (!isVoiceCloneSample(config.voice)) {
                throw MimoTtsException(
                    retryable = false,
                    message = "MiMo 音色复刻模型需要导入 mp3/wav 音频样本（不能使用普通文本），请点击“导入音频（voiceclone 必填）”按钮重新导入",
                )
            }
            MODEL_DESIGN -> if (config.voice.isBlank()) {
                throw MimoTtsException(
                    retryable = false,
                    message = "MiMo 音色设计模型需要在“自定义描述/音色”中填写音色描述",
                )
            } else if (isVoiceCloneSample(config.voice)) {
                throw MimoTtsException(
                    retryable = false,
                    message = "MiMo 音色设计模型需要文本描述，不能使用音色复刻音频样本，请切换模型后重新填写",
                )
            }
        }
    }

    internal fun isVoiceCloneSample(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_VOICE_CLONE_SAMPLE_CHARS) return false
        val match = VOICE_CLONE_DATA_URI.matchEntire(trimmed) ?: return false
        val payload = WHITESPACE_CHARS.replace(match.groupValues[2], "")
        if (payload.isEmpty() || payload.length % 4 == 1) return false
        return decodeBase64(payload) != null
    }

    internal fun voiceCloneSampleSizeKb(value: String): Int {
        val match = VOICE_CLONE_DATA_URI.matchEntire(value.trim()) ?: return 0
        val payloadLength = WHITESPACE_CHARS.replace(match.groupValues[2], "").length
        val bytes = payloadLength / 4 * 3 -
            (if (payloadLength % 4 == 2) 2 else if (payloadLength % 4 == 3) 1 else 0)
        return ((bytes + 1023) / 1024).coerceAtLeast(1)
    }

    internal fun encodeVoiceCloneSample(
        bytes: ByteArray,
        fileName: String? = null,
        mimeType: String? = null,
    ): String {
        if (bytes.isEmpty()) {
            throw MimoTtsException(retryable = false, message = "音频文件为空，请选择有效的 mp3 或 wav 文件")
        }
        if (bytes.size > MAX_AUDIO_FILE_BYTES) {
            throw MimoTtsException(retryable = false, message = "音频文件过大，编码后不能超过 10 MB")
        }
        val mime = detectVoiceCloneMime(bytes) ?: throw MimoTtsException(
            retryable = false,
            message = "仅支持 mp3 或 wav 格式的有效音频文件（当前文件：${fileName?.takeIf(String::isNotBlank) ?: mimeType.orEmpty().ifBlank { "未知格式" }}）",
        )
        val dataUri = "data:$mime;base64," + bytes.toByteString().base64()
        if (dataUri.length > MAX_VOICE_CLONE_SAMPLE_CHARS) {
            throw MimoTtsException(retryable = false, message = "音频文件过大，base64 编码后不能超过 10 MB，请压缩或裁剪后重试")
        }
        return dataUri
    }

    private fun detectVoiceCloneMime(bytes: ByteArray): String? {
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()
        ) {
            return "audio/wav"
        }
        if (bytes.size >= 3 &&
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()
        ) {
            return "audio/mpeg"
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                return "audio/mpeg"
            }
        }
        return null
    }

    internal fun buildRequestBody(
        config: MimoConfig,
        speechText: String,
        format: String = "mp3",
        context: MimoContext = MimoContext.EMPTY,
    ): String {
        val model = config.model.trim().ifEmpty { MODEL_PRESET }
        val style = config.style.trim()
        val inlineStyle = style in INLINE_STYLES && model != MODEL_DESIGN
        val assistantText = when {
            inlineStyle && !speechText.startsWith("($style)") -> "($style)$speechText"
            inlineStyle -> speechText
            else -> dialectTag(style, model)?.let { "($it)$speechText" } ?: speechText
        }
        val styleDirection = when {
            inlineStyle -> ""
            dialectTag(style, model) != null -> ""
            model == MODEL_DESIGN -> style
            else -> style
        }
        val directions = listOf(config.instructions, styleDirection)
            .map(String::trim)
            .filter { it.isNotBlank() && it != "无" && it != NO_STYLE }
            .joinToString("。")
        val contextText = buildContextText(context)
        val messages = JsonArray()
        val audio = JsonObject().apply { addProperty("format", format) }
        if (model == MODEL_DESIGN) {
            val controlText = listOf(config.voice.trim(), directions, contextText)
                .filter(String::isNotBlank)
                .joinToString("。")
            // voicedesign 的 user 消息用于描述音色，不能混入 assistant 的目标文本；
            // 明确声明其非朗读内容，避免模型把描述或朗读要求读出来。
            val userContent = if (controlText.isBlank()) {
                ""
            } else {
                DESIGN_CONTROL_PROMPT_PREFIX + controlText + CONTROL_PROMPT_SUFFIX
            }
            messages.add(message("user", userContent))
            messages.add(message("assistant", speechText))
        } else {
            val controlText = listOf(directions, contextText)
                .filter(String::isNotBlank)
                .joinToString("\n")
            // 官方接口规定只有 assistant 消息是目标文本，user 消息仅作为演播指令。
            // 额外包裹一层非朗读声明，降低模型把“朗读要求”本身念出来的概率。
            val userContent = if (controlText.isBlank()) {
                ""
            } else {
                CONTROL_PROMPT_PREFIX + controlText + CONTROL_PROMPT_SUFFIX
            }
            messages.add(message("user", userContent))
            messages.add(message("assistant", assistantText))
            audio.addProperty("voice", config.voice.trim().ifEmpty { DEFAULT_VOICE_ID })
        }
        return JsonObject().apply {
            addProperty("model", model)
            addProperty("stream", true)
            add("messages", messages)
            add("audio", audio)
            addProperty("temperature", config.temperature)
        }.toString()
    }

    private fun hasUserControlContent(
        config: MimoConfig,
        context: MimoContext,
    ): Boolean {
        val model = config.model.trim().ifEmpty { MODEL_PRESET }
        val style = config.style.trim()
        val inlineStyle = style in INLINE_STYLES && model != MODEL_DESIGN
        val styleDirection = when {
            inlineStyle -> ""
            dialectTag(style, model) != null -> ""
            model == MODEL_DESIGN -> style
            else -> style
        }
        val directions = listOf(config.instructions, styleDirection)
            .map(String::trim)
            .filter { it.isNotBlank() && it != "无" && it != NO_STYLE }
        val hasDesignVoice = model == MODEL_DESIGN && config.voice.trim().isNotBlank()
        return hasDesignVoice || directions.isNotEmpty() || !context.isEmpty
    }

    internal fun wavDurationSeconds(audio: ByteArray): Double? {
        if (audio.size < 44) return null
        val sampleRate = WavAudioSpeedProcessor.sampleRate(audio) ?: return null
        if (sampleRate <= 0) return null
        val buffer = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= audio.size) {
            val id = String(audio, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            if (id == "data") {
                if (size <= 0) return null
                val available = (audio.size - offset - 8).coerceAtLeast(0)
                val dataBytes = minOf(size, available)
                if (dataBytes <= 0) return null
                return dataBytes / 2.0 / sampleRate
            }
            if (size < 0) return null
            val next = offset + 8 + size + (size and 1)
            if (next <= offset || next > audio.size) return null
            offset = next
        }
        return null
    }

    internal fun isLikelyControlLeak(
        audio: ByteArray,
        speechText: String,
        config: MimoConfig,
        context: MimoContext = MimoContext.EMPTY,
    ): Boolean {
        if (!hasUserControlContent(config, context)) return false
        val duration = wavDurationSeconds(audio) ?: return false
        val speechChars = speechText.count { !it.isWhitespace() }.coerceAtLeast(1)
        val maxExpectedSeconds = maxOf(
            LEAK_GUARD_MIN_SECONDS,
            speechChars * LEAK_GUARD_SECONDS_PER_CHAR + LEAK_GUARD_BASE_SECONDS,
        )
        return duration > maxExpectedSeconds
    }

    private data class ContextToneRule(
        val keywords: List<String>,
        val cue: String,
    )

    private val contextToneRules = listOf(
        ContextToneRule(
            listOf("悲伤", "难过", "伤心", "哭", "泪", "悲痛", "痛苦", "哽咽", "心碎", "sad", "cry"),
            "偏悲伤低沉",
        ),
        ContextToneRule(
            listOf("愤怒", "生气", "发怒", "恼火", "怒吼", "咆哮", "斥责", "大骂", "恨", "咬牙", "angry", "furious"),
            "偏愤怒严厉",
        ),
        ContextToneRule(
            listOf("紧张", "害怕", "恐惧", "惊恐", "发抖", "颤抖", "慌张", "惊慌", "屏息", "afraid", "scared", "nervous"),
            "偏紧张不安",
        ),
        ContextToneRule(
            listOf("冷漠", "冷淡", "冷笑", "嘲讽", "讥讽", "不屑", "漠然", "冷静", "克制", "淡淡", "cold", "calm"),
            "偏冷淡克制",
        ),
        ContextToneRule(
            listOf("温柔", "轻柔", "轻声", "柔和", "温暖", "安慰", "舒缓", "低语", "喃喃", "gentle", "soft"),
            "偏温柔舒缓",
        ),
        ContextToneRule(
            listOf("疲惫", "疲倦", "叹气", "长叹", "无奈", "苦笑", "沙哑", "沉重", "tired", "sigh"),
            "偏疲惫或无奈",
        ),
        ContextToneRule(
            listOf("开心", "高兴", "快乐", "喜悦", "兴奋", "欢快", "激动", "惊喜", "欢笑", "大笑", "微笑", "雀跃", "欢呼", "happy", "excited", "joy"),
            "偏轻快愉悦",
        ),
        ContextToneRule(
            listOf("急促", "急忙", "赶紧", "连忙", "冲", "喊", "大叫", "高声", "厉声", "严肃", "坚定", "有力", "urgent", "shout"),
            "偏急促有力",
        ),
    )

    private fun buildContextCues(text: String, previous: Boolean): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val cues = ArrayList<String>()
        val lower = trimmed.lowercase(Locale.ROOT)
        contextToneRules.firstOrNull { rule ->
            rule.keywords.any { keyword -> lower.contains(keyword) }
        }?.let { cues += it.cue }

        val hasQuestion = trimmed.any { it == '？' || it == '?' }
        val hasExclamation = trimmed.any { it == '！' || it == '!' }
        val hasEllipsis = trimmed.contains('…') || trimmed.contains("...")
        val hasDialogue = trimmed.any { it in "“”「」『』" } || trimmed.contains('"')
        val lastMeaningful = trimmed.trimEnd('”', '」', '』', '"', '’').lastOrNull()
        if (previous) {
            when (lastMeaningful) {
                '？', '?' -> cues += "以疑问收尾"
                '！', '!' -> cues += "以感叹收尾"
                '。', '.', '…' -> Unit
                null -> Unit
                else -> cues += "语意未完，需要自然承接"
            }
            if (hasDialogue) cues += "含对话"
            if (hasEllipsis) cues += "含停顿或留白"
            if (hasQuestion && lastMeaningful != '？' && lastMeaningful != '?') cues += "含疑问语气"
            if (hasExclamation && lastMeaningful != '！' && lastMeaningful != '!') cues += "含感叹语气"
        } else {
            val first = trimmed.firstOrNull()
            if (hasDialogue) {
                cues += if (first == '“' || first == '「' || first == '『' || first == '"') {
                    "以对话开头"
                } else {
                    "含对话"
                }
            }
            if (hasQuestion) {
                cues += if (trimmed.endsWith('？') || trimmed.endsWith('?')) "以疑问收尾" else "含疑问语气"
            }
            if (hasExclamation) {
                cues += if (trimmed.endsWith('！') || trimmed.endsWith('!')) "以感叹收尾" else "含感叹语气"
            }
            if (hasEllipsis) cues += "含停顿或留白"
        }
        return cues.distinct().take(3)
    }

    private fun buildContextText(context: MimoContext): String {
        val previous = context.previous.trim()
        val next = context.next.trim()
        if (previous.isEmpty() && next.isEmpty()) return ""
        val sections = ArrayList<String>(2)
        if (previous.isNotEmpty()) {
            val cues = buildContextCues(previous, previous = true)
            sections += if (cues.isEmpty()) "上一段语气自然承接" else "上一段" + cues.joinToString("、")
        }
        if (next.isNotEmpty()) {
            val cues = buildContextCues(next, previous = false)
            sections += if (cues.isEmpty()) "下一段自然衔接" else "下一段" + cues.joinToString("、")
        }
        return "结合相邻段落保持语气连贯：" + sections.joinToString("；") +
            "。只朗读目标段落，不要朗读本说明。"
    }

    private fun buildHttpRequest(
        config: MimoConfig,
        speechText: String,
        format: String,
        chatCompletionsUrl: String,
        context: MimoContext = MimoContext.EMPTY,
    ): Request {
        val body = buildRequestBody(config, speechText, format, context)
        val apiKey = config.apiKey.trim()
        return Request.Builder()
            .url(chatCompletionsUrl)
            .header("Authorization", "Bearer $apiKey")
            .header("api-key", apiKey)
            .header("User-Agent", config.userAgent)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun dialectTag(style: String?, model: String = MODEL_PRESET): String? {
        if (model == MODEL_DESIGN) return null
        return when (val dialect = style?.trim()) {
            "粤语", "粵語" -> "粤语"
            "四川话", "东北话", "河南话" -> dialect
            else -> null
        }
    }

    private fun message(role: String, content: String) = JsonObject().apply {
        addProperty("role", role)
        addProperty("content", content)
    }

    private suspend fun executeWithRetry(
        request: Request,
        idleTimeoutMs: Long,
        wallTimeoutMs: Long,
        timeoutRetryable: Boolean,
        clientProvider: () -> OkHttpClient,
        maxRetries: Int?,
        retryBaseDelayMs: Long?,
        maxRetryAfterDelayMs: Long,
    ): ByteArray {
        val retries = (maxRetries ?: DEFAULT_RETRY_COUNT).coerceAtLeast(0)
        val attemptClient = clientForAttemptTimeout(clientProvider(), idleTimeoutMs, wallTimeoutMs)
        var timeoutRetriesUsed = 0
        var emptyAudioRetriesUsed = 0
        var contentFilterRetriesUsed = 0
        var lastError: MimoTtsException? = null
        for (attempt in 0..retries) {
            currentCoroutineContext().ensureActive()
            val error = try {
                return executeSingleAttempt(
                    client = attemptClient,
                    request = request,
                    idleTimeoutMs = idleTimeoutMs,
                    wallTimeoutMs = wallTimeoutMs,
                    maxRetryAfterDelayMs = maxRetryAfterDelayMs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: MimoTtsException) {
                e
            }
            lastError = error
            val retryTimeout = timeoutRetryable && error.timeout &&
                timeoutRetriesUsed < MAX_TIMEOUT_RETRY_COUNT
            val retryEmptyAudioAllowed = !error.emptyAudio ||
                emptyAudioRetriesUsed < MAX_EMPTY_AUDIO_RETRY_COUNT
            val retryContentFilterAllowed = error.contentFilter &&
                contentFilterRetriesUsed < MAX_CONTENT_FILTER_RETRY_COUNT
            val canRetry = attempt < retries && (
                retryTimeout ||
                    retryContentFilterAllowed ||
                    (error.retryable && retryEmptyAudioAllowed)
            )
            if (!canRetry) throw error
            if (retryTimeout) timeoutRetriesUsed++
            if (error.emptyAudio) emptyAudioRetriesUsed++
            if (error.contentFilter) contentFilterRetriesUsed++
            val waitMs = when {
                retryTimeout && !error.retryable -> 0L
                error.contentFilter -> minOf(
                    retryBaseDelayMs ?: CONTENT_FILTER_RETRY_DELAY_MS,
                    CONTENT_FILTER_RETRY_DELAY_MS,
                )
                else -> error.retryAfterDelayMs
                    ?: retryBaseDelayMs
                    ?: DEFAULT_RETRY_BASE_DELAY_MS * (attempt + 1) * (attempt + 1)
            }
            if (waitMs > 0L) delay(waitMs)
        }
        throw lastError ?: MimoTtsException(retryable = false, message = "MiMo TTS 请求失败")
    }

    private suspend fun executeSingleAttempt(
        client: OkHttpClient,
        request: Request,
        idleTimeoutMs: Long,
        wallTimeoutMs: Long,
        maxRetryAfterDelayMs: Long,
    ): ByteArray {
        val wallBackstopMs = wallTimeoutMs + OKHTTP_TIMEOUT_BACKSTOP_MS
        return try {
            withTimeout(wallBackstopMs) {
                suspendCancellableCoroutine { continuation ->
                    val call = client.newCall(request)
                    continuation.invokeOnCancellation {
                        call.cancel()
                    }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (!continuation.isActive) return
                            if (isTimeoutFailure(e)) {
                                val socketTimeout = hasSocketTimeoutCause(e)
                                continuation.resumeWithException(
                                    MimoTtsException(
                                        retryable = false,
                                        timeout = true,
                                        message = timeoutMessage(
                                            if (socketTimeout) idleTimeoutMs else wallTimeoutMs,
                                            wall = !socketTimeout,
                                        ),
                                        cause = e,
                                    )
                                )
                                return
                            }
                            val detail = sanitizeMimoError(e.message ?: e.javaClass.simpleName)
                            val msg = if (detail.isNotBlank()) {
                                "MiMo TTS 网络错误：$detail"
                            } else {
                                "MiMo TTS 网络错误"
                            }
                            continuation.resumeWithException(
                                MimoTtsException(
                                    retryable = isRetryableNetworkFailure(e),
                                    message = msg,
                                    cause = e,
                                )
                            )
                        }

                        override fun onResponse(call: Call, response: Response) {
                            try {
                                response.use { resp ->
                                    if (!continuation.isActive) return
                                    if (!resp.isSuccessful) {
                                        val rawBody = runCatching { resp.body.string() }.getOrDefault("")
                                        val sanitized = sanitizeMimoError(rawBody)
                                        val suffix = sanitized.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty()
                                        val retryAfterMs = if (resp.code == 429 || resp.code == 503) {
                                            parseRetryAfterDelayMs(
                                                headerValue = resp.header("Retry-After"),
                                                maxDelayMs = maxRetryAfterDelayMs,
                                            )
                                        } else {
                                            null
                                        }
                                        throw MimoTtsException(
                                            retryable = isRetryableHttpCode(resp.code),
                                            retryAfterDelayMs = retryAfterMs,
                                            message = "MiMo TTS 请求失败：HTTP ${resp.code}$suffix",
                                        )
                                    }
                                    val audio = parseResponse(resp) { !continuation.isActive }
                                    if (continuation.isActive) {
                                        continuation.resume(audio)
                                    }
                                }
                            } catch (e: CancellationException) {
                                if (continuation.isActive) {
                                    continuation.resumeWithException(e)
                                }
                            } catch (e: MimoTtsException) {
                                if (continuation.isActive) {
                                    continuation.resumeWithException(e)
                                }
                            } catch (t: Throwable) {
                                if (!continuation.isActive) return
                                if (isTimeoutFailure(t)) {
                                    val socketTimeout = hasSocketTimeoutCause(t)
                                    continuation.resumeWithException(
                                        MimoTtsException(
                                            retryable = false,
                                            timeout = true,
                                            message = timeoutMessage(
                                                if (socketTimeout) idleTimeoutMs else wallTimeoutMs,
                                                wall = !socketTimeout,
                                            ),
                                            cause = t,
                                        )
                                    )
                                    return
                                }
                                val detail = sanitizeMimoError(t.message ?: t.javaClass.simpleName)
                                val msg = if (detail.isNotBlank()) {
                                    "MiMo TTS 响应解析失败：$detail"
                                } else {
                                    "MiMo TTS 响应解析失败"
                                }
                                continuation.resumeWithException(
                                    MimoTtsException(
                                        retryable = isRetryableNetworkFailure(t),
                                        message = msg,
                                        cause = t,
                                    )
                                )
                            }
                        }
                    })
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw MimoTtsException(
                retryable = false,
                timeout = true,
                message = timeoutMessage(wallTimeoutMs, wall = true),
                cause = e,
            )
        }
    }

    internal fun parseResponse(
        response: Response,
        isCancelled: () -> Boolean = { false },
    ): ByteArray {
        val contentType = response.header("Content-Type").orEmpty()
        if (contentType.contains("text/event-stream", ignoreCase = true)) {
            return response.body.source().use { source ->
                parseSseAudio(nextLine = { source.readUtf8Line() }, isCancelled = isCancelled)
            }
        }
        val rawBody = response.body.string()
        if (rawBody.trimStart().startsWith("data:")) {
            val iter = rawBody.lineSequence().iterator()
            return parseSseAudio(
                nextLine = { if (iter.hasNext()) iter.next() else null },
                isCancelled = isCancelled,
            )
        }
        return parseNonStreamingJson(rawBody)
    }

    internal fun parseNonStreamingJson(rawBody: String): ByteArray {
        val parsed = extractNonStreamingAudio(rawBody)
        if (parsed == null) {
            val issue = inspectResponsePayload(rawBody)
            issue.explicitError?.let { throw apiErrorException(it) }
            val detail = formatResponseIssue(issue)
                ?: rawBody.takeIf { parseJsonObject(it) == null }
                    ?.let(::sanitizeMimoError)
                    ?.takeIf(String::isNotBlank)
            val contentFilter = isContentFilterFinishReason(issue.finishReason)
            throw missingAudioException(
                detail = detail,
                nonRetryable = issue.content != null && !contentFilter,
                contentFilter = contentFilter,
            )
        }
        if (WavAudioSpeedProcessor.sampleRate(parsed.bytes) != null) {
            return parsed.bytes
        }
        val format = parsed.format?.lowercase(Locale.ROOT)?.ifBlank { "mp3" } ?: "mp3"
        return if (format == "pcm16" || format == "pcm") {
            val aligned = Pcm16ByteAligner().align(parsed.bytes)
            if (aligned.isEmpty()) {
                throw missingAudioException()
            }
            pcm16MonoToWav(aligned, SAMPLE_RATE)
        } else {
            parsed.bytes
        }
    }

    internal fun parseSseAudio(
        nextLine: () -> String?,
        isCancelled: () -> Boolean = { false },
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val aligner = Pcm16ByteAligner()
        var audioFormat = "pcm16"
        var formatLocked = false
        var issue: ResponseIssue? = null
        while (!isCancelled()) {
            val line = nextLine() ?: break
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val payload = trimmed.removePrefix("data:").trim()
            if (payload.isEmpty()) continue
            if (payload == "[DONE]") break
            val parsed = extractSseAudioChunk(payload)
            if (parsed != null) {
                if (!formatLocked) {
                    if (!parsed.format.isNullOrBlank()) {
                        audioFormat = parsed.format.lowercase(Locale.ROOT)
                    }
                    formatLocked = true
                }
                val chunkBytes = if (audioFormat == "pcm16" || audioFormat == "pcm") {
                    aligner.align(parsed.bytes)
                } else {
                    parsed.bytes
                }
                if (chunkBytes.isNotEmpty()) {
                    output.write(chunkBytes)
                }
                continue
            }
            val currentIssue = inspectResponsePayload(payload)
            currentIssue.explicitError?.let { throw apiErrorException(it) }
            issue = mergeResponseIssue(issue, currentIssue)
        }
        val bytes = output.toByteArray()
        if (bytes.isEmpty()) {
            val detail = issue?.let(::formatResponseIssue)
            val contentFilter = isContentFilterFinishReason(issue?.finishReason)
            throw missingAudioException(
                detail = detail,
                nonRetryable = issue?.content != null && !contentFilter,
                contentFilter = contentFilter,
            )
        }
        return if (audioFormat == "pcm16" || audioFormat == "pcm") {
            pcm16MonoToWav(bytes, SAMPLE_RATE)
        } else {
            bytes
        }
    }

    fun resolveEndpoint(
        apiKey: String,
        configuredBaseUrl: String = "",
        onNotice: (String) -> Unit = ::logNoticeOnce,
    ): MimoEndpointResolution {
        val normalizedUrl = normalizeBaseUrl(configuredBaseUrl, "/chat/completions")
        if (normalizedUrl.isEmpty()) {
            return MimoEndpointResolution(baseUrl = defaultOpenAiBaseUrl(apiKey))
        }
        val parsedUri = runCatching { URI(normalizedUrl) }.getOrNull()
        val scheme = parsedUri?.scheme?.lowercase(Locale.ROOT)
        val host = parsedUri?.host
        if ((scheme != "http" && scheme != "https") || host.isNullOrBlank()) {
            return MimoEndpointResolution(
                baseUrl = normalizedUrl,
                invalidUrlError = "无效的端点地址：仅支持 http:// 或 https:// 地址",
            )
        }
        val effectiveUrl = rewriteOfficialUrlIfMismatched(
            url = normalizedUrl,
            apiKey = apiKey,
            defaultPathIfMissing = "/v1",
            onNotice = onNotice,
        )
        val effectiveUri = runCatching { URI(effectiveUrl) }.getOrNull()
        val effectiveScheme = effectiveUri?.scheme?.lowercase(Locale.ROOT)
        val effectiveHost = effectiveUri?.host.orEmpty()
        if (effectiveScheme == "http" && !isLoopbackHost(effectiveHost)) {
            onNotice(
                "MiMo TTS 正在使用非回环明文 HTTP 端点（$effectiveHost），" +
                    "API Key 将以明文传输，建议仅在可信局域网内使用或改用 HTTPS"
            )
        }
        return MimoEndpointResolution(
            baseUrl = if (effectiveUri?.path.isNullOrEmpty()) {
                "${effectiveUrl.trimEnd('/')}/v1"
            } else {
                effectiveUrl.trimEnd('/')
            }
        )
    }

    private fun defaultOpenAiBaseUrl(apiKey: String): String =
        if (isTokenPlanKey(apiKey)) TOKEN_PLAN_OPENAI_BASE_URL else PAYG_OPENAI_BASE_URL

    private fun isTokenPlanKey(apiKey: String): Boolean {
        val lower = apiKey.trim().lowercase(Locale.ROOT)
        return lower.startsWith("tp-") || lower.startsWith("ttp-")
    }

    private fun isPaygKey(apiKey: String): Boolean =
        apiKey.trim().lowercase(Locale.ROOT).startsWith("sk-")

    private fun normalizeBaseUrl(raw: String, endpointSuffix: String = ""): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (endpointSuffix.isNotEmpty() && trimmed.endsWith(endpointSuffix, ignoreCase = true)) {
            trimmed.dropLast(endpointSuffix.length).trimEnd('/')
        } else {
            trimmed
        }
    }

    private fun rewriteOfficialUrlIfMismatched(
        url: String,
        apiKey: String,
        defaultPathIfMissing: String = "",
        onNotice: (String) -> Unit = ::logNoticeOnce,
    ): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host ?: return trimmed
        val targetHost = when {
            isTokenPlanKey(apiKey) && host.equals(PAYG_HOST, ignoreCase = true) -> TOKEN_PLAN_HOST
            isPaygKey(apiKey) && host.equals(TOKEN_PLAN_HOST, ignoreCase = true) -> PAYG_HOST
            else -> return trimmed
        }
        val userInfoPrefix = uri.rawUserInfo?.let { "$it@" }.orEmpty()
        val portSuffix = if (uri.port != -1) ":${uri.port}" else ""
        val rawPath = uri.rawPath.orEmpty().ifEmpty { defaultPathIfMissing }
        val querySuffix = uri.rawQuery?.let { "?$it" }.orEmpty()
        val fragmentSuffix = uri.rawFragment?.let { "#$it" }.orEmpty()
        val rewritten = "https://$userInfoPrefix$targetHost$portSuffix$rawPath$querySuffix$fragmentSuffix"
        val keyKind = if (targetHost == TOKEN_PLAN_HOST) "Token Plan（tp-/ttp-）" else "按量计费（sk-）"
        onNotice(
            "MiMo $keyKind Key 检测到官方域名 $host，已自动改写为 $targetHost" +
                "（如需避免提示请留空或改配为 $targetHost）"
        )
        return rewritten
    }

    private fun logNoticeOnce(message: String) {
        if (loggedNotices.add(message)) {
            runCatching { AppLog.put(message) }
        }
    }

    private fun isLoopbackHost(host: String): Boolean {
        val normalized = host.trim().lowercase(Locale.ROOT).removeSurrounding("[", "]")
        return normalized == "localhost" ||
            normalized == "127.0.0.1" ||
            normalized == "::1" ||
            normalized == "0:0:0:0:0:0:0:1"
    }

    internal fun computeAttemptTimeoutMs(
        textLength: Int,
        promptLength: Int = 0,
    ): Long {
        val safeTextLength = textLength.coerceAtLeast(0).toLong()
        val safePromptLength = promptLength.coerceAtLeast(0).toLong()
        return maxOf(
            MIN_ATTEMPT_TIMEOUT_MS,
            BASE_ATTEMPT_TIMEOUT_MS +
                safeTextLength * MS_PER_CHAR +
                safePromptLength * PROMPT_MS_PER_CHAR
        ).coerceAtMost(MAX_ATTEMPT_TIMEOUT_MS)
    }

    internal fun computeIdleTimeoutMs(
        model: String,
        textLength: Int,
        promptLength: Int = 0,
    ): Long = if (model.trim().ifEmpty { MODEL_PRESET } == MODEL_PRESET) {
        PRESET_STREAM_IDLE_TIMEOUT_MS
    } else {
        computeAttemptTimeoutMs(textLength, promptLength)
            .coerceAtMost(SINGLE_RESPONSE_IDLE_TIMEOUT_MS)
    }

    private fun timeoutMessage(timeoutMs: Long, wall: Boolean = false): String {
        val timeoutSeconds = (timeoutMs + 999L) / 1_000L
        return if (wall) {
            "MiMo TTS 请求超时（总时长超过 ${timeoutSeconds}s）"
        } else {
            "MiMo TTS 请求超时（${timeoutSeconds}s 无新音频返回）"
        }
    }

    private fun clientForAttemptTimeout(
        base: OkHttpClient,
        idleTimeoutMs: Long,
        wallTimeoutMs: Long,
    ): OkHttpClient {
        val connectMs = minOf(wallTimeoutMs, CONNECT_TIMEOUT_CAP_MS)
        return base.newBuilder()
            // The shared HTTP client has a 60s call timeout. Replace it with the MiMo attempt
            // wall budget so long voice-clone/voice-design synthesis is not cancelled early.
            .callTimeout(wallTimeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .writeTimeout(wallTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(idleTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun isTimeoutFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current)) {
            if (current is InterruptedIOException) return true
            current = current.cause
        }
        return false
    }

    private fun hasSocketTimeoutCause(error: Throwable): Boolean {
        var current: Throwable? = error
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current)) {
            if (current is SocketTimeoutException) return true
            current = current.cause
        }
        return false
    }

    internal fun parseRetryAfterDelayMs(
        headerValue: String?,
        maxDelayMs: Long = MAX_RETRY_AFTER_DELAY_MS,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Long? {
        val trimmed = headerValue?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val cap = maxDelayMs.coerceAtLeast(0L)
        trimmed.toDoubleOrNull()?.let { seconds ->
            if (!seconds.isFinite() || seconds < 0.0) return null
            val millis = (seconds * 1_000.0).coerceAtMost(cap.toDouble()).toLong()
            return millis.coerceIn(0L, cap)
        }
        return runCatching {
            val targetEpochMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant()
                .toEpochMilli()
            (targetEpochMs - nowEpochMs).coerceIn(0L, cap)
        }.getOrNull()
    }

    internal fun isRetryableNetworkFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        var sawConnectFailure = false
        while (current != null) {
            when (current) {
                is CancellationException,
                is IllegalArgumentException,
                is SSLException,
                is UnknownHostException,
                is InterruptedIOException -> return false
                is ConnectException -> sawConnectFailure = true
            }
            current = current.cause
        }
        return sawConnectFailure
    }

    internal fun isRetryableHttpCode(code: Int): Boolean =
        code == 429 || code in 500..599

    internal fun decodeBase64(raw: String): ByteArray? {
        val stripped = WHITESPACE_CHARS.replace(raw, "")
        if (stripped.isEmpty()) return null
        val padded = when (stripped.length % 4) {
            0 -> stripped
            2 -> "$stripped=="
            3 -> "$stripped="
            else -> return null
        }
        return runCatching { padded.decodeBase64()?.toByteArray() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    private data class DecodedAudioPayload(
        val bytes: ByteArray,
        val format: String?,
    )

    private fun extractNonStreamingAudio(jsonBody: String): DecodedAudioPayload? {
        val root = runCatching {
            JsonParser.parseString(jsonBody).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull() ?: return null
        val choices = root.optJsonArray("choices") ?: return null
        if (choices.size() == 0) return null
        val firstChoice = choices.get(0)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val audio = firstChoice.optJsonObject("message")?.optJsonObject("audio") ?: return null
        val data = audio.optString("data") ?: return null
        val bytes = decodeBase64(data) ?: return null
        return DecodedAudioPayload(bytes = bytes, format = audio.optString("format"))
    }

    private fun extractSseAudioChunk(payload: String): DecodedAudioPayload? {
        val root = runCatching {
            JsonParser.parseString(payload).takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull() ?: return null
        val choices = root.optJsonArray("choices") ?: return null
        if (choices.size() == 0) return null
        val firstChoice = choices.get(0)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val audio = firstChoice.optJsonObject("delta")?.optJsonObject("audio")
            ?: firstChoice.optJsonObject("message")?.optJsonObject("audio")
            ?: return null
        val data = audio.optString("data") ?: return null
        val bytes = decodeBase64(data) ?: return null
        return DecodedAudioPayload(bytes = bytes, format = audio.optString("format"))
    }

    private data class ResponseIssue(
        val explicitError: String? = null,
        val content: String? = null,
        val finishReason: String? = null,
    )

    private fun inspectResponsePayload(raw: String): ResponseIssue {
        val root = parseJsonObject(raw) ?: return ResponseIssue()
        val explicitError = extractApiError(root)
        val firstChoice = root.optJsonArray("choices")
            ?.takeIf { it.size() > 0 }
            ?.get(0)
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
        val content = firstChoice?.optJsonObject("delta")?.optString("content")?.takeIf { it.isNotBlank() }
            ?: firstChoice?.optJsonObject("message")?.optString("content")?.takeIf { it.isNotBlank() }
        val finishReason = firstChoice?.optString("finish_reason")?.takeIf { it.isNotBlank() }
        return ResponseIssue(
            explicitError = explicitError,
            content = content,
            finishReason = finishReason,
        )
    }

    private fun mergeResponseIssue(
        current: ResponseIssue?,
        next: ResponseIssue,
    ): ResponseIssue {
        if (current == null) return next
        val content = when {
            next.content == null -> current.content
            current.content == null -> next.content
            else -> (current.content + next.content).take(MAX_RESPONSE_DETAIL_CHARS)
        }
        return ResponseIssue(
            explicitError = next.explicitError ?: current.explicitError,
            content = content,
            finishReason = next.finishReason ?: current.finishReason,
        )
    }

    private fun formatResponseIssue(issue: ResponseIssue): String? {
        val content = issue.content?.let(::sanitizeMimoError)?.takeIf { it.isNotBlank() }
        val finishReason = issue.finishReason?.let(::sanitizeMimoError)?.takeIf { it.isNotBlank() }
        return when {
            content != null && finishReason != null -> "$content（finish_reason=$finishReason）"
            content != null -> content
            finishReason != null -> "finish_reason=$finishReason"
            else -> null
        }
    }

    private fun isContentFilterFinishReason(finishReason: String?): Boolean {
        val normalized = finishReason?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized == "content_filter" ||
            normalized == "safety" ||
            normalized.contains("filter") ||
            normalized.contains("safety") ||
            normalized.contains("sensitive")
    }

    private fun apiErrorException(detail: String): MimoTtsException =
        MimoTtsException(
            retryable = false,
            message = "MiMo TTS 请求失败：${sanitizeMimoError(detail)}",
        )

    private fun missingAudioException(
        detail: String? = null,
        nonRetryable: Boolean = false,
        contentFilter: Boolean = false,
    ): MimoTtsException {
        val message = if (detail.isNullOrBlank()) {
            "MiMo TTS 没有返回音频数据"
        } else {
            "MiMo TTS 没有返回音频数据：$detail"
        }
        return when {
            contentFilter -> {
                val hint = "（可能为临时风控，可手动重试或切换引擎）"
                val maxBaseLength = (MAX_RESPONSE_DETAIL_CHARS - hint.length).coerceAtLeast(1)
                val base = if (message.length > maxBaseLength) {
                    message.take((maxBaseLength - 1).coerceAtLeast(0)) + "…"
                } else {
                    message
                }
                MimoTtsException(
                    retryable = false,
                    contentFilter = true,
                    message = base + hint,
                )
            }
            nonRetryable -> MimoTtsException(retryable = false, message = message)
            else -> MimoTtsException(
                retryable = true,
                emptyAudio = true,
                message = message,
            )
        }
    }

    private fun parseJsonObject(raw: String): JsonObject? = runCatching {
        JsonParser.parseString(raw).takeIf { it.isJsonObject }?.asJsonObject
    }.getOrNull()

    private fun extractApiError(root: JsonObject): String? {
        val error = root.get("error")
        val message = when {
            error == null -> null
            error.isJsonObject -> error.asJsonObject.let { errorObject ->
                errorObject.optString("message")
                    ?: errorObject.optString("type")
                    ?: errorObject.optString("code")
            }
            error.isJsonPrimitive -> error.asString
            else -> null
        }
        return (message ?: root.optString("message"))?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.optJsonObject(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.optJsonArray(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.optString(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString
}

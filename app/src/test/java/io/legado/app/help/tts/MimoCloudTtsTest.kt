package io.legado.app.help.tts

import com.google.gson.JsonParser
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.rule.RowUi
import io.legado.app.service.buildHttpTtsCacheFileName
import io.legado.app.service.httpTtsCacheIdentity
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread

class MimoCloudTtsTest {

    @Test
    fun `config parses defaults choices custom voices style temperature and user agent`() {
        val defaults = MimoCloudTts.parseConfig(emptyMap())
        assertEquals("", defaults.apiKey)
        assertEquals("", defaults.configuredBaseUrl)
        assertEquals(MimoCloudTts.MODEL_PRESET, defaults.model)
        assertEquals(MimoCloudTts.DEFAULT_VOICE_ID, defaults.voice)
        assertEquals("", defaults.style)
        assertEquals("", defaults.instructions)
        assertEquals(MimoCloudTts.DEFAULT_TEMPERATURE, defaults.temperature, 0f)
        assertEquals(MimoCloudTts.DEFAULT_USER_AGENT, defaults.userAgent)

        val endpoint = MimoCloudTts.parseConfig(
            mapOf(
                MimoCloudTts.KEY_ENDPOINT to "Token Plan（欧洲）",
                MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_CLONE,
                MimoCloudTts.KEY_CUSTOM_VOICE to " clone-voice ",
                MimoCloudTts.KEY_TEMPERATURE to "9",
                MimoCloudTts.KEY_USER_AGENT to " ",
            )
        )
        assertEquals("https://token-plan-ams.xiaomimimo.com", endpoint.configuredBaseUrl)
        assertEquals(MimoCloudTts.MODEL_CLONE, endpoint.model)
        assertEquals("clone-voice", endpoint.voice)
        assertEquals(1.5f, endpoint.temperature, 0f)
        assertEquals(MimoCloudTts.DEFAULT_USER_AGENT, endpoint.userAgent)

        val custom = MimoCloudTts.parseConfig(
            mapOf(
                MimoCloudTts.KEY_API_KEY to "  sk-test-key  ",
                MimoCloudTts.KEY_ENDPOINT to "无效选项",
                MimoCloudTts.KEY_CUSTOM_ENDPOINT to " https://proxy.example.com/v1 ",
                MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_DESIGN,
                MimoCloudTts.KEY_VOICE to "冰糖",
                MimoCloudTts.KEY_CUSTOM_VOICE to " 温柔女声 ",
                MimoCloudTts.KEY_STYLE to "无风格",
                MimoCloudTts.KEY_INSTRUCTIONS to " 自然 ",
                MimoCloudTts.KEY_TEMPERATURE to "not-a-number",
                MimoCloudTts.KEY_USER_AGENT to " custom-agent ",
            )
        )
        assertEquals("sk-test-key", custom.apiKey)
        assertEquals("https://proxy.example.com/v1", custom.configuredBaseUrl)
        assertEquals(MimoCloudTts.MODEL_DESIGN, custom.model)
        assertEquals("温柔女声", custom.voice)
        assertEquals("", custom.style)
        assertEquals("自然", custom.instructions)
        assertEquals(MimoCloudTts.DEFAULT_TEMPERATURE, custom.temperature, 0f)
        assertEquals("custom-agent", custom.userAgent)

        val legacyEndpoint = MimoCloudTts.parseConfig(
            mapOf(
                MimoCloudTts.KEY_ENDPOINT to "metered",
                MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_PRESET,
                MimoCloudTts.KEY_VOICE to "茉莉",
                MimoCloudTts.KEY_STYLE to "无",
            )
        )
        assertEquals("https://api.xiaomimimo.com", legacyEndpoint.configuredBaseUrl)
        assertEquals("茉莉", legacyEndpoint.voice)
        assertEquals("", legacyEndpoint.style)
    }

    @Test
    fun `built in http tts asset contains valid mimo engine with static login ui defaults`() {
        val asset = listOf(
            File("src/main/assets/defaultData/httpTTS.json"),
            File("app/src/main/assets/defaultData/httpTTS.json"),
        ).first { it.isFile }

        val engines = HttpTTS.fromJsonArray(asset.readText()).getOrThrow()
        val mimo = engines.single { it.id == MimoCloudTts.BUILTIN_ID }
        assertEquals("Xiaomi MiMo 云TTS", mimo.name)
        assertEquals("https://api.xiaomimimo.com/v1/chat/completions", mimo.url)
        assertEquals("audio/.*", mimo.contentType)
        assertTrue(MimoCloudTts.isMimoTts(mimo))
        assertFalse(MimoCloudTts.isMimoTts(HttpTTS(id = 1L)))
        assertTrue(mimo.hasLoginForm())
        assertNotNull(mimo.getLoginJs())

        val rows = GSON.fromJsonArray<RowUi>(mimo.loginUi.orEmpty()).getOrThrow()
        assertEquals(100, mimo.pauseDuration)
        assertEquals(1798190405972L, mimo.lastUpdateTime)
        assertEquals("", mimo.header)
        assertEquals("", mimo.jsLib)
        assertEquals("", mimo.loginCheckJs)
        assertEquals("function login() {}", mimo.loginUrl)

        val expectedNames = listOf(
            "apiKey",
            "model",
            "voice",
            "style",
            "customVoice",
            "instructions",
            "temperature",
            "userAgent",
        )
        assertEquals(expectedNames, rows.map { it.name })
        assertEquals(
            mapOf(
                "apiKey" to "'API Key'",
                "model" to "'朗读模型'",
                "voice" to "'内置音色（仅默认模型生效）'",
                "style" to "'风格'",
                "customVoice" to "'自定义描述/音色（voicedesign 必填）'",
                "instructions" to "'朗读要求'",
                "temperature" to "'温度（0-1.5）'",
                "userAgent" to "'User-Agent（可选）'",
            ),
            rows.associate { it.name to it.viewName.orEmpty() },
        )
        rows.forEach { row ->
            val viewName = row.viewName.orEmpty()
            assertTrue("viewName must be single quoted: $viewName", viewName.startsWith("'") && viewName.endsWith("'"))
            assertTrue("viewName must have text: $viewName", viewName.length >= 3)
        }
        assertEquals("password", rows.first { it.name == "apiKey" }.type)
        assertEquals(
            MimoCloudTts.MODELS,
            rows.first { it.name == "model" }.chars?.toList(),
        )
        assertEquals(
            MimoCloudTts.VOICES,
            rows.first { it.name == "voice" }.chars?.toList(),
        )
        assertEquals(
            listOf("无风格") + MimoCloudTts.STYLES,
            rows.first { it.name == "style" }.chars?.toList(),
        )

        val defaults = rows.associate { it.name to (it.default ?: "") }
        val config = MimoCloudTts.parseConfig(defaults)
        assertEquals("", config.configuredBaseUrl)
        assertEquals(MimoCloudTts.MODEL_PRESET, config.model)
        assertEquals(MimoCloudTts.DEFAULT_VOICE_ID, config.voice)
        assertEquals("", config.style)
        assertEquals("", config.instructions)
        assertEquals(MimoCloudTts.DEFAULT_TEMPERATURE, config.temperature, 0f)
        assertEquals(MimoCloudTts.DEFAULT_USER_AGENT, config.userAgent)
    }

    @Test
    fun `endpoint resolution routes keys rewrites official hosts preserves proxies and validates urls`() {
        val tpKey = "tp-fake-tokenplan-0001"
        val ttpKey = "ttp-fake-tokenplan-0002"
        val skKey = "sk-fake-payg-0003"

        assertEquals(
            "https://token-plan-cn.xiaomimimo.com/v1",
            MimoCloudTts.resolveEndpoint(tpKey, onNotice = {}).baseUrl,
        )
        assertEquals(
            "https://token-plan-cn.xiaomimimo.com/v1",
            MimoCloudTts.resolveEndpoint(ttpKey, onNotice = {}).baseUrl,
        )
        assertEquals(
            "https://api.xiaomimimo.com/v1",
            MimoCloudTts.resolveEndpoint(skKey, onNotice = {}).baseUrl,
        )
        assertEquals(
            "https://api.xiaomimimo.com/v1",
            MimoCloudTts.resolveEndpoint("custom-key", onNotice = {}).baseUrl,
        )

        val tpNotices = mutableListOf<String>()
        val rewritten = MimoCloudTts.resolveEndpoint(
            apiKey = tpKey,
            configuredBaseUrl = "https://api.xiaomimimo.com/v1/",
            onNotice = tpNotices::add,
        )
        assertNull(rewritten.invalidUrlError)
        assertEquals("https://token-plan-cn.xiaomimimo.com/v1", rewritten.baseUrl)
        assertEquals(1, tpNotices.size)
        assertFalse(tpNotices.single().contains(tpKey))

        val preserved = MimoCloudTts.resolveEndpoint(
            apiKey = tpKey,
            configuredBaseUrl = "https://api.xiaomimimo.com:8443/custom?x=1#frag",
            onNotice = {},
        )
        assertNull(preserved.invalidUrlError)
        assertEquals("https://token-plan-cn.xiaomimimo.com:8443/custom?x=1#frag", preserved.baseUrl)
        assertEquals(
            "https://token-plan-cn.xiaomimimo.com:8443/custom/chat/completions?x=1#frag",
            preserved.chatCompletionsUrl,
        )

        val skRewritten = MimoCloudTts.resolveEndpoint(
            apiKey = skKey,
            configuredBaseUrl = "https://token-plan-cn.xiaomimimo.com/v1",
            onNotice = {},
        )
        assertEquals("https://api.xiaomimimo.com/v1", skRewritten.baseUrl)

        val normalized = MimoCloudTts.resolveEndpoint(
            apiKey = tpKey,
            configuredBaseUrl = "https://token-plan-cn.xiaomimimo.com/v1/chat/completions/",
            onNotice = {},
        )
        assertEquals("https://token-plan-cn.xiaomimimo.com/v1", normalized.baseUrl)
        assertEquals(
            "https://token-plan-cn.xiaomimimo.com/v1/chat/completions",
            normalized.chatCompletionsUrl,
        )

        val rootNoPath = MimoCloudTts.resolveEndpoint(
            apiKey = skKey,
            configuredBaseUrl = "https://proxy.example.com/",
            onNotice = {},
        )
        assertEquals("https://proxy.example.com/v1", rootNoPath.baseUrl)
        assertEquals("https://proxy.example.com/v1/chat/completions", rootNoPath.chatCompletionsUrl)

        val customPath = MimoCloudTts.resolveEndpoint(
            apiKey = tpKey,
            configuredBaseUrl = "https://proxy.example.com/api.xiaomimimo.com/v1/",
            onNotice = {},
        )
        assertEquals("https://proxy.example.com/api.xiaomimimo.com/v1", customPath.baseUrl)
        assertEquals(
            "https://proxy.example.com/api.xiaomimimo.com/v1/chat/completions",
            customPath.chatCompletionsUrl,
        )

        val arbitraryPath = MimoCloudTts.resolveEndpoint(
            apiKey = tpKey,
            configuredBaseUrl = "https://proxy.example.com/gateway",
            onNotice = {},
        )
        assertEquals("https://proxy.example.com/gateway", arbitraryPath.baseUrl)
        assertEquals(
            "https://proxy.example.com/gateway/chat/completions",
            arbitraryPath.chatCompletionsUrl,
        )

        val loopbackNotices = mutableListOf<String>()
        for (url in listOf("http://127.0.0.1:8080/v1/", "http://localhost:8080/v1", "http://[::1]:8080/v1")) {
            val resolved = MimoCloudTts.resolveEndpoint(tpKey, url, onNotice = loopbackNotices::add)
            assertNull("Loopback URL should be accepted: $url", resolved.invalidUrlError)
        }
        assertTrue("Loopback HTTP should not emit plaintext warning", loopbackNotices.isEmpty())

        val lanNotices = mutableListOf<String>()
        val lan = MimoCloudTts.resolveEndpoint(
            apiKey = skKey,
            configuredBaseUrl = "http://192.168.1.50:8080/v1/",
            onNotice = lanNotices::add,
        )
        assertNull(lan.invalidUrlError)
        assertEquals("http://192.168.1.50:8080/v1", lan.baseUrl)
        assertEquals(1, lanNotices.size)
        assertTrue(lanNotices.single().contains("192.168.1.50"))
        assertFalse(lanNotices.single().contains(skKey))

        for (badUrl in listOf("ftp://example.com/v1", "file:///etc/passwd", "https://", "not-a-url")) {
            val bad = MimoCloudTts.resolveEndpoint(skKey, badUrl, onNotice = {})
            assertNotNull("Expected invalid URL to fail: $badUrl", bad.invalidUrlError)
        }
    }

    @Test
    fun `request body follows preset dialect inline style and voice design rules`() {
        val base = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "冰糖",
            style = "开心",
            instructions = "轻快自然",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )

        val preset = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(base, "你好世界", MimoCloudTts.STREAM_AUDIO_FORMAT)
        ).asJsonObject
        assertEquals(MimoCloudTts.MODEL_PRESET, preset.get("model").asString)
        assertTrue(preset.get("stream").asBoolean)
        assertEquals(0.6f, preset.get("temperature").asFloat, 0f)
        assertEquals(
            MimoCloudTts.STREAM_AUDIO_FORMAT,
            preset.getAsJsonObject("audio").get("format").asString,
        )
        assertEquals("冰糖", preset.getAsJsonObject("audio").get("voice").asString)
        val presetMessages = preset.getAsJsonArray("messages")
        assertEquals(2, presetMessages.size())
        assertEquals("user", presetMessages.get(0).asJsonObject.get("role").asString)
        val presetUserContent = presetMessages.get(0).asJsonObject.get("content").asString
        assertTrue(presetUserContent.contains("不是要朗读的正文"))
        assertTrue(presetUserContent.contains("不要朗读、复述或提及这些要求"))
        assertTrue(presetUserContent.contains("\n轻快自然"))
        assertTrue(presetUserContent.endsWith("不要朗读、复述或提及以上任何内容。）"))
        assertEquals("assistant", presetMessages.get(1).asJsonObject.get("role").asString)
        assertEquals("(开心)你好世界", presetMessages.get(1).asJsonObject.get("content").asString)
        assertFalse(presetMessages.get(1).asJsonObject.get("content").asString.contains("轻快自然"))

        val alreadyStyled = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(base, "(开心)你好世界", "wav")
        ).asJsonObject
        assertEquals(
            "(开心)你好世界",
            alreadyStyled.getAsJsonArray("messages").get(1).asJsonObject.get("content").asString,
        )
        assertEquals("wav", alreadyStyled.getAsJsonObject("audio").get("format").asString)

        val dialect = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(base.copy(style = "粤语", instructions = ""), "你好", "mp3")
        ).asJsonObject
        assertEquals("", dialect.getAsJsonArray("messages").get(0).asJsonObject.get("content").asString)
        assertEquals("(粤语)你好", dialect.getAsJsonArray("messages").get(1).asJsonObject.get("content").asString)

        val normalStyle = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(base.copy(style = "温柔", instructions = ""), "你好", "mp3")
        ).asJsonObject
        val normalUserContent = normalStyle.getAsJsonArray("messages").get(0).asJsonObject.get("content").asString
        assertTrue(normalUserContent.contains("不是要朗读的正文"))
        assertTrue(normalUserContent.contains("\n温柔"))
        assertTrue(normalUserContent.endsWith("不要朗读、复述或提及以上任何内容。）"))
        assertEquals("你好", normalStyle.getAsJsonArray("messages").get(1).asJsonObject.get("content").asString)

        val design = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(
                base.copy(
                    model = MimoCloudTts.MODEL_DESIGN,
                    voice = "温柔女声",
                    style = "开心",
                    instructions = "自然",
                ),
                "你好世界",
                "mp3",
            )
        ).asJsonObject
        assertEquals(MimoCloudTts.MODEL_DESIGN, design.get("model").asString)
        assertNull(design.getAsJsonObject("audio").get("voice"))
        assertEquals("mp3", design.getAsJsonObject("audio").get("format").asString)
        val designUserContent = design.getAsJsonArray("messages").get(0).asJsonObject.get("content").asString
        assertTrue(designUserContent.contains("不是要朗读的正文"))
        assertTrue(designUserContent.contains("\n温柔女声。自然。开心"))
        assertTrue(designUserContent.endsWith("不要朗读、复述或提及以上任何内容。）"))
        assertEquals(
            "你好世界",
            design.getAsJsonArray("messages").get(1).asJsonObject.get("content").asString,
        )

        val clone = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(
                base.copy(model = MimoCloudTts.MODEL_CLONE, voice = "clone-id"),
                "克隆",
                "mp3",
            )
        ).asJsonObject
        assertEquals("clone-id", clone.getAsJsonObject("audio").get("voice").asString)
        assertEquals(MimoCloudTts.MODEL_CLONE, clone.get("model").asString)
    }

    @Test
    fun `structured reading requirements stay in non spoken user control message`() {
        val instructions = """
            朗读节奏：
            采用新说书人平稳的中快语速，整体比普通有声书旁白稍快。
            表演要求：
            保持传统玄幻评书的讲述气势，语气刚劲、沉稳、有感染力。
        """.trimIndent()
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "白桦",
            style = "平静",
            instructions = instructions,
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )

        val body = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(config, "第三十八回 为尼特罗所做的准备。", MimoCloudTts.STREAM_AUDIO_FORMAT)
        ).asJsonObject
        val messages = body.getAsJsonArray("messages")
        val user = messages.get(0).asJsonObject
        val assistant = messages.get(1).asJsonObject
        assertEquals("user", user.get("role").asString)
        assertEquals("assistant", assistant.get("role").asString)
        val userContent = user.get("content").asString
        assertTrue(userContent.startsWith("以下内容只是控制朗读语气与节奏的演播要求，不是要朗读的正文。"))
        assertTrue(userContent.contains("不要朗读、复述或提及这些要求"))
        assertTrue(userContent.contains(instructions))
        assertTrue(userContent.endsWith("不要朗读、复述或提及以上任何内容。）"))
        assertEquals("(平静)第三十八回 为尼特罗所做的准备。", assistant.get("content").asString)
        val assistantContent = assistant.get("content").asString
        assertFalse(assistantContent.contains("朗读节奏"))
        assertFalse(assistantContent.contains("表演要求"))
        assertFalse(assistantContent.contains("新说书人"))
    }

    @Test
    fun `suspicious control leak retries once without user control instructions`() = runBlocking {
        val longInstructions = """
            朗读节奏：
            采用新说书人平稳的中快语速，整体比普通有声书旁白稍快。节奏明快、连贯、紧凑。
            表演要求：
            保持传统玄幻评书的讲述气势，语气刚劲、沉稳、有感染力。不要温柔舒缓，不要刻意嘶吼。
        """.trimIndent()
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "白桦",
            style = "平静",
            instructions = longInstructions,
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val longPcm = ByteArray(24_000 * 2 * 10)
        val shortPcm = byteArrayOf(1, 2, 3, 4)
        val expected = pcm16MonoToWav(shortPcm, 24_000)
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                bodies += request.bodyText()
                if (bodies.size == 1) {
                    sseResponse(request, listOf(longPcm))
                } else {
                    sseResponse(request, listOf(shortPcm))
                }
            }
            .build()

        val audio = MimoCloudTts.synthesize(
            config = config,
            text = "清晨的山风穿过石阶。",
            speed = 1f,
            clientProvider = { client },
            attemptTimeoutMs = 2_000L,
            maxRetries = 0,
        )
        assertArrayEquals(expected, audio)
        assertEquals(2, bodies.size)
        val first = JsonParser.parseString(bodies[0]).asJsonObject
        val firstUser = first.getAsJsonArray("messages").get(0)
            .asJsonObject.get("content").asString
        assertTrue(firstUser.contains(longInstructions))
        val second = JsonParser.parseString(bodies[1]).asJsonObject
        val secondMessages = second.getAsJsonArray("messages")
        val secondUser = secondMessages.get(0).asJsonObject.get("content").asString
        assertEquals("", secondUser)
        assertEquals(
            "(平静)清晨的山风穿过石阶。",
            secondMessages.get(1).asJsonObject.get("content").asString,
        )
        assertFalse(second.toString().contains("朗读节奏"))
        assertFalse(second.toString().contains("表演要求"))
    }

    @Test
    fun `control leak guard checks wav duration and only applies when control text exists`() {
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "白桦",
            style = "平静",
            instructions = "朗读节奏：中快语速，新说书人评书语气，刚劲沉稳。",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val normalWav = pcm16MonoToWav(ByteArray(24_000 * 2 * 2), 24_000)
        val leakedWav = pcm16MonoToWav(ByteArray(24_000 * 2 * 10), 24_000)
        assertEquals(2.0, MimoCloudTts.wavDurationSeconds(normalWav)!!, 0.01)
        assertEquals(10.0, MimoCloudTts.wavDurationSeconds(leakedWav)!!, 0.01)
        assertFalse(MimoCloudTts.isLikelyControlLeak(normalWav, "清晨的山风穿过石阶。", config))
        assertTrue(MimoCloudTts.isLikelyControlLeak(leakedWav, "清晨的山风穿过石阶。", config))
        assertFalse(
            MimoCloudTts.isLikelyControlLeak(
                leakedWav,
                "清晨的山风穿过石阶。",
                config.copy(instructions = ""),
            )
        )
    }

    @Test
    fun `switching models selects only the parameters valid for the active model`() {
        val selectedVoice = "茉莉"
        val designDescription = "温柔治愈女声"
        val cloneSample = "data:audio/mpeg;base64," +
            Base64.getEncoder().encodeToString(byteArrayOf(0x49, 0x44, 0x33, 0x01))
        val otherCloneSample = "data:audio/wav;base64," +
            Base64.getEncoder().encodeToString(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x01))
        assertTrue(MimoCloudTts.isVoiceCloneSample(cloneSample))
        assertTrue(MimoCloudTts.isVoiceCloneSample(otherCloneSample))
        assertFalse(MimoCloudTts.isVoiceCloneSample(designDescription))
        assertFalse(MimoCloudTts.isVoiceCloneSample("data:audio/ogg;base64,AAAA"))
        assertFalse(
            MimoCloudTts.isVoiceCloneSample(
                "data:audio/mpeg;base64," + "A".repeat(MimoCloudTts.MAX_VOICE_CLONE_SAMPLE_CHARS)
            )
        )

        val loginInfo = mutableMapOf(
            MimoCloudTts.KEY_API_KEY to "tp-fake-key",
            MimoCloudTts.KEY_VOICE to selectedVoice,
            MimoCloudTts.KEY_STYLE to "开心",
            MimoCloudTts.KEY_CUSTOM_VOICE to designDescription,
            MimoCloudTts.KEY_VOICE_SAMPLE to cloneSample,
        )

        loginInfo[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_DESIGN
        val designConfig = MimoCloudTts.parseConfig(loginInfo)
        assertEquals(designDescription, designConfig.voice)
        val design = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(designConfig, "设计音色", "mp3")
        ).asJsonObject
        assertNull(design.getAsJsonObject("audio").get("voice"))
        val switchedDesignUserContent = design.getAsJsonArray("messages").get(0).asJsonObject.get("content").asString
        assertTrue(switchedDesignUserContent.contains("不是要朗读的正文"))
        assertTrue(switchedDesignUserContent.contains("$designDescription。开心"))
        assertTrue(switchedDesignUserContent.endsWith("不要朗读、复述或提及以上任何内容。）"))
        assertFalse(design.toString().contains(cloneSample))

        loginInfo[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_PRESET
        val presetConfig = MimoCloudTts.parseConfig(loginInfo)
        assertEquals(selectedVoice, presetConfig.voice)
        val preset = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(presetConfig, "切回默认", "mp3")
        ).asJsonObject
        assertEquals(selectedVoice, preset.getAsJsonObject("audio").get("voice").asString)
        assertFalse(preset.toString().contains(designDescription))
        assertFalse(preset.toString().contains("data:audio"))

        loginInfo[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_CLONE
        val cloneConfig = MimoCloudTts.parseConfig(loginInfo)
        assertEquals(cloneSample, cloneConfig.voice)
        val clone = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(cloneConfig, "克隆", "mp3")
        ).asJsonObject
        assertEquals(cloneSample, clone.getAsJsonObject("audio").get("voice").asString)
        assertFalse(clone.toString().contains(designDescription))

        loginInfo[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_PRESET
        val presetAfterClone = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(MimoCloudTts.parseConfig(loginInfo), "再切回默认", "mp3")
        ).asJsonObject
        assertEquals(selectedVoice, presetAfterClone.getAsJsonObject("audio").get("voice").asString)
        assertFalse(presetAfterClone.toString().contains("data:audio"))

        loginInfo[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_DESIGN
        val designAfterClone = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(MimoCloudTts.parseConfig(loginInfo), "再切回设计", "mp3")
        ).asJsonObject
        assertNull(designAfterClone.getAsJsonObject("audio").get("voice"))
        assertFalse(designAfterClone.toString().contains("data:audio"))

        val legacyCloneInfo = mapOf(
            MimoCloudTts.KEY_API_KEY to "tp-fake-key",
            MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_CLONE,
            MimoCloudTts.KEY_CUSTOM_VOICE to cloneSample,
        )
        assertEquals(cloneSample, MimoCloudTts.parseConfig(legacyCloneInfo).voice)

        val staleCloneInfo = mapOf(
            MimoCloudTts.KEY_API_KEY to "tp-fake-key",
            MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_CLONE,
            MimoCloudTts.KEY_CUSTOM_VOICE to designDescription,
        )
        val staleCloneConfig = MimoCloudTts.parseConfig(staleCloneInfo)
        assertFalse(MimoCloudTts.isVoiceCloneSample(staleCloneConfig.voice))
        try {
            runBlocking {
                MimoCloudTts.synthesize(
                    staleCloneConfig,
                    "切换模型残留描述",
                    1f,
                    clientProvider = { error("Network must not be called") },
                )
            }
            fail("Expected stale voicedesign text to be rejected for voiceclone")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("音频样本"))
        }
    }

    @Test
    fun `config uses stored voiceclone file reference and isolates it from voicedesign fields`() {
        val info = mutableMapOf(
            MimoCloudTts.KEY_API_KEY to "tp-fake-key",
            MimoCloudTts.KEY_MODEL to MimoCloudTts.MODEL_CLONE,
            MimoCloudTts.KEY_VOICE to "茉莉",
            MimoCloudTts.KEY_CUSTOM_VOICE to "温柔治愈女声",
            MimoCloudTts.KEY_VOICE_SAMPLE_FILE to "voice_sample_-101.txt",
            MimoCloudTts.KEY_VOICE_SAMPLE_NAME to "voice.mp3",
            MimoCloudTts.KEY_VOICE_SAMPLE_SIZE to "128",
            MimoCloudTts.KEY_VOICE_SAMPLE_HASH to "hash-a",
        )
        val clone = MimoCloudTts.parseConfig(info)
        assertEquals("voice_sample_-101.txt", clone.voice)
        assertEquals("voice_sample_-101.txt", clone.voiceSampleFile)
        assertEquals("hash-a", clone.voiceSampleHash)
        val cloneIdentity = MimoCloudTts.cacheIdentity(clone)
        assertFalse(cloneIdentity.contains("voice_sample"))
        assertNotEquals(cloneIdentity, MimoCloudTts.cacheIdentity(clone.copy(voiceSampleHash = "hash-b")))

        info[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_DESIGN
        val design = MimoCloudTts.parseConfig(info)
        assertEquals("温柔治愈女声", design.voice)
        assertEquals("", design.voiceSampleFile)
        assertEquals("", design.voiceSampleHash)

        info[MimoCloudTts.KEY_MODEL] = MimoCloudTts.MODEL_PRESET
        val preset = MimoCloudTts.parseConfig(info)
        assertEquals("茉莉", preset.voice)
        assertEquals("", preset.voiceSampleFile)
        assertEquals("", preset.voiceSampleHash)
    }

    @Test
    fun `voice clone sample encoder accepts mp3 and wav and rejects unrelated files`() {
        val mp3Bytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02)
        val mp3Uri = MimoCloudTts.encodeVoiceCloneSample(mp3Bytes, "voice.mp3", "audio/mpeg")
        assertTrue(mp3Uri.startsWith("data:audio/mpeg;base64,"))
        assertTrue(MimoCloudTts.isVoiceCloneSample(mp3Uri))
        assertArrayEquals(
            mp3Bytes,
            Base64.getDecoder().decode(mp3Uri.substringAfter("base64,")),
        )
        assertEquals(1, MimoCloudTts.voiceCloneSampleSizeKb(mp3Uri))

        val wavBytes = ByteArray(44).also {
            "RIFF".toByteArray().copyInto(it, 0)
            "WAVE".toByteArray().copyInto(it, 8)
        }
        val wavUri = MimoCloudTts.encodeVoiceCloneSample(wavBytes, "voice.wav", "audio/wav")
        assertTrue(wavUri.startsWith("data:audio/wav;base64,"))
        assertTrue(MimoCloudTts.isVoiceCloneSample(wavUri))

        val frameSyncMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64)
        assertTrue(
            MimoCloudTts.encodeVoiceCloneSample(frameSyncMp3, "voice.bin", null)
                .startsWith("data:audio/mpeg;base64,")
        )

        listOf(
            byteArrayOf(0x4F, 0x67, 0x67, 0x53) to "voice.ogg",
            "not audio".toByteArray() to "voice.mp3",
            byteArrayOf() to "voice.mp3",
        ).forEach { (bytes, name) ->
            try {
                MimoCloudTts.encodeVoiceCloneSample(bytes, name, "audio/mpeg")
                fail("Expected invalid voice clone sample rejection: $name")
            } catch (e: MimoTtsException) {
                assertFalse(e.retryable)
            }
        }

        val tooLarge = ByteArray(MimoCloudTts.MAX_VOICE_CLONE_SAMPLE_CHARS + 1).also {
            "ID3".toByteArray().copyInto(it, 0)
        }
        try {
            MimoCloudTts.encodeVoiceCloneSample(tooLarge, "large.mp3", "audio/mpeg")
            fail("Expected oversized voice clone sample rejection")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("过大") || e.message.orEmpty().contains("10 MB"))
        }
    }

    @Test
    fun `base64 decoder accepts padding whitespace and url safe variants`() {
        val payloadOnePad = byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xFE.toByte(), 0x3F, 0xFF.toByte())
        val payloadTwoPad = byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xBE.toByte(), 0xFE.toByte())
        val unpaddedStd1 = Base64.getEncoder().withoutPadding().encodeToString(payloadOnePad)
        val unpaddedStd2 = Base64.getEncoder().withoutPadding().encodeToString(payloadTwoPad)
        val unpaddedUrlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadOnePad)
        assertTrue('-' in unpaddedUrlSafe || '_' in unpaddedUrlSafe)

        assertArrayEquals(payloadOnePad, MimoCloudTts.decodeBase64(unpaddedStd1))
        assertArrayEquals(payloadTwoPad, MimoCloudTts.decodeBase64(unpaddedStd2))
        assertArrayEquals(payloadOnePad, MimoCloudTts.decodeBase64(unpaddedUrlSafe))
        assertArrayEquals(
            payloadOnePad,
            MimoCloudTts.decodeBase64(unpaddedStd1.chunked(3).joinToString("\r\n ")),
        )
        assertNull(MimoCloudTts.decodeBase64("   "))
        assertNull(MimoCloudTts.decodeBase64("!"))
    }

    @Test
    fun `non streaming json returns mp3 wraps pcm16 and preserves existing wav`() {
        val mp3Bytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02)
        val encoded = Base64.getEncoder().encodeToString(mp3Bytes)
        val parsedMp3 = MimoCloudTts.parseNonStreamingJson(
            """{"choices":[{"message":{"audio":{"data":"$encoded","format":"mp3"}}}]}"""
        )
        assertArrayEquals(mp3Bytes, parsedMp3)

        val pcm = byteArrayOf(1, 2, 3, 4, 5, 6)
        val encodedPcm = Base64.getEncoder().encodeToString(pcm)
        val wav = MimoCloudTts.parseNonStreamingJson(
            """{"choices":[{"message":{"audio":{"data":"$encodedPcm","format":"pcm16"}}}]}"""
        )
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(24_000, littleEndianInt(wav, 24))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))

        val preservedWav = MimoCloudTts.parseNonStreamingJson(
            """{"choices":[{"message":{"audio":{"data":"${Base64.getEncoder().encodeToString(wav)}"}}}]}"""
        )
        assertArrayEquals(wav, preservedWav)

        try {
            MimoCloudTts.parseNonStreamingJson(
                """{"error":{"message":"Invalid Bearer tp-fake-secret-1234"}}"""
            )
            fail("Expected missing audio error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.message.orEmpty().contains("请求失败"))
            assertTrue(e.message.orEmpty().contains("Invalid Bearer"))
            assertFalse(e.message.orEmpty().contains("tp-fake-secret-1234"))
        }

        try {
            MimoCloudTts.parseNonStreamingJson(
                """{"choices":[{"message":{"content":"该内容无法朗读"},"finish_reason":"content_filter"}]}"""
            )
            fail("Expected missing audio error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.contentFilter)
            assertTrue(e.message.orEmpty().contains("该内容无法朗读"))
            assertTrue(e.message.orEmpty().contains("finish_reason=content_filter"))
        }

        try {
            MimoCloudTts.parseNonStreamingJson("""{"choices":[]}""")
            fail("Expected missing audio error")
        } catch (e: MimoTtsException) {
            assertEquals("MiMo TTS 没有返回音频数据", e.message)
            assertTrue(e.retryable)
            assertTrue(e.emptyAudio)
        }
    }

    @Test
    fun `sse fallback aligns pcm chunks and preserves mp3 chunks`() {
        val aligner = Pcm16ByteAligner()
        assertArrayEquals(byteArrayOf(1, 2), aligner.align(byteArrayOf(1, 2, 3)))
        assertTrue(aligner.hasCarry())
        assertArrayEquals(byteArrayOf(3, 4), aligner.align(byteArrayOf(4)))
        assertFalse(aligner.hasCarry())
        assertArrayEquals(ByteArray(0), aligner.align(byteArrayOf(5)))
        assertTrue(aligner.hasCarry())
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), aligner.align(byteArrayOf(6, 7, 8)))
        assertFalse(aligner.hasCarry())

        val chunk1 = Base64.getEncoder().encodeToString(byteArrayOf(0x01, 0x02, 0x03))
        val chunk2 = Base64.getEncoder().encodeToString(byteArrayOf(0x04, 0x05, 0x06))
        val lines = listOf(
            ": keep-alive",
            "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"audio\":null}}]}",
            "",
            "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$chunk1\"}}}]}",
            "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$chunk2\"}}}]}",
            "data: [DONE]",
        ).iterator()
        val pcmWav = MimoCloudTts.parseSseAudio(
            nextLine = { if (lines.hasNext()) lines.next() else null },
        )
        assertEquals(44 + 6, pcmWav.size)
        assertEquals("RIFF", String(pcmWav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(pcmWav, 8, 4, Charsets.US_ASCII))
        assertEquals(24_000, littleEndianInt(pcmWav, 24))
        assertArrayEquals(
            byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06),
            pcmWav.copyOfRange(44, pcmWav.size),
        )

        val mp3Bytes = byteArrayOf(0x49, 0x44, 0x33, 0x03)
        val mp3Chunk = Base64.getEncoder().encodeToString(mp3Bytes)
        val mp3Lines = listOf(
            "data: {\"choices\":[{\"message\":{\"audio\":{\"data\":\"$mp3Chunk\",\"format\":\"mp3\"}}}]}",
            "data: [DONE]",
        ).iterator()
        val mp3 = MimoCloudTts.parseSseAudio(
            nextLine = { if (mp3Lines.hasNext()) mp3Lines.next() else null },
        )
        assertArrayEquals(mp3Bytes, mp3)

        val request = Request.Builder().url("https://proxy.example.com/v1/chat/completions").build()
        val response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "text/event-stream")
            .body(
                (
                    "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$chunk1\"}}}]}\n" +
                        "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$chunk2\"}}}]}\n" +
                        "data: [DONE]\n"
                    ).toResponseBody("text/event-stream".toMediaType())
            )
            .build()
        assertArrayEquals(pcmWav, MimoCloudTts.parseResponse(response))

        try {
            MimoCloudTts.parseSseAudio(nextLine = { null })
            fail("Expected empty SSE error")
        } catch (e: MimoTtsException) {
            assertEquals("MiMo TTS 没有返回音频数据", e.message)
            assertTrue(e.retryable)
            assertTrue(e.emptyAudio)
        }
    }

    @Test
    fun `sse errors and non audio details are sanitized and classified`() {
        val errorLines = listOf(
            "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}",
            "data: {\"error\":{\"message\":\"upstream rejected Bearer tp-fake-secret-1234\"}}",
            "data: [DONE]",
        ).iterator()
        try {
            MimoCloudTts.parseSseAudio(nextLine = { if (errorLines.hasNext()) errorLines.next() else null })
            fail("Expected SSE error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.message.orEmpty().contains("请求失败"))
            assertTrue(e.message.orEmpty().contains("upstream rejected"))
            assertFalse(e.message.orEmpty().contains("tp-fake-secret-1234"))
        }

        val contentLines = listOf(
            "data: {\"choices\":[{\"delta\":{\"content\":\"无法朗读\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"该内容\"}}]}",
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",
            "data: [DONE]",
        ).iterator()
        try {
            MimoCloudTts.parseSseAudio(nextLine = { if (contentLines.hasNext()) contentLines.next() else null })
            fail("Expected missing audio error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.message.orEmpty().contains("无法朗读该内容"))
            assertTrue(e.message.orEmpty().contains("finish_reason=stop"))
        }

        val filterLines = listOf(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}",
            "data: [DONE]",
        ).iterator()
        try {
            MimoCloudTts.parseSseAudio(nextLine = { if (filterLines.hasNext()) filterLines.next() else null })
            fail("Expected missing audio error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.contentFilter)
            assertTrue(e.message.orEmpty().contains("finish_reason=content_filter"))
        }
    }

    @Test
    fun `retry after parser timeout scaling and network failure classification`() {
        val fixedNow = 1_700_000_000_000L
        val futureDate = DateTimeFormatter.RFC_1123_DATE_TIME
            .withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(fixedNow + 3_000L))
        val pastDate = DateTimeFormatter.RFC_1123_DATE_TIME
            .withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(fixedNow - 5_000L))
        assertEquals(2_000L, MimoCloudTts.parseRetryAfterDelayMs("2", 5_000L, fixedNow))
        assertEquals(500L, MimoCloudTts.parseRetryAfterDelayMs("0.5", 5_000L, fixedNow))
        assertEquals(5_000L, MimoCloudTts.parseRetryAfterDelayMs("120", 5_000L, fixedNow))
        assertEquals(3_000L, MimoCloudTts.parseRetryAfterDelayMs(futureDate, 5_000L, fixedNow))
        assertEquals(0L, MimoCloudTts.parseRetryAfterDelayMs(pastDate, 5_000L, fixedNow))
        assertNull(MimoCloudTts.parseRetryAfterDelayMs("not-a-number", 5_000L, fixedNow))
        assertNull(MimoCloudTts.parseRetryAfterDelayMs("-1", 5_000L, fixedNow))
        assertNull(MimoCloudTts.parseRetryAfterDelayMs(null, 5_000L, fixedNow))

        assertEquals(60_000L, MimoCloudTts.computeAttemptTimeoutMs(0))
        assertEquals(60_000L, MimoCloudTts.computeAttemptTimeoutMs(150))
        assertEquals(60_000L, MimoCloudTts.computeAttemptTimeoutMs(200))
        assertEquals(60_000L, MimoCloudTts.computeAttemptTimeoutMs(300))
        assertEquals(60_000L, MimoCloudTts.computeAttemptTimeoutMs(400))
        assertEquals(62_000L, MimoCloudTts.computeAttemptTimeoutMs(400, promptLength = 500))
        assertEquals(77_000L, MimoCloudTts.computeAttemptTimeoutMs(650))
        assertEquals(87_000L, MimoCloudTts.computeAttemptTimeoutMs(650, promptLength = 500))
        assertEquals(120_000L, MimoCloudTts.computeAttemptTimeoutMs(5_000))
        assertEquals(120_000L, MimoCloudTts.computeAttemptTimeoutMs(400, promptLength = 10_000))

        assertTrue(MimoCloudTts.isRetryableNetworkFailure(ConnectException("refused")))
        assertTrue(
            MimoCloudTts.isRetryableNetworkFailure(
                IOException("wrapper", ConnectException("refused"))
            )
        )
        assertFalse(MimoCloudTts.isRetryableNetworkFailure(SSLHandshakeException("bad cert")))
        assertFalse(MimoCloudTts.isRetryableNetworkFailure(UnknownHostException("missing.invalid")))
        assertFalse(MimoCloudTts.isRetryableNetworkFailure(SocketTimeoutException("read timed out")))
        assertTrue(MimoCloudTts.isRetryableHttpCode(429))
        assertTrue(MimoCloudTts.isRetryableHttpCode(503))
        assertFalse(MimoCloudTts.isRetryableHttpCode(400))
        assertFalse(MimoCloudTts.isRetryableHttpCode(401))
    }

    @Test
    fun `error sanitizer redacts secrets flattens whitespace and truncates`() {
        val raw = "Failed Authorization: Bearer tp-fake-bearer-1234, api-key: sk-fake-hdr-5678, " +
            "\"api_key\":\"rawSecretToken\", ttp-fake-token-9012\n\t   tail"
        val sanitized = sanitizeMimoError(raw, maxLen = 240)
        assertFalse(sanitized.contains("tp-fake-bearer-1234"))
        assertFalse(sanitized.contains("sk-fake-hdr-5678"))
        assertFalse(sanitized.contains("rawSecretToken"))
        assertFalse(sanitized.contains("ttp-fake-token-9012"))
        assertTrue(sanitized.contains("Bearer ***"))
        assertFalse(sanitized.contains('\n'))
        assertEquals(12, sanitizeMimoError("a".repeat(50), maxLen = 12).length)
        assertEquals("", sanitizeMimoError("   "))
    }

    @Test
    fun `cache identity tracks mimo fields and cache file name preserves legacy default`() {
        val base = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "冰糖",
            style = "开心",
            instructions = "自然",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val identity = MimoCloudTts.cacheIdentity(base)
        assertEquals(identity, MimoCloudTts.cacheIdentity(base.copy()))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(apiKey = "sk-other")))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(model = MimoCloudTts.MODEL_CLONE)))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(voice = "茉莉")))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(style = "悲伤")))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(instructions = "慢")))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(temperature = 0.8f)))
        assertNotEquals(identity, MimoCloudTts.cacheIdentity(base.copy(userAgent = "other")))
        assertNotEquals(
            identity,
            MimoCloudTts.cacheIdentity(base.copy(configuredBaseUrl = "https://proxy2.example.com/v1")),
        )
        val cloneIdentityA = MimoCloudTts.cacheIdentity(
            base.copy(model = MimoCloudTts.MODEL_CLONE, voice = "data:audio/mpeg;base64,QUFBQQ==")
        )
        val cloneIdentityB = MimoCloudTts.cacheIdentity(
            base.copy(model = MimoCloudTts.MODEL_CLONE, voice = "data:audio/mpeg;base64,QkJCQg==")
        )
        assertFalse(cloneIdentityA.contains("data:audio"))
        assertNotEquals(cloneIdentityA, cloneIdentityB)

        val legacy = buildHttpTtsCacheFileName(
            "chapter", "url", 10, "a", "b", "content",
        )
        assertEquals(
            legacy,
            buildHttpTtsCacheFileName("chapter", "url", 10, "a", "b", "content", ""),
        )
        assertNotEquals(
            legacy,
            buildHttpTtsCacheFileName("chapter", "url", 10, "a", "b", "content", identity),
        )
        assertNotEquals(
            buildHttpTtsCacheFileName("chapter", "url", 10, "a", "b", "content", identity),
            buildHttpTtsCacheFileName("chapter", "url", 10, "a", "b", "content", identity + "x"),
        )
        assertEquals("", httpTtsCacheIdentity(HttpTTS(id = 1L)))
        assertEquals("", httpTtsCacheIdentity(null))
    }

    @Test
    fun `request body turns neighbor context into safe tone cues without leaking speakable text`() {
        val base = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "冰糖",
            style = "开心",
            instructions = "轻快自然",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val previousRaw = "他愤怒地吼道：“真的吗？”"
        val nextRaw = "她开心地欢呼：“太好了！”"
        val context = MimoContext(previous = " $previousRaw ", next = " $nextRaw ")
        val body = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(base, "当前段落", "mp3", context)
        ).asJsonObject
        val messages = body.getAsJsonArray("messages")
        assertEquals(2, messages.size())
        val user = messages.get(0).asJsonObject
        val assistant = messages.get(1).asJsonObject
        assertEquals("user", user.get("role").asString)
        val userText = user.get("content").asString
        assertTrue(userText.contains("轻快自然"))
        assertTrue(userText.contains("偏愤怒严厉"))
        assertTrue(userText.contains("以疑问收尾"))
        assertTrue(userText.contains("偏轻快愉悦"))
        assertTrue(userText.contains("含感叹语气"))
        assertTrue(userText.contains("不要朗读本说明"))
        assertFalse(userText.contains(previousRaw))
        assertFalse(userText.contains(nextRaw))
        assertFalse(userText.contains("真的吗"))
        assertFalse(userText.contains("太好了"))
        assertFalse(body.toString().contains(previousRaw))
        assertFalse(body.toString().contains(nextRaw))
        assertEquals("assistant", assistant.get("role").asString)
        assertEquals("(开心)当前段落", assistant.get("content").asString)
        assertFalse(assistant.get("content").asString.contains(previousRaw))
        assertFalse(assistant.get("content").asString.contains(nextRaw))

        val onlyNext = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(
                base.copy(style = "", instructions = ""),
                "当前段落",
                "mp3",
                MimoContext(next = "UNIQUE_NEXT_CONTEXT"),
            )
        ).asJsonObject
        val onlyNextUser = onlyNext.getAsJsonArray("messages").get(0)
            .asJsonObject.get("content").asString
        assertFalse(onlyNextUser.contains("上一段"))
        assertFalse(onlyNextUser.contains("UNIQUE_NEXT_CONTEXT"))
        assertTrue(onlyNextUser.contains("下一段自然衔接"))

        val design = JsonParser.parseString(
            MimoCloudTts.buildRequestBody(
                base.copy(model = MimoCloudTts.MODEL_DESIGN, voice = "温柔女声"),
                "当前段落",
                "mp3",
                context,
            )
        ).asJsonObject
        val designMessages = design.getAsJsonArray("messages")
        val designUser = designMessages.get(0).asJsonObject.get("content").asString
        assertTrue(designUser.contains("温柔女声"))
        assertTrue(designUser.contains("偏愤怒严厉"))
        assertTrue(designUser.contains("偏轻快愉悦"))
        assertFalse(designUser.contains(previousRaw))
        assertFalse(designUser.contains(nextRaw))
        assertEquals("当前段落", designMessages.get(1).asJsonObject.get("content").asString)
    }

    @Test
    fun `cache identity includes neighbor context only when enabled and context is present`() {
        val base = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "冰糖",
            style = "开心",
            instructions = "自然",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val off = MimoCloudTts.cacheIdentity(base)
        assertTrue(off.startsWith("mimo-v5|"))
        assertEquals(off, MimoCloudTts.cacheIdentity(base, MimoContext.EMPTY))
        assertEquals(off, MimoCloudTts.cacheIdentity(base, MimoContext("  ", "\n")))
        val withPrevious = MimoCloudTts.cacheIdentity(base, MimoContext(previous = "上一段"))
        val withNext = MimoCloudTts.cacheIdentity(base, MimoContext(next = "下一段"))
        val withBoth = MimoCloudTts.cacheIdentity(base, MimoContext("上一段", "下一段"))
        assertNotEquals(off, withPrevious)
        assertNotEquals(off, withNext)
        assertNotEquals(withPrevious, withNext)
        assertNotEquals(withBoth, withPrevious)
        assertNotEquals(withBoth, withNext)
        assertNotEquals(
            withBoth,
            MimoCloudTts.cacheIdentity(base, MimoContext("另一段", "下一段")),
        )
        assertNotEquals(
            withBoth,
            MimoCloudTts.cacheIdentity(base, MimoContext("上一段", "另一段")),
        )
        assertEquals(
            withBoth,
            MimoCloudTts.cacheIdentity(base, MimoContext(" 上一段 ", " 下一段 ")),
        )

        assertEquals("", httpTtsCacheIdentity(HttpTTS(id = 1L), MimoContext("上一段", "下一段")))
    }

    @Test
    fun `synthesize sends dual auth headers streaming pcm16 request and parses sse response`() = runBlocking {
        val pcmBytes = byteArrayOf(1, 2, 3, 4)
        val requests = mutableListOf<Request>()
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                bodies += request.bodyText()
                sseResponse(request, listOf(pcmBytes))
            }
            .build()
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "冰糖",
            style = "开心",
            instructions = "轻快自然",
            temperature = 0.6f,
            userAgent = "custom-agent",
        )

        val audio = MimoCloudTts.synthesize(
            config = config,
            text = "你好世界",
            speed = 1f,
            clientProvider = { client },
            attemptTimeoutMs = 2_000L,
            maxRetries = 0,
        )
        assertArrayEquals(pcm16MonoToWav(pcmBytes, 24_000), audio)
        assertEquals(1, requests.size)
        val request = requests.single()
        assertEquals("https://proxy.example.com/v1/chat/completions", request.url.toString())
        assertEquals("Bearer tp-fake-key", request.header("Authorization"))
        assertEquals("tp-fake-key", request.header("api-key"))
        assertEquals("custom-agent", request.header("User-Agent"))
        val body = JsonParser.parseString(bodies.single()).asJsonObject
        assertTrue(body.get("stream").asBoolean)
        assertEquals(
            MimoCloudTts.STREAM_AUDIO_FORMAT,
            body.getAsJsonObject("audio").get("format").asString,
        )
    }

    @Test
    fun `synthesize requests streaming pcm16 when speed differs from one`() = runBlocking {
        val captured = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                captured += request.bodyText()
                jsonResponse(request, 400, """{"error":"bad request"}""")
            }
            .build()
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "mimo_default",
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "加速测试",
                speed = 1.5f,
                clientProvider = { client },
                attemptTimeoutMs = 2_000L,
                maxRetries = 0,
            )
            fail("Expected HTTP 400 failure")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertTrue(e.message.orEmpty().contains("HTTP 400"))
        }
        val body = JsonParser.parseString(captured.single()).asJsonObject
        assertTrue(body.get("stream").asBoolean)
        assertEquals(
            MimoCloudTts.STREAM_AUDIO_FORMAT,
            body.getAsJsonObject("audio").get("format").asString,
        )
    }

    @Test
    fun `synthesize retries 503 and connect failures and bounds timeout retries`() = runBlocking {
        val pcmBytes = byteArrayOf(1, 2, 3, 4)
        val expected = pcm16MonoToWav(pcmBytes, 24_000)
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "mimo_default",
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )

        val attempts503 = AtomicInteger(0)
        val retryClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                if (attempts503.incrementAndGet() == 1) {
                    jsonResponse(request, 503, """{"error":"unavailable"}""")
                } else {
                    sseResponse(request, listOf(pcmBytes))
                }
            }
            .build()
        val retried = MimoCloudTts.synthesize(
            config = config,
            text = "重试",
            speed = 1f,
            clientProvider = { retryClient },
            attemptTimeoutMs = 2_000L,
            maxRetries = 1,
            retryBaseDelayMs = 1L,
        )
        assertArrayEquals(expected, retried)
        assertEquals(2, attempts503.get())

        val connectAttempts = AtomicInteger(0)
        val connectClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (connectAttempts.incrementAndGet() == 1) {
                    throw ConnectException("Connection refused")
                }
                val request = chain.request()
                request.bodyText()
                sseResponse(request, listOf(pcmBytes))
            }
            .build()
        val connected = MimoCloudTts.synthesize(
            config = config,
            text = "连接重试",
            speed = 1f,
            clientProvider = { connectClient },
            attemptTimeoutMs = 2_000L,
            maxRetries = 1,
            retryBaseDelayMs = 1L,
        )
        assertArrayEquals(expected, connected)
        assertEquals(2, connectAttempts.get())

        val badRequestAttempts = AtomicInteger(0)
        val badRequestClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                badRequestAttempts.incrementAndGet()
                val request = chain.request()
                request.bodyText()
                jsonResponse(
                    request,
                    400,
                    """{"error":"Rejected Authorization: Bearer tp-fake-secret-9999 api-key=sk-fake-secret-8888"}""",
                )
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "客户端错误",
                speed = 1f,
                clientProvider = { badRequestClient },
                attemptTimeoutMs = 2_000L,
                maxRetries = 3,
                retryBaseDelayMs = 1L,
            )
            fail("Expected HTTP 400 failure")
        } catch (e: MimoTtsException) {
            assertEquals("400 must not be retried", 1, badRequestAttempts.get())
            val message = e.message.orEmpty()
            assertTrue(message.contains("HTTP 400"))
            assertTrue(message.contains("***"))
            assertFalse(message.contains("tp-fake-secret-9999"))
            assertFalse(message.contains("sk-fake-secret-8888"))
        }

        val timeoutThenSuccessAttempts = AtomicInteger(0)
        val timeoutThenSuccessClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (timeoutThenSuccessAttempts.incrementAndGet() == 1) {
                    throw SocketTimeoutException("read timed out")
                }
                val request = chain.request()
                request.bodyText()
                sseResponse(request, listOf(pcmBytes))
            }
            .build()
        val recovered = MimoCloudTts.synthesize(
            config = config,
            text = "超时后重试",
            speed = 1f,
            clientProvider = { timeoutThenSuccessClient },
            attemptTimeoutMs = 1_000L,
            maxRetries = 3,
            retryBaseDelayMs = 1L,
        )
        assertArrayEquals(expected, recovered)
        assertEquals(2, timeoutThenSuccessAttempts.get())

        val timeoutAttempts = AtomicInteger(0)
        val timeoutClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                timeoutAttempts.incrementAndGet()
                throw SocketTimeoutException("read timed out")
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "超时",
                speed = 1f,
                clientProvider = { timeoutClient },
                attemptTimeoutMs = 1_000L,
                maxRetries = 3,
                retryBaseDelayMs = 1L,
            )
            fail("Expected timeout failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.timeout)
            assertEquals("Preset timeout retries once", 2, timeoutAttempts.get())
            assertEquals("MiMo TTS 请求超时（1s 无新音频返回）", e.message)
        }

        val designTimeouts = AtomicInteger(0)
        val designClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                designTimeouts.incrementAndGet()
                throw SocketTimeoutException("read timed out")
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config.copy(model = MimoCloudTts.MODEL_DESIGN, voice = "温柔女声"),
                text = "设计音色超时",
                speed = 1f,
                clientProvider = { designClient },
                attemptTimeoutMs = 1_000L,
                maxRetries = 3,
                retryBaseDelayMs = 1L,
            )
            fail("Expected timeout failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.timeout)
            assertEquals("Voice design timeout must not be retried", 1, designTimeouts.get())
            assertEquals("MiMo TTS 请求超时（1s 无新音频返回）", e.message)
        }
    }

    @Test
    fun `synthesize retries bounded empty audio but not explicit sse errors`() = runBlocking {
        val pcmBytes = byteArrayOf(1, 2, 3, 4)
        val expected = pcm16MonoToWav(pcmBytes, 24_000)
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "mimo_default",
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )

        val recoverAttempts = AtomicInteger(0)
        val recoverClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                if (recoverAttempts.incrementAndGet() == 1) {
                    sseResponse(request, emptyList())
                } else {
                    sseResponse(request, listOf(pcmBytes))
                }
            }
            .build()
        val recovered = MimoCloudTts.synthesize(
            config = config,
            text = "空流后恢复",
            speed = 1f,
            clientProvider = { recoverClient },
            attemptTimeoutMs = 2_000L,
            maxRetries = 3,
            retryBaseDelayMs = 1L,
        )
        assertArrayEquals(expected, recovered)
        assertEquals(2, recoverAttempts.get())

        val emptyAttempts = AtomicInteger(0)
        val emptyClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                emptyAttempts.incrementAndGet()
                sseResponse(request, emptyList())
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "持续空流",
                speed = 1f,
                clientProvider = { emptyClient },
                attemptTimeoutMs = 2_000L,
                maxRetries = 5,
                retryBaseDelayMs = 1L,
            )
            fail("Expected empty audio failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.retryable)
            assertTrue(e.emptyAudio)
            assertTrue(e.message.orEmpty().contains("没有返回音频数据"))
            assertEquals(1 + MimoCloudTts.MAX_EMPTY_AUDIO_RETRY_COUNT, emptyAttempts.get())
        }

        val filterRecoverAttempts = AtomicInteger(0)
        val filterRecoverClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                if (filterRecoverAttempts.incrementAndGet() <= MimoCloudTts.MAX_CONTENT_FILTER_RETRY_COUNT) {
                    sseContentFilterResponse(request)
                } else {
                    sseResponse(request, listOf(pcmBytes))
                }
            }
            .build()
        val filterRecovered = MimoCloudTts.synthesize(
            config = config,
            text = "高风险重试后恢复",
            speed = 1f,
            clientProvider = { filterRecoverClient },
            attemptTimeoutMs = 2_000L,
            maxRetries = 3,
            retryBaseDelayMs = 1L,
        )
        assertArrayEquals(expected, filterRecovered)
        assertEquals(1 + MimoCloudTts.MAX_CONTENT_FILTER_RETRY_COUNT, filterRecoverAttempts.get())

        val filterAttempts = AtomicInteger(0)
        val filterClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                filterAttempts.incrementAndGet()
                sseContentFilterResponse(request)
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "持续高风险",
                speed = 1f,
                clientProvider = { filterClient },
                attemptTimeoutMs = 2_000L,
                maxRetries = 5,
                retryBaseDelayMs = 1L,
            )
            fail("Expected content filter failure")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertFalse(e.emptyAudio)
            assertTrue(e.contentFilter)
            assertTrue(e.message.orEmpty().contains("high risk"))
            assertTrue(e.message.orEmpty().contains("finish_reason=content_filter"))
            assertTrue(e.message.orEmpty().contains("可能为临时风控，可手动重试或切换引擎"))
            assertEquals("Content filter retries twice", 1 + MimoCloudTts.MAX_CONTENT_FILTER_RETRY_COUNT, filterAttempts.get())
        }

        val errorAttempts = AtomicInteger(0)
        val errorClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                request.bodyText()
                errorAttempts.incrementAndGet()
                jsonResponse(
                    request,
                    200,
                    """data: {"error":{"message":"bad request tp-fake-secret-9999"}}""",
                    "text/event-stream",
                )
            }
            .build()
        try {
            MimoCloudTts.synthesize(
                config = config,
                text = "明确错误",
                speed = 1f,
                clientProvider = { errorClient },
                attemptTimeoutMs = 2_000L,
                maxRetries = 3,
                retryBaseDelayMs = 1L,
            )
            fail("Expected explicit SSE error")
        } catch (e: MimoTtsException) {
            assertFalse(e.retryable)
            assertTrue(e.message.orEmpty().contains("请求失败"))
            assertTrue(e.message.orEmpty().contains("bad request"))
            assertFalse(e.message.orEmpty().contains("tp-fake-secret-9999"))
            assertEquals(1, errorAttempts.get())
        }
    }

    @Test
    fun `synthesize stops waiting at the wall timeout backstop`() = runBlocking {
        val config = MimoConfig(
            apiKey = "tp-fake-key",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = "mimo_default",
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        val attempts = AtomicInteger(0)
        val release = CountDownLatch(1)
        val blockedClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts.incrementAndGet()
                release.await(6, TimeUnit.SECONDS)
                throw IOException("released")
            }
            .build()
        try {
            try {
                MimoCloudTts.synthesize(
                    config = config,
                    text = "整体超时",
                    speed = 1f,
                    clientProvider = { blockedClient },
                    attemptTimeoutMs = 1_000L,
                    attemptWallTimeoutMs = 1_000L,
                    maxRetries = 0,
                    retryBaseDelayMs = 1L,
                )
                fail("Expected wall timeout failure")
            } catch (e: MimoTtsException) {
                assertTrue(e.timeout)
                assertEquals(1, attempts.get())
                assertEquals("MiMo TTS 请求超时（总时长超过 1s）", e.message)
            }
        } finally {
            release.countDown()
            blockedClient.dispatcher.executorService.shutdownNow()
            blockedClient.connectionPool.evictAll()
        }
    }

    @Test
    fun `synthesize replaces inherited shared client call timeout with attempt wall budget`(): Unit = runBlocking {
        val pcmBytes = byteArrayOf(1, 2, 3, 4)
        val expected = pcm16MonoToWav(pcmBytes, 24_000)
        val server = ServerSocket(0)
        var serverFailure: Throwable? = null
        val serverThread = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val byte = input.read()
                        if (byte < 0) break
                        header.append(byte.toChar())
                    }
                    val contentLength = Regex("(?i)\\r\\ncontent-length:\\s*(\\d+)")
                        .find(header)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    var remaining = contentLength
                    val buffer = ByteArray(4096)
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read < 0) break
                        remaining -= read
                    }
                    Thread.sleep(350)
                    val encoded = Base64.getEncoder().encodeToString(pcmBytes)
                    val body = "data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"$encoded\",\"format\":\"pcm16\"}}}]}\n" +
                        "data: [DONE]\n"
                    val bodyBytes = body.toByteArray()
                    val out = socket.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray()
                    )
                    out.write(bodyBytes)
                    out.flush()
                }
            } catch (t: Throwable) {
                serverFailure = t
            }
        }
        val client = OkHttpClient.Builder()
            .callTimeout(100, TimeUnit.MILLISECONDS)
            .readTimeout(100, TimeUnit.MILLISECONDS)
            .build()
        val config = MimoConfig(
            apiKey = "sk-fake-key",
            configuredBaseUrl = "http://127.0.0.1:${server.localPort}/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = MimoCloudTts.DEFAULT_VOICE_ID,
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        try {
            val audio = MimoCloudTts.synthesize(
                config = config,
                text = "长请求超时测试",
                speed = 1f,
                clientProvider = { client },
                attemptTimeoutMs = 3_000L,
                maxRetries = 0,
            )
            assertArrayEquals(expected, audio)
        } finally {
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            serverThread.join(5_000)
        }
        serverFailure?.let { throw AssertionError("mock server failed", it) }
    }

    @Test
    fun `synthesize validates config and speakable text before network`() = runBlocking {
        val clientProvider: () -> OkHttpClient = { error("Network must not be called") }
        val base = MimoConfig(
            apiKey = "",
            configuredBaseUrl = "https://proxy.example.com/v1",
            model = MimoCloudTts.MODEL_PRESET,
            voice = MimoCloudTts.DEFAULT_VOICE_ID,
            style = "",
            instructions = "",
            temperature = 0.6f,
            userAgent = MimoCloudTts.DEFAULT_USER_AGENT,
        )
        try {
            MimoCloudTts.synthesize(base, "你好", 1f, clientProvider = clientProvider)
            fail("Expected blank key failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("API Key"))
        }
        try {
            MimoCloudTts.synthesize(base.copy(apiKey = "tp-key", model = MimoCloudTts.MODEL_CLONE, voice = ""), "你好", 1f, clientProvider = clientProvider)
            fail("Expected blank clone voice failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("导入音频"))
        }
        try {
            MimoCloudTts.synthesize(
                base.copy(apiKey = "tp-key", model = MimoCloudTts.MODEL_CLONE, voice = "普通文本"),
                "你好",
                1f,
                clientProvider = clientProvider,
            )
            fail("Expected non-sample clone voice failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("音频样本"))
        }
        try {
            MimoCloudTts.synthesize(base.copy(apiKey = "tp-key"), "  \n ", 1f, clientProvider = clientProvider)
            fail("Expected empty text failure")
        } catch (e: MimoTtsException) {
            assertEquals("朗读文本不能为空", e.message)
        }
        try {
            MimoCloudTts.synthesize(
                base.copy(apiKey = "tp-key", configuredBaseUrl = "ftp://example.com"),
                "你好",
                1f,
                clientProvider = clientProvider,
            )
            fail("Expected invalid endpoint failure")
        } catch (e: MimoTtsException) {
            assertTrue(e.message.orEmpty().contains("无效的端点地址"))
        }
    }

    @Test
    fun `speech text normalizer handles wrappers punctuation and speakable content`() {
        assertEquals("“你好”，世界。", MimoSpeechTextNormalizer.normalize(" 【你好】 ，  世界 。 "))
        assertEquals("\"hello\"", MimoSpeechTextNormalizer.normalize(" [hello] "))
        assertTrue(MimoSpeechTextNormalizer.hasSpeakableContent("abc"))
        assertFalse(MimoSpeechTextNormalizer.hasSpeakableContent(" \n，。！？"))
        val pcm = byteArrayOf(1, 2, 3, 4)
        val wav = pcm16MonoToWav(pcm, 24_000)
        assertEquals(24_000, WavAudioSpeedProcessor.sampleRate(wav))
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertNull(WavAudioSpeedProcessor.sampleRate(pcm))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun `only voice clone splits long paragraphs into shorter speech requests`() {
        assertEquals(
            MimoCloudTts.VOICECLONE_SPEECH_CHUNK_CHARS,
            MimoCloudTts.speechChunkLimitForModel(MimoCloudTts.MODEL_CLONE),
        )
        assertNull(MimoCloudTts.speechChunkLimitForModel(MimoCloudTts.MODEL_PRESET))
        assertNull(MimoCloudTts.speechChunkLimitForModel(MimoCloudTts.MODEL_DESIGN))
        assertNull(MimoCloudTts.speechChunkLimitForModel(null))
        assertNull(MimoCloudTts.speechChunkLimit(null))
    }

    private fun sseResponse(
        request: Request,
        chunks: List<ByteArray>,
        format: String = MimoCloudTts.STREAM_AUDIO_FORMAT,
    ): Response {
        val body = buildString {
            chunks.forEach { chunk ->
                val encoded = Base64.getEncoder().encodeToString(chunk)
                append("data: {\"choices\":[{\"delta\":{\"audio\":{\"data\":\"")
                append(encoded)
                append("\",\"format\":\"")
                append(format)
                append("\"}}}]}\n")
            }
            append("data: [DONE]\n")
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "text/event-stream")
            .body(body.toResponseBody("text/event-stream".toMediaType()))
            .build()
    }

    private fun sseContentFilterResponse(request: Request): Response =
        jsonResponse(
            request,
            200,
            "data: {\"choices\":[{\"delta\":{\"content\":\"The request was rejected because it was considered high risk\"},\"finish_reason\":\"content_filter\"}]}\n" +
                "data: [DONE]\n",
            "text/event-stream",
        )

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String,
        contentType: String = "application/json",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERROR")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    private fun Request.bodyText(): String {
        val buffer = okio.Buffer()
        body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()
}

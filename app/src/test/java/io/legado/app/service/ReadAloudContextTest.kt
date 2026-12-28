package io.legado.app.service

import io.legado.app.help.tts.MimoContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudContextTest {
    @Test
    fun `context switch is visible opt in and defaults to off`() {
        val preference = readProjectFile("src/main/res/xml/pref_config_aloud.xml")
        val appConfig = readProjectFile("src/main/java/io/legado/app/help/config/AppConfig.kt")
        val zhStrings = readProjectFile("src/main/res/values-zh/strings.xml")
        val keyMarker = "android:key=\"readAloudContext\""
        val preferenceSection = preference.substringBefore(keyMarker)
            .substringAfterLast("<io.legado.app.lib.prefs.SwitchPreference") +
            keyMarker + preference.substringAfter(keyMarker).substringBefore("/>")

        assertTrue(preferenceSection.contains("android:defaultValue=\"false\""))
        assertTrue(preferenceSection.contains("android:title=\"@string/read_aloud_context\""))
        assertTrue(preferenceSection.contains("android:summary=\"@string/read_aloud_context_summary\""))
        assertTrue(appConfig.contains("getPrefBoolean(PreferKey.readAloudContext, false)"))
        assertTrue(zhStrings.contains("<string name=\"read_aloud_context\">联系上下文</string>"))
        assertTrue(zhStrings.contains("仅对内置 MiMo TTS 生效：把上下段传给 TTS，让语气更连贯，但可能会让模型“加戏”"))
    }

    @Test
    fun `resolveMimoContext is empty when disabled or at single paragraph edges`() {
        val texts = listOf("上一段", "当前段", "下一段")
        assertEquals(MimoContext.EMPTY, resolveMimoContext(false, texts, 1))
        assertEquals(MimoContext("", "当前段"), resolveMimoContext(true, texts, 0))
        val first = resolveMimoContext(true, texts, 0)
        assertEquals("", first.previous)
        assertEquals("当前段", first.next)
        val last = resolveMimoContext(true, texts, 2)
        assertEquals("当前段", last.previous)
        assertEquals("", last.next)
        assertEquals(MimoContext.EMPTY, resolveMimoContext(true, emptyList(), 0))
    }

    @Test
    fun `resolveMimoContext trims neighbors and skips unreadable paragraphs`() {
        val texts = listOf(" 上一段 ", "……", " 当前段 ", "   ", " 下一段\n ")
        val context = resolveMimoContext(true, texts, 2)
        assertEquals("上一段", context.previous)
        assertEquals("下一段", context.next)
        assertFalse(context.isEmpty)
    }

    private fun readProjectFile(pathInApp: String): String {
        val file = sequenceOf(File(pathInApp), File("app/$pathInApp")).first { it.isFile }
        return file.readText().replace("\r\n", "\n")
    }
}

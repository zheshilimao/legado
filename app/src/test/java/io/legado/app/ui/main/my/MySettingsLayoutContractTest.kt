package io.legado.app.ui.main.my

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class MySettingsLayoutContractTest {

    @Test
    fun `my page groups entries into general and function settings`() {
        val screen = parse("app/src/main/res/xml/pref_main.xml").documentElement
        val categories = children(screen, "PreferenceCategory")
        assertEquals(listOf("@string/my_general", "@string/my_function_settings"), categories.map {
            it.getAttribute("android:title")
        })
        categories.forEach {
            assertEquals("false", it.getAttribute("app:allowDividerAbove"))
        }
        assertEquals(
            listOf("bookSourceManage", "ruleManage", "bookmark", "readRecord"),
            childKeys(categories[0]),
        )
        assertEquals(
            listOf("theme_setting", "web_dav_setting", "setting", "webService", "about"),
            childKeys(categories[1]),
        )
        val bookmark = children(categories[0], "Preference").single {
            it.getAttribute("android:key") == "bookmark"
        }
        assertEquals("@string/bookmark_manage", bookmark.getAttribute("android:title"))
    }

    @Test
    fun `auto backup is first in backup category and defaults off`() {
        val screen = parse("app/src/main/res/xml/pref_config_backup.xml").documentElement
        val category = children(screen, "PreferenceCategory").single {
            it.getAttribute("android:title") == "@string/backup_restore"
        }
        assertEquals("autoBackup", children(category, "Preference").first().getAttribute("android:key"))
        val appConfig = read("app/src/main/java/io/legado/app/help/config/AppConfig.kt")
        assertTrue(appConfig.contains("getPrefBoolean(PreferKey.autoBackup, false)"))
        val restore = read("app/src/main/java/io/legado/app/help/storage/Restore.kt")
        assertTrue(restore.contains("edit.putBoolean(PreferKey.autoBackup, false)"))
        assertFalse(restore.contains("edit.putBoolean(PreferKey.autoBackup, true)"))
    }

    @Test
    fun `current update log lists the requested changes`() {
        val log = read("app/src/main/assets/updateLog.md")
        val current = log.substringAfter("**2026/12/28**\n")
            .substringBefore("\n**2026/12/27**")
        assertTrue(current.contains("- 恢复「检查更新」，更新源改为个人仓库 GitHub Releases"))
        assertFalse(current.contains("cdn.mgz.la"))
        val previous = log.substringAfter("**2026/12/27**\n")
            .substringBefore("\n**2026/12/26**")
        assertTrue(previous.contains("- 修复朗读衔接时偶发重复句尾"))
        assertTrue(previous.contains("- 修复朗读偶发因音频缓存不完整而中断，继续朗读时会重试当前段落"))
        assertTrue(previous.contains("- 「关于」页面移除「检查测试版更新」入口"))
        assertFalse(previous.contains("cdn.mgz.la"))
        assertFalse(previous.contains("移除「检查更新」"))
    }

    private fun parse(relativePath: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resolve(relativePath))

    private fun children(element: Element, tag: String): List<Element> {
        val nodes = element.childNodes
        return (0 until nodes.length).mapNotNull { index ->
            (nodes.item(index) as? Element)?.takeIf { it.tagName.endsWith(tag) }
        }
    }

    private fun childKeys(element: Element) = children(element, "Preference").map {
        it.getAttribute("android:key")
    }

    private fun read(relativePath: String) = resolve(relativePath).readText()

    private fun resolve(relativePath: String): File {
        var directory: File? = File(System.getProperty("user.dir")!!).canonicalFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.exists()) return candidate
            val appCandidate = File(directory, "app/src/main").takeIf { it.isDirectory }
            if (appCandidate != null) return File(directory, relativePath)
            directory = directory.parentFile
        }
        error("Cannot resolve $relativePath from ${System.getProperty("user.dir")}")
    }
}

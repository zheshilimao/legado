package io.legado.app.ui.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OtherSettingsCategoryTest {

    @Test
    fun `other settings are grouped into ordered categories without losing entries`() {
        val xml = projectFile("src/main/res/xml/pref_config_other.xml").readText()
        val withoutComments = xml.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val categories = Regex("android:title=\"@string/(other_settings_[a-z]+)\"").findAll(withoutComments)
            .map { it.groupValues[1] }.toList()
        assertEquals(
            listOf(
                "other_settings_general",
                "other_settings_audio",
                "other_settings_network",
                "other_settings_content",
                "other_settings_storage",
                "other_settings_performance",
                "other_settings_debug",
            ),
            categories,
        )
        val keys = Regex("android:key=\"([^\"]+)\"").findAll(withoutComments)
            .map { it.groupValues[1] }.toList()
        assertEquals(keys.distinct(), keys)
        assertEquals(
            setOf(
                "language", "bookMetadataSync", "autoClearExpired", "showAddToShelfAlert",
                "showMangaUi", "videoSetting", "process_text", "externalDictDirectLaunch",
                "externalDictApp", "mediaButtonOnExit", "readAloudByMediaButton",
                "ignoreAudioFocus", "userAgent", "customHosts", "Cronet",
                "webServiceWakeLock", "webDangerousOps", "webLanAccess",
                "replaceEnableDefault", "sourceEditMaxLine", "checkSource", "uploadRule",
                "defaultBookTreeUri", "moveLegacyBooks", "preDownloadNum", "bitmapCacheSize",
                "imageRetainNum", "cleanCache", "clearWebViewData", "shrinkDatabase",
                "antiAlias", "threadCount", "recordLog", "recordHttpLog", "recordHeapDump",
            ),
            keys.toSet(),
        )
        assertTrue(xml.contains("android:key=\"updateToVariant\""))
        assertTrue(xml.contains("</androidx.preference.PreferenceScreen>"))
    }

    @Test
    fun `all locale string resources define the new category titles`() {
        val titles = listOf(
            "other_settings_general",
            "other_settings_audio",
            "other_settings_network",
            "other_settings_content",
            "other_settings_storage",
            "other_settings_performance",
            "other_settings_debug",
        )
        val stringFiles = File(if (File("src/main").isDirectory) "src/main/res" else "app/src/main/res")
            .listFiles { file -> file.isDirectory && File(file, "strings.xml").isFile }
            .orEmpty()
        assertTrue(stringFiles.isNotEmpty())
        stringFiles.forEach { dir ->
            val strings = File(dir, "strings.xml").readText()
            titles.forEach { title ->
                assertTrue("${dir.name} is missing $title", strings.contains("name=\"$title\""))
            }
        }
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }
}

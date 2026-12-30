package io.legado.app.ui.book.read

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudFloatingBarTest {

    @Test
    fun `playback controls float on the reader and only show with the read aloud menu`() {
        val dialog = projectFile("src/main/res/layout/dialog_read_aloud.xml").readText()
        val layout = projectFile("src/main/res/layout/view_read_aloud_float_bar.xml").readText()
        val host = projectFile("src/main/res/layout/activity_book_read.xml").readText()
        val activity = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt"
        ).readText()

        assertTrue(dialog.contains("@+id/ll_engine_row"))
        listOf(
            "@+id/ll_engine",
            "@+id/iv_engine",
            "@+id/tv_engine_name",
            "@+id/ll_immersive_listen",
            "@+id/iv_immersive_listen",
            "@+id/tv_immersive_listen",
        ).forEach { assertTrue("Missing top bar item $it", dialog.contains(it)) }
        val rootTag = dialog.substringAfter("<LinearLayout").substringBefore(">")
        assertTrue(rootTag.contains("android:paddingTop=\"12dp\""))
        assertTrue(rootTag.contains("android:paddingBottom=\"6dp\""))
        val engineRow = dialog.substringAfter("@+id/ll_engine_row\"").substringBefore(">")
        assertTrue(engineRow.contains("android:gravity=\"center_vertical\""))
        for (id in listOf("ll_engine", "ll_immersive_listen")) {
            val entry = dialog.substringAfter("@+id/$id\"").substringBefore(">")
            assertTrue("$id must share the row width", entry.contains("android:layout_width=\"0dp\""))
            assertTrue("$id must share the row width", entry.contains("android:layout_weight=\"1\""))
            assertTrue("$id must stay compact", entry.contains("android:layout_height=\"44dp\""))
            assertTrue("$id must center its icon and label",
                entry.contains("android:gravity=\"center\""))
        }
        val engineName = dialog.substringAfter("@+id/tv_engine_name\"").substringBefore(">")
        assertTrue(engineName.contains("android:text=\"@string/speak_engine\""))
        assertFalse(engineName.contains("maxWidth"))
        val utilityRow = dialog.substringAfter("@+id/ll_utility_row\"").substringBefore(">")
        assertTrue(utilityRow.contains("android:orientation=\"horizontal\""))
        for (id in listOf("ll_timer", "ll_tts_SpeechRate")) {
            val entry = dialog.substringAfter("@+id/$id\"").substringBefore(">")
            assertTrue("$id must share the utility row", entry.contains("android:layout_width=\"0dp\""))
            assertTrue("$id must share the utility row", entry.contains("android:layout_weight=\"1\""))
            assertTrue("$id must stay compact", entry.contains("android:layout_height=\"38dp\""))
            assertTrue("$id must center its icon and label",
                entry.contains("android:gravity=\"center\""))
            assertTrue("$id must be tappable", entry.contains("android:clickable=\"true\""))
        }
        assertTrue(dialog.contains("@+id/tv_timer"))
        assertTrue(dialog.contains("@+id/iv_timer"))
        assertTrue(dialog.contains("@+id/tv_tts_speed"))
        assertTrue(dialog.contains("@+id/tv_tts_speed_value"))
        assertFalse(dialog.contains("seek_timer"))
        assertFalse(dialog.contains("seek_tts_speechRate"))
        assertFalse(dialog.contains("iv_tts_speech_reduce"))
        assertFalse(dialog.contains("iv_tts_speech_add"))
        assertFalse(dialog.contains("cb_tts_follow_sys"))
        assertFalse(dialog.contains("ThemeSeekBar"))
        assertFalse(dialog.contains("ThemeSwitch"))
        assertTrue("Bottom navigation is separated from the utility row",
            dialog.contains("android:background=\"@color/bg_divider_line\""))
        assertFalse(dialog.contains("@+id/ll_playback_controls"))
        assertFalse(dialog.contains("@+id/ll_playback_capsule"))
        assertFalse(dialog.contains("@+id/ll_playback_position"))
        assertTrue(host.contains("@layout/view_read_aloud_float_bar"))
        listOf(
            "@+id/ll_playback_capsule",
            "@+id/iv_playback_cover",
            "@+id/iv_pause_aloud",
            "@+id/iv_stop_aloud",
            "@+id/ll_playback_position",
            "@+id/ll_back_to_speech",
            "@+id/ll_read_from_here",
            "@+id/v_playback_divider",
        ).forEach { assertTrue("Missing $it", layout.contains(it)) }
        assertEquals(
            2,
            Regex("@drawable/bg_read_aloud_float_bar").findAll(layout).count(),
        )
        assertTrue(activity.contains("aloudControls"))
        assertTrue(activity.contains("showReadAloudDialog"))
        assertTrue(activity.contains("updateReadAloudFloatBar"))
        assertTrue(activity.contains("override fun dispatchTouchEvent"))
        assertTrue(activity.contains("isTouchOnReadAloudControls"))
        assertTrue(activity.contains("readAloudOutsideTouchConsumed"))
        val showActionMenu = activity.substringAfter("override fun showActionMenu()")
            .substringBefore("override fun showReadAloudDialog")
        assertTrue(showActionMenu.contains("isReadAloudDialogShowing()"))
        assertTrue(showActionMenu.contains("dismissDialogFragment<ReadAloudDialog>()"))
        val controls = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadAloudControls.kt"
        ).readText()
        val dialogSource = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudDialog.kt"
        ).readText()
        assertTrue(controls.contains("ReadAloudBarVisibility.shouldShow"))
        assertTrue(controls.contains("translationX"))
        assertTrue(controls.contains("menuTopOnScreen"))
        assertTrue(controls.contains("positionPill.isVisible = showPositionPref && !following"))
        assertTrue(controls.contains("text.gravity = Gravity.CENTER"))
        assertTrue(controls.contains("prefs.getInt(PreferKey.readAloudControlsOpacity, 90)"))
        assertTrue(controls.contains("ColorUtils.withAlpha(background, opacity)"))
        assertFalse(controls.contains("PreferKey.readAloudControlsDrag"))
        assertTrue(dialogSource.contains("FLAG_NOT_TOUCH_MODAL"))
        assertFalse(dialogSource.contains("binding.tvEngineName.text = engineName"))
        assertTrue(dialogSource.contains("binding.llEngine.contentDescription"))
        assertTrue(dialogSource.contains("onReadAloudMenuLayoutChanged"))
        assertTrue(dialogSource.contains("llImmersiveListen.setOnClickListener"))
        assertTrue(dialogSource.contains("callBack?.openImmersiveListen()"))
        assertTrue(dialogSource.contains("ivImmersiveListen.setColorFilter(textColor)"))
        assertTrue(dialogSource.contains("tvImmersiveListen.setTextColor(textColor)"))
        assertTrue(dialogSource.contains("llTimer.setOnClickListener"))
        assertTrue(dialogSource.contains("llTtsSpeechRate.setOnClickListener"))
        assertTrue(dialogSource.contains("ReadAloudSpeedDialog().show"))
        assertTrue(dialogSource.contains("override fun onSleepTimerMinute"))
        assertTrue(activity.contains("override fun openImmersiveListen()"))
        val speedDialog = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudSpeedDialog.kt"
        ).readText()
        val speedLayout = projectFile(
            "src/main/res/layout/dialog_read_aloud_speed.xml"
        ).readText()
        assertTrue(speedDialog.contains("AppConfig.ttsSpeechRate"))
        assertTrue(speedDialog.contains("AppConfig.ttsFlowSys"))
        assertTrue(speedDialog.contains("callBack?.onSpeechRateChanged()"))
        assertTrue(speedLayout.contains("@+id/seek_speech_rate"))
        assertTrue(speedLayout.contains("@+id/sw_follow_sys"))
        assertTrue(speedLayout.contains("@string/flow_sys"))
        for (id in listOf("tv_back_to_speech", "tv_read_from_here")) {
            val label = layout.substringAfter("@+id/$id").substringBefore("/>")
            assertTrue("$id text must be centered", label.contains("android:gravity=\"center\""))
        }
    }

    @Test
    fun `floating playback visibility follows running state and read aloud menu`() {
        assertFalse(ReadAloudBarVisibility.shouldShow(false, true, true))
        assertTrue(ReadAloudBarVisibility.shouldShow(true, true, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(true, true, false))
        assertFalse(ReadAloudBarVisibility.shouldShow(true, false, false))
        assertTrue(ReadAloudBarVisibility.shouldShow(true, false, true))
        for (following in listOf(false, true)) {
            for (pause in listOf(false, true)) {
                for (position in listOf(false, true)) {
                    for (immersive in listOf(false, true)) {
                        val expected = pause || immersive || (position && !following)
                        assertEquals(
                            expected,
                            ReadAloudBarVisibility.shouldShow(
                                true, following, true, pause, position, immersive,
                            ),
                        )
                        assertFalse(
                            ReadAloudBarVisibility.shouldShow(
                                true, following, false, pause, position, immersive,
                            ),
                        )
                    }
                }
            }
        }
        assertFalse(ReadAloudBarVisibility.shouldShow(true, true, true, false, true, false))
        assertTrue(ReadAloudBarVisibility.shouldShow(true, false, true, false, true, false))
    }

    @Test
    fun `playback control settings keep original visibility switches and width`() {
        val preferences = projectFile("src/main/res/xml/pref_config_aloud_controls.xml").readText()
        val controlsDialog = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudControlsDialog.kt"
        ).readText()
        val keys = Regex("android:key=\"([^\"]+)\"").findAll(preferences)
            .map { it.groupValues[1] }.toList()
        assertEquals(
            listOf(
                "readAloudControlsRealtime",
                "readAloudControlsPause",
                "readAloudControlsImmersive",
                "readAloudControlsPosition",
                "readAloudControlsWidth",
                "readAloudControlsOpacity",
            ),
            keys,
        )
        assertTrue(preferences.contains("android:key=\"readAloudControlsOpacity\""))
        assertTrue(preferences.contains("android:defaultValue=\"90\""))
        assertFalse(controlsDialog.contains("readAloudControlsReveal"))
        assertFalse(controlsDialog.contains("readAloudControlsReset"))
        assertFalse(controlsDialog.contains("showReadAloudControls"))
    }

    @Test
    fun `concentrated update log keeps only the requested summary`() {
        val log = projectFile("src/main/assets/updateLog.md").readText()
        val section = log.substringAfter("**2026/12/30**").substringBefore("**2026/12/28**")
        assertEquals(
            listOf(
                "- 优化MiMo TTS 遇到  content_filter  这类临时风控拦截且没有返回音频时的处理",
                "- 优化朗读控件显示：朗读播放控件不再悬浮在阅读页，改为随朗读菜单一起显隐",
                "- 修复 MiMo TTS 超时并优化 voiceclone 长段落分段合成",
                "- 统一底栏菜单间距并适配阅读背景配色",
                "- 优化了部分弹窗显示效果",
                "- 优化了一些其他问题",
            ),
            section.lines().filter { it.startsWith("- ") },
        )
    }

    @Test
    fun `read aloud settings dialog uses the shared bottom sheet surface`() {
        val source = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudConfigDialog.kt"
        ).readText()
        val preferences = projectFile("src/main/res/xml/pref_config_aloud.xml").readText()

        assertTrue(source.contains("setWindowAnimations(0)"))
        assertTrue(source.contains("clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)"))
        assertTrue(source.contains("attr.gravity = Gravity.BOTTOM"))
        assertTrue(source.contains("setLayout(ViewGroup.LayoutParams.MATCH_PARENT, 360.dpToPx())"))
        assertTrue(source.contains("ReadBarPalette.current(requireContext()).background"))
        assertTrue(source.contains("ReadPreferencePaletteController(listView, palette)"))
        assertTrue(source.contains("bottomDialog++"))
        assertTrue(source.contains("bottomDialog--"))
        assertFalse(source.contains("val maxHeight ="))
        assertFalse(preferences.contains("ThemeSwitch"))
        assertTrue(preferences.contains("app:isBottomBackground=\"true\""))
    }

    @Test
    fun `follow changes publish a dedicated refresh event`() {
        val eventBus = projectFile(
            "src/main/java/io/legado/app/constant/EventBus.kt"
        ).readText()
        val service = projectFile(
            "src/main/java/io/legado/app/service/BaseReadAloudService.kt"
        ).readText()

        assertTrue(eventBus.contains("READ_ALOUD_FOLLOW"))
        assertTrue(service.section("fun detachReadAloudFollow", "fun restoreReadAloudFollow")
            .contains("postEvent(EventBus.READ_ALOUD_FOLLOW,"))
        assertTrue(service.section("fun restoreReadAloudFollow", "fun shouldSyncSpeechNavigation")
            .contains("postEvent(EventBus.READ_ALOUD_FOLLOW,"))
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }

    private fun String.section(start: String, end: String): String =
        substringAfter(start).substringBefore(end)
}

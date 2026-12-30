package io.legado.app.ui.book.read

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.legado.app.R
import io.legado.app.constant.BookType
import io.legado.app.constant.PageAnim
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.config.LocalConfig
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.TextFile
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.config.ClickActionConfigDialog
import io.legado.app.ui.book.read.config.ReadAloudControlsDialog
import io.legado.app.ui.book.read.config.ReadAloudDialog
import io.legado.app.ui.book.read.page.ReadView
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.dpToPx
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Reader menu playback controls: width preference and settings surface. */
@RunWith(AndroidJUnit4::class)
class ReadAloudScaleUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = context.defaultSharedPreferences
    private val savedMenuHelp = LocalConfig.all["readMenuHelpVersion"]
    private val savedPrefs = listOf(
        PreferKey.readAloudControlsSize,
        PreferKey.readAloudControlsWidth,
        PreferKey.readAloudControlsOpacity,
        PreferKey.readAloudControlsRealtime,
        PreferKey.readAloudControlsPause,
        PreferKey.readAloudControlsImmersive,
        PreferKey.readAloudControlsPosition,
        PreferKey.coverRotation,
    ).associateWith { prefs.all[it] }
    private val savedRunning = BaseReadAloudService.isRun
    private val savedPaused = BaseReadAloudService.pause
    private val savedFollowing = BaseReadAloudService.followReadAloudPosition
    private val savedNightMode = AppCompatDelegate.getDefaultNightMode()
    private var scenario: ActivityScenario<ReadBookActivity>? = null
    private var book: Book? = null
    private var textFile: File? = null

    @Before fun setUp() {
        prefs.edit()
            .putBoolean(PreferKey.readAloudControlsRealtime, true)
            .putBoolean(PreferKey.readAloudControlsPause, true)
            .putBoolean(PreferKey.readAloudControlsImmersive, true)
            .putBoolean(PreferKey.readAloudControlsPosition, true)
            .remove(PreferKey.readAloudControlsWidth)
            .remove(PreferKey.readAloudControlsOpacity)
            .remove(PreferKey.readAloudControlsSize)
            .commit()
        LocalConfig.edit().putInt("readMenuHelpVersion", 1).commit()
        val file = File.createTempFile("aloud-menu-", ".txt", context.cacheDir).also { textFile = it }
        file.writeText((0..60).joinToString("\n") { "Reader content line $it for the playback menu regression." })
        val fixture = Book(bookUrl = file.absolutePath, originName = file.name, name = file.name,
            charset = "UTF-8", type = BookType.local or BookType.text, totalChapterNum = 1)
            .apply { setPageAnim(PageAnim.noAnim) }
        book = fixture
        appDb.bookDao.insert(fixture)
        appDb.bookChapterDao.insert(BookChapter(bookUrl = fixture.bookUrl, url = "aloud-menu-chapter",
            title = "Playback controls", start = 0L, end = file.length()))
        scenario = ActivityScenario.launch(Intent(context, ReadBookActivity::class.java)
            .putExtra("bookUrl", fixture.bookUrl))
        scenario!!.onActivity { activity ->
            activity.supportFragmentManager.fragments.filterIsInstance<ClickActionConfigDialog>()
                .forEach { it.view?.findViewById<View>(R.id.iv_close)?.performClick() }
        }
        await("reader content") {
            ReadBook.book?.bookUrl == fixture.bookUrl && ReadBook.curTextChapter?.isCompleted == true &&
                !it.findViewById<ReadView>(R.id.read_view).curPage.textPage.isMsgPage && it.bottomDialog == 0
        }
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync {
            playbackFlag("isRun", savedRunning)
            playbackFlag("pause", savedPaused)
            if (savedFollowing) BaseReadAloudService.restoreReadAloudFollow()
            else BaseReadAloudService.detachReadAloudFollow()
        }
        scenario?.close()
        book?.let {
            appDb.bookChapterDao.delByBook(it.bookUrl)
            appDb.bookDao.delete(it)
        }
        textFile?.delete()
        TextFile.clear()
        LocalConfig.edit().apply {
            if (savedMenuHelp == null) remove("readMenuHelpVersion")
            else putInt("readMenuHelpVersion", savedMenuHelp as Int)
        }.commit()
        instrumentation.runOnMainSync { AppCompatDelegate.setDefaultNightMode(savedNightMode) }
        prefs.edit().apply {
            savedPrefs.forEach { (key, value) ->
                when (value) {
                    null -> remove(key)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }.commit()
    }

    @Test fun selectedWidthScalesControlsRowAndContents() {
        instrumentation.runOnMainSync {
            playbackFlag("isRun", true)
            playbackFlag("pause", false)
            BaseReadAloudService.detachReadAloudFollow()
        }
        for (selectedWidth in listOf(null, 288, 144, 120, 432)) {
            val widthDp = selectedWidth ?: 213
            prefs.edit().apply {
                if (selectedWidth == null) remove(PreferKey.readAloudControlsWidth)
                else putInt(PreferKey.readAloudControlsWidth, selectedWidth)
            }.commit()
            val dialog = openReadAloudDialog()
            await("controls row laid out") {
                it.bottomDialog == 1 &&
                    (it.findViewById<View>(R.id.ll_playback_position)?.width ?: 0) > 0
            }
            await("pills sit just above the read aloud menu") { activity ->
                val menuView = activity.supportFragmentManager
                    .findFragmentByTag("ReadAloudDialog")?.view ?: return@await false
                val capsule = activity.findViewById<View>(R.id.ll_playback_capsule)
                if (menuView.height <= 0 || capsule.height <= 0) return@await false
                val menuLocation = IntArray(2).also { menuView.getLocationOnScreen(it) }
                val capsuleLocation = IntArray(2).also { capsule.getLocationOnScreen(it) }
                capsuleLocation[1] > 0 &&
                    capsuleLocation[1] + capsule.height <= menuLocation[1]
            }
            var screenWidth = 0
            var actual = Rect()
            scenario!!.onActivity { activity ->
                val root = activity.findViewById<View>(R.id.read_aloud_float_bar_container)
                val capsule = root.findViewById<View>(R.id.ll_playback_capsule)
                val position = root.findViewById<View>(R.id.ll_playback_position)
                val density = activity.resources.displayMetrics.density
                screenWidth = activity.resources.displayMetrics.widthPixels
                val availableWidthPx = screenWidth.coerceAtLeast(120.dpToPx())
                val requestedDp = widthDp.toFloat()
                val baseScale = requestedDp / 213f
                val baseHeightDp = requestedDp / .74f / 6f
                val basePaddingDp = (4f * baseScale).coerceAtLeast(2f)
                val baseCoverDp = (baseHeightDp - 6f * baseScale).coerceAtLeast(20f)
                val baseButtonDp = (baseHeightDp * .8f).coerceAtLeast(20f)
                val baseCapsuleGapDp = (4f * baseScale).coerceAtLeast(2f)
                val baseCapsuleWidthDp = basePaddingDp * 2 + baseCoverDp +
                    baseCapsuleGapDp + baseButtonDp * 2 + baseCapsuleGapDp
                val basePillsGapDp = (8f * baseScale).coerceAtLeast(6f)
                val basePositionWidthDp = 148f * baseScale
                val baseTotalDp = basePositionWidthDp + baseCapsuleWidthDp + basePillsGapDp
                val fit = (availableWidthPx / density / baseTotalDp).coerceAtMost(1f)
                val visualScale = baseScale * fit
                val expectedHeight = (baseHeightDp * fit * density).roundToInt()
                    .coerceAtLeast(28.dpToPx())
                val expectedWidth = (basePositionWidthDp * fit * density).roundToInt()
                val expectedCapsuleWidth = (baseCapsuleWidthDp * fit * density).roundToInt()
                assertEquals("Position pill uses the selected width", expectedWidth, position.width)
                assertEquals("Capsule follows the original size", expectedCapsuleWidth, capsule.width)
                assertEquals("Pills use the same height", expectedHeight, capsule.height)
                assertEquals("Pills use the same height", expectedHeight, position.height)
                assertEquals("Left pill attaches to the left edge", 0f, capsule.x, 1f)
                assertEquals("Right pill attaches to the right edge",
                    screenWidth.toFloat(), position.x + position.width, 1f)
                assertTrue("Pills fit on screen", capsule.width + position.width <= availableWidthPx)
                val compact = visualScale < .65f
                val expectedIcon = ((if (compact) 12f else 18f) * visualScale * density)
                    .roundToInt().coerceAtLeast(12.dpToPx())
                for (id in listOf(R.id.iv_back_to_speech, R.id.iv_read_from_here)) {
                    val icon = root.findViewById<View>(id)
                    if (compact) {
                        assertEquals(View.GONE, icon.visibility)
                    } else {
                        assertTrue("Icons stay visible", icon.isVisible)
                        assertEquals("Icon scales with width", expectedIcon, icon.layoutParams.width)
                    }
                }
                val expectedTextSp = ((if (compact) 17f else 13f) * visualScale)
                    .coerceAtLeast(7f)
                for (id in listOf(R.id.tv_back_to_speech, R.id.tv_read_from_here)) {
                    val label = root.findViewById<TextView>(id)
                    val sp = label.textSize / activity.resources.displayMetrics.scaledDensity
                    assertTrue("Label scales with width: $sp vs $expectedTextSp",
                        abs(sp - expectedTextSp) <= .5f)
                }
                val rowBounds = Rect()
                assertTrue(position.getGlobalVisibleRect(rowBounds))
                actual = rowBounds
                val first = root.findViewById<View>(R.id.ll_back_to_speech)
                val last = root.findViewById<View>(R.id.ll_read_from_here)
                assertTrue("Existing menu actions remain visible", first.isVisible && last.isVisible)
                assertEquals(activity.getString(R.string.read_aloud_back_short),
                    root.findViewById<TextView>(R.id.tv_back_to_speech).text.toString())
                assertEquals(activity.getString(R.string.read_aloud_here_short),
                    root.findViewById<TextView>(R.id.tv_read_from_here).text.toString())
                assertEquals(activity.getString(R.string.immersive_listen),
                    root.findViewById<View>(R.id.iv_playback_cover)
                        .contentDescription.toString())
                assertEquals(activity.getString(R.string.read_aloud_from_here),
                    last.contentDescription.toString())
            }
            assertTrue("Row must be visible on screen", actual.width() > 0 && actual.height() > 0)
            instrumentDismissReadAloudDialog()
            await("read aloud dialog dismissed") { it.bottomDialog == 0 }
        }
    }

    @Test fun visibilitySwitchesAndWidthApplyWhileOpen() {
        instrumentation.runOnMainSync {
            playbackFlag("isRun", true)
            playbackFlag("pause", false)
            BaseReadAloudService.detachReadAloudFollow()
        }
        prefs.edit().putInt(PreferKey.readAloudControlsWidth, 180).commit()
        val dialog = openReadAloudDialog()
        await("controls row laid out") {
            it.bottomDialog == 1 &&
                it.findViewById<View>(R.id.ll_playback_position)?.isShown == true
        }
        await("open controls laid out") {
            it.findViewById<View>(R.id.ll_playback_position)?.width == 180.dpToPx()
        }
        scenario!!.onActivity { activity ->
            assertEquals(180.dpToPx(), activity.findViewById<View>(R.id.ll_playback_position).width)
            ReadAloudControlsDialog().showNow(activity.supportFragmentManager, "width-prefs")
        }
        await("preference dialog visible") { it.bottomDialog == 2 }
        scenario!!.onActivity { activity ->
            val prefsDialog = activity.supportFragmentManager.findFragmentByTag("width-prefs") as ReadAloudControlsDialog
            prefsDialog.childFragmentManager.executePendingTransactions()
            val fragment = prefsDialog.childFragmentManager.fragments.single() as
                ReadAloudControlsDialog.ControlsPreferenceFragment
            val width = checkNotNull(fragment.findPreference<SeekBarPreference>(PreferKey.readAloudControlsWidth))
            assertEquals(180, width.value)
            assertTrue(width.isEnabled)
            val screen = fragment.preferenceScreen
            assertNotNull(screen.findPreference<Preference>("readAloudControlsRealtime"))
            assertNotNull(screen.findPreference<Preference>("readAloudControlsPause"))
            assertNotNull(screen.findPreference<Preference>("readAloudControlsImmersive"))
            assertNotNull(screen.findPreference<Preference>("readAloudControlsPosition"))
            val opacity = checkNotNull(
                screen.findPreference<SeekBarPreference>(PreferKey.readAloudControlsOpacity)
            )
            assertEquals(90, opacity.value)
            assertNull(screen.findPreference<Preference>("readAloudControlsAutoHide"))
            assertNull(screen.findPreference<Preference>("readAloudControlsDrag"))
            assertNull(screen.findPreference<Preference>("readAloudControlsDock"))
            assertEquals(7, screen.preferenceCount)
            prefsDialog.dismissNow()
        }
        await("preference dialog dismissed") { it.bottomDialog == 1 }
        prefs.edit().putInt(PreferKey.readAloudControlsWidth, 120).commit()
        await("open controls row follows width change") {
            it.findViewById<View>(R.id.ll_playback_position)?.width == 120.dpToPx()
        }
        instrumentDismissReadAloudDialog()
        await("read aloud dialog dismissed") { it.bottomDialog == 0 }
    }

    @Test fun playbackControlsFollowVisibilitySwitches() {
        instrumentation.runOnMainSync {
            playbackFlag("isRun", true)
            playbackFlag("pause", false)
            BaseReadAloudService.detachReadAloudFollow()
        }
        val dialog = openReadAloudDialog()
        await("controls row laid out") {
            it.bottomDialog == 1 &&
                it.findViewById<View>(R.id.read_aloud_float_bar_container)?.isShown == true
        }
        scenario!!.onActivity { activity ->
            prefs.edit()
                .putBoolean(PreferKey.readAloudControlsPause, true)
                .putBoolean(PreferKey.readAloudControlsImmersive, true)
                .putBoolean(PreferKey.readAloudControlsPosition, true)
                .commit()
            val root = activity.findViewById<View>(R.id.read_aloud_float_bar_container)
            val dialogRoot = dialog.requireView()
            assertEquals(View.VISIBLE, root.visibility)
            assertEquals(View.VISIBLE, root.findViewById<View>(R.id.ll_playback_capsule).visibility)
            assertEquals(View.VISIBLE, root.findViewById<View>(R.id.ll_playback_position).visibility)
            assertEquals(View.VISIBLE, dialogRoot.findViewById<View>(R.id.ll_engine_row).visibility)
            prefs.edit()
                .putBoolean(PreferKey.readAloudControlsPause, false)
                .putBoolean(PreferKey.readAloudControlsImmersive, false)
                .putBoolean(PreferKey.readAloudControlsPosition, false)
                .commit()
            assertEquals(View.GONE, root.visibility)
            assertEquals(View.VISIBLE, dialogRoot.findViewById<View>(R.id.ll_engine_row).visibility)
            prefs.edit()
                .putBoolean(PreferKey.readAloudControlsPosition, true)
                .commit()
            assertEquals(View.VISIBLE, root.visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.ll_playback_capsule).visibility)
            assertEquals(View.VISIBLE, root.findViewById<View>(R.id.ll_playback_position).visibility)
            assertEquals(View.VISIBLE, dialogRoot.findViewById<View>(R.id.ll_engine_row).visibility)
            BaseReadAloudService.restoreReadAloudFollow()
        }
        await("position pill hides while following speech") {
            val root = it.findViewById<View>(R.id.read_aloud_float_bar_container)
            root.isShown && !root.findViewById<View>(R.id.ll_playback_position).isShown
        }
        instrumentDismissReadAloudDialog()
        await("read aloud dialog dismissed") { it.bottomDialog == 0 }
    }

    private fun openReadAloudDialog(): ReadAloudDialog {
        scenario!!.onActivity { it.showReadAloudDialog() }
        await("read aloud dialog visible") { it.bottomDialog == 1 }
        var result: ReadAloudDialog? = null
        scenario!!.onActivity { activity ->
            result = activity.supportFragmentManager.findFragmentByTag("ReadAloudDialog") as? ReadAloudDialog
        }
        return checkNotNull(result)
    }

    private fun instrumentDismissReadAloudDialog() {
        scenario!!.onActivity { activity ->
            (activity.supportFragmentManager.findFragmentByTag("ReadAloudDialog") as? ReadAloudDialog)
                ?.dismissAllowingStateLoss()
        }
    }

    private fun playbackFlag(name: String, value: Boolean) {
        BaseReadAloudService::class.java.getDeclaredField(name).apply { isAccessible = true }
            .setBoolean(null, value)
    }

    private fun await(description: String, timeoutMillis: Long = 10000, condition: (ReadBookActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        do {
            var ready = false
            scenario!!.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $description")
    }
}

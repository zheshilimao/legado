package io.legado.app.ui.main.my

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.widget.ListView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.legado.app.R
import io.legado.app.constant.AppConst.appInfo
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.storage.Restore
import io.legado.app.help.storage.writePreferenceSnapshot
import io.legado.app.lib.prefs.SwitchPreference
import io.legado.app.service.WebService
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.OtherConfigFragment
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.main.my.MyFragment.MyPreferenceFragment
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MyPageCustomizationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val prefs = context.defaultSharedPreferences
    private val savedPrefs = prefs.all
    private val savedLocal = LocalConfig.all
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        prefs.edit()
            .putBoolean(PreferKey.autoRefresh, false).putBoolean(PreferKey.autoCheckNewBackup, false)
            .putString(PreferKey.defaultHomePage, "my").commit()
        LocalConfig.edit().putBoolean("privacyPolicyOk", true)
            .putLong("appVersionCode", appInfo.versionCode).putString("password", "").commit()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitMain { it.isResumed && it.findPreference<Preference>("webService")?.isVisible == true }
    }

    @After fun cleanUp() {
        scenario?.close()
        prefs.edit().clear().apply { savedPrefs.forEach { (key, value) -> putValue(key, value) } }.commit()
        LocalConfig.edit().clear().apply { savedLocal.forEach { (key, value) -> putValue(key, value) } }.commit()
    }

    @Test fun settingsPanesFollowWindowSizeAndKeepTheActiveSection() {
        scenario?.close()
        scenario = null
        prefs.edit().remove(PreferKey.settingsTwoPane).commit()
        fun display(command: String): String {
            val fd = instrumentation.uiAutomation.executeShellCommand("wm $command")
            return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        }
        fun open(tag: String) = ActivityScenario.launch<ConfigActivity>(
            Intent(context, ConfigActivity::class.java).putExtra("configTag", tag)
        )
        fun chooseSection(title: Int) {
            onView(allOf(withText(title), isDescendantOfA(withId(R.id.config_navigation)))).perform(click())
        }
        val size = Regex("Override size: (\\d+x\\d+)").find(display("size"))?.groupValues?.get(1)
        val density = Regex("Override density: (\\d+)").find(display("density"))?.groupValues?.get(1)
        try {
            // Fixed density avoids the emulator's physical pixel limit for forced display sizes.
            display("density 160")
            display("size 720x960")
            open(ConfigTag.THEME_CONFIG).use { settings ->
                awaitSettings(ConfigTag.THEME_CONFIG, split = false)
                onView(withText(R.string.settings_two_pane)).perform(click())
                awaitSettings(ConfigTag.THEME_CONFIG, split = true)
                screenshot("settings-two-pane-portrait")

                chooseSection(R.string.cover_config)
                awaitSettings(ConfigTag.COVER_CONFIG, split = true)
                onView(allOf(withText(R.string.cover_font_config),
                    isDescendantOfA(withId(R.id.configFrameLayout)))).perform(click())
                awaitSettings(ConfigTag.COVER_FONT_CONFIG, split = true)
                var before: Fragment? = null
                settings.onActivity { before = it.supportFragmentManager.findFragmentById(R.id.configFrameLayout) }
                assertEquals(ConfigTag.COVER_FONT_CONFIG, before?.tag)
                chooseSection(R.string.cover_font_config)
                settings.onActivity {
                    assertSame(before, it.supportFragmentManager.findFragmentById(R.id.configFrameLayout))
                    assertEquals(ConfigTag.COVER_FONT_CONFIG, it.intent.getStringExtra("configTag"))
                }
                settings.recreate()
                awaitSettings(ConfigTag.COVER_FONT_CONFIG, split = true)
                display("size 960x720")
                awaitSettings(ConfigTag.COVER_FONT_CONFIG, split = true, landscape = true)
                screenshot("settings-two-pane-landscape")
                chooseSection(R.string.theme_setting)
                awaitSettings(ConfigTag.THEME_CONFIG, split = true, landscape = true)
                onView(withText(R.string.settings_two_pane)).perform(click())
                awaitSettings(ConfigTag.THEME_CONFIG, split = false, landscape = true)
                onView(withText(R.string.settings_two_pane)).perform(click())
                awaitSettings(ConfigTag.THEME_CONFIG, split = true, landscape = true)
                display("size 360x740")
                awaitSettings(ConfigTag.THEME_CONFIG, split = false, narrow = true)
                screenshot("settings-two-pane-narrow")
                onView(allOf(withText(R.string.welcome_style),
                    isDescendantOfA(withId(R.id.configFrameLayout)))).perform(click())
                awaitSettings(ConfigTag.WELCOME_CONFIG, split = false, narrow = true)
                pressBack()
                awaitSettings(ConfigTag.THEME_CONFIG, split = false, narrow = true)
            }
        } finally {
            display("size ${size ?: "reset"}")
            display("density ${density ?: "reset"}")
            instrumentation.waitForIdleSync()
        }
    }

    private fun awaitSettings(
        tag: String,
        split: Boolean,
        landscape: Boolean = false,
        narrow: Boolean = false,
    ) {
        val deadline = SystemClock.uptimeMillis() + 10000
        do {
            var ready = false
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED).filterIsInstance<ConfigActivity>()
                    .singleOrNull() ?: return@runOnMainSync
                val navigation = activity.findViewById<ListView>(R.id.config_navigation)
                val detail = activity.findViewById<View>(R.id.configFrameLayout)
                val row = detail.parent as View
                val fragment = activity.supportFragmentManager.findFragmentById(detail.id) ?: return@runOnMainSync
                ready = activity.hasWindowFocus() && fragment.tag == tag && fragment.isVisible &&
                    (fragment.view?.height ?: 0) > 0 && detail.width > 0 &&
                    (row.width / activity.resources.displayMetrics.density < 600) == narrow &&
                    (row.width > row.height) == landscape && navigation.isShown == split &&
                    if (split) {
                        navigation.childCount > 0 && navigation.right <= detail.left &&
                            navigation.checkedItemPosition >= 0 &&
                            navigation.getItemAtPosition(navigation.checkedItemPosition) == activity.title.toString()
                    } else detail.width == row.width
            }
            if (ready) return
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Settings did not reach $tag, split=$split, landscape=$landscape, narrow=$narrow")
    }

    @Test fun removedMyEntriesAreAbsent() {
        lateinit var my: MyPreferenceFragment
        scenario!!.onActivity { my = main(it) }
        listOf(
            "autoTaskManage", "autoTaskService", "mcpService", "fileManage",
            "themeMode", "txtTocRuleManage", "replaceManage", "dictRuleManage",
        ).forEach {
            assertNull("My page should not expose $it", my.findPreference<Preference>(it))
        }
        assertNotNull(my.findPreference<Preference>("ruleManage"))
    }

    @Test fun myLayoutGroupsEntriesIntoGeneralAndFunctionSettings() {
        lateinit var my: MyPreferenceFragment
        scenario!!.onActivity { my = main(it) }
        val screen = my.preferenceScreen
        assertEquals(2, screen.preferenceCount)
        val general = screen.getPreference(0) as PreferenceCategory
        val functions = screen.getPreference(1) as PreferenceCategory
        assertEquals(context.getString(R.string.my_general), general.title)
        assertEquals(context.getString(R.string.my_function_settings), functions.title)
        fun keys(group: PreferenceCategory) =
            (0 until group.preferenceCount).map { group.getPreference(it).key }
        assertEquals(
            listOf("bookSourceManage", "ruleManage", "bookmark", "readRecord"),
            keys(general),
        )
        assertEquals(
            listOf("theme_setting", "web_dav_setting", "setting", "webService", "about"),
            keys(functions),
        )
        assertEquals(context.getString(R.string.bookmark_manage), my.findPreference<Preference>("bookmark")?.title)
    }

    @android.annotation.SuppressLint("RestrictedApi")
    @Test fun webLanAccessDefaultsOnAndNeverStartsWeb() {
        val lanKey = PreferKey.webLanAccess
        scenario?.close()
        scenario = null
        assertFalse("Web must be stopped before changing access settings", WebService.isRun)
        prefs.edit().remove(lanKey).commit()
        val intent = Intent(context, ConfigActivity::class.java)
            .putExtra("configTag", ConfigTag.OTHER_CONFIG)
        ActivityScenario.launch<ConfigActivity>(intent).use { settings ->
            fun checkOptions(lan: Boolean) {
                instrumentation.waitForIdleSync()
                settings.onActivity {
                    val fragment = it.supportFragmentManager.findFragmentByTag(ConfigTag.OTHER_CONFIG)
                        as OtherConfigFragment
                    assertEquals(lan, fragment.findPreference<SwitchPreference>(lanKey)!!.isChecked)
                    listOf(
                        "webAuthEnabled", "webSessionMinutes", "webPort", "mcpPort",
                        "jsSourceApiTokenRequired", "jsSourceApiTokenManual",
                        "webServiceAutoStart", "mcpServiceAutoStart",
                        "autoUpdateVariant", "liveUpdateNotifications",
                    ).forEach { key ->
                        assertNull("Other settings should not expose $key", fragment.findPreference<Preference>(key))
                    }
                    val list = fragment.listView
                    val adapter = list.adapter as PreferenceGroupAdapter
                    val position = adapter.getPreferenceAdapterPosition(lanKey)
                    assertTrue(position >= 0)
                    (list.layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(position, list.height / 8)
                }
                onView(withText(R.string.web_lan_access)).check(matches(isCompletelyDisplayed()))
                assertEquals(lan, AppConfig.webLanAccess)
                assertFalse(WebService.isRun)
            }
            checkOptions(lan = true)
            screenshot("web-access-default")
            onView(withText(R.string.web_lan_access)).perform(click())
            checkOptions(lan = false)
            settings.recreate()
            checkOptions(lan = false)
            onView(withText(R.string.web_lan_access)).perform(click())
            checkOptions(lan = true)
        }
    }

    @Test fun realConfigRestoreKeepsLocalWebSettingsAndRestoresPreferences() {
        val directory = File(context.cacheDir, "my-page-backup-${UUID.randomUUID()}").apply { mkdirs() }
        val webLan = AppConfig.webLanAccess
        val webDangerous = AppConfig.webDangerousOps
        val webRunning = WebService.isRun
        val savedWebService = prefs.getBoolean(PreferKey.webService, false)
        try {
            writePreferenceSnapshot(context, directory.absolutePath, "config") {
                putBoolean(PreferKey.webLanAccess, !webLan)
                putBoolean(PreferKey.webDangerousOps, !webDangerous)
                putBoolean(PreferKey.webService, !webRunning)
                putBoolean("enableReadRecord", true)
            }
            runBlocking(Dispatchers.IO) { Restore.restoreLocked(directory.absolutePath) }
            assertTrue(prefs.getBoolean("enableReadRecord", false))
            assertEquals(webLan, AppConfig.webLanAccess)
            assertEquals(webDangerous, AppConfig.webDangerousOps)
            assertEquals(savedWebService, prefs.getBoolean(PreferKey.webService, false))
            assertEquals(webRunning, WebService.isRun)
            writePreferenceSnapshot(context, directory.absolutePath, "config") {
                putBoolean("enableReadRecord", false)
            }
            runBlocking(Dispatchers.IO) { Restore.restoreLocked(directory.absolutePath) }
            assertFalse(prefs.getBoolean("enableReadRecord", true))
        } finally { directory.deleteRecursively() }
    }

    private fun main(activity: MainActivity): MyPreferenceFragment = activity.supportFragmentManager.fragments
        .filterIsInstance<MyFragment>().single().childFragmentManager.findFragmentByTag("prefFragment") as MyPreferenceFragment

    private fun awaitMain(condition: (MyPreferenceFragment) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        do {
            var ready = false
            scenario!!.onActivity { activity -> ready = runCatching { condition(main(activity)) }.getOrDefault(false) }
            if (ready) return
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("My page did not reach the expected state")
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.getExternalFilesDir("ui-regression"), "$name.png").outputStream()
                .use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }

    private fun SharedPreferences.Editor.putValue(key: String, value: Any?) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is String -> putString(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is Set<*> -> { @Suppress("UNCHECKED_CAST") putStringSet(key, value as Set<String>) }
        }
    }
}

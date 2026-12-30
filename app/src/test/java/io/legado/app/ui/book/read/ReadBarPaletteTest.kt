package io.legado.app.ui.book.read

import android.graphics.Color
import com.google.android.material.color.utilities.ColorUtils.lstarFromArgb
import com.google.android.material.color.utilities.Contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@Suppress("RestrictedApi")
class ReadBarPaletteTest {
    private val lightPage = 0xFFF5E6C8.toInt()
    private val darkPage = 0xFF172032.toInt()
    private val lightText = 0xFF2B2118.toInt()
    private val darkText = 0xFFB2D7B6.toInt()

    @Test
    fun `light and dark reading backgrounds tint the bottom bar`() {
        val light = ReadBarPalette.resolve(
            themeBackground = 0xFFF5F5F5.toInt(),
            themeToolbar = 0xFFEEEEEE.toInt(),
            pageBackground = lightPage,
            pageText = lightText,
        )
        val dark = ReadBarPalette.resolve(
            themeBackground = 0xFF121212.toInt(),
            themeToolbar = 0xFF424242.toInt(),
            pageBackground = darkPage,
            pageText = darkText,
        )
        assertNotEquals(light.background, dark.background)
        assertNotEquals(lightPage, light.background)
        assertNotEquals(darkPage, dark.background)
        assertNotEquals(light.cardBackground, light.background)
        assertNotEquals(dark.cardBackground, dark.background)
        assertEquals(lightText, light.text)
        assertEquals(darkText, dark.text)
        assertEquals(255, light.background ushr 24)
        assertEquals(255, dark.background ushr 24)
        assertEquals(255, light.cardBackground ushr 24)
        checkContrast(light)
        checkContrast(dark)
    }

    @Test
    fun `exact page mode keeps the page color and corrects low contrast text`() {
        val palette = ReadBarPalette.resolve(
            themeBackground = Color.WHITE,
            themeToolbar = 0xFFEEEEEE.toInt(),
            pageBackground = lightPage,
            pageText = 0x44F5E6C8.toInt(),
            exactPageColor = true,
        )
        assertEquals(lightPage, palette.background)
        checkContrast(palette)
    }

    @Test
    fun `missing page colors fall back to the theme toolbar`() {
        val palette = ReadBarPalette.resolve(
            themeBackground = 0xFFF5F5F5.toInt(),
            themeToolbar = 0xFFEEEEEE.toInt(),
        )
        assertEquals(0xFFEEEEEE.toInt(), palette.background)
        checkContrast(palette)
    }

    @Test
    fun `bottom bar layouts and sources share the palette and six dp spacing`() {
        val dialog = projectFile("src/main/res/layout/dialog_read_aloud.xml")
        val menu = projectFile("src/main/res/layout/view_read_menu.xml")
        val dialogRoot = dialog.substringAfter("<LinearLayout").substringBefore(">")
        assertTrue(dialogRoot.contains("android:paddingBottom=\"6dp\""))
        val bottomBar = menu.substringAfter("@+id/ll_bottom_bg\"").substringBefore(">")
        assertTrue(bottomBar.contains("android:paddingBottom=\"6dp\""))
        assertTrue(projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudDialog.kt"
        ).contains("ReadBarPalette.current(requireContext())"))
        assertTrue(projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadMenu.kt"
        ).contains("ReadBarPalette.current(context, exactPageColor = immersiveMenu)"))
        assertTrue(projectFile(
            "src/main/java/io/legado/app/ui/book/read/SearchMenu.kt"
        ).contains("ReadBarPalette.current(context)"))
        assertTrue(projectFile(
            "src/main/java/io/legado/app/ui/book/read/BaseReadBookActivity.kt"
        ).contains("ReadBarPalette.current(this).background"))
    }

    @Test
    fun `reading setting and style dialogs follow the page palette`() {
        val moreConfig = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/MoreConfigDialog.kt"
        )
        val styleDialog = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadStyleDialog.kt"
        )
        val aloudConfig = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudConfigDialog.kt"
        )
        val paletteController = projectFile(
            "src/main/java/io/legado/app/ui/book/read/config/ReadPreferencePaletteController.kt"
        )
        val bookActivity = projectFile(
            "src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt"
        )

        assertTrue(moreConfig.contains("ReadBarPalette.current(requireContext()).background"))
        assertTrue(moreConfig.contains("ReadPreferencePaletteController(listView, palette)"))
        assertTrue(moreConfig.contains("listView.setEdgeEffectColor(palette.accent)"))
        assertTrue(styleDialog.contains("palette = ReadBarPalette.current(requireContext())"))
        assertTrue(styleDialog.contains("rootView.setBackgroundColor(bg)"))
        assertTrue(styleDialog.contains("it.applyPalette(textColor, accentColor)"))
        assertTrue(styleDialog.contains("cbShareLayout.applyPalette("))
        assertTrue(styleDialog.contains("palette.accent"))
        assertTrue(aloudConfig.contains("ReadBarPalette.current(requireContext()).background"))
        assertTrue(aloudConfig.contains("ReadPreferencePaletteController(listView, palette)"))
        assertTrue(paletteController.contains("androidx.preference.R.id.seekbar_value"))
        assertTrue(paletteController.contains("androidx.preference.R.id.seekbar"))
        assertTrue(paletteController.contains("preference_divider_above"))
        assertTrue(bookActivity.contains("fragment is MoreConfigDialog"))
        assertTrue(bookActivity.contains("fragment is ReadStyleDialog"))
        assertTrue(bookActivity.contains("readAloudConfigDialog.dismissAllowingStateLoss()"))
    }

    private fun checkContrast(palette: ReadBarPalette) = with(palette) {
        fun checkPair(text: Int, surface: Int) {
            assertEquals(255, text ushr 24)
            assertTrue(Contrast.ratioOfTones(lstarFromArgb(text), lstarFromArgb(surface)) >= 4.5)
        }
        checkPair(text, background)
        checkPair(text, cardBackground)
    }

    private fun projectFile(pathInApp: String): String {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .first { it.isFile }
            .readText()
    }
}

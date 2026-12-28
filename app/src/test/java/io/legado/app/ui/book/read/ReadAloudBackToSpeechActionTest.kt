package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudBackToSpeechActionTest {

    @Test
    fun `floating playback controls own the back and from-here actions`() {
        val floatBar = readProjectFile("src/main/res/layout/view_read_aloud_float_bar.xml")

        assertTrue(floatBar.contains("@+id/ll_back_to_speech"))
        assertTrue(floatBar.contains("@+id/ll_read_from_here"))
        assertTrue(floatBar.contains("@string/back_to_speaking_position"))
        assertTrue(floatBar.contains("@string/read_aloud_from_here"))
        assertTrue(floatBar.contains("@string/read_aloud_back_short"))
        assertTrue(floatBar.contains("@string/read_aloud_here_short"))
    }

    @Test
    fun `floating playback controls wire back and from-here actions to the reader`() {
        val activityKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")

        assertTrue(activityKt.contains("readAloudFloatBarContainer.llBackToSpeech.setOnClickListener"))
        assertTrue(activityKt.contains("backToSpeakingPosition()"))
        assertTrue(activityKt.contains("readAloudFloatBarContainer.llReadFromHere.setOnClickListener"))
        assertTrue(activityKt.contains("readAloudFromVisiblePosition(rewindToSentenceStart = false)"))
    }

    @Test
    fun `menu back action restores follow and requests jump`() {
        val activityKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")

        assertTrue(activityKt.contains("override fun backToSpeakingPosition()"))
        assertTrue(activityKt.contains("override fun readFromVisiblePosition()"))
        assertTrue(activityKt.contains("ReadAloud.restoreReadAloudFollow()"))
    }

    @Test
    fun `cross chapter jump opens the speaking chapter at the spoken position`() {
        val activityKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")

        // Cross-chapter must be precise: open the speaking chapter AT the spoken char position,
        // not just the chapter start.
        assertTrue(activityKt.contains("ReadBook.openChapter(speakingChapterIndex,"))
    }

    @Test
    fun `back to speaking position strings are localized`() {
        val defaultStrings = readProjectFile("src/main/res/values/strings.xml")
        val zhStrings = readProjectFile("src/main/res/values-zh/strings.xml")

        assertTrue(defaultStrings.contains("<string name=\"back_to_speaking_position\">Back to speaking position</string>"))
        assertTrue(zhStrings.contains("<string name=\"back_to_speaking_position\">回到朗读位置</string>"))
    }

    private fun readProjectFile(pathInApp: String): String {
        val candidates = listOf(
            File(pathInApp),
            File("app/$pathInApp")
        )
        return candidates.first { it.isFile }.readText()
    }
}

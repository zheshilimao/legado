package io.legado.app.ui.book.read.config

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudDialogStyleTest {

    @Test
    fun `read aloud related dialogs disable window animations`() {
        val paths = listOf(
            "src/main/java/io/legado/app/ui/book/read/config/SpeakEngineDialog.kt",
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudConfigDialog.kt",
            "src/main/java/io/legado/app/ui/font/FontSelectDialog.kt",
            "src/main/java/io/legado/app/ui/widget/dialog/SleepTimerDialog.kt",
            "src/main/java/io/legado/app/ui/book/read/config/ReadAloudSpeedDialog.kt",
        )
        paths.forEach { path ->
            val source = listOf(File(path), File("app/$path"))
                .firstOrNull { it.isFile }
                ?.readText()
                ?: error("Missing project file: $path")
            val onStart = source.substringAfter("override fun onStart()")
                .substringBefore("override fun ")
            assertTrue("$path should disable window animations", onStart.contains("setWindowAnimations(0)"))
        }
    }
}

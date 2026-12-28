package io.legado.app.help.config

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadConfigDefaultLayoutTest {

    private fun assetFile(relative: String): File = listOf(
        File("app/$relative"),
        File(relative),
    ).first { it.isFile }

    @Test
    fun `built in layouts place fangqidian first and wechat reading second`() {
        val asset = assetFile("src/main/assets/defaultData/readConfig.json")
        val array = JsonParser.parseString(asset.readText()).asJsonArray
        val names = array.map { it.asJsonObject.get("name").asString }
        assertEquals("仿起点", names[0])
        assertEquals("微信读书", names[1])
        assertEquals(listOf("仿起点", "微信读书", "预设1", "预设2", "预设3", "预设4", "预设5"), names)

        val first = array[0].asJsonObject
        assertEquals(1, first.get("bgType").asInt)
        assertEquals("仿起点.jpg", first.get("bgStr").asString)
        assertEquals(1, first.get("bgTypeNight").asInt)
        assertEquals("仿起点_夜间.jpg", first.get("bgStrNight").asString)
        assertTrue(assetFile("src/main/assets/bg/仿起点.jpg").length() > 0)
        assertTrue(assetFile("src/main/assets/bg/仿起点_夜间.jpg").length() > 0)
    }

    @Test
    fun `legacy saved layouts gain fangqidian at front and keep wechat reading second`() {
        val defaults = listOf(
            ReadBookConfig.Config(name = "仿起点"),
            ReadBookConfig.Config(name = "微信读书"),
            ReadBookConfig.Config(name = "预设1"),
        )
        val configs = mutableListOf(
            ReadBookConfig.Config(name = "微信读书", textSize = 24),
            ReadBookConfig.Config(name = "预设1", textSize = 20),
            ReadBookConfig.Config(name = "我的排版", textSize = 18),
        )

        assertTrue(ensureFangqidianBuiltInLayout(configs, defaults))
        assertEquals(listOf("仿起点", "微信读书", "预设1", "我的排版"), configs.map { it.name })
        assertEquals(24, configs[1].textSize)
        assertEquals(18, configs[3].textSize)
        assertFalse(ensureFangqidianBuiltInLayout(configs, defaults))
        assertEquals(listOf("仿起点", "微信读书", "预设1", "我的排版"), configs.map { it.name })
    }
}

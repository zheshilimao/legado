package io.legado.app.ui.book.read

/**
 * 朗读播放控件只在朗读进行中且朗读菜单可见时显示。
 * 左侧胶囊是否显示由暂停/继续、沉浸听书开关决定；
 * 「原进度/从本页」胶囊只在脱离朗读跟随位置时显示，避免在原进度页面重复提供无意义入口。
 */
object ReadAloudBarVisibility {
    fun shouldShow(
        isRun: Boolean,
        following: Boolean,
        menuVisible: Boolean,
        pauseEnabled: Boolean = true,
        positionEnabled: Boolean = true,
        immersiveEnabled: Boolean = pauseEnabled,
    ): Boolean = isRun && menuVisible &&
        (pauseEnabled || immersiveEnabled || (positionEnabled && !following))
}

package io.legado.app.ui.book.read

import android.content.Context
import androidx.annotation.ColorInt
import androidx.core.graphics.toColorInt
import com.google.android.material.color.utilities.ColorUtils.lstarFromArgb
import com.google.android.material.color.utilities.Contrast
import com.google.android.material.color.utilities.Hct
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.ColorUtils.stripAlpha
import io.legado.app.utils.getCompatColor

/** Colors for the bottom reading bar and its dialogs, aligned with the current page. */
@Suppress("RestrictedApi")
internal data class ReadBarPalette(
    @param:ColorInt val background: Int,
    @param:ColorInt val text: Int,
    @param:ColorInt val cardBackground: Int,
    @param:ColorInt val accent: Int,
) {
    companion object {
        fun current(context: Context, exactPageColor: Boolean = false): ReadBarPalette {
            if (AppConfig.isEInkMode) {
                val bg = context.bottomBackground
                val text = context.getPrimaryTextColor(ColorUtils.isColorLight(bg))
                return ReadBarPalette(
                    background = stripAlpha(bg),
                    text = text,
                    cardBackground = stripAlpha(context.getCompatColor(R.color.background_card)),
                    accent = resolveAccent(context.accentColor, bg, text),
                )
            }
            val page = currentPageColors()
            return resolve(
                themeBackground = context.backgroundColor,
                themeToolbar = context.bottomBackground,
                pageBackground = page?.first,
                pageText = page?.second,
                exactPageColor = exactPageColor,
                themeAccent = context.accentColor,
            )
        }

        private fun currentPageColors(): Pair<Int, Int?>? {
            val config = ReadBookConfig.durConfig
            val pageBackground = if (config.curBgType() == 0) {
                runCatching { config.curBgStr().toColorInt() }.getOrNull()
            } else {
                ReadBookConfig.bgMeanColor.takeIf { it != 0 }
            } ?: return null
            val pageText = runCatching { config.curTextColor() }.getOrNull()
            return pageBackground to pageText
        }

        fun resolve(
            @ColorInt themeBackground: Int,
            @ColorInt themeToolbar: Int,
            pageBackground: Int? = null,
            pageText: Int? = null,
            exactPageColor: Boolean = false,
            @ColorInt themeAccent: Int? = null,
        ): ReadBarPalette {
            val base = stripAlpha(pageBackground ?: themeBackground)
            val baseHct = Hct.fromInt(base)
            val dark = baseHct.tone < 50.0
            fun shifted(hct: Hct, delta: Double) = Hct.from(
                hct.hue,
                hct.chroma,
                (hct.tone + delta).coerceIn(0.0, 100.0),
            ).toInt()
            val bar = when {
                pageBackground == null -> stripAlpha(themeToolbar)
                exactPageColor -> base
                else -> shifted(baseHct, if (dark) 5.0 else -3.0)
            }
            val barHct = Hct.fromInt(bar)
            val barDark = barHct.tone < 50.0
            val card = shifted(barHct, if (barDark) 6.0 else -5.0)
            val fallbackText = if (barDark) 0xFFE6E6E6.toInt() else 0xFF262626.toInt()
            val text = readable(pageText ?: fallbackText, bar, card)
            return ReadBarPalette(
                background = bar,
                text = text,
                cardBackground = card,
                accent = resolveAccent(themeAccent ?: text, bar, text),
            )
        }

        // 控件强调色沿用主题色，但必须能在弹窗背景上辨认；不足时退回正文色。
        private fun resolveAccent(
            @ColorInt accent: Int,
            @ColorInt background: Int,
            @ColorInt fallback: Int,
        ): Int {
            val candidate = stripAlpha(accent)
            val ratio = Contrast.ratioOfTones(lstarFromArgb(candidate), lstarFromArgb(background))
            return if (ratio >= 2.5) candidate else fallback
        }

        // 使用最终不透明颜色，确保在底栏和卡片上都有足够对比度。
        private fun readable(@ColorInt preferred: Int, vararg backgrounds: Int): Int {
            val candidates = intArrayOf(
                stripAlpha(preferred),
                android.graphics.Color.BLACK,
                android.graphics.Color.WHITE,
            )
            fun ratio(text: Int, surface: Int): Double =
                Contrast.ratioOfTones(lstarFromArgb(text), lstarFromArgb(surface))
            return candidates.firstOrNull { candidate ->
                backgrounds.all { ratio(candidate, it) >= 4.5 }
            } ?: candidates.maxBy { candidate ->
                backgrounds.minOf { ratio(candidate, it) }
            }
        }
    }
}

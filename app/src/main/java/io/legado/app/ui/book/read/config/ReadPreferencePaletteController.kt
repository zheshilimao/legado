package io.legado.app.ui.book.read.config

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.ui.book.read.ReadBarPalette
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.applyTint
import io.legado.app.utils.dpToPx

/** 让偏好列表的每一行跟随阅读底部弹窗配色，覆盖自定义偏好与系统偏好控件。 */
internal class ReadPreferencePaletteController(
    private val listView: RecyclerView,
    private val palette: ReadBarPalette,
) : RecyclerView.OnChildAttachStateChangeListener {

    private val dataObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = decorateSoon()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = decorateSoon()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = decorateSoon()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = decorateSoon()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = decorateSoon()
    }
    private val decorateRunnable = Runnable { decorateVisibleRows() }
    private val secondaryText = ColorUtils.withAlpha(palette.text, 0.78f)
    private val dividerColor = ColorUtils.withAlpha(
        ColorUtils.shiftColor(
            palette.background,
            if (ColorUtils.isColorLight(palette.background)) 0.95f else 1.05f,
        ),
        0.5f,
    )

    fun attach() {
        listView.addOnChildAttachStateChangeListener(this)
        listView.adapter?.registerAdapterDataObserver(dataObserver)
        decorateSoon()
    }

    fun detach() {
        listView.removeOnChildAttachStateChangeListener(this)
        listView.adapter?.unregisterAdapterDataObserver(dataObserver)
        listView.removeCallbacks(decorateRunnable)
    }

    private fun decorateSoon() {
        listView.removeCallbacks(decorateRunnable)
        listView.post(decorateRunnable)
    }

    private fun decorateVisibleRows() {
        for (index in 0 until listView.childCount) {
            decorateRow(listView.getChildAt(index))
        }
    }

    override fun onChildViewAttachedToWindow(view: View) = decorateRow(view)

    override fun onChildViewDetachedFromWindow(view: View) = Unit

    private fun decorateRow(row: View) {
        row.background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.withAlpha(palette.text, 0.10f)),
            ColorDrawable(Color.TRANSPARENT),
            null,
        )
        val categoryTitle = row.findViewById<TextView>(R.id.preference_title)
        val dividerAbove = row.findViewById<View>(R.id.preference_divider_above)
        if (dividerAbove != null) {
            categoryTitle?.setTextColor(palette.accent)
            categoryTitle?.background = null
            dividerAbove.setBackgroundColor(dividerColor)
            row.findViewById<View>(R.id.preference_divider_below)
                ?.setBackgroundColor(dividerColor)
            return
        }
        categoryTitle?.setTextColor(palette.text)
        row.findViewById<TextView>(R.id.preference_desc)?.setTextColor(secondaryText)
        row.findViewById<ImageView>(R.id.preference_icon)?.setColorFilter(palette.accent)
        row.findViewById<TextView>(R.id.tv_seek_value)?.setTextColor(palette.text)
        row.findViewById<ImageView>(R.id.iv_seek_reduce)
            ?.setColorFilter(palette.text)
        row.findViewById<ImageView>(R.id.iv_seek_plus)
            ?.setColorFilter(palette.text)
        row.findViewById<TextView>(R.id.text_view)?.apply {
            setTextColor(palette.text)
            background = pillBackground()
        }
        // androidx.preference.SeekBarPreference 的内置控件
        row.findViewById<TextView>(android.R.id.title)?.setTextColor(palette.text)
        row.findViewById<TextView>(android.R.id.summary)?.setTextColor(secondaryText)
        row.findViewById<TextView>(androidx.preference.R.id.seekbar_value)
            ?.setTextColor(palette.text)
        row.findViewById<SeekBar>(androidx.preference.R.id.seekbar)?.applyTint(
            palette.accent,
            ColorUtils.isColorLight(palette.text),
        )
        row.findViewById<SwitchCompat>(androidx.preference.R.id.switchWidget)?.applyTint(
            palette.accent,
            ColorUtils.isColorLight(palette.text),
        )
    }

    private fun pillBackground(): RippleDrawable {
        val radius = 16f.dpToPx()
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(palette.cardBackground)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(ColorUtils.withAlpha(palette.text, 0.12f)),
            content,
            mask,
        )
    }
}

package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.widget.TooltipCompat
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.databinding.DialogReadAloudBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBarPalette
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.dialog.SleepTimerDialog
import io.legado.app.utils.*
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.util.Locale


class ReadAloudDialog : BaseDialogFragment(R.layout.dialog_read_aloud),
    SpeakEngineDialog.CallBack,
    SleepTimerDialog.CallBack,
    ReadAloudSpeedDialog.CallBack {
    private val callBack: CallBack? get() = activity as? CallBack
    private val binding by viewBinding(DialogReadAloudBinding::bind)
    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            setBackgroundDrawableResource(R.color.background)
            decorView.setPadding(0, 0, 0, 0)
            val attr = attributes
            attr.dimAmount = 0.0f
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        binding.rootView.post { notifyMenuLayoutChanged() }
    }

    private fun notifyMenuLayoutChanged() {
        (activity as? ReadBookActivity)?.onReadAloudMenuLayoutChanged()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as ReadBookActivity).bottomDialog--
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bottomDialog = (activity as ReadBookActivity).bottomDialog++
        if (bottomDialog > 0) {
            dismiss()
            return
        }
        applyPalette(ReadBarPalette.current(requireContext()))
        binding.rootView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                binding.rootView.post { notifyMenuLayoutChanged() }
            }
        }
        initData()
        initEvent()
    }

    private fun applyPalette(palette: ReadBarPalette) = binding.run {
        val bg = palette.background
        val textColor = palette.text
        rootView.setBackgroundColor(bg)
        tvPre.setTextColor(textColor)
        tvNext.setTextColor(textColor)
        ivPlayPrev.setColorFilter(textColor)
        ivPlayPause.setColorFilter(textColor)
        ivPlayNext.setColorFilter(textColor)
        ivStop.setColorFilter(textColor)
        ivTimer.setColorFilter(textColor)
        tvTimer.setTextColor(textColor)
        ivTtsSpeed.setColorFilter(textColor)
        tvTtsSpeed.setTextColor(textColor)
        tvTtsSpeedValue.setTextColor(textColor)
        ivCatalog.setColorFilter(textColor)
        tvCatalog.setTextColor(textColor)
        ivMainMenu.setColorFilter(textColor)
        tvMainMenu.setTextColor(textColor)
        ivToBackstage.setColorFilter(textColor)
        tvToBackstage.setTextColor(textColor)
        ivSetting.setColorFilter(textColor)
        tvSetting.setTextColor(textColor)
        ivEngine.setColorFilter(textColor)
        tvEngineName.setTextColor(textColor)
        ivImmersiveListen.setColorFilter(textColor)
        tvImmersiveListen.setTextColor(textColor)
        viewAloudDivider.setBackgroundColor(ColorUtils.withAlpha(textColor, 0.15f))
        fun card(radiusDp: Float, strokeDp: Float = 0f): RippleDrawable {
            val content = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusDp.dpToPx()
                setColor(palette.cardBackground)
                if (strokeDp > 0f) {
                    setStroke(strokeDp.dpToPx().toInt(), ColorUtils.withAlpha(textColor, 0.2f))
                }
            }
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusDp.dpToPx()
                setColor(android.graphics.Color.WHITE)
            }
            return RippleDrawable(
                ColorStateList.valueOf(ColorUtils.withAlpha(textColor, 0.12f)),
                content,
                mask,
            )
        }
        llEngine.background = card(12f)
        llImmersiveListen.background = card(12f)
        llTimer.background = card(10f, 0.8f)
        llTtsSpeechRate.background = card(10f, 0.8f)
    }

    private fun initData() = binding.run {
        upEngineName()
        upPlayState()
        upStopText()
        upTtsSpeechRateSummary()
    }

    private fun initEvent() = binding.run {
        llMainMenu.setOnClickListener {
            callBack?.showMenuBar()
            dismissAllowingStateLoss()
        }
        llSetting.setOnClickListener {
            ReadAloudConfigDialog().show(childFragmentManager, "readAloudConfigDialog")
        }
        llEngine.setOnClickListener {
            SpeakEngineDialog().show(childFragmentManager, "speakEngineDialog")
        }
        llImmersiveListen.setOnClickListener {
            callBack?.openImmersiveListen()
            dismissAllowingStateLoss()
        }
        tvPre.setOnClickListener {
            if (ReadAloud.followReadAloudPosition) {
                ReadAloud.prevChapter(requireContext())
            } else {
                ReadBook.moveToPrevChapter(upContent = true, toLast = false)
            }
        }
        tvNext.setOnClickListener {
            if (ReadAloud.followReadAloudPosition) {
                ReadAloud.nextChapter(requireContext())
            } else {
                ReadBook.moveToNextChapter(upContent = true)
            }
        }
        ivStop.setOnClickListener {
            ReadAloud.stop(requireContext())
            dismissAllowingStateLoss()
        }
        ivPlayPause.setOnClickListener { callBack?.onClickReadAloud() }
        ivPlayPrev.setOnClickListener { ReadAloud.prevParagraph(requireContext()) }
        ivPlayNext.setOnClickListener { ReadAloud.nextParagraph(requireContext()) }
        llCatalog.setOnClickListener { callBack?.openChapterList() }
        llToBackstage.setOnClickListener { callBack?.finish() }
        llTimer.setOnClickListener {
            showDialogFragment(
                SleepTimerDialog.newInstance(
                    BaseReadAloudService.timeMinute,
                    BaseReadAloudService.chapterToStop,
                )
            )
        }
        llTtsSpeechRate.setOnClickListener {
            ReadAloudSpeedDialog().show(childFragmentManager, "readAloudSpeedDialog")
        }
    }

    private fun upEngineName() {
        val engineName = ReadAloud.getEngineName(requireContext())
        binding.llEngine.contentDescription = "${getString(R.string.speak_engine)}: $engineName"
    }

    override fun upSpeakEngineSummary() {
        upEngineName()
    }

    private fun upPlayState() {
        val paused = BaseReadAloudService.pause
        val iconRes = if (!paused) R.drawable.ic_pause_24dp else R.drawable.ic_play_24dp
        val descRes = if (!paused) R.string.pause else R.string.resume
        binding.ivPlayPause.setImageResource(iconRes)
        binding.ivPlayPause.contentDescription = getString(descRes)
        TooltipCompat.setTooltipText(
            binding.ivPlayPause,
            binding.ivPlayPause.contentDescription,
        )
        val textColor = ReadBarPalette.current(requireContext()).text
        binding.ivPlayPause.setColorFilter(textColor)
    }

    private fun upStopText() = binding.run {
        val value = when {
            BaseReadAloudService.chapterToStop > 0 -> getString(
                R.string.sleep_timer_chapters,
                BaseReadAloudService.chapterToStop,
            )

            BaseReadAloudService.timeMinute > 0 -> getString(
                R.string.timer_m,
                BaseReadAloudService.timeMinute,
            )

            !BaseReadAloudService.isRun && AppConfig.ttsTimer > 0 -> getString(
                R.string.timer_m,
                AppConfig.ttsTimer,
            )

            else -> null
        }
        tvTimer.text = if (value == null) {
            getString(R.string.set_timer)
        } else {
            "${getString(R.string.set_timer)} $value"
        }
        llTimer.contentDescription = tvTimer.text
    }

    private fun upTtsSpeechRateSummary() = binding.run {
        val value = if (AppConfig.ttsFlowSys) {
            getString(R.string.flow_sys)
        } else {
            String.format(Locale.ROOT, "%.1fx", (AppConfig.ttsSpeechRate + 5) / 10f)
        }
        tvTtsSpeedValue.text = value
        llTtsSpeechRate.contentDescription = "${getString(R.string.read_aloud_speed)} $value"
    }

    private fun upTtsSpeechRate() {
        ReadAloud.upTtsSpeechRate(requireContext())
        if (!BaseReadAloudService.pause) {
            ReadAloud.pause(requireContext())
            ReadAloud.resume(requireContext())
        }
    }

    override fun onSpeechRateChanged() {
        upTtsSpeechRate()
        upTtsSpeechRateSummary()
    }

    override fun onSleepTimerMinute(minute: Int) {
        AppConfig.ttsTimer = minute
        ReadAloud.setTimer(requireContext(), minute)
        upStopText()
    }

    override fun onSleepTimerChapter(count: Int) {
        ReadAloud.setChapterStop(requireContext(), count)
        upStopText()
    }

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { upPlayState() }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) {
            upStopText()
        }
        observeEvent<Int>(EventBus.READ_ALOUD_CHAPTER_STOP) {
            upStopText()
        }
    }

    interface CallBack {
        fun showMenuBar()
        fun openImmersiveListen()
        fun openChapterList()
        fun onClickReadAloud()
        fun backToSpeakingPosition()
        fun readFromVisiblePosition()
        fun onRealtimeStatusChanged()
        fun finish()
    }
}

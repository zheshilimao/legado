package io.legado.app.ui.book.read.config

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogReadAloudSpeedBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.setLayout
import io.legado.app.utils.viewbindingdelegate.viewBinding
import java.util.Locale

class ReadAloudSpeedDialog : BaseDialogFragment(R.layout.dialog_read_aloud_speed) {

    interface CallBack {
        fun onSpeechRateChanged()
    }

    private val binding by viewBinding(DialogReadAloudSpeedBinding::bind)
    private val callBack: CallBack? get() = parentFragment as? CallBack

    override fun onStart() {
        super.onStart()
        dialog?.window?.setWindowAnimations(0)
        setLayout(0.86f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) = binding.run {
        seekSpeechRate.progress = AppConfig.ttsSpeechRate.coerceIn(0, seekSpeechRate.max)
        swFollowSys.isChecked = AppConfig.ttsFlowSys
        upEnabled()
        upSpeechRateText()
        seekSpeechRate.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                upSpeechRateText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                AppConfig.ttsSpeechRate = seekBar.progress
                callBack?.onSpeechRateChanged()
            }
        })
        swFollowSys.setOnUserCheckedChangeListener { isChecked ->
            AppConfig.ttsFlowSys = isChecked
            upEnabled()
            upSpeechRateText()
            callBack?.onSpeechRateChanged()
        }
    }

    private fun upEnabled() = binding.run {
        seekSpeechRate.isEnabled = !swFollowSys.isChecked
    }

    @SuppressLint("SetTextI18n")
    private fun upSpeechRateText(progress: Int = binding.seekSpeechRate.progress) = binding.run {
        tvSpeechRateValue.text = if (swFollowSys.isChecked) {
            getString(R.string.flow_sys)
        } else {
            String.format(Locale.ROOT, "%.1fx", (progress + 5) / 10f)
        }
    }
}

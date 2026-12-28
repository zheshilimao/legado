package io.legado.app.ui.book.read

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.TextViewCompat
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ViewReadAloudFloatBarBinding
import io.legado.app.help.CoverRotationController
import io.legado.app.help.coverBorderFadeAlpha
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.BookCover
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.image.CircleImageView
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.dpToPx
import kotlin.math.roundToInt

/**
 * 阅读页上的朗读播放控件：
 * 左侧胶囊固定贴左边缘（封面/暂停/停止），右侧胶囊固定贴右边缘（原进度/从本页），
 * 只在朗读进行中且朗读菜单打开时显示。
 */
class ReadAloudControls(
    private val binding: ViewReadAloudFloatBarBinding,
    private val refresh: () -> Unit,
    private val openImmersive: (View, Float) -> Unit = { _, _ -> },
    private val dismissMenu: () -> Unit = {},
    private val menuTopOnScreen: () -> Int? = { null },
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val bar = binding.root
    private val context = bar.context
    private val prefs = context.defaultSharedPreferences
    private val parent get() = bar.parent as ViewGroup
    private val capsule get() = binding.llPlaybackCapsule
    private val positionPill get() = binding.llPlaybackPosition
    private var menuVisible = false
    private var transitionPending = false
    /** 过渡期间冻结位置：共享元素在过渡开始时采样目标，中途重排会让落点漂移。 */
    private var positionFrozen = false
    private var pillHeight = 0
    private var capsuleWidth = 0
    private var positionWidth = 0
    private var returnCoverAnimator: ValueAnimator? = null
    private var lastCoverKey: String? = null
    private var coverReturnToken = 0
    private val capsuleRotation = CoverRotationController(
        binding.ivPlaybackCover,
        isPlaying = { BaseReadAloudService.isPlay() },
    )
    private var followingImmersive = false
    /** 跟随是否被放行：进入过渡时打开，落定恢复旋转时关掉，避免落定后被拉回旧角度。 */
    private var followEnabled = false
    /**
     * 沉浸听书在前台时小封面被完全遮住：每帧跟随大封面的当前角度。
     * 这样退出转场开始前两端就已经是同一个角度，不需要在小封面可见时再写一次。
     */
    private val followImmersiveAngle = object : Runnable {
        override fun run() {
            if (followEnabled && BaseReadAloudService.immersiveListenActive) {
                if (!followingImmersive) {
                    followingImmersive = true
                    capsuleRotation.setSuspended(true)
                }
                val shared = CoverRotationController.immersiveAngle
                if (shared.isFinite()) setCoverRotationAngle(shared)
                bar.postOnAnimation(this)
            } else {
                followingImmersive = false
                bar.postDelayed(this, 500L)
            }
        }
    }
    private val layoutListener = View.OnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
        if (bar.isVisible) {
            if (view === parent && right - left != oldRight - oldLeft) {
                updateSize()
            }
            position()
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(this)
        bar.addOnLayoutChangeListener(layoutListener)
        parent.addOnLayoutChangeListener(layoutListener)
        bar.post(followImmersiveAngle)
        binding.ivPauseAloud.setOnLongClickListener {
            ReadAloud.stop(context)
            dismissMenu()
            true
        }
        binding.ivStopAloud.setOnClickListener {
            ReadAloud.stop(context)
            dismissMenu()
        }
        binding.ivPlaybackCover.setOnClickListener {
            if (transitionPending) return@setOnClickListener
            transitionPending = true
            // 共享元素过渡期间锁定角度：圆封面只做位置与尺寸变化，不边转边缩
            pauseRotationForTransition()
            openImmersive(binding.ivPlaybackCover, capsuleRotation.currentAngle)
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == PreferKey.coverRotation) {
            capsuleRotation.sync()
        } else if (key?.startsWith("readAloudControls") == true) {
            refresh()
        }
    }

    fun update(menuVisible: Boolean) {
        this.menuVisible = menuVisible
        val following = ReadAloud.followReadAloudPosition
        val isRun = BaseReadAloudService.isRun
        val showPause = prefs.getBoolean(PreferKey.readAloudControlsPause, true)
        val showImmersive = prefs.getBoolean(PreferKey.readAloudControlsImmersive, true)
        val showPositionPref = prefs.getBoolean(PreferKey.readAloudControlsPosition, true)
        val showLeft = showImmersive || showPause
        val shouldShow = ReadAloudBarVisibility.shouldShow(
            isRun = isRun,
            following = following,
            menuVisible = menuVisible,
            pauseEnabled = showPause,
            positionEnabled = showPositionPref,
            immersiveEnabled = showImmersive,
        )
        bar.isVisible = shouldShow
        capsule.isVisible = showLeft
        positionPill.isVisible = showPositionPref && !following
        binding.ivPlaybackCover.isVisible = showImmersive
        binding.ivStopAloud.isVisible = showImmersive
        binding.ivPauseAloud.isVisible = showPause
        // 浮窗不可见或封面关闭时停掉封面旋转，重新显示后从当前角度续转
        capsuleRotation.setObscured(!shouldShow || !showImmersive)
        if (!shouldShow) {
            coverReturnToken++
            returnCoverAnimator?.cancel()
            return
        }
        if (showImmersive) loadCapsuleCover()
        val iconRes = if (BaseReadAloudService.pause) R.drawable.ic_play_24dp else R.drawable.ic_pause_24dp
        val descRes = if (BaseReadAloudService.pause) R.string.resume else R.string.pause
        binding.ivPauseAloud.setImageResource(iconRes)
        binding.ivPauseAloud.contentDescription = context.getString(descRes)
        updateSize()
        position()
        capsuleRotation.sync()
    }

    private fun loadCapsuleCover() {
        val book = ReadBook.book ?: return
        val path = book.getDisplayCover()
        val key = listOf(book.bookUrl, path, AppConfig.useDefaultCover, book.name, book.author)
            .joinToString("|")
        if (key == lastCoverKey) return
        lastCoverKey = key
        val cover = binding.ivPlaybackCover
        if (path.isNullOrBlank() || AppConfig.useDefaultCover) {
            // 和沉浸页大封面用同一张详情页封面快照，转起来是同一张图
            cover.post {
                val size = minOf(cover.width, cover.height).takeIf { it > 0 } ?: return@post
                BookCover.buildDetailSnapshot(context, book, size) { bmp ->
                    cover.setImageBitmap(bmp)
                }?.let { cover.setImageBitmap(it) }
            }
            return
        }
        BookCover.load(context, path, sourceOrigin = book.getCoverSourceOrigin())
            .into(cover)
    }

    private fun updateSize() {
        val parentWidth = parent.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        val availableWidthPx = parentWidth.coerceAtLeast(MIN_BAR_WIDTH.dpToPx())
        val density = context.resources.displayMetrics.density
        val showPause = prefs.getBoolean(PreferKey.readAloudControlsPause, true)
        val showImmersive = prefs.getBoolean(PreferKey.readAloudControlsImmersive, true)
        val showPosition = prefs.getBoolean(PreferKey.readAloudControlsPosition, true) &&
            !ReadAloud.followReadAloudPosition
        val showLeft = showImmersive || showPause
        val pauseOnly = !showImmersive && showPause
        val requestedWidthDp = readAloudControlWidth(prefs).toFloat()
        val baseScale = requestedWidthDp / DEFAULT_BAR_WIDTH
        val baseHeightDp = requestedWidthDp / BAR_LEGACY_SHRINK / BAR_LEGACY_DIVISOR
        val basePaddingDp = (4f * baseScale).coerceAtLeast(2f)
        val baseCoverDp = (baseHeightDp - 6f * baseScale).coerceAtLeast(20f)
        val baseButtonDp = (baseHeightDp * .8f).coerceAtLeast(20f)
        val baseCapsuleGapDp = (4f * baseScale).coerceAtLeast(2f)
        val baseCapsuleWidthDp = when {
            !showLeft -> 0f
            pauseOnly -> baseHeightDp
            else -> basePaddingDp * 2 + baseCoverDp +
                (if (showPause) baseCapsuleGapDp + baseButtonDp else 0f) +
                baseCapsuleGapDp + baseButtonDp
        }
        val basePillsGapDp = if (showLeft && showPosition) {
            (8f * baseScale).coerceAtLeast(6f)
        } else {
            0f
        }
        val basePositionWidthDp = if (showPosition) requestedWidthDp else 0f
        val baseTotalDp = basePositionWidthDp + baseCapsuleWidthDp + basePillsGapDp
        val fit = if (baseTotalDp > 0f) {
            (availableWidthPx / density / baseTotalDp).coerceAtMost(1f)
        } else {
            1f
        }
        val visualScale = baseScale * fit
        val heightPx = (baseHeightDp * fit * density).roundToInt()
            .coerceAtLeast(28.dpToPx())
        val legacyWidthPx = (basePositionWidthDp * fit * density).roundToInt()
        val capsuleWidthPx = (baseCapsuleWidthDp * fit * density).roundToInt()
        val paddingPx = (basePaddingDp * fit * density).roundToInt()
        val coverPx = (baseCoverDp * fit * density).roundToInt()
            .coerceAtLeast(20.dpToPx())
        val buttonPx = (baseButtonDp * fit * density).roundToInt()
            .coerceAtLeast(20.dpToPx())
        val capsuleGapPx = (baseCapsuleGapDp * fit * density).roundToInt()
            .coerceAtLeast(2.dpToPx())
        val foreground = ColorUtils.withAlpha(
            context.getPrimaryTextColor(ColorUtils.isColorLight(context.bottomBackground)),
            1f,
        )

        pillHeight = heightPx
        capsuleWidth = capsuleWidthPx
        positionWidth = legacyWidthPx

        capsule.updateLayoutParams<FrameLayout.LayoutParams> {
            width = capsuleWidthPx
            height = heightPx
        }
        capsule.setPadding(
            if (pauseOnly) 0 else paddingPx, 0,
            if (pauseOnly) 0 else paddingPx, 0,
        )
        stylePill(capsule, heightPx, foreground)

        positionPill.updateLayoutParams<FrameLayout.LayoutParams> {
            width = legacyWidthPx
            height = heightPx
        }
        val inset = (8f * visualScale * density).roundToInt()
        positionPill.setPaddingRelative(inset, 0, inset, 0)
        stylePill(positionPill, heightPx, foreground)

        binding.ivPlaybackCover.apply {
            minimumWidth = 0
            minimumHeight = 0
            updateLayoutParams<LinearLayout.LayoutParams> {
                width = coverPx
                height = coverPx
            }
        }
        binding.ivPauseAloud.apply {
            val pauseSize = if (pauseOnly) heightPx else buttonPx
            minimumWidth = 0
            minimumHeight = 0
            updateLayoutParams<LinearLayout.LayoutParams> {
                width = pauseSize
                height = pauseSize
                marginStart = if (showImmersive) capsuleGapPx else 0
            }
            val padding = ((if (pauseOnly) 12f else 6f) * visualScale * density).roundToInt()
            setPadding(padding, padding, padding, padding)
            setColorFilter(foreground)
        }
        binding.ivStopAloud.apply {
            minimumWidth = 0
            minimumHeight = 0
            updateLayoutParams<LinearLayout.LayoutParams> {
                width = buttonPx
                height = buttonPx
                marginStart = capsuleGapPx
            }
            val padding = (7f * visualScale * density).roundToInt()
            setPadding(padding, padding, padding, padding)
            setColorFilter(foreground)
        }

        val compact = visualScale < .65f
        val cellPadding = (2f * visualScale * density).roundToInt().coerceAtLeast(1)
        listOf(binding.llBackToSpeech, binding.llReadFromHere).forEach {
            it.minimumHeight = 0
            it.gravity = Gravity.CENTER
            it.updateLayoutParams<LinearLayout.LayoutParams> { height = heightPx }
            it.setPaddingRelative(cellPadding, 0, cellPadding, 0)
        }
        val iconSize = ((if (compact) 14f else 20f) * visualScale * density)
            .roundToInt()
            .coerceAtLeast(12.dpToPx())
        listOf(binding.ivBackToSpeech, binding.ivReadFromHere).forEach {
            it.isVisible = !compact
            it.updateLayoutParams<LinearLayout.LayoutParams> {
                width = iconSize
                height = iconSize
            }
            it.setColorFilter(foreground)
        }
        binding.vPlaybackDivider.apply {
            updateLayoutParams<LinearLayout.LayoutParams> {
                width = (visualScale * density).roundToInt().coerceAtLeast(1)
                height = (18f * visualScale * density).roundToInt()
                    .coerceAtLeast(8.dpToPx())
            }
            setBackgroundColor(ColorUtils.withAlpha(foreground, .3f))
        }
        listOf(binding.tvBackToSpeech, binding.tvReadFromHere).forEach { text ->
            text.includeFontPadding = false
            text.gravity = Gravity.CENTER
            text.updateLayoutParams<LinearLayout.LayoutParams> {
                width = LinearLayout.LayoutParams.WRAP_CONTENT
                weight = 0f
                marginStart = if (compact) 0 else (6f * visualScale * density).roundToInt()
                height = LinearLayout.LayoutParams.WRAP_CONTENT
            }
            TextViewCompat.setAutoSizeTextTypeWithDefaults(
                text, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE,
            )
            text.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                ((if (compact) 19f else 14f) * visualScale * density).coerceAtLeast(1f),
            )
            text.setTextColor(foreground)
        }
    }

    private fun stylePill(view: View, heightPx: Int, foreground: Int) {
        val background = context.bottomBackground
        val opacity = prefs.getInt(PreferKey.readAloudControlsOpacity, 90)
            .coerceIn(0, 100) / 100f
        (view.background?.mutate() as? GradientDrawable)?.apply {
            setColor(ColorUtils.withAlpha(background, opacity))
            setStroke(
                1.dpToPx(),
                ColorUtils.withAlpha(foreground, if (AppConfig.isEInkMode) 1f else .25f),
            )
            cornerRadius = heightPx / 2f
        }
    }

    private fun position() {
        if (positionFrozen) return
        if (bar.width == 0 || parent.height == 0) return
        val insets = ViewCompat.getRootWindowInsets(parent)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val left = (insets?.left ?: 0).toFloat()
        val right = (parent.width - (insets?.right ?: 0)).toFloat()
        val minTop = (insets?.top ?: 0).toFloat()
        val parentLocation = IntArray(2)
        parent.getLocationOnScreen(parentLocation)
        val menuTop = menuTopOnScreen()?.let { (it - parentLocation[1]).toFloat() }
        if (menuTop == null) {
            // 菜单尚未完成布局时先不显示，等菜单布局回调重新定位，避免闪到页面顶部
            bar.alpha = 0f
            return
        }
        val pillHeight = pillHeight.takeIf { it > 0 } ?: capsule.height
        val top = (menuTop - MENU_GAP_DP.dpToPx() - pillHeight).coerceAtLeast(minTop)
        val pillWidth = capsuleWidth.takeIf { it > 0 } ?: capsule.width
        val positionPillWidth = positionWidth.takeIf { it > 0 } ?: positionPill.width
        bar.alpha = 1f
        capsule.translationX = left
        capsule.translationY = top
        positionPill.translationX = right - positionPillWidth
        positionPill.translationY = top
        if ((capsule.isVisible && pillWidth <= 0) ||
            (positionPill.isVisible && positionPillWidth <= 0)
        ) {
            bar.post { if (!positionFrozen) position() }
        }
    }

    fun onMovement(percentOfPage: Float) = Unit

    fun reveal(resetPosition: Boolean = false) {
        if (resetPosition) {
            prefs.edit().remove(PreferKey.readAloudControlsX)
                .remove(PreferKey.readAloudControlsY).apply()
        }
        refresh()
    }

    fun save() = Bundle()

    fun restore(state: Bundle?) = Unit

    /** 共享元素转场期间冻结封面旋转，转场结束后再恢复，避免与转场动画同时驱动角度。 */
    fun pauseRotationForTransition() {
        followEnabled = true
        capsuleRotation.setSuspended(true)
    }

    fun resumeRotation() {
        // 恢复旋转时必须先关掉跟随，否则下一帧又把角度写回退出角，看起来就是停住不动
        followEnabled = false
        followingImmersive = false
        capsuleRotation.setSuspended(false)
    }

    /**
     * 共享元素返回：转场一开始就让小封面从当前角度继续转。
     * 进入时是源端（小封面）冻结、目标端（大封面）已经在跑；返回要对称——
     * 源端（大封面）冻结保证飞行画面稳，接收端（小封面）必须已经在跑，
     * 否则落点撤掉 GhostView 后它是静止的，要等落定回调才起转，看起来就是停一下。
     */
    fun resumeRotationForSharedReturn() {
        // 必须先关跟随：跟随每帧 setAngle，会把刚起转的动画 cancel 再重启，等于把它拽在退出角上不动
        followEnabled = false
        followingImmersive = false
        // 解除转场冻结；sync() 内部按「播放中 + 旋转开关」决定起不起转
        capsuleRotation.setSuspended(false)
    }

    fun setCoverRotationAngle(angle: Float) = capsuleRotation.setAngle(angle)

    /**
     * 进入沉浸听书（菜单入口，无共享元素）时挂起浮窗封面旋转：
     * 浮窗在后台完全不可见，转出来的角度也用不到——退出时由 ghost 或共享元素统一接管角度。
     */
    fun suspendRotation() {
        followEnabled = false
        followingImmersive = false
        capsuleRotation.setSuspended(true)
    }

    /** 返回前把胶囊一次展开到位：返回过渡一开始所有控件就在位。 */
    fun prepareCapsuleForReturn() {
        transitionPending = false
        position()
    }

    /** 小封面圆心（相对 parent）：用不旋转的控件位置加封面布局坐标算，角度变化不影响圆心。 */
    private fun coverCenterOnScreen(): FloatArray {
        val cover = binding.ivPlaybackCover
        val parentPos = intArrayOf(0, 0)
        parent.getLocationOnScreen(parentPos)
        val coverPos = intArrayOf(0, 0)
        cover.getLocationOnScreen(coverPos)
        return floatArrayOf(
            coverPos[0] - parentPos[0] + cover.width / 2f,
            coverPos[1] - parentPos[1] + cover.height / 2f,
            cover.width.toFloat(),
            cover.height.toFloat(),
        )
    }

    /**
     * 进入沉浸听书后（阅读页已被完全盖住）让控件保持原位：
     * 返回时共享元素采样的目标才等于落定位置。
     */
    fun ensureExpandedForImmersive() {
        position()
    }

    /**
     * 过渡已结束（共享元素回调或兜底超时）：解冻、对齐一次，
     * 然后立刻按当前角度续转，转速与原来一致。
     */
    fun onReturnSettled() {
        positionFrozen = false
        followingImmersive = false
        // 顺序很关键：先从当前角度把旋转续上，再重排位置；
        // 反过来的话重排那一两帧角度是静止的，看起来就是停一下才开始转
        resumeRotation()
        position()
    }

    /**
     * 从沉浸听书返回正文：控件立刻展开到位，这里只冻结位置。
     * 复旋统一由落定（[onReturnSettled]）负责——它由过渡结束回调或兜底触发，
     * 不用固定时长去猜过渡什么时候走完。
     */
    fun onReturnFromImmersive() {
        transitionPending = false
        prepareCapsuleForReturn()
        // 过渡期间不再重排：位置由过渡开始时的采样决定，中途变化会"多走一点再弹回"
        positionFrozen = true
    }

    /**
     * 从菜单入口进入沉浸页没有进入共享元素；若返回时封面可见，
     * 用临时圆形封面把大封面缩放移动回小封面，补足退出过渡。
     */
    fun animateCoverReturn(bounds: IntArray, angle: Float) {
        if (bounds.size != 4 || bounds[2] <= 0 || bounds[3] <= 0 || !bar.isAttachedToWindow) {
            // 缩回动画起不来就没有 onAnimationEnd：直接按落定处理，
            // 否则位置一直冻结、旋转也一直挂着不转
            onReturnSettled()
            return
        }
        val token = ++coverReturnToken
        bar.doOnPreDraw {
            if (token == coverReturnToken && bar.isShown) {
                startCoverReturn(bounds, angle)
            } else if (token == coverReturnToken) {
                onReturnSettled()
            }
        }
    }

    private fun startCoverReturn(bounds: IntArray, angle: Float) {
        val cover = binding.ivPlaybackCover
        if (!cover.isShown || cover.width <= 0 || cover.height <= 0) {
            onReturnSettled()
            return
        }
        returnCoverAnimator?.cancel()
        val parentPos = intArrayOf(0, 0)
        parent.getLocationOnScreen(parentPos)
        val startSize = minOf(bounds[2], bounds[3]).toFloat()
        val startX = bounds[0] - parentPos[0] + (bounds[2] - startSize) / 2f
        val startY = bounds[1] - parentPos[1] + (bounds[3] - startSize) / 2f
        // 终点按「落点小控件的圆直径」算，再补回描边把图片挤掉的量：
        // 描边不叠加、照旧画在内侧（每边 inset 掉 borderWidth-1），
        // 补上之后 ghost 里的真实图片在落点正好等于小封面的图片直径，之后不再变
        val borderPx = 2.dpToPx()
        val endSize = minOf(cover.width, cover.height) + 2f * (borderPx - 1f)
        // 圆心用不旋转的控件位置算：小封面在转，直接取它旋转后的原点会偏一个半径
        val center = coverCenterOnScreen()
        val ghost = CircleImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(cover.drawable?.constantState?.newDrawable(resources) ?: cover.drawable)
            layout(0, 0, startSize.roundToInt(), startSize.roundToInt())
            x = startX
            y = startY
            // 大封面的主题色描边：全程 2dp 可见，缩到后半程再平滑淡掉
            borderColor = ThemeStore.accentColor(context)
            borderWidth = borderPx
            contentRotation = angle
        }
        val overlay = parent.overlay
        overlay.add(ghost)
        cover.alpha = 0f
        // 缩回动画期间只锁定小封面角度，不打开跟随：ghost 的角度由退出时一次性带入，
        // 全程固定不再变，不需要每帧去追沉浸页的角度
        capsuleRotation.setSuspended(true)
        setCoverRotationAngle(angle)
        // 只改 ghost 自己的尺寸与位置（它是 overlay 里的独立 View，不参与正文排版）：
        // 若用 scale 缩放，2dp 描边会一起缩到 0.15dp，等于途中就没了
        val startCenterX = startX + startSize / 2f
        val startCenterY = startY + startSize / 2f
        val endCenterX = center[0]
        val endCenterY = center[1]
        returnCoverAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                val size = startSize + (endSize - startSize) * t
                val side = size.roundToInt().coerceAtLeast(1)
                if (ghost.width != side) ghost.layout(0, 0, side, side)
                ghost.x = startCenterX + (endCenterX - startCenterX) * t - size / 2f
                ghost.y = startCenterY + (endCenterY - startCenterY) * t - size / 2f
                ghost.borderAlpha = coverBorderFadeAlpha(t)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    overlay.remove(ghost)
                    cover.alpha = 1f
                    returnCoverAnimator = null
                    // 缩回到位即视为落定：解冻位置、对齐一次
                    onReturnSettled()
                }
            })
        }
        returnCoverAnimator?.start()
    }

    fun dispose() {
        coverReturnToken++
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        bar.removeOnLayoutChangeListener(layoutListener)
        parent.removeOnLayoutChangeListener(layoutListener)
        bar.removeCallbacks(followImmersiveAngle)
        returnCoverAnimator?.cancel()
        capsuleRotation.dispose()
    }
}

/** 悬浮胶囊与朗读菜单顶边之间的间距。 */
private const val MENU_GAP_DP = 8f

/** 朗读播放控件宽度相对用户设置值的收窄系数，和除数一起决定控件外形比例。 */
internal const val BAR_LEGACY_SHRINK = .74f
/** 首版高度取「用户宽度 ÷ 6」，配合收窄系数即 4.44 : 1 的外形。 */
internal const val BAR_LEGACY_DIVISOR = 6f
/** 最小宽度。 */
internal const val MIN_BAR_WIDTH = 120
/** 默认宽度取首版的实际控件宽度（288 × 0.74 ≈ 213dp）。 */
internal const val DEFAULT_BAR_WIDTH = 213

internal fun readAloudControlWidth(prefs: SharedPreferences): Int = prefs.getInt(
    PreferKey.readAloudControlsWidth,
    if (prefs.contains(PreferKey.readAloudControlsSize)) {
        // 老版本只调过尺寸档位：沿用「档位 × 6」换算，保持原有观感
        prefs.getInt(PreferKey.readAloudControlsSize, 48).coerceIn(48, 72) * 6
    } else {
        DEFAULT_BAR_WIDTH
    },
).coerceIn(MIN_BAR_WIDTH, 432)

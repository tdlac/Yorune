/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FullscreenLyricsDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.playback.lyrics.ui

import android.app.Dialog
import android.content.Context
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.allowHardware
import coil3.request.ImageRequest
import coil3.size.Scale
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogFullscreenLyricsBinding
import org.oxycblt.auxio.databinding.ItemFullscreenLyricLineBinding
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.image.coil.addHeader
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricFrameConfig
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus
import org.oxycblt.auxio.playback.lyrics.LyricFrameImageSource
import org.oxycblt.auxio.playback.lyrics.LyricFrameRatio
import org.oxycblt.auxio.playback.lyrics.LyricFrameStore
import org.oxycblt.auxio.playback.lyrics.LyricFrameStyle
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.LyricQuoteStore
import org.oxycblt.auxio.playback.msToDs
import org.oxycblt.auxio.playback.playbackSubtitle
import org.oxycblt.auxio.playback.timer.SleepTimerDialogFragment
import org.oxycblt.auxio.playback.timer.SleepTimerState
import org.oxycblt.auxio.playback.ui.StyledSeekBar
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.ui.accent.PlaybackAccent
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.webdav.WebDavCoverSetter
import org.oxycblt.auxio.webdav.normalizeRemoteUrl
import org.oxycblt.musikr.Song

/**
 * 全屏沉浸歌词弹窗（namida / caress 风格）。 封面铺满整页、模糊+压暗成氛围底（不占布局），大字歌词浮在其上做绝对主角。 当前行停在视口 42% 阅读锚线上，靠「象牙字色 +
 * semibold 加粗」站立，字号与行高恒定； 其余行按到锚点的距离连续淡化。点按氛围底空白处展开全屏封面，下滑收起。
 */
@AndroidEntryPoint
class FullscreenLyricsDialog : DialogFragment() {

    private val playbackModel: PlaybackViewModel by activityViewModels()

    @Inject lateinit var coverSetter: WebDavCoverSetter
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var lyricFrameStore: LyricFrameStore
    @Inject lateinit var lyricQuoteStore: LyricQuoteStore
    @Inject lateinit var bookmarkStore: BookmarkStore
    @Inject lateinit var sleepTimerState: SleepTimerState
    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var imageLoader: ImageLoader

    private var _binding: DialogFullscreenLyricsBinding? = null
    private val binding
        get() = _binding!!

    private lateinit var lyricAdapter: FullscreenLyricAdapter
    private lateinit var scrollController: LyricScrollController
    private var callController: LyricCallModeController? = null
    private var isUserScrolling = false
    private var isResumeVisible: Boolean? = null
    private var isLyricsLoading = false
    private var hasLyrics = false

    private val viewportPaddingReserve by lazy { (28 * resources.displayMetrics.density).toInt() }

    // 展开态全屏封面：独立层，点按/下滑收起。
    private var isCoverExpanded = false

    // 控制条静止淡化：播放时淡到低对比，任何触摸提亮并重新计时。
    private val fadeControlsRunnable = Runnable { fadeControls() }
    private var isControlsFaded = false
    private var lastPlayingState: Boolean? = null

    // P3 收敛态 TalkBack 防幽灵：缓存顶栏/transport 行后代的原始交互态，收敛时关闭、唤醒时恢复。
    private data class ChromeInteraction(val clickable: Boolean, val focusable: Boolean)
    private val chromeInteractionBackup = mutableMapOf<View, ChromeInteraction>()

    // 图片框：当前专辑配置 + 图片加载任务（切歌/退出时取消）。
    private var frameConfig: LyricFrameConfig? = null
    private var frameLoadJob: Job? = null
    private var frameSource: LyricFrameImageSource? = null
    // ORIGINAL 档当前图片的真实宽高比（图片加载后取值，0 表示尚未拿到）。
    private var frameOriginalAspect = 0f
    private var lastDurationDs = 1L
    private var lastPositionDs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 浮动弹窗主题只占系统栏之下的父容器区域，封面会在状态栏处留下断层；
        // 改用非浮动的应用主题，与图片、视频查看弹窗一致。
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog =
            object : ComponentDialog(requireContext(), theme) {
                override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        pokeControls()
                    }
                    return super.dispatchTouchEvent(ev)
                }
            }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isCoverExpanded) {
                        collapseCover()
                    } else {
                        dismiss()
                    }
                }
            },
        )
        return dialog
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
            window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            window.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            // 根布局自身有 playback_surface_lowest + 氛围封面/压暗层，window 透明可避免底部
            // 露出 window 默认近白底色（真机白块）；深浅主题均由根布局颜色资源兜底。
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                window.attributes =
                    window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            } else {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                            }
                    }
            }
            val isLight = !requireContext().isNight && !isOverlayFrameActive()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                // 沉浸歌词页真正隐藏状态栏，划动边缘可临时呼出。
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars())
                isAppearanceLightStatusBars = isLight
                isAppearanceLightNavigationBars = isLight
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogFullscreenLyricsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupLyricsList()
        // 歌词行已创建，主色要在这里一并落到高亮行与承载 plate。
        applyAccent()

        setupControls()
        setupCoverExpansion()
        setupLyricFrame()
        setupCallController()
        applySystemBarInsets()
        observeViewModel()
    }

    override fun onDestroyView() {
        _binding?.let {
            org.oxycblt.auxio.ui.Effect.cancel(it.coverExpandHost)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenControls)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenHeader)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenTransportRow)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenProgressHost)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenCollapsedProgress)
            org.oxycblt.auxio.ui.Effect.cancel(it.btnLyricResume)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenPlayPause)
        }
        chromeInteractionBackup.clear()
        lastPlayingState = null
        binding.root.removeCallbacks(fadeControlsRunnable)
        frameLoadJob?.cancel()
        frameLoadJob = null
        frameSource = null
        callController?.release()
        callController = null
        scrollController.release()
        isResumeVisible = null
        isLyricsLoading = false
        hasLyrics = false
        isCoverExpanded = false
        isControlsFaded = false
        _binding = null
        super.onDestroyView()
    }

    /**
     * 沉浸歌词跟随 4 层配色的「主色」层（或开启封面取色后的播放主色）。
     *
     * 主色源与播放面板/迷你条完全一致：都是 [playbackModel.playbackAccent]，由 Primary 种子经
     * [AccentPalette.playbackColorsForSurface] 做对比度保护后得出。这里不用 ?attr/colorPrimary，
     * 因为那会被 ThemeOverlay 固定到旧象牙色，封面取色与自定义主色就落不到歌词页上。
     */
    private fun isPhoneCallActive(): Boolean {
        val cfg = frameConfig ?: return false
        return cfg.enabled && cfg.style == LyricFrameStyle.PHONE_CALL
    }

    private fun isOverlayFrameActive(): Boolean {
        val cfg = frameConfig ?: return false
        return cfg.enabled &&
            (cfg.style == LyricFrameStyle.OVERLAY || cfg.style == LyricFrameStyle.PHONE_CALL)
    }

    private fun isTopBottomFrameActive(): Boolean {
        val cfg = frameConfig ?: return false
        return cfg.enabled && cfg.style == LyricFrameStyle.TOP_BOTTOM
    }

    private fun applyAccent() {
        val root = _binding?.root ?: return
        val isNight = requireContext().isNight
        val darkBackdrop = isNight || isOverlayFrameActive()
        val raw =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, darkBackdrop)
        val colors =
            if (isOverlayFrameActive() && !isNight) {
                AccentPalette.playbackColorsForSurface(
                    seed = raw,
                    dark = true,
                    background = Color.rgb(18, 20, 22),
                )
            } else {
                PlaybackAccent.colorsForSurface(root, raw, isNight)
            }

        // 进度条 thumb / activeTrack（含波浪）由 PlaybackAccent 统一改，保证同色不割裂。
        PlaybackAccent.apply(root, colors.accent, colors.onAccent)
        applyLyricAccent(colors, darkBackdrop)
        applyChromeColors(colors, isNight)
        callController?.setAccentColor(colors.accent)
    }

    /** 把主色落到歌词高亮、承载 plate、播放键、细进度线与「回到当前」按钮。 */
    private fun applyLyricAccent(colors: AccentPalette.PlaybackColors, darkBackdrop: Boolean) {
        val plateFill =
            Color.argb(
                if (darkBackdrop) 0x38 else 0x24,
                Color.red(colors.accentDim),
                Color.green(colors.accentDim),
                Color.blue(colors.accentDim),
            )
        val inactiveTextColor =
            if (isOverlayFrameActive()) {
                Color.rgb(236, 236, 232)
            } else {
                ContextCompat.getColor(requireContext(), R.color.playback_on_surface_variant)
            }
        lyricAdapter.setAccent(colors.accent, plateFill, inactiveTextColor)

        val onSurface =
            if (isOverlayFrameActive()) Color.rgb(236, 236, 232)
            else ContextCompat.getColor(requireContext(), R.color.playback_on_surface)
        val subtleCircle = ColorUtils.setAlphaComponent(onSurface, if (darkBackdrop) 30 else 16)
        val subtleIcon = ColorUtils.setAlphaComponent(onSurface, if (darkBackdrop) 210 else 168)
        (binding.fullscreenPlayPause.background?.mutate() as? RippleDrawable)
            ?.findDrawableByLayerId(android.R.id.background)
            ?.setTint(subtleCircle)
        binding.fullscreenPlayPause.imageTintList = ColorStateList.valueOf(subtleIcon)

        val tint =
            ColorStateList.valueOf(
                Color.argb(
                    if (darkBackdrop) 0x38 else 0x1F,
                    Color.red(colors.accentDim),
                    Color.green(colors.accentDim),
                    Color.blue(colors.accentDim),
                )
            )
        binding.btnLyricResume.setTextColor(colors.accent)
        binding.btnLyricResume.backgroundTintList = tint
        binding.btnLyricLanguage.setTextColor(colors.accent)
        binding.btnLyricLanguage.backgroundTintList = tint

        // 收敛态细进度线配色：高对比主色 + 柔和轨道 + 极淡暗底防亮图发虚
        val collapsedTrack = ColorUtils.setAlphaComponent(onSurface, if (darkBackdrop) 46 else 36)
        val collapsedBackdrop =
            ColorUtils.setAlphaComponent(Color.BLACK, if (darkBackdrop) 36 else 18)
        binding.fullscreenCollapsedProgress.setColors(
            activeColor = colors.accent,
            trackColor = collapsedTrack,
            backdropColor = collapsedBackdrop,
        )
    }

    /**
     * 按当前样式统一顶栏与底控文字/图标对比度：
     * - 浮层（OVERLAY）：整页暗渐变托底，顶栏与底控统一浅白色系。
     * - 上下（TOP_BOTTOM）：顶栏叠在图片顶部暗渐变上用浅白色系，底控落在 playback_surface 跟随主题色。
     * - 默认（DEFAULT）：顶栏歌名与歌词同色系、副标题 50% 同色系，底控跟随主题色。
     */
    private fun applyChromeColors(colors: AccentPalette.PlaybackColors, isNight: Boolean) {
        val overlay = isOverlayFrameActive()
        val topBottom = isTopBottomFrameActive()
        val lightOnImage = Color.rgb(236, 236, 232)
        val onSurface = ContextCompat.getColor(requireContext(), R.color.playback_on_surface)
        val onSurfaceVar =
            ContextCompat.getColor(requireContext(), R.color.playback_on_surface_variant)

        val headerText = if (overlay || topBottom) lightOnImage else onSurface
        val headerSub = ColorUtils.setAlphaComponent(headerText, 128) // 50% 同色系（对齐 HTML）
        val headerTint = ColorStateList.valueOf(headerText)
        binding.fullscreenTitle.setTextColor(headerText)
        binding.fullscreenArtist.setTextColor(headerSub)
        binding.btnCloseLyric.imageTintList = headerTint
        binding.btnLyricFrame.imageTintList = headerTint

        val ctrlColor = if (overlay) lightOnImage else onSurfaceVar
        val ctrlTint = ColorStateList.valueOf(ctrlColor)
        binding.fullscreenTimePos.setTextColor(ctrlColor)
        binding.fullscreenTimeDur.setTextColor(ctrlColor)
        binding.fullscreenSkipPrev.imageTintList = ctrlTint
        binding.fullscreenSkipNext.imageTintList = ctrlTint

        dialog?.window?.let { window ->
            val lightNav = !isNight && !overlay
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars())
                isAppearanceLightStatusBars = !isNight && !overlay && !topBottom
                isAppearanceLightNavigationBars = lightNav
            }
        }
    }

    private fun hideStatusBar() {
        dialog?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    private fun applySystemBarInsets() {
        val headerPadTop = binding.fullscreenHeader.paddingTop
        val headerPadStart = binding.fullscreenHeader.paddingStart
        val headerPadEnd = binding.fullscreenHeader.paddingEnd
        val controlsPadBottom = binding.fullscreenControls.paddingBottom
        val controlsPadStart = binding.fullscreenControls.paddingStart
        val controlsPadEnd = binding.fullscreenControls.paddingEnd
        val closeLp = binding.expandedCoverClose.layoutParams as? ViewGroup.MarginLayoutParams
        val closeMarginTop = closeLp?.topMargin ?: 0
        val closeMarginStart = closeLp?.marginStart ?: 0

        binding.root.setOnApplyWindowInsetsListener { _, rawInsets ->
            val compat = WindowInsetsCompat.toWindowInsetsCompat(rawInsets)
            val cutout = compat.getInsets(WindowInsetsCompat.Type.displayCutout())
            val nav = compat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val sideLeft = maxOf(nav.left, cutout.left)
            val sideRight = maxOf(nav.right, cutout.right)
            // 状态栏已隐藏：顶栏只避让刘海/挖孔，不再多留一大段状态栏空白。
            val topSafe = cutout.top
            binding.fullscreenHeader.updatePadding(
                left = headerPadStart + sideLeft,
                top = headerPadTop + topSafe,
                right = headerPadEnd + sideRight,
            )
            binding.fullscreenLyricsRecycler.updatePadding(left = sideLeft, right = sideRight)
            binding.fullscreenControls.updatePadding(
                left = controlsPadStart + sideLeft,
                right = controlsPadEnd + sideRight,
                bottom = controlsPadBottom + nav.bottom,
            )
            // 收敛态细进度线贴近手势条上方（或屏幕底边）
            binding.fullscreenCollapsedProgress
                .updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = nav.bottom
                    leftMargin = sideLeft
                    rightMargin = sideRight
                }
            (binding.expandedCoverClose.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.topMargin = closeMarginTop + topSafe
                lp.marginStart = closeMarginStart + sideLeft
                binding.expandedCoverClose.layoutParams = lp
            }
            callController?.applyInsets(topSafe, nav.bottom, sideLeft, sideRight)
            rawInsets
        }
        binding.root.requestApplyInsets()
    }

    private fun setupLyricsList() {
        lyricAdapter =
            FullscreenLyricAdapter(
                onLyricClicked = { line ->
                    // 点行即表态「我要跟着这里看」：交还自动跟读，并把这一行拉到锚点。
                    isUserScrolling = false
                    val index = lyricAdapter.currentList.indexOfFirst { it.timeMs == line.timeMs }
                    if (index >= 0) {
                        scrollController.followTo(index) { applyHighlight(index) }
                    }
                    invalidateResumeButton()
                    playbackModel.seekToMs(line.timeMs)
                }
            )

        val lyricsLayoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
        scrollController =
            LyricScrollController(
                binding.fullscreenLyricsRecycler,
                lyricsLayoutManager,
                anchorFraction = READING_ANCHOR,
                otherLineAlpha = 0.5f,
                highlightAlwaysOpaque = true,
            )

        binding.fullscreenLyricsRecycler.apply {
            layoutManager = lyricsLayoutManager
            adapter = lyricAdapter
            addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        invalidateResumeButton()
                    }

                    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                        when (newState) {
                            RecyclerView.SCROLL_STATE_DRAGGING -> {
                                isUserScrolling = true
                                scrollController.stop()
                            }
                            RecyclerView.SCROLL_STATE_IDLE,
                            RecyclerView.SCROLL_STATE_SETTLING -> invalidateResumeButton()
                        }
                    }
                }
            )
            // 内边距按锚线上下分开撑开，第一行和最后一行才可能落到 42% 那条阅读线上。
            addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
                if (bottom == oldBottom) {
                    return@addOnLayoutChangeListener
                }
                applyViewportPadding()
                if (!isUserScrolling) {
                    snapToHighlightedLine()
                }
                scrollController.invalidateDepth()
            }
            post { applyViewportPadding() }
        }

        binding.btnLyricResume.setOnClickListener {
            val index = lyricAdapter.getHighlightedIndex()
            if (index >= 0) {
                isUserScrolling = false
                if (scrollController.needsTravel(index)) {
                    // plate 早就画在这一行上了，这里只要盖住瞬时定位那段断点。
                    scrollController.travelTo(index)
                } else {
                    scrollController.moveTo(index)
                }
            }
            invalidateResumeButton()
        }
    }

    private fun applyViewportPadding() {
        val recycler = _binding?.fullscreenLyricsRecycler ?: return
        val height = recycler.height
        if (height == 0) return
        // 锚线比例以 LyricScrollController.anchorFraction 为唯一实时来源：高亮行位置与视口
        // padding 必须读同一个当前值，切样式（P2/P4）运行时改锚点后两者才不会错位。
        val anchor = if (::scrollController.isInitialized) scrollController.anchorFraction else READING_ANCHOR
        val top = ((height * anchor).toInt() - viewportPaddingReserve).coerceAtLeast(0)
        val bottom = ((height * (1f - anchor)).toInt() - viewportPaddingReserve).coerceAtLeast(0)
        if (recycler.paddingTop != top || recycler.paddingBottom != bottom) {
            // 坑 #22：只更新上下，保留左右 inset 安全区。
            recycler.updatePadding(top = top, bottom = bottom)
        }
    }

    /**
     * 运行时切换阅读锚线比例（P2「上下」样式按歌词区自身高度重算、P4 通话态回落默认时调用）。
     * setter 内部已触发逐行纵深重算，这里同步刷新视口 padding 与归位，保证高亮点和视口一致。
     */
    fun setReadingAnchor(fraction: Float) {
        if (!::scrollController.isInitialized) return
        scrollController.anchorFraction = fraction
        applyViewportPadding()
        if (!isUserScrolling) snapToHighlightedLine()
    }

    /**
     * 按样式设置歌词非高亮行的纵深透明度。上下样式的歌词落在浅色模糊氛围底上，
     * 需要更实的字（更高的 alpha 上限与边缘下限）才不发虚；其余样式沿用原始淡出纵深。
     * 统一在此处理，避免样式分支散落重复赋值。
     */
    private fun setLyricDepth(strong: Boolean) {
        if (!::scrollController.isInitialized) return
        scrollController.otherLineAlpha = if (strong) 0.85f else 0.55f
        scrollController.edgeAlpha = if (strong) 0.45f else 0.18f
    }

    // ---- 图片框（P2）----

    private fun buildMultiStopGradient(colors: IntArray, positions: FloatArray): PaintDrawable {
        return PaintDrawable().apply {
            shape = RectShape()
            shaderFactory =
                object : ShapeDrawable.ShaderFactory() {
                    override fun resize(width: Int, height: Int): Shader {
                        return LinearGradient(
                            0f,
                            0f,
                            0f,
                            height.toFloat().coerceAtLeast(1f),
                            colors,
                            positions,
                            Shader.TileMode.CLAMP,
                        )
                    }
                }
        }
    }

    private fun setupLyricFrame() {
        val surface = ContextCompat.getColor(requireContext(), R.color.playback_surface)
        val darkScrimBase = Color.rgb(9, 11, 13)

        // 浮层全屏五段渐变：对齐 HTML scrim.clear（0% .52 -> 18% .10 -> 34% .16 -> 72% .62 -> 100% .92）
        binding.lyricFrameOverlayScrim.background =
            buildMultiStopGradient(
                intArrayOf(
                    ColorUtils.setAlphaComponent(darkScrimBase, 136),
                    ColorUtils.setAlphaComponent(darkScrimBase, 26),
                    ColorUtils.setAlphaComponent(darkScrimBase, 42),
                    ColorUtils.setAlphaComponent(darkScrimBase, 160),
                    ColorUtils.setAlphaComponent(darkScrimBase, 236),
                ),
                floatArrayOf(0f, 0.18f, 0.34f, 0.72f, 1f),
            )

        // 上下样式顶部暗渐变：托住顶栏
        binding.lyricFrameTopScrim.background =
            buildMultiStopGradient(
                intArrayOf(
                    ColorUtils.setAlphaComponent(darkScrimBase, 142),
                    ColorUtils.setAlphaComponent(darkScrimBase, 32),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.45f, 1f),
            )

        // 上下样式底边接缝渐变：透明 → 70% surface → 100% surface，完美融入下方纯色歌词区
        binding.lyricFrameBottomScrim.background =
            buildMultiStopGradient(
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(surface, 178),
                    surface,
                ),
                floatArrayOf(0f, 0.62f, 1f),
            )

        binding.btnLyricFrame.setOnClickListener { openFramePicker() }

        // 首次布局与横竖屏切换时按真实宽高重算图框高度，杜绝 width=0 导致 1px 图框。
        binding.root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            val newW = right - left
            val newH = bottom - top
            if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
                val cfg = frameConfig
                if (cfg != null && cfg.enabled && cfg.style != LyricFrameStyle.DEFAULT) {
                    setFrameConstraints(topBottom = cfg.style == LyricFrameStyle.TOP_BOTTOM)
                }
            }
        }
    }

    private fun setupCallController() {
        callController =
            LyricCallModeController(
                context = requireContext(),
                binding = binding.callOverlay,
                frameImageView = binding.lyricFrameImage,
                scope = viewLifecycleOwner.lifecycleScope,
                imageLoader = imageLoader,
                quoteStore = lyricQuoteStore,
                bookmarkStore = bookmarkStore,
                onTogglePlayPause = { playbackModel.togglePlaying() },
                onHangup = { dismiss() },
                onOpenFramePicker = { openFramePicker() },
                onOpenSleepTimer = {
                    if (childFragmentManager.findFragmentByTag(SleepTimerDialogFragment.TAG) == null) {
                        SleepTimerDialogFragment()
                            .show(childFragmentManager, SleepTimerDialogFragment.TAG)
                    }
                },
                onVoiceModeChanged = { voice ->
                    val existing = frameConfig ?: return@LyricCallModeController
                    val song = playbackModel.song.value ?: return@LyricCallModeController
                    val updated = existing.copy(callVoiceMode = voice)
                    frameConfig = updated
                    val key = lyricFrameStore.keyFor(song.album)
                    viewLifecycleOwner.lifecycleScope.launch {
                        lyricFrameStore.setConfig(key, updated)
                    }
                },
            )
    }

    /** 打开选图弹窗，回调进入裁剪界面或即时切换样式。 */
    private fun openFramePicker() {
        if (childFragmentManager.findFragmentByTag(LyricFramePickerSheet.TAG) != null) return
        val sheet = LyricFramePickerSheet.newInstance()
        sheet.onPick = { source -> openFrameCrop(source, sheet.currentStyle(), sheet.currentRatio()) }
        sheet.onApplyStyleOnly = { style, ratio ->
            val existing = frameConfig
            if (existing != null && existing.enabled) {
                val updated = existing.copy(style = style, ratio = ratio)
                frameConfig = updated
                playbackModel.song.value?.let { song ->
                    val key = lyricFrameStore.keyFor(song.album)
                    viewLifecycleOwner.lifecycleScope.launch {
                        lyricFrameStore.setConfig(key, updated)
                    }
                }
                applyFrameStyle()
            }
        }
        sheet.onReset = {
            resetFrame()
            (childFragmentManager.findFragmentByTag(LyricFramePickerSheet.TAG) as? DialogFragment)
                ?.dismissAllowingStateLoss()
        }
        sheet.show(childFragmentManager, LyricFramePickerSheet.TAG)
    }

    private var pendingStyle = LyricFrameStyle.OVERLAY
    private var pendingRatio = LyricFrameRatio.SCREEN

    private fun openFrameCrop(
        source: LyricFrameImageSource,
        style: LyricFrameStyle,
        ratio: LyricFrameRatio,
    ) {
        pendingStyle = style
        pendingRatio = ratio
        val focus =
            if (frameConfig?.imageKey == source.key) frameConfig?.focus ?: LyricFrameFocus()
            else LyricFrameFocus()
        val dialog =
            LyricFrameCropDialog.newInstance(source, focus, ratio).apply {
                onConfirm = { finalFocus, finalRatio ->
                    saveFrameConfig(source, style, finalRatio, finalFocus)
                    // 确认取景后关闭底层选图抽屉，立即呈现歌词页新效果（显式指定外部 Dialog 的 childFragmentManager）。
                    (this@FullscreenLyricsDialog.childFragmentManager.findFragmentByTag(
                        LyricFramePickerSheet.TAG
                    ) as? DialogFragment)
                        ?.dismissAllowingStateLoss()
                    hideStatusBar()
                }
            }
        dialog.show(childFragmentManager, LyricFrameCropDialog.TAG)
    }

    /** 保存配置：选图源缓存到 [frameSource]，imageKey/取景写入 Store。 */
    private fun saveFrameConfig(
        source: LyricFrameImageSource,
        style: LyricFrameStyle,
        ratio: LyricFrameRatio,
        focus: LyricFrameFocus,
    ) {
        val song = playbackModel.song.value ?: return
        val album = song.album
        val key = lyricFrameStore.keyFor(album)
        val base = frameConfig ?: LyricFrameConfig()
        val config =
            base.copy(
                enabled = true,
                albumTitle = base.albumTitle.ifEmpty { album.name.resolve(requireContext()) },
                circle = base.circle.ifEmpty {
                    album.artists.firstOrNull()?.name?.resolve(requireContext()).orEmpty()
                },
                style = style,
                imageKey = source.key,
                ratio = ratio,
                focus = focus,
            )
        frameConfig = config
        frameSource = source
        viewLifecycleOwner.lifecycleScope.launch { lyricFrameStore.setConfig(key, config) }
        applyFrameStyle()
    }

    /** 恢复默认：关闭图片框，回到模糊封面底，锚线回 42%。 */
    private fun resetFrame() {
        val song = playbackModel.song.value ?: return
        val key = lyricFrameStore.keyFor(song.album)
        frameConfig = null
        frameSource = null
        frameOriginalAspect = 0f
        viewLifecycleOwner.lifecycleScope.launch { lyricFrameStore.clearOverride(key) }
        applyFrameStyle()
    }

    /**
     * 按当前样式应用图片框：
     * - DEFAULT：隐藏图片框，恢复模糊封面底与 42% 锚线。
     * - OVERLAY：图片铺满全屏（不模糊），叠加全屏五段渐变托住顶栏与歌词，锚线沿用视口 42%。
     * - TOP_BOTTOM：上方 4:3/1:1/原图比例图框 + 下方纯色 playback_surface，底边渐变无缝衔接，
     *   锚线落在歌词区自身高度 42%。
     */
    private fun applyFrameStyle() {
        val config = frameConfig
        frameOriginalAspect = 0f
        val isActive = config != null && config.enabled && config.style != LyricFrameStyle.DEFAULT
        if (!isActive || config == null) {
            callController?.setActive(enabled = false, voice = false, focus = LyricFrameFocus())
            binding.fullscreenHeader.isVisible = true
            binding.fullscreenControls.isVisible = true
            binding.lyricAmbientCover.isVisible = true
            binding.lyricAmbientScrim.isVisible = true
            binding.lyricFrameBlurBg.isVisible = false
            binding.lyricFrameHost.isVisible = false
            binding.lyricFrameOverlayScrim.isVisible = false
            binding.lyricFrameTopScrim.isVisible = false
            binding.lyricFrameBottomScrim.isVisible = false
            binding.lyricFrameImage.bottomFadePx = 0f
            setFrameConstraints(topBottom = false)
            setReadingAnchor(READING_ANCHOR)
            setLyricDepth(strong = false)
            updateLyricVisibility()
            applyAmbientBlur()
            applyAccent()
            return
        }

        val phoneCall = config.style == LyricFrameStyle.PHONE_CALL
        val topBottom = config.style == LyricFrameStyle.TOP_BOTTOM

        // 通话态：隐藏普通态顶栏/底控/滚动歌词列表，交由 LyricCallModeController 呈现方案 C 双态界面。
        binding.fullscreenHeader.isVisible = !phoneCall
        binding.fullscreenControls.isVisible = !phoneCall
        if (phoneCall) {
            binding.root.removeCallbacks(fadeControlsRunnable)
            binding.fullscreenCollapsedProgress.isVisible = false
            binding.btnLyricResume.isVisible = false
        }

        // 浮层/通话铺满全屏不需要下方模糊底；上下样式下方采用同源选图的模糊氛围底 + 压暗层，
        // 上方清晰图底边用 Alpha 景深羽化无缝融进下方模糊底，避免纯色干巴感。
        binding.lyricAmbientCover.isVisible = false
        binding.lyricFrameBlurBg.isVisible = topBottom
        binding.lyricAmbientScrim.isVisible = topBottom
        binding.lyricFrameHost.isVisible = true
        binding.lyricFrameOverlayScrim.isVisible = !topBottom
        binding.lyricFrameTopScrim.isVisible = topBottom
        binding.lyricFrameBottomScrim.isVisible = false
        binding.lyricFrameImage.bottomFadePx =
            if (topBottom) 76f * resources.displayMetrics.density else 0f

        setFrameConstraints(topBottom = topBottom)

        if (phoneCall) {
            callController?.setActive(
                enabled = true,
                voice = config.callVoiceMode,
                focus = config.focus,
            )
            playbackModel.song.value?.let { callController?.bindSong(it) }
            callController?.updatePlaying(playbackModel.isPlaying.value)
            callController?.updatePositionMs(lastPositionDs * 100L)
            syncCallCurrentLine(playbackModel.currentLyricLine.value)
        } else {
            callController?.setActive(enabled = false, voice = false, focus = config.focus)
            if (topBottom) {
                setReadingAnchor(0.42f)
                setLyricDepth(strong = false)
                applyAmbientBlur()
            } else {
                setReadingAnchor(READING_ANCHOR)
                setLyricDepth(strong = false)
            }
        }
        updateLyricVisibility()
        applyAccent()
        loadFrameImage(config)
    }

    /**
     * 调整图框与歌词视口的约束关系：
     * - 上下样式：图框钉在顶部、高度 = min(宽度 / 比例, 屏高 * 56%)，recycler 顶部锚到图框底部、底到底。
     * - 浮层/默认：图框铺满全屏（或隐藏），recycler 铺满全屏（靠 padding 与 fadingEdge 柔和过渡）。
     */
    private fun setFrameConstraints(topBottom: Boolean) {
        val config = frameConfig
        val aspect =
            when {
                config?.ratio == LyricFrameRatio.ORIGINAL ->
                    frameOriginalAspect.takeIf { it > 0f } ?: (4f / 3f)
                config?.ratio == LyricFrameRatio.SCREEN || config == null -> 4f / 3f
                else -> config.ratio.aspect
            }
        val rootW = binding.root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val rootH = binding.root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val maxFrameH = (rootH * 0.56f).toInt().coerceAtLeast(1)
        val targetH = (rootW / aspect).toInt().coerceIn(1, maxFrameH)

        binding.lyricFrameHost
            .updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
                if (topBottom) {
                    topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                    bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
                    height = targetH
                } else {
                    topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                    bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                    height = 0
                }
            }
        binding.fullscreenLyricsRecycler
            .updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
                topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
                topToBottom = if (topBottom) R.id.lyric_frame_host else R.id.fullscreen_header
                bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
                bottomToTop = R.id.fullscreen_controls
            }
        binding.root.post {
            if (_binding == null) return@post
            applyViewportPadding()
            if (!isUserScrolling) snapToHighlightedLine()
        }
    }

    /**
     * 加载 downsample 后的原图并交由 [FrameMatrixImageView] 用 Matrix 实时取景（报告 1.4 修订）：
     * 不再走 Coil Transformation 裁剪，取景/转屏零重复解码。
     */
    private fun loadFrameImage(config: LyricFrameConfig) {
        frameLoadJob?.cancel()
        val song = playbackModel.song.value ?: return
        frameOriginalAspect = 0f
        binding.lyricFrameImage.setFocus(config.focus)
        frameLoadJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val context = requireContext()
                val source = resolveFrameSource(config, song)
                frameSource = source
                val cap =
                    with(context.resources.displayMetrics) { minOf(widthPixels, heightPixels) * 5 / 2 }
                val builder =
                    ImageRequest.Builder(context)
                        .data(source.data)
                        .size(cap, cap)
                        .scale(Scale.FIT)
                        .apply {
                            if (!source.authHeader.isNullOrEmpty()) {
                                addHeader("Authorization", source.authHeader)
                            }
                        }
                val result = imageLoader.execute(builder.build())
                val image = (result as? coil3.request.SuccessResult)?.image
                if (image == null) {
                    // 图片加载失败时静默回退默认模糊底（报告 3.9a），避免黑屏空白。
                    if (source.key != LyricFrameImageSource.KEY_COVER) {
                        val fallback = coverSourceFor(song)
                        val fbReq =
                            ImageRequest.Builder(context)
                                .data(fallback.data)
                                .size(cap, cap)
                                .scale(Scale.FIT)
                                .build()
                        val fbImg = (imageLoader.execute(fbReq) as? coil3.request.SuccessResult)?.image
                        if (fbImg != null && frameConfig === config) {
                            bindLoadedFrameDrawable(config, fbImg.asDrawable(context.resources))
                            return@launch
                        }
                    }
                    return@launch
                }
                if (frameConfig === config) {
                    bindLoadedFrameDrawable(config, image.asDrawable(context.resources))
                }
            }
    }

    private fun bindLoadedFrameDrawable(
        config: LyricFrameConfig,
        drawable: android.graphics.drawable.Drawable,
    ) {
        if (config.ratio == LyricFrameRatio.ORIGINAL) {
            val w = drawable.intrinsicWidth
            val h = drawable.intrinsicHeight
            frameOriginalAspect = if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 0f
            setFrameConstraints(topBottom = config.style == LyricFrameStyle.TOP_BOTTOM)
        }
        binding.lyricFrameImage.setFocus(config.focus)
        binding.lyricFrameImage.setImageDrawable(drawable)
        if (config.style == LyricFrameStyle.TOP_BOTTOM) {
            // 同源图同步喂给下方模糊氛围底，确保特典图与封面都能生成同色系柔焦底。
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
                val blurred = blurDrawableLegacy(drawable)
                if (blurred != null) {
                    binding.lyricFrameBlurBg.setImageBitmap(blurred)
                } else {
                    binding.lyricFrameBlurBg.setImageDrawable(
                        drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable
                    )
                }
            } else {
                binding.lyricFrameBlurBg.setImageDrawable(
                    drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable
                )
            }
            applyAmbientBlur()
        }
    }

    private fun coverSourceFor(song: Song): LyricFrameImageSource {
        val coverData: Any = song.cover ?: song
        return LyricFrameImageSource(
            LyricFrameImageSource.KEY_COVER,
            "",
            coverData,
            null,
        )
    }

    private fun currentAuthHeader(): String? =
        webDavSettings.configFlow.value.run {
            if (username.isNotEmpty() || password.isNotEmpty()) {
                Credentials.basic(username, password)
            } else null
        }

    private fun extraToSource(item: ExtraMediaItem): LyricFrameImageSource {
        val data: Any =
            item.coilData
                ?: item.filePath?.let { File(it) }
                ?: normalizeRemoteUrl(item.uri.toString())
                ?: item.uri
        val auth = if (item.coilData == null) item.authHeader ?: currentAuthHeader() else null
        return LyricFrameImageSource(item.uri.toString(), item.name, data, auth)
    }

    /**
     * 由 imageKey 还原当前曲目的图源（支持退出重进与跨歌持久化恢复）：
     * 封面直接取 cover；特典先查内存缓存 → resolveSync → resolveAsync 深探，失配则静默回退封面。
     */
    private suspend fun resolveFrameSource(
        config: LyricFrameConfig,
        song: Song,
    ): LyricFrameImageSource {
        if (config.imageKey == LyricFrameImageSource.KEY_COVER || config.imageKey.isEmpty()) {
            return coverSourceFor(song)
        }
        frameSource
            ?.takeIf {
                it.key == config.imageKey && it.key != LyricFrameImageSource.KEY_COVER
            }
            ?.let { return it }

        val context = requireContext()
        val syncMatch =
            AlbumExtraMediaResolver.resolveSync(song.album, context)
                .firstOrNull {
                    it.type == ExtraMediaItem.MediaType.IMAGE &&
                        it.uri.toString() == config.imageKey
                }
        if (syncMatch != null) return extraToSource(syncMatch)

        val asyncMatch =
            AlbumExtraMediaResolver.resolveAsync(
                    album = song.album,
                    context = context,
                    authHeader = currentAuthHeader(),
                    cloud139RootPath = webDavSettings.cloud139RootPath,
                    quarkRootPath = webDavSettings.quarkRootPath,
                    serverRootUrl = webDavSettings.serverUrl,
                )
                .firstOrNull {
                    it.type == ExtraMediaItem.MediaType.IMAGE &&
                        it.uri.toString() == config.imageKey
                }
        if (asyncMatch != null) return extraToSource(asyncMatch)

        return coverSourceFor(song)
    }

    private fun setupControls() {
        binding.fullscreenProgress.setCompactMode(true)
        binding.fullscreenProgress.onTimeTextChanged = { pos, dur ->
            _binding?.fullscreenTimePos?.text = pos
            _binding?.fullscreenTimeDur?.text = dur
        }
        binding.fullscreenProgress.listener =
            object : StyledSeekBar.Listener {
                override fun onSeekConfirmed(positionDs: Long) {
                    // 列表跟不跟到新位置由 updateCurrentLine 决定：用户正在手动翻看就不抢。
                    playbackModel.seekTo(positionDs)
                }
            }

        binding.fullscreenSkipPrev.setOnClickListener { playbackModel.prev() }
        binding.fullscreenSkipNext.setOnClickListener { playbackModel.next() }
        binding.fullscreenPlayPause.setOnClickListener { playbackModel.togglePlaying() }

        // 仅允许点击左上角关闭按钮退出沉浸
        binding.btnCloseLyric.setOnClickListener { dismiss() }
        binding.btnLyricLanguage.setOnClickListener {
            pokeControls()
            if (childFragmentManager.findFragmentByTag(LyricTrackSheetDialog.TAG) == null) {
                LyricTrackSheetDialog.newInstance()
                    .show(childFragmentManager, LyricTrackSheetDialog.TAG)
            }
        }

        // 展开态封面由 coverExpandHost 吞掉事件；常规唤醒已由 Dialog.dispatchTouchEvent 统一处理。
    }

    /** 点按标题区展开全屏封面；点按空白处唤醒控件（收敛由 2.5s 计时器负责，不手动切换）。 */
    private fun setupCoverExpansion() {
        binding.fullscreenTitleContainer.setOnClickListener { expandCover() }
        // P3 bug 修复：ACTION_DOWN 已 pokeControls 唤醒，此处若再 toggle 会立刻重新淡出，
        // 导致收敛态点空白永远唤不醒。改为只唤醒、不淡出。
        binding.lyricAmbientScrim.setOnClickListener { revealControls(instant = false) }

        // 展开层：点按空白或关闭按钮收起；下滑收起
        binding.coverExpandHost.setOnTouchListener(
            object : View.OnTouchListener {
                private var downY = 0f

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> downY = event.y
                        MotionEvent.ACTION_UP -> {
                            val dy = event.y - downY
                            if (dy > SWIPE_SLOP || kotlin.math.abs(dy) < SWIPE_SLOP) collapseCover()
                        }
                    }
                    return true // 吞掉事件，避免透传到下面的歌词/控制条
                }
            }
        )
        binding.expandedCoverClose.setOnClickListener { collapseCover() }
    }

    private fun expandCover() {
        if (isCoverExpanded) return
        isCoverExpanded = true
        // bind 一次，保证展开层取到的是当前曲目（含自设封面）
        playbackModel.song.value?.let { binding.expandedCover.bind(it) }
        animateCover(show = true)
    }

    private fun collapseCover() {
        if (!isCoverExpanded) return
        isCoverExpanded = false
        animateCover(show = false)
        // 收起封面后恢复 HUD 计时：播放中继续静止则重新收敛，避免控件一直常亮。
        revealControls(instant = false)
    }

    private fun animateCover(show: Boolean) {
        val host = binding.coverExpandHost
        org.oxycblt.auxio.ui.Effect.cancel(host)
        if (show) {
            host.isVisible = true
            host.alpha = 0f
            host.translationY = (24 * resources.displayMetrics.density)
            org.oxycblt.auxio.ui.Effect.DEFAULT.alpha(host, 1f)
            org.oxycblt.auxio.ui.Spatial.DEFAULT.translateY(host, 0f)
        } else {
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(host, 0f, View.GONE) { canceled ->
                if (!canceled && _binding != null) {
                    host.translationY = 0f
                }
            }
            org.oxycblt.auxio.ui.Spatial.FAST.translateY(
                host,
                (16 * resources.displayMetrics.density),
            )
        }
    }

    private fun isTouchExplorationEnabled(): Boolean {
        val ctx = context ?: return false
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        return am?.isTouchExplorationEnabled == true
    }

    /**
     * 视频播放器式 HUD：播放静止 [CONTROLS_FADE_DELAY_MS]（3s）后顶栏与底控整行收敛隐藏，
     * 只在屏幕最底边留一条 2.5dp 细进度线；暂停或 TalkBack 开启时常亮不收敛。
     */
    private fun scheduleControlsFade() {
        binding.root.removeCallbacks(fadeControlsRunnable)
        if (isPhoneCallActive()) return
        if (playbackModel.isPlaying.value && !isCoverExpanded && !isTouchExplorationEnabled()) {
            binding.root.postDelayed(fadeControlsRunnable, CONTROLS_FADE_DELAY_MS)
        }
    }

    /**
     * 唤醒控件：顶栏与底控回归、细进度线淡出，恢复无障碍与交互，重新计时。
     * [instant] 为 true 时跳过弹簧直接落位（暂停时用），false 用 FAST 弹簧（触摸唤醒）。
     */
    private fun revealControls(instant: Boolean) {
        if (_binding == null || isCoverExpanded || isPhoneCallActive()) return
        binding.root.removeCallbacks(fadeControlsRunnable)
        if (!isControlsFaded && !instant) {
            scheduleControlsFade()
            return
        }
        isControlsFaded = false
        setChromeInteractive(interactive = true)

        val header = binding.fullscreenHeader
        val controls = binding.fullscreenControls
        val collapsed = binding.fullscreenCollapsedProgress
        if (instant) {
            org.oxycblt.auxio.ui.Effect.cancel(header)
            org.oxycblt.auxio.ui.Effect.cancel(controls)
            org.oxycblt.auxio.ui.Effect.cancel(collapsed)
            header.alpha = 1f
            header.translationY = 0f
            header.isVisible = true
            controls.alpha = 1f
            controls.isVisible = true
            collapsed.alpha = 0f
            collapsed.isVisible = false
        } else {
            header.isVisible = true
            controls.isVisible = true
            org.oxycblt.auxio.ui.Effect.FAST.alpha(header, 1f)
            org.oxycblt.auxio.ui.Spatial.FAST.translateY(header, 0f)
            org.oxycblt.auxio.ui.Effect.FAST.alpha(controls, 1f)
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(collapsed, 0f, View.GONE)
        }
        scheduleControlsFade()
    }

    /** 保留 pokeControls 语义：任意交互唤醒并重计时。 */
    private fun pokeControls() = revealControls(instant = false)

    /**
     * 收敛：顶栏微上移淡出，底控整块淡出，只在屏幕最底边淡入 2.5dp 细进度线（对齐 HTML）。
     */
    private fun fadeControls() {
        if (
            _binding == null ||
                isCoverExpanded ||
                isPhoneCallActive() ||
                !playbackModel.isPlaying.value ||
                isTouchExplorationEnabled()
        ) {
            return
        }
        isControlsFaded = true
        setChromeInteractive(interactive = false)
        val liftPx = -8f * resources.displayMetrics.density
        org.oxycblt.auxio.ui.Effect.SLOW.alpha(binding.fullscreenHeader, 0f)
        org.oxycblt.auxio.ui.Spatial.SLOW.translateY(binding.fullscreenHeader, liftPx)
        org.oxycblt.auxio.ui.Effect.SLOW.alpha(binding.fullscreenControls, 0f)
        binding.fullscreenCollapsedProgress.isVisible = true
        org.oxycblt.auxio.ui.Effect.SLOW.alpha(binding.fullscreenCollapsedProgress, 1f)
    }

    /**
     * TalkBack/焦点防幽灵：收敛态给顶栏与底控设 NO_HIDE_DESCENDANTS，
     * 并缓存/关闭所有后代的 clickable+focusable；唤醒时按缓存原样恢复。
     */
    private fun setChromeInteractive(interactive: Boolean) {
        val roots = listOf(binding.fullscreenHeader, binding.fullscreenControls)
        roots.forEach { root ->
            root.importantForAccessibility =
                if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            flattenChrome(root).forEach { child ->
                if (interactive) {
                    chromeInteractionBackup[child]?.let { state ->
                        child.isClickable = state.clickable
                        child.isFocusable = state.focusable
                    }
                } else {
                    if (!chromeInteractionBackup.containsKey(child)) {
                        chromeInteractionBackup[child] =
                            ChromeInteraction(child.isClickable, child.isFocusable)
                    }
                    child.isClickable = false
                    child.isFocusable = false
                }
            }
        }
    }

    /** 深度优先收集 [root] 的所有后代（不含 root 自身）。 */
    private fun flattenChrome(root: View): List<View> {
        val out = mutableListOf<View>()
        fun walk(v: View) {
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val child = v.getChildAt(i)
                    out += child
                    walk(child)
                }
            }
        }
        walk(root)
        return out
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playbackModel.playbackAccent.collectLatest { applyAccent() } }
                launch { playbackModel.song.collectLatest { bindCover(it) } }
                launch { playbackModel.durationMs.collectLatest { updateDuration(it) } }
                // 图片框配置变化（选图确认/恢复默认/备份恢复）时即时刷新。
                launch {
                    lyricFrameStore.configs.collectLatest {
                        playbackModel.song.value?.let { song -> refreshFrameConfig(song) }
                    }
                }

                launch {
                    playbackModel.isLyricsLoading.collectLatest { loading ->
                        isLyricsLoading = loading
                        updateLyricVisibility()
                    }
                }
                launch { playbackModel.currentLyric.collectLatest { updateLyric(it) } }
                launch {
                    playbackModel.resolvedLyric.collectLatest { resolved ->
                        updateLanguageBadge(resolved)
                    }
                }
                launch {
                    playbackModel.subtitleTaskState.collectLatest {
                        updateLanguageBadge(playbackModel.resolvedLyric.value)
                    }
                }
                launch { playbackModel.currentLyricLine.collectLatest { updateCurrentLine(it) } }
                launch { playbackModel.isPlaying.collectLatest { updatePlaying(it) } }
                launch { playbackModel.positionDs.collectLatest { updatePosition(it) } }
                launch {
                    sleepTimerState.config.collectLatest { cfg ->
                        callController?.updateSleepTimerActive(
                            cfg.enableAfterMins || cfg.enableAfterItems
                        )
                    }
                }

                // 手动换封面不会换歌、song 流不重发：这里补一次绑定（与专辑详情/播放条一致）。
                // 否则歌词页开着时设封面，图上不会实时刷新。
                launch {
                    coverSetter.coverChanged.collect { uid ->
                        val song = playbackModel.song.value ?: return@collect
                        if (song.album.uid == uid) bindCover(song)
                    }
                }
            }
        }
    }

    /** 绑定封面：铺满做氛围底（模糊+压暗），歌词浮在其上；展开层开着时同步换图。 */
    private suspend fun bindCover(song: Song?) {
        if (song == null) return
        val context = requireContext()
        binding.fullscreenTitle.text = song.name.resolve(context)
        binding.fullscreenArtist.text = playbackSubtitle(context, song)

        binding.lyricAmbientCover.bind(song)
        callController?.bindSong(song)
        refreshFrameConfig(song)
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            applyLegacyAmbientBlur(song)
        }
        if (isCoverExpanded) binding.expandedCover.bind(song)
    }

    /** 从 Store 读取当前专辑的图片框配置并应用；未配置则恢复默认模糊底。 */
    private fun refreshFrameConfig(song: Song) {
        frameConfig = lyricFrameStore.resolve(song.album)
        applyFrameStyle()
        // 默认态才雾化氛围底；图片态用清晰图片，模糊底被 frame 覆盖。
        if (frameConfig?.enabled != true || frameConfig?.style == LyricFrameStyle.DEFAULT) {
            applyAmbientBlur()
        }
    }

    /** 把封面氛围底雾化（namida/caress 的封面融底观感）。API 31+ 用 RenderEffect 真模糊；API < 31 由 [applyLegacyAmbientBlur] 生成低分辨率软模糊底。 */
    private fun applyAmbientBlur() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        val radius = 48f * resources.displayMetrics.density
        val effect =
            android.graphics.RenderEffect.createBlurEffect(
                radius,
                radius,
                android.graphics.Shader.TileMode.CLAMP,
            )
        binding.lyricAmbientCover.setRenderEffect(effect)
        binding.lyricFrameBlurBg.setRenderEffect(effect)
    }

    /** API 28–30 降采样软模糊兜底：将封面缩至 72×72 并做 2 轮快速盒式模糊，避免清晰封面文字与浅色歌词重叠。 */
    private suspend fun applyLegacyAmbientBlur(song: Song) {
        val ctx = context ?: return
        val isDefaultStyle =
            frameConfig?.enabled != true || frameConfig?.style == LyricFrameStyle.DEFAULT
        if (!isDefaultStyle) return
        val coverData: Any = song.cover ?: return
        val blurred =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val req =
                        coil3.request.ImageRequest.Builder(ctx)
                            .data(coverData)
                            .size(96, 96)
                            .allowHardware(false)
                            .build()
                    val result = binding.lyricAmbientCover.imageLoader.execute(req)
                    val drawable = result.image?.asDrawable(ctx.resources) ?: return@runCatching null
                    blurDrawableLegacy(drawable)
                }.getOrNull()
            } ?: return
        val b = _binding ?: return
        val stillDefault =
            frameConfig?.enabled != true || frameConfig?.style == LyricFrameStyle.DEFAULT
        if (stillDefault) {
            b.lyricFrameBlurBg.setImageBitmap(blurred)
            b.lyricFrameBlurBg.isVisible = true
        }
    }

    private fun blurDrawableLegacy(
        drawable: android.graphics.drawable.Drawable,
        size: Int = 72,
        radius: Int = 5,
        passes: Int = 2,
    ): android.graphics.Bitmap? =
        runCatching {
            val bmp =
                android.graphics.Bitmap.createBitmap(
                    size,
                    size,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            val canvas = android.graphics.Canvas(bmp)
            val srcBmp = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (
                srcBmp != null &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                    srcBmp.config == android.graphics.Bitmap.Config.HARDWARE
            ) {
                val swCopy = srcBmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    ?: return@runCatching null
                try {
                    canvas.drawBitmap(
                        swCopy,
                        null,
                        android.graphics.Rect(0, 0, size, size),
                        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
                    )
                } finally {
                    swCopy.recycle()
                }
            } else {
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
            }

            val pixels = IntArray(size * size)
            val temp = IntArray(size * size)
            bmp.getPixels(pixels, 0, size, 0, 0, size, size)
            val div = radius * 2 + 1

            repeat(passes) {
                // 水平方向模糊
                for (y in 0 until size) {
                    val row = y * size
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dx in -radius..radius) {
                        val c = pixels[row + dx.coerceIn(0, size - 1)]
                        rSum += (c shr 16) and 0xFF
                        gSum += (c shr 8) and 0xFF
                        bSum += c and 0xFF
                    }
                    for (x in 0 until size) {
                        temp[row + x] =
                            (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                        val prev = pixels[row + (x - radius).coerceIn(0, size - 1)]
                        val next = pixels[row + (x + radius + 1).coerceIn(0, size - 1)]
                        rSum += ((next shr 16) and 0xFF) - ((prev shr 16) and 0xFF)
                        gSum += ((next shr 8) and 0xFF) - ((prev shr 8) and 0xFF)
                        bSum += (next and 0xFF) - (prev and 0xFF)
                    }
                }
                // 垂直方向模糊
                for (x in 0 until size) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dy in -radius..radius) {
                        val c = temp[dy.coerceIn(0, size - 1) * size + x]
                        rSum += (c shr 16) and 0xFF
                        gSum += (c shr 8) and 0xFF
                        bSum += c and 0xFF
                    }
                    for (y in 0 until size) {
                        pixels[y * size + x] =
                            (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                        val prev = temp[(y - radius).coerceIn(0, size - 1) * size + x]
                        val next = temp[(y + radius + 1).coerceIn(0, size - 1) * size + x]
                        rSum += ((next shr 16) and 0xFF) - ((prev shr 16) and 0xFF)
                        gSum += ((next shr 8) and 0xFF) - ((prev shr 8) and 0xFF)
                        bSum += (next and 0xFF) - (prev and 0xFF)
                    }
                }
            }
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            bmp
        }.getOrNull()

    private fun updateDuration(durationMs: Long) {
        if (durationMs > 0) {
            val durDs = durationMs.msToDs().coerceAtLeast(1L)
            lastDurationDs = durDs
            binding.fullscreenProgress.durationDs = durDs
            syncCollapsedProgress()
        }
    }

    private fun updateLanguageBadge(resolved: org.oxycblt.auxio.playback.lyrics.ResolvedLyric) {
        val b = _binding ?: return
        val ctx = context ?: return
        val song = playbackModel.song.value
        val taskState = playbackModel.subtitleTaskState.value
        val badge =
            when {
                taskState.isRunningFor(song) && !taskState.badgeText.isNullOrBlank() ->
                    taskState.badgeText
                playbackModel.currentLyricBundle.value.hasMultipleTracks ->
                    resolved.formatLanguageBadge(ctx)
                playbackModel.currentLyricBundle.value.isNotEmpty ->
                    ctx.getString(R.string.lbl_badge_ai_translate)
                song != null ->
                    ctx.getString(R.string.lbl_badge_generate_sub)
                else -> null
            }
        if (badge.isNullOrBlank()) {
            b.btnLyricLanguage.isVisible = false
        } else {
            b.btnLyricLanguage.text = badge
            b.btnLyricLanguage.isVisible = true
        }
    }

    private fun updateLyricVisibility() {
        val b = _binding ?: return
        val inCall = isPhoneCallActive()
        b.fullscreenLyricsRecycler.isVisible = !inCall && hasLyrics
        b.fullscreenLoading.isVisible = !inCall && !hasLyrics && isLyricsLoading
        b.fullscreenEmpty.isVisible = !inCall && !hasLyrics && !isLyricsLoading
    }

    private fun updateLyric(lyric: Lyric?) {
        val lines = lyric?.lines.orEmpty()
        hasLyrics = lines.isNotEmpty()
        updateLyricVisibility()
        lyricAdapter.submitList(lines) {
            val currentLine = playbackModel.currentLyricLine.value
            if (currentLine != null) {
                val idx =
                    lines
                        .indexOfFirst {
                            it.timeMs == currentLine.timeMs && it.text == currentLine.text
                        }
                        .takeIf { it >= 0 }
                        ?: lines.indexOfFirst { it.timeMs == currentLine.timeMs }
                if (idx >= 0) {
                    applyHighlight(idx)
                }
            }
            if (!isUserScrolling) {
                snapToHighlightedLine()
            }
            scrollController.invalidateDepth()
        }
    }

    private fun syncCallCurrentLine(line: LyricLine?) {
        val lines = lyricAdapter.currentList
        val idx = if (line != null) lines.indexOfFirst { it.timeMs == line.timeMs } else -1
        val nextTimeMs = if (idx >= 0 && idx + 1 < lines.size) lines[idx + 1].timeMs else null
        callController?.updateCurrentLine(line, nextTimeMs)
    }

    private fun updateCurrentLine(line: LyricLine?) {
        syncCallCurrentLine(line)
        val lines = lyricAdapter.currentList
        if (lines.isEmpty() || line == null) return

        val index = lines.indexOfFirst { it.timeMs == line.timeMs }
        if (index == -1) return
        if (lyricAdapter.getHighlightedIndex() == index) {
            scrollController.setHighlightedIndex(index)
            return
        }

        // 换句即归位：播放推进到新的一行是最强的跟读意图，无论之前是否手动翻看，
        // 都把新句拉回 42% 锚线——保证「播放哪句、哪句就停在固定位置」。
        // 点亮交给 followTo：远距离时必须等视口落地再亮 plate，否则先看见框出现在别处、再被瞬移过来。
        isUserScrolling = false
        scrollController.followTo(index) { applyHighlight(index) }
        invalidateResumeButton()
    }

    private fun applyHighlight(index: Int) {
        lyricAdapter.setHighlightedIndex(index)
        scrollController.setHighlightedIndex(index)
    }

    private fun snapToHighlightedLine() {
        val index = lyricAdapter.getHighlightedIndex()
        if (index >= 0) {
            scrollController.snapTo(index)
        }
    }

    private fun invalidateResumeButton() {
        val resume = _binding?.btnLyricResume ?: return
        val shouldShow = isUserScrolling && scrollController.isHighlightedOffAnchor()
        if (shouldShow == isResumeVisible) return
        isResumeVisible = shouldShow
        if (shouldShow) {
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(resume, 0.75f, View.GONE)
        } else {
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(resume, 0f, View.GONE)
        }
    }

    private fun updatePlaying(isPlaying: Boolean) {
        val stateAttr =
            if (isPlaying) android.R.attr.state_checked else -android.R.attr.state_checked
        binding.fullscreenPlayPause.setImageState(intArrayOf(stateAttr), true)
        val wasPlaying = lastPlayingState
        if (wasPlaying != null && wasPlaying != isPlaying) {
            binding.fullscreenPlayPause.scaleX = 0.90f
            binding.fullscreenPlayPause.scaleY = 0.90f
            org.oxycblt.auxio.ui.Spatial.FAST.scale(binding.fullscreenPlayPause, 1f)
        }
        lastPlayingState = isPlaying
        binding.fullscreenProgress.setWaveEnabled(isPlaying)
        callController?.updatePlaying(isPlaying)
        if (isPlaying) {
            scheduleControlsFade()
        } else {
            // 暂停时常亮：取消计时并立即唤醒（不走弹簧），不再排新的收敛。
            binding.root.removeCallbacks(fadeControlsRunnable)
            if (isControlsFaded || wasPlaying == true) {
                revealControls(instant = true)
            }
        }
    }

    private fun updatePosition(positionDs: Long) {
        // 拖动期间 StyledSeekBar 自己挂起外部位置写入，这里无需再加 isUserSeeking 判断。
        lastPositionDs = positionDs.coerceAtLeast(0L)
        binding.fullscreenProgress.positionDs = positionDs
        syncCollapsedProgress()
        callController?.updatePositionMs(lastPositionDs * 100L)
    }

    private fun syncCollapsedProgress() {
        val dur = lastDurationDs.coerceAtLeast(1L)
        binding.fullscreenCollapsedProgress.progress = (lastPositionDs.toFloat() / dur.toFloat())
    }

    companion object {
        const val TAG = "FullscreenLyricsDialog"

        /** 阅读锚线在视口高度的比例。放在中线偏上而不是正中：上方只需瞥见上一句的尾巴， 下方留给「马上要唱到的」两三行，视线不用在屏幕上下来回找。 */
        private const val READING_ANCHOR = 0.42f

        /** 展开/收起封面的最小滑动距离（px），小于它视为点按。 */
        private const val SWIPE_SLOP = 36f

        /** 播放静止多久后收敛顶栏与底控，仅留底部 2.5dp 细进度线（对齐 HTML 3s）。 */
        private const val CONTROLS_FADE_DELAY_MS = 3000L

        fun newInstance() = FullscreenLyricsDialog()
    }
}

/** 全屏沉浸歌词适配器 */
private class FullscreenLyricAdapter(private val onLyricClicked: (LyricLine) -> Unit) :
    ListAdapter<LyricLine, FullscreenLyricAdapter.ViewHolder>(DIFF_CALLBACK) {

    private var highlightedIndex: Int = -1

    /** 与 ViewHolder 共享同一个可变实例，主色切换时无需重建列表。 */
    private val lyricAccent = LyricAccent()

    fun setAccent(accent: Int, plateFill: Int, inactiveTextColor: Int) {
        if (
            lyricAccent.accent == accent &&
                lyricAccent.plateFill == plateFill &&
                lyricAccent.inactiveTextColor == inactiveTextColor
        ) {
            return
        }
        lyricAccent.accent = accent
        lyricAccent.plateFill = plateFill
        lyricAccent.inactiveTextColor = inactiveTextColor
        notifyItemRangeChanged(0, itemCount, PAYLOAD_HIGHLIGHT)
    }

    fun getHighlightedIndex(): Int = highlightedIndex

    fun setHighlightedIndex(index: Int): Boolean {
        if (highlightedIndex == index) return false
        val old = highlightedIndex
        highlightedIndex = index
        // 只换层级（字色/字重/底 plate）：Inter 两个字重的行高相同，重绑不会触发行高重算，滚动位移不会失效。
        if (old in 0 until itemCount) notifyItemChanged(old, PAYLOAD_HIGHLIGHT)
        if (highlightedIndex in 0 until itemCount)
            notifyItemChanged(highlightedIndex, PAYLOAD_HIGHLIGHT)
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding =
            ItemFullscreenLyricLineBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false,
            )
        return ViewHolder(binding, onLyricClicked, lyricAccent)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), position == highlightedIndex)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_HIGHLIGHT)) {
            holder.updateHighlight(position == highlightedIndex)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    class LyricAccent(
        var accent: Int = 0,
        var plateFill: Int = 0,
        var inactiveTextColor: Int = 0,
    )

    class ViewHolder(
        private val binding: ItemFullscreenLyricLineBinding,
        private val onLyricClicked: (LyricLine) -> Unit,
        private val lyricAccent: LyricAccent,
    ) : RecyclerView.ViewHolder(binding.root) {

        // 主色尚未解析时的兜底；正常情况下由 applyAccent() 注入 4 层主色。
        private val fallbackAccent =
            ContextCompat.getColor(itemView.context, R.color.playback_on_surface)
        private val variantColor =
            ContextCompat.getColor(itemView.context, R.color.playback_on_surface_variant)

        fun bind(line: LyricLine, isHighlighted: Boolean) {
            binding.root.setOnClickListener { onLyricClicked(line) }
            binding.fullscreenLyricLineText.text = line.text

            val trans = line.translation?.takeIf { it.isNotBlank() }
            if (trans != null) {
                binding.fullscreenLyricLineTranslation.isVisible = true
                binding.fullscreenLyricLineTranslation.text = trans
            } else {
                binding.fullscreenLyricLineTranslation.isVisible = false
            }

            updateHighlight(isHighlighted)
        }

        fun updateHighlight(isHighlighted: Boolean) {
            // 字体统一用冬青黑体 W6（稳重、中日全覆盖），不切字重——切换字体会让中文回退、观感割裂。
            // 焦点靠三重叠加：主色字 + 恒亮 alpha(LyricScrollController) + 主色淡底 plate。
            val inactiveColor =
                if (lyricAccent.inactiveTextColor != 0) lyricAccent.inactiveTextColor
                else variantColor
            val color =
                if (!isHighlighted) inactiveColor
                else if (lyricAccent.accent != 0) lyricAccent.accent
                else fallbackAccent
            binding.fullscreenLyricLineText.setTextColor(color)
            binding.fullscreenLyricLineTranslation.setTextColor(color)
            // plate 是文字容器：只动背景 drawable 的色调与 alpha，不动 view alpha（否则连字一起淡掉）。
            binding.fullscreenLyricLinePlate.background?.mutate()?.apply {
                if (lyricAccent.plateFill != 0) setTint(lyricAccent.plateFill)
                alpha = if (isHighlighted) 255 else 0
            }
        }
    }

    companion object {
        private const val PAYLOAD_HIGHLIGHT = "payload_highlight"

        val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<LyricLine>() {
                override fun areItemsTheSame(oldItem: LyricLine, newItem: LyricLine) =
                    oldItem.timeMs == newItem.timeMs && oldItem.text == newItem.text

                override fun areContentsTheSame(oldItem: LyricLine, newItem: LyricLine) =
                    oldItem == newItem
            }
    }
}

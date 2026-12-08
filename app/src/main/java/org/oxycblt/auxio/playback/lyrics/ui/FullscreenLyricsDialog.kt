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
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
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
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogFullscreenLyricsBinding
import org.oxycblt.auxio.databinding.ItemFullscreenLyricLineBinding
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.PlaybackBottomActionController
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.msToDs
import org.oxycblt.auxio.playback.playbackSubtitle
import org.oxycblt.auxio.playback.ui.StyledSeekBar
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.ui.accent.PlaybackAccent
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.WebDavCoverSetter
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

    private var _binding: DialogFullscreenLyricsBinding? = null
    private val binding
        get() = _binding!!

    private lateinit var lyricAdapter: FullscreenLyricAdapter
    private lateinit var scrollController: LyricScrollController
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 浮动弹窗主题只占系统栏之下的父容器区域，封面会在状态栏处留下断层；
        // 改用非浮动的应用主题，与图片、视频查看弹窗一致。
        setStyle(STYLE_NORMAL, R.style.Theme_Auxio)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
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
            window.setBackgroundDrawable(
                ColorDrawable(ContextCompat.getColor(requireContext(), R.color.playback_surface))
            )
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
            val isLight = !requireContext().isNight
            WindowCompat.getInsetsController(window, window.decorView).apply {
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
        applySystemBarInsets()
        observeViewModel()
    }

    override fun onDestroyView() {
        _binding?.let {
            org.oxycblt.auxio.ui.Effect.cancel(it.coverExpandHost)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenControls)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenHeader)
            org.oxycblt.auxio.ui.Effect.cancel(it.btnLyricResume)
            org.oxycblt.auxio.ui.Effect.cancel(it.fullscreenPlayPause)
        }
        lastPlayingState = null
        binding.root.removeCallbacks(fadeControlsRunnable)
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
    private fun applyAccent() {
        val root = _binding?.root ?: return
        val isNight = requireContext().isNight
        val raw =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        val colors = PlaybackAccent.colorsForSurface(root, raw, isNight)

        // 进度条 thumb / activeTrack（含波浪）由 PlaybackAccent 统一改，保证同色不割裂。
        PlaybackAccent.apply(root, colors.accent, colors.onAccent)
        applyLyricAccent(colors, isNight)
    }

    /** 把主色落到歌词高亮、承载 plate、播放键与「回到当前」按钮。 */
    private fun applyLyricAccent(colors: AccentPalette.PlaybackColors, isNight: Boolean) {
        val plateFill =
            Color.argb(
                if (isNight) 0x33 else 0x24,
                Color.red(colors.accentDim),
                Color.green(colors.accentDim),
                Color.blue(colors.accentDim),
            )
        lyricAdapter.setAccent(colors.accent, plateFill)

        // 沉浸歌词页核心任务是阅读歌词：播放/暂停键保持极低存在感的中性微透底，不用亮主色抢戏。
        val onSurface = ContextCompat.getColor(requireContext(), R.color.playback_on_surface)
        val subtleCircle =
            ColorUtils.setAlphaComponent(onSurface, if (isNight) 22 else 16)
        val subtleIcon = ColorUtils.setAlphaComponent(onSurface, if (isNight) 176 else 168)
        (binding.fullscreenPlayPause.background?.mutate() as? RippleDrawable)
            ?.findDrawableByLayerId(android.R.id.background)
            ?.setTint(subtleCircle)
        binding.fullscreenPlayPause.imageTintList = ColorStateList.valueOf(subtleIcon)

        val tint =
            ColorStateList.valueOf(
                Color.argb(
                    if (isNight) 0x33 else 0x1F,
                    Color.red(colors.accentDim),
                    Color.green(colors.accentDim),
                    Color.blue(colors.accentDim),
                )
            )
        binding.btnLyricResume.setTextColor(colors.accent)
        binding.btnLyricResume.backgroundTintList = tint
        binding.btnLyricLanguage.setTextColor(colors.accent)
        binding.btnLyricLanguage.backgroundTintList = tint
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

        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.systemBarInsetsCompat
            binding.fullscreenHeader.updatePadding(
                left = headerPadStart + bars.left,
                top = headerPadTop + bars.top,
                right = headerPadEnd + bars.right,
            )
            binding.fullscreenLyricsRecycler.updatePadding(left = bars.left, right = bars.right)
            binding.fullscreenControls.updatePadding(
                left = controlsPadStart + bars.left,
                right = controlsPadEnd + bars.right,
                bottom = controlsPadBottom + bars.bottom,
            )
            (binding.expandedCoverClose.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                lp.topMargin = closeMarginTop + bars.top
                lp.marginStart = closeMarginStart + bars.left
                binding.expandedCoverClose.layoutParams = lp
            }
            insets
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
        val top = ((height * READING_ANCHOR).toInt() - viewportPaddingReserve).coerceAtLeast(0)
        val bottom =
            ((height * (1f - READING_ANCHOR)).toInt() - viewportPaddingReserve).coerceAtLeast(0)
        if (recycler.paddingTop != top || recycler.paddingBottom != bottom) {
            recycler.updatePadding(top = top, bottom = bottom)
        }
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

        // 整页任何触摸都让控制条提亮并重新计时（展开态的触摸由展开层自己吞掉）
        binding.root.setOnTouchListener(
            object : View.OnTouchListener {
                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) pokeControls()
                    return false
                }
            }
        )
    }

    /** 点按标题区展开全屏封面；点按空白处安静切换控件显隐，不打断阅读。 */
    private fun setupCoverExpansion() {
        binding.fullscreenTitleContainer.setOnClickListener { expandCover() }
        binding.lyricAmbientScrim.setOnClickListener { toggleImmersiveChrome() }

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

    /** 播放中静止 2.5s 后淡化（底控 0.12、顶栏 0.16），触摸/交互用 FAST 立即唤醒回 1 并重新计时，静止退场用 SLOW 柔和消隐；暂停时常亮。 只动 alpha，不改布局；淡化期间控件仍可点（命中不受影响）。 */
    private fun scheduleControlsFade() {
        binding.root.removeCallbacks(fadeControlsRunnable)
        if (playbackModel.isPlaying.value && !isCoverExpanded) {
            binding.root.postDelayed(fadeControlsRunnable, CONTROLS_FADE_DELAY_MS)
        }
    }

    private fun toggleImmersiveChrome() {
        if (_binding == null || isCoverExpanded) return
        if (isControlsFaded) {
            pokeControls()
        } else {
            binding.root.removeCallbacks(fadeControlsRunnable)
            fadeControls()
        }
    }

    private fun pokeControls() {
        if (!isControlsFaded) {
            scheduleControlsFade()
            return
        }
        isControlsFaded = false
        org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.fullscreenControls, 1f)
        org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.fullscreenHeader, 1f)
        scheduleControlsFade()
    }

    private fun fadeControls() {
        if (_binding == null || isCoverExpanded) return
        isControlsFaded = true
        org.oxycblt.auxio.ui.Effect.SLOW.alpha(binding.fullscreenControls, CONTROLS_FADED_ALPHA)
        org.oxycblt.auxio.ui.Effect.SLOW.alpha(binding.fullscreenHeader, HEADER_FADED_ALPHA)
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playbackModel.playbackAccent.collectLatest { applyAccent() } }
                launch { playbackModel.song.collectLatest { bindCover(it) } }
                launch { playbackModel.durationMs.collectLatest { updateDuration(it) } }

                launch {
                    playbackModel.isLyricsLoading.collectLatest { loading ->
                        isLyricsLoading = loading
                        updateLyricVisibility()
                    }
                }
                launch { playbackModel.currentLyric.collectLatest { updateLyric(it) } }
                launch {
                    playbackModel.resolvedLyric.collectLatest { resolved ->
                        val ctx = context ?: return@collectLatest
                        val badge =
                            if (playbackModel.currentLyricBundle.value.hasMultipleTracks) {
                                resolved.formatLanguageBadge(ctx)
                            } else {
                                null
                            }
                        if (badge.isNullOrBlank()) {
                            binding.btnLyricLanguage.isVisible = false
                        } else {
                            binding.btnLyricLanguage.text = badge
                            binding.btnLyricLanguage.isVisible = true
                        }
                    }
                }
                launch { playbackModel.currentLyricLine.collectLatest { updateCurrentLine(it) } }
                launch { playbackModel.isPlaying.collectLatest { updatePlaying(it) } }
                launch { playbackModel.positionDs.collectLatest { updatePosition(it) } }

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
        applyAmbientBlur()
        if (isCoverExpanded) binding.expandedCover.bind(song)
    }

    /** 把封面氛围底雾化（namida/caress 的封面融底观感）。 API 31+ 用 RenderEffect 真模糊；低版本跳过——scrim 压暗层仍能把封面压成氛围底。 */
    private fun applyAmbientBlur() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        val radius = 48f * resources.displayMetrics.density
        binding.lyricAmbientCover.setRenderEffect(
            android.graphics.RenderEffect.createBlurEffect(
                radius,
                radius,
                android.graphics.Shader.TileMode.CLAMP,
            )
        )
    }

    private fun updateDuration(durationMs: Long) {
        if (durationMs > 0) {
            binding.fullscreenProgress.durationDs = durationMs.msToDs()
        }
    }

    private fun updateLyricVisibility() {
        val b = _binding ?: return
        b.fullscreenLyricsRecycler.isVisible = hasLyrics
        b.fullscreenLoading.isVisible = !hasLyrics && isLyricsLoading
        b.fullscreenEmpty.isVisible = !hasLyrics && !isLyricsLoading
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

    private fun updateCurrentLine(line: LyricLine?) {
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
        if (lastPlayingState != null && lastPlayingState != isPlaying) {
            binding.fullscreenPlayPause.scaleX = 0.90f
            binding.fullscreenPlayPause.scaleY = 0.90f
            org.oxycblt.auxio.ui.Spatial.FAST.scale(binding.fullscreenPlayPause, 1f)
        }
        lastPlayingState = isPlaying
        binding.fullscreenProgress.setWaveEnabled(isPlaying)
        if (isPlaying) {
            scheduleControlsFade()
        } else {
            // 暂停时常亮：用户此刻要看清控件。
            binding.root.removeCallbacks(fadeControlsRunnable)
            if (isControlsFaded) {
                isControlsFaded = false
                org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.fullscreenControls, 1f)
                org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.fullscreenHeader, 1f)
            }
        }
    }

    private fun updatePosition(positionDs: Long) {
        // 拖动期间 StyledSeekBar 自己挂起外部位置写入，这里无需再加 isUserSeeking 判断。
        binding.fullscreenProgress.positionDs = positionDs
    }

    companion object {
        const val TAG = "FullscreenLyricsDialog"

        /** 阅读锚线在视口高度的比例。放在中线偏上而不是正中：上方只需瞥见上一句的尾巴， 下方留给「马上要唱到的」两三行，视线不用在屏幕上下来回找。 */
        private const val READING_ANCHOR = 0.42f

        /** 展开/收起封面的最小滑动距离（px），小于它视为点按。 */
        private const val SWIPE_SLOP = 36f

        /** 控制条静止多久后淡化、淡化到多少。 */
        private const val CONTROLS_FADE_DELAY_MS = 2500L
        private const val CONTROLS_FADED_ALPHA = 0.12f
        private const val HEADER_FADED_ALPHA = 0.16f

        fun newInstance() = FullscreenLyricsDialog()
    }
}

/** 全屏沉浸歌词适配器 */
private class FullscreenLyricAdapter(private val onLyricClicked: (LyricLine) -> Unit) :
    ListAdapter<LyricLine, FullscreenLyricAdapter.ViewHolder>(DIFF_CALLBACK) {

    private var highlightedIndex: Int = -1

    /** 与 ViewHolder 共享同一个可变实例，主色切换时无需重建列表。 */
    private val lyricAccent = LyricAccent()

    fun setAccent(accent: Int, plateFill: Int) {
        if (lyricAccent.accent == accent && lyricAccent.plateFill == plateFill) return
        lyricAccent.accent = accent
        lyricAccent.plateFill = plateFill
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

    class LyricAccent(var accent: Int = 0, var plateFill: Int = 0)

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
            val color =
                if (!isHighlighted) variantColor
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

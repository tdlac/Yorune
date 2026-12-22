/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsManager.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * 管理系统级全局悬浮窗歌词 (Floating Lyrics)。 支持全屏自由拖动、记忆位置、穿透锁定防误触、外观样式（字号/不透明度/背景/颜色/单双行）实时预览 与实时 StateFlow
 * 同步。
 */
@Singleton
class FloatingLyricsManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val lyricRepository: LyricRepository,
    private val playbackSettings: PlaybackSettings,
    private val playbackStateManager: PlaybackStateManager,
) : PlaybackSettings.Listener, PlaybackStateManager.Listener {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var floatingView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var scope: CoroutineScope? = null
    private var lyricsJob: Job? = null

    // 样式对话框拖动期间的临时外观，取消或关闭时回落到落盘值
    private var previewStyle: FloatingLyricsStyle? = null

    /** 当前应当生效的样式：预览值优先于设置值。 */
    private val activeStyle: FloatingLyricsStyle
        get() = previewStyle ?: playbackSettings.floatingLyricsStyle

    private var lastPrimaryText: String? = null
    private var lastSecondaryText: String? = null
    private var scrollStartMs = 0L
    private var scrollEndMs: Long? = null
    private val scrollLyrics =
        object : Runnable {
            override fun run() {
                val view = floatingView ?: return
                val progression = playbackStateManager.progression
                val elapsedMs = progression.calculateElapsedPositionMs() - scrollStartMs
                val durationMs = scrollEndMs?.minus(scrollStartMs)
                val primaryOverflow =
                    scrollText(
                        view.findViewById(R.id.floating_lyric_primary),
                        elapsedMs,
                        durationMs,
                    )
                val secondaryOverflow =
                    scrollText(
                        view.findViewById(R.id.floating_lyric_secondary),
                        elapsedMs,
                        durationMs,
                    )
                if (progression.isPlaying && (primaryOverflow || secondaryOverflow)) {
                    view.postOnAnimation(this)
                }
            }
        }

    // 拖动参数缓存
    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false

    init {
        playbackSettings.registerListener(this)
    }

    /** 检查是否已授予悬浮窗权限。 */
    fun canDrawOverlays(): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /** 引导用户前往系统设置授予悬浮窗权限。 */
    fun requestOverlayPermission(activityContext: Context? = null) {
        val targetContext = activityContext ?: context
        try {
            val intent =
                Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                    .apply {
                        if (activityContext == null) {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
            targetContext.startActivity(intent)
            Toast.makeText(
                    targetContext,
                    R.string.msg_overlay_permission_required,
                    Toast.LENGTH_LONG,
                )
                .show()
        } catch (e: Exception) {
            L.e(e, "Failed to launch overlay permission settings")
        }
    }

    /** 绑定启动悬浮窗服务监听。 */
    fun attach() {
        if (scope == null) {
            scope = CoroutineScope(Dispatchers.Main + Job())
        }
        playbackStateManager.addListener(this)
        syncState()
    }

    /** 释放悬浮窗与协程资源。 */
    fun release() {
        playbackStateManager.removeListener(this)
        lyricsJob?.cancel()
        lyricsJob = null
        scope?.cancel()
        scope = null
        dismiss()
    }

    /** 切换悬浮歌词显示/隐藏状态。 */
    fun toggle(activityContext: Context? = null): Boolean {
        if (!canDrawOverlays()) {
            requestOverlayPermission(activityContext)
            return false
        }
        val targetState = !playbackSettings.floatingLyricsEnabled
        playbackSettings.floatingLyricsEnabled = targetState
        syncState()
        return targetState
    }

    /** 从 UI 触发的切换：如果已锁定则先解除锁定，否则切换显示状态。 */
    fun toggleFromUi(activityContext: Context? = null) {
        if (!canDrawOverlays()) {
            requestOverlayPermission(activityContext)
            return
        }
        if (playbackSettings.floatingLyricsEnabled && playbackSettings.floatingLyricsLocked) {
            setLocked(false)
            return
        }
        toggle(activityContext)
    }

    /** 当前是否处于锁定穿透状态，供设置界面回显。 */
    val isLocked: Boolean
        get() = playbackSettings.floatingLyricsLocked

    /** 设置穿透锁定状态。 */
    fun setLocked(locked: Boolean) {
        if (playbackSettings.floatingLyricsLocked == locked) return
        playbackSettings.floatingLyricsLocked = locked
        updateWindowTouchability()
        val msgRes =
            if (locked) R.string.msg_floating_lyrics_locked
            else R.string.msg_floating_lyrics_unlocked
        Toast.makeText(context, msgRes, Toast.LENGTH_SHORT).show()
    }

    /** 样式编辑期间的实时预览：只改视图，不写设置，关闭对话框后由 [clearStylePreview] 回落。 */
    fun previewStyle(style: FloatingLyricsStyle) {
        previewStyle = style
        applyStyle()
    }

    /** 结束实时预览，回到已保存的样式。 */
    fun clearStylePreview() {
        if (previewStyle == null) return
        previewStyle = null
        applyStyle()
    }

    /** 把悬浮窗放回水平居中、顶部 100dp 的默认停放点，并清掉记忆坐标。 */
    fun resetPosition() {
        playbackSettings.floatingLyricsX = -1
        playbackSettings.floatingLyricsY = -1

        val view = floatingView ?: return
        val params = windowParams ?: return
        val metrics = context.resources.displayMetrics

        params.x =
            if (view.width > 0) {
                (metrics.widthPixels - view.width) / 2
            } else {
                (metrics.widthPixels - (260 * metrics.density).toInt()) / 2
            }
        params.y = (100 * metrics.density).toInt()

        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            L.w(e, "Failed to reset floating window position")
        }
    }

    override fun onFloatingLyricsSettingsChanged() {
        syncState()
        applyStyle()
    }

    override fun onIndexMoved(index: Int, manual: Boolean) {
        updateLyricContent(
            lyricRepository.currentLyricLine.value,
            lyricRepository.nextLyricLine.value,
        )
    }

    override fun onProgressionChanged(progression: Progression) {
        if (scrollEndMs == null) {
            scrollStartMs = minOf(scrollStartMs, progression.calculateElapsedPositionMs())
        }
        restartScrolling()
    }

    override fun onSongUpdated(song: Song) {
        updateLyricContent(
            lyricRepository.currentLyricLine.value,
            lyricRepository.nextLyricLine.value,
        )
    }

    override fun onNewPlayback(
        parent: org.oxycblt.musikr.MusicParent?,
        queue: List<org.oxycblt.musikr.Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        updateLyricContent(
            lyricRepository.currentLyricLine.value,
            lyricRepository.nextLyricLine.value,
        )
    }

    private fun syncState() {
        if (playbackSettings.floatingLyricsEnabled && canDrawOverlays()) {
            show()
        } else {
            dismiss()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show() {
        if (floatingView != null) {
            updateWindowTouchability()
            return
        }

        try {
            val inflater = LayoutInflater.from(context)
            val view = inflater.inflate(R.layout.view_floating_lyrics, null)
            val params = createWindowParams()

            setupViews(view, params)
            windowManager.addView(view, params)

            floatingView = view
            windowParams = params

            startObservingLyrics()
            // 记忆坐标可能是上一次旋转前存的，等首帧量出真实尺寸后夹回屏内。
            view.post { enforceBounds() }
            L.d("Floating lyrics view attached successfully")
        } catch (e: Exception) {
            L.e(e, "Failed to add floating lyrics view to WindowManager")
        }
    }

    private fun dismiss() {
        lyricsJob?.cancel()
        lyricsJob = null
        lastPrimaryText = null
        lastSecondaryText = null
        scrollStartMs = 0L
        scrollEndMs = null

        floatingView?.let {
            it.removeCallbacks(scrollLyrics)
            try {
                windowManager.removeView(it)
                L.d("Floating lyrics view removed")
            } catch (e: Exception) {
                L.w(e, "Failed to remove floating lyrics view")
            }
        }
        floatingView = null
        windowParams = null
    }

    private fun createWindowParams(): WindowManager.LayoutParams {
        val windowType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            }

        var flags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        if (playbackSettings.floatingLyricsLocked) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        val displayMetrics = context.resources.displayMetrics
        val density = displayMetrics.density

        val savedX = playbackSettings.floatingLyricsX
        val savedY = playbackSettings.floatingLyricsY

        val defaultX = (displayMetrics.widthPixels - (260 * density).toInt()) / 2
        val defaultY = (100 * density).toInt()

        return WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                gravity = Gravity.TOP or Gravity.START
                x = if (savedX >= 0) savedX else defaultX
                y = if (savedY >= 0) savedY else defaultY
            }
    }

    private fun updateWindowTouchability() {
        val view = floatingView ?: return
        val params = windowParams ?: return

        var flags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        if (playbackSettings.floatingLyricsLocked) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            // 锁定状态下收起控制面板
            view.findViewById<View>(R.id.floating_controls)?.isVisible = false
        } else {
            // 解锁后主动恢复控制栏可见，避免用户必须盲点一次悬浮窗才能看到按钮
            view.findViewById<View>(R.id.floating_controls)?.isVisible = true
        }

        params.flags = flags
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            L.w(e, "Failed to update floating window layout params")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupViews(view: View, params: WindowManager.LayoutParams) {
        val root = view.findViewById<FloatingLyricsLayout>(R.id.floating_root) ?: return
        val controls = view.findViewById<View>(R.id.floating_controls)
        val lockBtn = view.findViewById<ImageView>(R.id.floating_btn_lock)
        val closeBtn = view.findViewById<ImageView>(R.id.floating_btn_close)

        updateContentWidth(view)

        val primaryView = view.findViewById<TextView>(R.id.floating_lyric_primary)
        val secondaryView = view.findViewById<TextView>(R.id.floating_lyric_secondary)

        primaryView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> restartScrolling() }
        secondaryView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> restartScrolling() }

        // 悬浮窗不属于任何 Activity 的窗口令牌，转屏/分屏只能自己刷新尺寸与坐标
        root.onScreenSizeChanged = {
            updateContentWidth(view)
            enforceBounds(view)
            restartScrolling()
        }

        applyStyle(view)

        // 拖动与点击展开控制栏
        root.setOnTouchListener { _, event ->
            if (playbackSettings.floatingLyricsLocked) {
                return@setOnTouchListener false
            }

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (hypot(dx.toDouble(), dy.toDouble()) > 10.0) {
                        isDragging = true
                        val metrics = context.resources.displayMetrics
                        val (clampedX, clampedY) =
                            floatingLyricClampPosition(
                                initialX + dx.toInt(),
                                initialY + dy.toInt(),
                                view.width,
                                view.height,
                                metrics.widthPixels,
                                metrics.heightPixels,
                                (32 * metrics.density).toInt(),
                            )
                        params.x = clampedX
                        params.y = clampedY
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (e: Exception) {
                            L.w(e, "Failed to drag floating window")
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        // 记忆松手停放坐标
                        playbackSettings.floatingLyricsX = params.x
                        playbackSettings.floatingLyricsY = params.y
                    } else {
                        // 未拖动，单击展开/收起控制栏
                        controls.isVisible = !controls.isVisible
                    }
                    true
                }
                else -> false
            }
        }

        lockBtn.setOnClickListener { setLocked(true) }

        closeBtn.setOnClickListener {
            playbackSettings.floatingLyricsEnabled = false
            dismiss()
        }
    }

    /** 长句宽度上限：屏幕宽度的 92%，扣掉内边距与控制按钮预留位，防止整句贴边撑满。 */
    private fun updateContentWidth(view: View) {
        val primaryView = view.findViewById<TextView>(R.id.floating_lyric_primary) ?: return
        val secondaryView = view.findViewById<TextView>(R.id.floating_lyric_secondary) ?: return
        val metrics = context.resources.displayMetrics
        val maxTabletPx = (560f * metrics.density).toInt()
        val maxAllowedRootWidth = minOf((metrics.widthPixels * 0.92f).toInt(), maxTabletPx)
        val reservedPaddingAndBtns = (88 * metrics.density).toInt()
        val maxContentWidth =
            (maxAllowedRootWidth - reservedPaddingAndBtns).coerceAtLeast(
                (metrics.widthPixels * 0.6f).toInt()
            )

        primaryView.maxWidth = maxContentWidth
        secondaryView.maxWidth = maxContentWidth
    }

    /** 把窗口夹回屏内，每个轴至少留出一截可见区域。丢进状态栏后面或拖出屏外是这个功能最难自救的 故障，所以首帧、旋转、改字号之后都过一遍。 */
    private fun enforceBounds(targetView: View? = floatingView) {
        val view = targetView ?: return
        val params = windowParams ?: return
        if (view.width == 0 || view.height == 0) return

        val metrics = context.resources.displayMetrics
        val minVisible = (32 * metrics.density).toInt()
        val (clampedX, clampedY) =
            floatingLyricClampPosition(
                params.x,
                params.y,
                view.width,
                view.height,
                metrics.widthPixels,
                metrics.heightPixels,
                minVisible,
            )
        if (clampedX == params.x && clampedY == params.y) return

        params.x = clampedX
        params.y = clampedY
        playbackSettings.floatingLyricsX = clampedX
        playbackSettings.floatingLyricsY = clampedY
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            L.w(e, "Failed to clamp floating window back into the screen")
        }
    }

    private fun applyStyle(targetView: View? = floatingView) {
        val view = targetView ?: return
        val primaryView = view.findViewById<TextView>(R.id.floating_lyric_primary) ?: return
        val secondaryView = view.findViewById<TextView>(R.id.floating_lyric_secondary) ?: return
        val params = windowParams
        val style = activeStyle

        primaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSizeSp)
        secondaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.secondaryFontSizeSp)
        primaryView.setTextColor(style.textColor)
        secondaryView.setTextColor(style.secondaryTextColor)
        primaryView.setShadowLayer(style.shadowRadius, 1.2f, 1.2f, style.shadowColor)
        secondaryView.setShadowLayer(
            style.secondaryShadowRadius,
            1.0f,
            1.0f,
            style.secondaryShadowColor,
        )
        applyBackground(view, style)
        // 刻意不给整个视图设 alpha：那会把字一起压淡。透明度只作用在文字与背景各自的 ARGB alpha 上。
        view.alpha = 1f

        // 单行/双行切换改变的是内容本身，走一次完整的内容刷新
        updateLyricContent(
            lyricRepository.currentLyricLine.value,
            lyricRepository.nextLyricLine.value,
        )
        restartScrolling()

        if (params != null && view.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(view, params)
            } catch (e: Exception) {
                L.w(e, "Failed to update view layout on style change")
            }
            view.post { enforceBounds() }
        }
    }

    private fun applyBackground(view: View, style: FloatingLyricsStyle) {
        val fill = style.backgroundColor
        if (fill == FloatingLyricsStyle.NO_BACKGROUND) {
            view.background = null
            return
        }

        val density = context.resources.displayMetrics.density
        view.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(fill)
                cornerRadius = 14f * density
                setStroke((0.8f * density).toInt().coerceAtLeast(1), style.backgroundStrokeColor)
            }
    }

    private fun startObservingLyrics() {
        lyricsJob?.cancel()
        val currentScope = scope ?: CoroutineScope(Dispatchers.Main + Job()).also { scope = it }

        lyricsJob =
            currentScope.launch {
                combine(lyricRepository.currentLyricLine, lyricRepository.nextLyricLine) {
                        current,
                        next ->
                        Pair(current, next)
                    }
                    .collect { (current, next) -> updateLyricContent(current, next) }
            }
    }

    private fun updateLyricContent(current: LyricLine?, next: LyricLine?) {
        val view = floatingView ?: return
        val primaryView = view.findViewById<TextView>(R.id.floating_lyric_primary) ?: return
        val secondaryView = view.findViewById<TextView>(R.id.floating_lyric_secondary) ?: return

        val currentSong = playbackStateManager.currentSong
        val dualLine = activeStyle.dualLine

        val primaryText: String
        val secondaryText: String?

        if (current != null && current.text.isNotBlank()) {
            primaryText = current.text.trim()
            val translationText =
                current.translation?.trim()?.replace('\n', ' ')?.ifBlank { null }
            secondaryText =
                if (dualLine) {
                    translationText ?: next?.text?.trim()?.ifBlank { null }
                } else {
                    null
                }
        } else if (currentSong != null) {
            primaryText = currentSong.name.resolve(context)
            secondaryText = if (dualLine) currentSong.artists.resolveNames(context) else null
        } else {
            primaryText = context.getString(R.string.lbl_no_lyrics)
            secondaryText = null
        }

        // 相同文字也可能是不同时间戳的重复句，滚动区间必须先更新。
        if (current != null && current.text.isNotBlank()) {
            scrollStartMs = current.timeMs
            scrollEndMs = next?.timeMs ?: currentSong?.durationMs
        } else {
            if (primaryText != lastPrimaryText || secondaryText != lastSecondaryText) {
                scrollStartMs = playbackStateManager.progression.calculateElapsedPositionMs()
            }
            scrollEndMs = null
        }

        if (primaryText != lastPrimaryText || secondaryText != lastSecondaryText) {
            lastPrimaryText = primaryText
            lastSecondaryText = secondaryText
            primaryView.text = primaryText
            secondaryView.text = secondaryText
            secondaryView.isVisible = !secondaryText.isNullOrBlank()
        }
        restartScrolling()
    }

    private fun restartScrolling() {
        val view = floatingView ?: return
        view.removeCallbacks(scrollLyrics)
        view.post(scrollLyrics)
    }

    private fun scrollText(textView: TextView, elapsedMs: Long, durationMs: Long?): Boolean {
        if (!textView.isVisible) return false
        val layout = textView.layout ?: return false
        val viewport = textView.width - textView.compoundPaddingLeft - textView.compoundPaddingRight
        if (viewport <= 0 || layout.lineCount == 0) return false
        val left = floor(layout.getLineLeft(0)).toInt()
        val right = ceil(layout.getLineRight(0)).toInt()
        val overflow = (right - left - viewport).coerceAtLeast(0)
        val offset =
            floatingLyricScrollOffset(
                overflow,
                elapsedMs,
                durationMs,
                24f * context.resources.displayMetrics.density,
            )
        val x =
            if (layout.getParagraphDirection(0) < 0) right - viewport - offset else left + offset
        textView.scrollTo(x, 0)
        return offset < overflow
    }
}

internal fun floatingLyricScrollOffset(
    overflowPx: Int,
    elapsedMs: Long,
    durationMs: Long?,
    pixelsPerSecond: Float,
): Int {
    if (overflowPx <= 0) return 0
    val offset =
        if (durationMs != null && durationMs > 0) {
            val holdMs = minOf(1000L, durationMs / 5)
            val progress =
                ((elapsedMs - holdMs).toDouble() / (durationMs - 2 * holdMs)).coerceIn(0.0, 1.0)
            overflowPx * progress
        } else {
            (elapsedMs - 1000L).coerceAtLeast(0L) / 1000.0 * pixelsPerSecond
        }
    return offset.coerceIn(0.0, overflowPx.toDouble()).roundToInt()
}

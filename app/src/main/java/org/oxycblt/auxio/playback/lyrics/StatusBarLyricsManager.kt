/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatusBarLyricsManager.kt is part of Auxio.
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
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.privacy.PrivacyStore
import timber.log.Timber as L

/**
 * 真正的状态栏歌词（顶层穿透悬浮窗实现）。
 *
 * 支持横竖屏独立位置记忆、自动跟随系统深浅色文字、VTT/SRT `endTimeMs` 精准自适应滚速、
 * 中途 Seek/恢复按进度续滚，以及播放倍速实时联动。
 */
@Singleton
class StatusBarLyricsManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val lyricRepository: LyricRepository,
    private val settings: StatusBarLyricsSettings,
    private val playbackSettings: PlaybackSettings,
    private val playbackStateManager: PlaybackStateManager,
    private val privacyStore: PrivacyStore,
) : PlaybackStateManager.Listener, PlaybackSettings.Listener {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val keyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private var containerView: FrameLayout? = null
    private var lyricTextView: StatusBarMarqueeTextView? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var scope: CoroutineScope? = null
    private var lyricsJob: Job? = null
    private var privacyJob: Job? = null
    private var lockReceiverRegistered = false
    private var configCallbackRegistered = false
    private var attached = false

    private val lockStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                syncVisibilityAndStyle()
            }
        }

    private val configCallbacks =
        object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                syncVisibilityAndStyle()
            }

            override fun onLowMemory() = Unit
        }

    private var previewStyle: StatusBarLyricsStyle? = null
    private var isPreviewing = false
    private var lastDisplayedText: String = ""
    private var lastDisplayedDurationMs: Long? = null
    private var lastLineTimeMs: Long? = null
    private var lastNextLineTimeMs: Long? = null

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("auxio_statusbar_")) {
                syncVisibilityAndStyle()
            }
        }

    private val activeStyle: StatusBarLyricsStyle
        get() = previewStyle ?: settings.style

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun requestOverlayPermission(activityContext: Context? = null) {
        val target = activityContext ?: context
        try {
            val intent =
                Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                    .apply {
                        if (activityContext == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
            target.startActivity(intent)
            Toast.makeText(target, R.string.msg_overlay_permission_required, Toast.LENGTH_LONG)
                .show()
        } catch (e: Exception) {
            L.e(e, "Failed to request overlay permission for status bar lyrics")
        }
    }

    fun attach() {
        if (attached) {
            syncVisibilityAndStyle()
            return
        }
        attached = true
        if (scope == null) {
            scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        }
        settings.registerListener(prefListener)
        playbackSettings.registerListener(this)
        playbackStateManager.addListener(this)
        registerLockStateReceiver()
        registerConfigCallbacks()
        startObservingPrivacy()
        syncVisibilityAndStyle()
    }

    fun release() {
        attached = false
        settings.unregisterListener(prefListener)
        playbackSettings.unregisterListener(this)
        playbackStateManager.removeListener(this)
        unregisterLockStateReceiver()
        unregisterConfigCallbacks()
        privacyJob?.cancel()
        privacyJob = null
        lyricsJob?.cancel()
        lyricsJob = null
        scope?.cancel()
        scope = null
        dismissOverlay()
    }

    private fun registerLockStateReceiver() {
        if (lockReceiverRegistered) return
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
        runCatching {
                ContextCompat.registerReceiver(
                    context,
                    lockStateReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                lockReceiverRegistered = true
            }
            .onFailure { L.w(it, "Failed to register lockscreen state receiver") }
    }

    private fun unregisterLockStateReceiver() {
        if (!lockReceiverRegistered) return
        lockReceiverRegistered = false
        runCatching { context.unregisterReceiver(lockStateReceiver) }
    }

    private fun registerConfigCallbacks() {
        if (configCallbackRegistered) return
        runCatching {
                context.registerComponentCallbacks(configCallbacks)
                configCallbackRegistered = true
            }
            .onFailure { L.w(it, "Failed to register configuration callbacks") }
    }

    private fun unregisterConfigCallbacks() {
        if (!configCallbackRegistered) return
        configCallbackRegistered = false
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
    }

    private fun startObservingPrivacy() {
        if (privacyJob?.isActive == true) return
        val s = scope ?: CoroutineScope(Dispatchers.Main.immediate + Job()).also { scope = it }
        privacyJob =
            s.launch {
                privacyStore.lockscreenPrivacy.collect { syncVisibilityAndStyle() }
            }
    }

    private fun isBlockedByLockscreenPrivacy(): Boolean =
        !isPreviewing &&
            privacyStore.lockscreenPrivacy.value &&
            (keyguardManager?.isKeyguardLocked == true)

    fun previewStyle(style: StatusBarLyricsStyle) {
        previewStyle = style
        isPreviewing = true
        syncVisibilityAndStyle()
    }

    fun clearStylePreview() {
        if (!isPreviewing && previewStyle == null) return
        previewStyle = null
        isPreviewing = false
        syncVisibilityAndStyle()
    }

    override fun onProgressionChanged(progression: Progression) {
        syncVisibilityAndStyle(recalculateDuration = true)
    }

    override fun onPlaybackSpeedChanged() {
        syncVisibilityAndStyle(recalculateDuration = true)
    }

    fun syncVisibilityAndStyle(recalculateDuration: Boolean = false) {
        val shouldShow =
            canDrawOverlays() &&
                !isBlockedByLockscreenPrivacy() &&
                (isPreviewing || (settings.enabled && playbackStateManager.progression.isPlaying))
        if (!shouldShow) {
            lyricsJob?.cancel()
            lyricsJob = null
            dismissOverlay()
            return
        }

        ensureOverlayCreated()
        applyStyleToOverlay()
        startObservingLyrics()
        updateDisplayedText(
            lyricRepository.currentLyricLine.value,
            lyricRepository.nextLyricLine.value,
            recalculateDuration = recalculateDuration,
        )
    }

    private fun startObservingLyrics() {
        if (lyricsJob?.isActive == true) return
        val s = scope ?: CoroutineScope(Dispatchers.Main.immediate + Job()).also { scope = it }
        lyricsJob =
            s.launch {
                combine(lyricRepository.currentLyricLine, lyricRepository.nextLyricLine) { cur, next ->
                        cur to next
                    }
                    .collect { (line, nextLine) ->
                        updateDisplayedText(line, nextLine)
                    }
            }
    }

    /**
     * 估算当前句的真实墙钟展示时长（毫秒）与中途切入时的起始滚动进度（0f..0.92f）。
     *
     * 优先采纳 VTT/SRT 字幕自带的 `endTimeMs`，避免台词念完后长时间静音把滚速拉慢；
     * 若用户中途拖动进度条或暂停后恢复，则按已播比例直接从对应位置平滑续滚至句尾。
     */
    private fun estimateLineTiming(line: LyricLine?, nextLine: LyricLine?): Pair<Long?, Float> {
        if (line == null) {
            return (if (isPreviewing) PREVIEW_ADAPTIVE_DURATION_MS else null) to 0f
        }
        val playbackSpeed = playbackSettings.playbackSpeed.coerceIn(0.5f, 3.0f)
        val elapsedMs = playbackStateManager.progression.calculateElapsedPositionMs()

        val nextStartMs = nextLine?.timeMs?.takeIf { it > line.timeMs }
        val explicitEndMs = line.endTimeMs?.takeIf { it > line.timeMs }
        val songDurationMs = playbackStateManager.currentSong?.durationMs

        val effectiveEndMs =
            when {
                explicitEndMs != null && nextStartMs != null -> minOf(explicitEndMs, nextStartMs)
                explicitEndMs != null -> explicitEndMs
                nextStartMs != null -> nextStartMs
                songDurationMs != null && songDurationMs > line.timeMs ->
                    minOf(songDurationMs, line.timeMs + 8_000L)
                else -> null
            } ?: return null to 0f

        val fullMediaMs = (effectiveEndMs - line.timeMs).coerceAtLeast(900L)
        val fullWallMs = (fullMediaMs / playbackSpeed).toLong().coerceAtLeast(900L)

        // 中途 Seek 或暂停后恢复：若当前播放点已落入本句中后段，按进度比例续滚而非重头飞闪
        val progress =
            if (elapsedMs > line.timeMs + 350L && fullMediaMs > 1_200L) {
                ((elapsedMs - line.timeMs).toFloat() / fullMediaMs.toFloat()).coerceIn(0f, 0.92f)
            } else {
                0f
            }
        return fullWallMs to progress
    }

    private fun updateDisplayedText(
        line: LyricLine?,
        nextLine: LyricLine?,
        recalculateDuration: Boolean = false,
    ) {
        val tv = lyricTextView ?: return
        val container = containerView ?: return
        val style = activeStyle

        val rawLine =
            line?.translation?.trim()?.takeIf { it.isNotEmpty() }
                ?: line?.text?.trim().orEmpty()
        val text =
            when {
                rawLine.isNotEmpty() -> rawLine.replace('\n', ' ')
                isPreviewing -> PREVIEW_LYRIC_TEXT
                else -> ""
            }

        if (text.isEmpty()) {
            tv.stopScrolling()
            container.visibility = View.INVISIBLE
            lastDisplayedText = ""
            lastDisplayedDurationMs = null
            lastLineTimeMs = null
            lastNextLineTimeMs = null
            return
        }

        val activeLine = if (rawLine.isNotEmpty()) line else null
        val activeLineTimeMs = activeLine?.timeMs
        val activeNextTimeMs = if (rawLine.isNotEmpty()) nextLine?.timeMs else null
        val shouldLoopPreview = rawLine.isEmpty() && isPreviewing
        container.visibility = View.VISIBLE
        if (text != lastDisplayedText) {
            val (durationMs, initialProgress) = estimateLineTiming(activeLine, nextLine)
            lastDisplayedText = text
            lastDisplayedDurationMs = durationMs
            lastLineTimeMs = activeLineTimeMs
            lastNextLineTimeMs = activeNextTimeMs
            tv.animate().cancel()
            tv.alpha = 0.25f
            tv.setLyricContent(
                newText = text,
                durationMs = durationMs,
                adaptive = style.adaptiveSpeed,
                speedPercent = style.scrollSpeedPercent,
                loopOnEnd = shouldLoopPreview,
                initialProgress = initialProgress,
                forceRestart = true,
            )
            tv.animate().alpha(1f).setDuration(180L).start()
        } else if (
            recalculateDuration ||
                activeLineTimeMs != lastLineTimeMs ||
                activeNextTimeMs != lastNextLineTimeMs
        ) {
            val (durationMs, initialProgress) = estimateLineTiming(activeLine, nextLine)
            lastLineTimeMs = activeLineTimeMs
            lastNextLineTimeMs = activeNextTimeMs
            if (recalculateDuration || durationMs != lastDisplayedDurationMs) {
                lastDisplayedDurationMs = durationMs
                tv.setLyricContent(
                    newText = text,
                    durationMs = durationMs,
                    adaptive = style.adaptiveSpeed,
                    speedPercent = style.scrollSpeedPercent,
                    loopOnEnd = shouldLoopPreview,
                    initialProgress = initialProgress,
                    forceRestart = recalculateDuration,
                )
            }
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun ensureOverlayCreated() {
        if (containerView != null) return

        val tv = StatusBarMarqueeTextView(context)

        val root =
            FrameLayout(context).apply {
                addView(
                    tv,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }

        val params = buildLayoutParams(activeStyle)
        try {
            windowManager.addView(root, params)
            containerView = root
            lyricTextView = tv
            windowParams = params
        } catch (e: Exception) {
            L.w(e, "Failed to attach status bar lyrics overlay")
        }
    }

    private fun isCurrentLandscape(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching { windowManager.currentWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() > bounds.height()
            }
        }
        return StatusBarLyricsStyle.isLandscape(context)
    }

    private fun applyStyleToOverlay() {
        val root = containerView ?: return
        val tv = lyricTextView ?: return
        val style = activeStyle
        val isLandscape = isCurrentLandscape()
        val layout = style.layoutFor(isLandscape)
        val resolvedTextColor = style.resolveTextColor(StatusBarLyricsStyle.isNightMode(context))
        val density = context.resources.displayMetrics.density

        tv.setTextSizeSp(style.fontSizeSp.toFloat())
        tv.setTextColor(resolvedTextColor)
        tv.setAlignmentGravity(
            when (layout.position) {
                StatusBarLyricPosition.CENTER -> Gravity.CENTER
                StatusBarLyricPosition.RIGHT -> Gravity.CENTER_VERTICAL or Gravity.END
                StatusBarLyricPosition.LEFT -> Gravity.CENTER_VERTICAL or Gravity.START
            }
        )

        // 深色字体配淡白影，浅色字体配柔和暗影，保证任意壁纸/应用顶栏清晰可读
        val isDarkText = ColorUtils.calculateLuminance(resolvedTextColor) < 0.35
        val shadowColor = if (isDarkText) Color.argb(160, 255, 255, 255) else Color.argb(190, 0, 0, 0)
        tv.setShadow(2.2f * density, 0f, 0.8f * density, shadowColor)
        tv.setHorizontalInsetDp(if (style.showBackground || isPreviewing) 10f else 4f)
        tv.updateSpeedConfig(style.adaptiveSpeed, style.scrollSpeedPercent)

        root.background =
            when {
                style.showBackground ->
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 999f * density
                        setColor(Color.argb(155, 18, 18, 22))
                    }
                isPreviewing ->
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 999f * density
                        setColor(Color.argb(90, 18, 18, 22))
                        setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(180, 255, 255, 255))
                    }
                else -> null
            }

        val updated = buildLayoutParams(style)
        windowParams = updated
        runCatching { windowManager.updateViewLayout(root, updated) }
    }

    @SuppressLint("RtlHardcoded")
    private fun buildLayoutParams(style: StatusBarLyricsStyle): WindowManager.LayoutParams {
        val density = context.resources.displayMetrics.density
        val isLandscape = isCurrentLandscape()
        val layout = style.layoutFor(isLandscape)
        val widthPx = (layout.widthDp * density).toInt().coerceAtLeast((60 * density).toInt())
        val statusBarHeight = getStatusBarHeightPx()
        val heightPx = statusBarHeight.coerceIn((24 * density).toInt(), (44 * density).toInt())

        val flags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        @Suppress("DEPRECATION")
        val windowType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            }

        val params =
            WindowManager.LayoutParams(
                widthPx,
                heightPx,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT,
            )

        params.gravity =
            when (layout.position) {
                StatusBarLyricPosition.LEFT -> Gravity.TOP or Gravity.START
                StatusBarLyricPosition.CENTER -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                StatusBarLyricPosition.RIGHT -> Gravity.TOP or Gravity.END
            }
        params.x = (layout.offsetXdp * density).toInt()
        params.y = (layout.offsetYdp * density).toInt()
        params.alpha = (style.alphaPercent / 100f).coerceIn(0.4f, 1.0f)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
        }
        return params
    }

    private fun getStatusBarHeightPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val top =
                runCatching {
                        windowManager.currentWindowMetrics.windowInsets
                            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                            .top
                    }
                    .getOrDefault(0)
            if (top > 0) return top
        }
        return getLegacyStatusBarHeightPx()
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun getLegacyStatusBarHeightPx(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) {
            val h = context.resources.getDimensionPixelSize(resId)
            if (h > 0) return h
        }
        return (30 * context.resources.displayMetrics.density).toInt()
    }

    private fun dismissOverlay() {
        val view = containerView ?: return
        lyricTextView?.stopScrolling()
        containerView = null
        lyricTextView = null
        windowParams = null
        lastDisplayedText = ""
        lastDisplayedDurationMs = null
        lastLineTimeMs = null
        lastNextLineTimeMs = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    companion object {
        private const val PREVIEW_LYRIC_TEXT =
            "状态栏歌词实时预览 · 滚动速度会贴合每句歌词时长自适应调整 · Yorune"
        private const val PREVIEW_ADAPTIVE_DURATION_MS = 4_200L
    }
}

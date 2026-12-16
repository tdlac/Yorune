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
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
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
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.privacy.PrivacyStore
import timber.log.Timber as L

/**
 * 真正的状态栏歌词（仿网易云音乐状态栏歌词实现）。
 *
 * 基于系统级顶层穿透悬浮窗（`TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE |
 * FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS` + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`），
 * 无需 Root/Xposed 或厂商白名单，在 HyperOS/MIUI、ColorOS、OriginOS、原生 Android 上均可稳定贴合状态栏实时滚动显示，
 * 且触摸完全穿透，不阻挡下拉通知栏与状态栏交互。
 */
@Singleton
class StatusBarLyricsManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val lyricRepository: LyricRepository,
    private val settings: StatusBarLyricsSettings,
    private val playbackStateManager: PlaybackStateManager,
    private val privacyStore: PrivacyStore,
) : PlaybackStateManager.Listener {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val keyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private var containerView: FrameLayout? = null
    private var lyricTextView: TextView? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var scope: CoroutineScope? = null
    private var lyricsJob: Job? = null
    private var privacyJob: Job? = null
    private var lockReceiverRegistered = false
    private var attached = false

    private val lockStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                syncVisibilityAndStyle()
            }
        }

    private var previewStyle: StatusBarLyricsStyle? = null
    private var isPreviewing = false
    private var lastDisplayedText: String = ""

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
        playbackStateManager.addListener(this)
        registerLockStateReceiver()
        startObservingPrivacy()
        syncVisibilityAndStyle()
    }

    fun release() {
        attached = false
        settings.unregisterListener(prefListener)
        playbackStateManager.removeListener(this)
        unregisterLockStateReceiver()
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
        syncVisibilityAndStyle()
    }

    fun syncVisibilityAndStyle() {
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
        updateDisplayedText(lyricRepository.currentLyricLine.value)
    }

    private fun startObservingLyrics() {
        if (lyricsJob?.isActive == true) return
        val s = scope ?: CoroutineScope(Dispatchers.Main.immediate + Job()).also { scope = it }
        lyricsJob =
            s.launch {
                lyricRepository.currentLyricLine.collect { line ->
                    updateDisplayedText(line)
                }
            }
    }

    private fun updateDisplayedText(line: LyricLine?) {
        val tv = lyricTextView ?: return
        val container = containerView ?: return

        val rawLine =
            line?.translation?.trim()?.takeIf { it.isNotEmpty() }
                ?: line?.text?.trim().orEmpty()
        val text =
            when {
                rawLine.isNotEmpty() -> rawLine.replace('\n', ' ')
                isPreviewing -> "状态栏歌词实时预览 · Yorune"
                else -> ""
            }

        if (text.isEmpty()) {
            container.visibility = View.INVISIBLE
            lastDisplayedText = ""
            return
        }

        container.visibility = View.VISIBLE
        if (text != lastDisplayedText) {
            lastDisplayedText = text
            tv.animate().cancel()
            tv.alpha = 0.25f
            tv.text = text
            tv.isSelected = false
            tv.isSelected = true
            tv.animate().alpha(1f).setDuration(180L).start()
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun ensureOverlayCreated() {
        if (containerView != null) return

        val density = context.resources.displayMetrics.density
        val tv =
            TextView(context).apply {
                isSingleLine = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSelected = true
                isFocusable = false
                isFocusableInTouchMode = false
                isHorizontalFadingEdgeEnabled = true
                setFadingEdgeLength((10f * density).toInt())
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                setPadding((4f * density).toInt(), 0, (4f * density).toInt(), 0)
            }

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

    private fun applyStyleToOverlay() {
        val root = containerView ?: return
        val tv = lyricTextView ?: return
        val style = activeStyle
        val density = context.resources.displayMetrics.density

        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSizeSp.toFloat())
        tv.setTextColor(style.textColor)
        tv.gravity =
            when (style.position) {
                StatusBarLyricPosition.CENTER -> Gravity.CENTER
                StatusBarLyricPosition.RIGHT -> Gravity.CENTER_VERTICAL or Gravity.END
                StatusBarLyricPosition.LEFT -> Gravity.CENTER_VERTICAL or Gravity.START
            }

        // 深色字体配淡白影，浅色字体配柔和暗影，保证任意壁纸/应用顶栏清晰可读
        val isDarkText = ColorUtils.calculateLuminance(style.textColor) < 0.35
        val shadowColor = if (isDarkText) Color.argb(140, 255, 255, 255) else Color.argb(180, 0, 0, 0)
        tv.setShadowLayer(2.2f * density, 0f, 0.8f * density, shadowColor)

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
        val widthPx = (style.widthDp * density).toInt().coerceAtLeast((60 * density).toInt())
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
            when (style.position) {
                StatusBarLyricPosition.LEFT -> Gravity.TOP or Gravity.START
                StatusBarLyricPosition.CENTER -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                StatusBarLyricPosition.RIGHT -> Gravity.TOP or Gravity.END
            }
        params.x = (style.offsetXdp * density).toInt()
        params.y = (style.offsetYdp * density).toInt()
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
        containerView = null
        lyricTextView = null
        windowParams = null
        lastDisplayedText = ""
        runCatching { windowManager.removeViewImmediate(view) }
    }
}

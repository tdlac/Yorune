/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricCallModeController.kt is part of Auxio.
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

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ViewLyricCallOverlayBinding
import org.oxycblt.auxio.detail.albumCharacterNames
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.auxio.playback.formatDurationSecs
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.LyricQuoteStore
import org.oxycblt.auxio.playback.lyrics.SavedLyricQuote
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Song

/**
 * 沉浸通话态（方案 C：面对面视频 ↔ 深夜语音双态 + 底部三键磨砂胶囊 + 更多托盘）控制器。
 */
class LyricCallModeController(
    private val context: Context,
    private val binding: ViewLyricCallOverlayBinding,
    private val frameImageView: FrameMatrixImageView,
    private val scope: CoroutineScope,
    private val imageLoader: ImageLoader,
    private val quoteStore: LyricQuoteStore,
    private val bookmarkStore: BookmarkStore,
    private val onTogglePlayPause: () -> Unit,
    private val onHangup: () -> Unit,
    private val onOpenFramePicker: () -> Unit,
    private val onOpenSleepTimer: () -> Unit,
    private val onVoiceModeChanged: (Boolean) -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val topBarBaseTop = binding.callTopBar.paddingTop
    private val topBarBaseStart = binding.callTopBar.paddingStart
    private val topBarBaseEnd = binding.callTopBar.paddingEnd
    private val dockBaseBottom =
        (binding.callDockBar.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0

    private var active = false
    private var voiceMode = false
    private var isPlaying = false
    private var accentColor = Color.rgb(158, 203, 176)
    private var currentSong: Song? = null
    private var currentLine: LyricLine? = null
    private var currentPositionMs = 0L
    private var currentFocus = LyricFrameFocus()
    private var currentSpeaker = ""
    private var isMoreTrayOpen = false

    private var haloAnim1: AnimatorSet? = null
    private var haloAnim2: AnimatorSet? = null
    private var breathAnim: AnimatorSet? = null

    private val silenceFadeRunnable = Runnable {
        if (active && isPlaying) {
            binding.callSubtitleText.animate().alpha(0f).setDuration(420L).start()
            binding.callEqView.setActive(false)
        }
    }
    private val hideToastRunnable = Runnable {
        binding.callToast
            .animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction { binding.callToast.isVisible = false }
            .start()
    }

    init {
        setupVisualDrawables()
        setupListeners()
    }

    private fun setupVisualDrawables() {
        val glassBg = Color.argb(156, 20, 23, 27)
        val glassStroke = Color.argb(38, 255, 255, 255)
        val softCircle = Color.argb(34, 255, 255, 255)

        binding.callDockBar.background = pillDrawable(glassBg, glassStroke, 34f * density)
        binding.callMoreTray.background = pillDrawable(Color.argb(200, 20, 23, 27), glassStroke, 24f * density)
        binding.btnCallModeSwitch.background = pillDrawable(Color.argb(132, 16, 19, 22), glassStroke, 999f)
        binding.callHoldBadge.background = pillDrawable(Color.argb(165, 16, 19, 22), glassStroke, 999f)
        binding.callToast.background = pillDrawable(Color.argb(210, 16, 19, 23), glassStroke, 999f)

        binding.callQuoteLikeIcon.background = circleDrawable(softCircle)
        binding.callMoreIcon.background = circleDrawable(softCircle)
        binding.callBookmarkIcon.background = circleDrawable(softCircle)
        binding.callSnapshotIcon.background = circleDrawable(softCircle)
        binding.callTimerIcon.background = circleDrawable(softCircle)

        // 唯一红色磨砂挂断键：取语义 colorError（appcompat attr，遵守规则 3.1 与坑 #17）
        val errorColor =
            context.getAttrColorCompat(androidx.appcompat.R.attr.colorError).defaultColor
        binding.callHangupIcon.background =
            circleDrawable(ColorUtils.setAlphaComponent(errorColor, 222))

        binding.callLiveDot.background = circleDrawable(Color.rgb(110, 231, 168))
        updateHaloDrawables()
    }

    private fun setupListeners() {
        // 单击空白处：若更多托盘开着先收起；否则切换通话保持（暂停/继续）
        binding.callTouchArea.setOnClickListener {
            if (isMoreTrayOpen) {
                setMoreTrayOpen(false)
            } else {
                onTogglePlayPause()
            }
        }

        binding.btnCallModeSwitch.setOnClickListener {
            setMoreTrayOpen(false)
            val next = !voiceMode
            setVoiceMode(next)
            onVoiceModeChanged(next)
            showToast(
                context.getString(
                    if (next) R.string.lbl_call_switch_to_voice else R.string.lbl_call_switch_to_video
                )
            )
        }

        binding.btnCallFrameSettings.setOnClickListener {
            setMoreTrayOpen(false)
            onOpenFramePicker()
        }

        // 左：收藏当前台词（独立于场景书签）
        binding.btnCallQuoteLike.setOnClickListener {
            setMoreTrayOpen(false)
            toggleCurrentQuote()
        }

        // 中：挂断（退出沉浸页、音频继续播放）
        binding.btnCallHangup.setOnClickListener {
            setMoreTrayOpen(false)
            onHangup()
        }

        // 右：展开/收起更多托盘（书签 / 剧照 / 定时）
        binding.btnCallMore.setOnClickListener {
            setMoreTrayOpen(!isMoreTrayOpen)
        }

        binding.btnCallBookmark.setOnClickListener {
            setMoreTrayOpen(false)
            addCurrentBookmark()
        }

        binding.btnCallSnapshot.setOnClickListener {
            setMoreTrayOpen(false)
            captureSnapshot()
        }

        binding.btnCallTimer.setOnClickListener {
            setMoreTrayOpen(false)
            onOpenSleepTimer()
        }
    }

    fun applyInsets(topSafe: Int, navBottom: Int, sideLeft: Int, sideRight: Int) {
        binding.callTopBar.updatePadding(
            left = topBarBaseStart + sideLeft,
            top = topBarBaseTop + topSafe,
            right = topBarBaseEnd + sideRight,
        )
        binding.callDockBar.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = dockBaseBottom + navBottom
        }
    }

    fun setActive(enabled: Boolean, voice: Boolean, focus: LyricFrameFocus) {
        active = enabled
        currentFocus = focus
        binding.callOverlayRoot.isVisible = enabled
        if (!enabled) {
            setMoreTrayOpen(false)
            stopAllAnimations()
            clearFrameBlur()
            frameImageView.scaleX = 1f
            frameImageView.scaleY = 1f
            return
        }
        setVoiceMode(voice)
        updatePlayingVisuals()
        syncQuoteLikeVisual()
    }

    fun setVoiceMode(voice: Boolean) {
        voiceMode = voice
        if (!active) return
        binding.callVoiceCenter.isVisible = voice
        binding.callVideoName.isVisible = !voice
        binding.callModeSwitchIcon.setImageResource(
            if (voice) R.drawable.ic_videocam_24 else R.drawable.ic_mic_24
        )
        binding.callModeSwitchLabel.setText(
            if (voice) R.string.lbl_call_switch_to_video else R.string.lbl_call_switch_to_voice
        )
        updateFrameBackdropEffect()
        updatePlayingVisuals()
    }

    fun setAccentColor(color: Int) {
        accentColor = color
        binding.callEqView.setBarColor(color)
        updateHaloDrawables()
    }

    fun bindSong(song: Song) {
        currentSong = song
        currentSpeaker = resolveSpeakerName(song)
        binding.callVideoName.text = currentSpeaker
        binding.callVoiceName.text = currentSpeaker

        // 语音态圆形头像：加载当前曲封面
        val coverData: Any = song.cover ?: song
        val req =
            ImageRequest.Builder(context)
                .data(coverData)
                .size(256, 256)
                .target(
                    onSuccess = { img ->
                        binding.callVoiceAvatar.setImageDrawable(img.asDrawable(context.resources))
                    },
                    onError = {
                        binding.callVoiceAvatar.setImageResource(R.drawable.ic_image_24)
                    },
                )
                .build()
        imageLoader.enqueue(req)
        syncQuoteLikeVisual()
    }

    fun updatePlaying(playing: Boolean) {
        isPlaying = playing
        if (!active) return
        updatePlayingVisuals()
    }

    fun updatePositionMs(positionMs: Long) {
        currentPositionMs = positionMs.coerceAtLeast(0L)
        if (!active) return
        binding.callTimer.text = (currentPositionMs / 1000L).formatDurationSecs(true)
    }

    /** 一句一现 + 长空白期淡出 */
    fun updateCurrentLine(line: LyricLine?, nextLineTimeMs: Long?) {
        currentLine = line
        binding.callOverlayRoot.removeCallbacks(silenceFadeRunnable)
        if (!active) return

        val text = line?.text?.trim().orEmpty()
        if (text.isEmpty()) {
            binding.callSubtitleText.animate().alpha(0f).setDuration(260L).start()
            syncQuoteLikeVisual()
            return
        }
        val prev = binding.callSubtitleText.text?.toString().orEmpty()
        if (prev != text) {
            binding.callSubtitleText
                .animate()
                .alpha(0f)
                .setDuration(150L)
                .withEndAction {
                    binding.callSubtitleText.text = text
                    if (isPlaying) {
                        binding.callSubtitleText.animate().alpha(1f).setDuration(260L).start()
                    }
                }
                .start()
        } else if (isPlaying) {
            binding.callSubtitleText.animate().alpha(1f).setDuration(220L).start()
        }

        if (isPlaying) {
            binding.callEqView.setActive(true)
            // 若距下一句间隔超过 4.5 秒（或已到末句），停留 3.5 秒后自动淡出留白对视
            val gapMs = if (nextLineTimeMs != null && line != null) nextLineTimeMs - line.timeMs else Long.MAX_VALUE
            if (gapMs > 4500L) {
                binding.callOverlayRoot.postDelayed(silenceFadeRunnable, 3500L)
            }
        }
        syncQuoteLikeVisual()
    }

    fun updateSleepTimerActive(enabled: Boolean) {
        binding.callTimerIcon.imageTintList =
            ColorStateList.valueOf(if (enabled) accentColor else Color.WHITE)
    }

    fun release() {
        stopAllAnimations()
        binding.callOverlayRoot.removeCallbacks(silenceFadeRunnable)
        binding.callOverlayRoot.removeCallbacks(hideToastRunnable)
        clearFrameBlur()
    }

    private fun updatePlayingVisuals() {
        binding.callHoldBadge.isVisible = !isPlaying
        binding.callSubtitleText.isVisible = isPlaying
        binding.callEqView.setActive(active && isPlaying)
        binding.callLiveDot.background =
            circleDrawable(if (isPlaying) Color.rgb(110, 231, 168) else Color.rgb(245, 198, 120))
        updateFrameBackdropEffect()

        if (active && isPlaying) {
            if (voiceMode) {
                stopBreathAnimation()
                startHaloAnimations()
            } else {
                stopHaloAnimations()
                startBreathAnimation()
            }
        } else {
            stopHaloAnimations()
            stopBreathAnimation()
        }
    }

    /** 视频态清晰 / 暂停轻柔失焦 / 语音态深度模糊氛围底 */
    private fun updateFrameBackdropEffect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val blurDp =
            when {
                voiceMode -> 32f
                !isPlaying -> 10f
                else -> 0f
            }
        if (blurDp <= 0f) {
            frameImageView.setRenderEffect(null)
        } else {
            val r = blurDp * density
            frameImageView.setRenderEffect(
                RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
            )
        }
    }

    private fun clearFrameBlur() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            frameImageView.setRenderEffect(null)
        }
    }

    private fun startBreathAnimation() {
        if (breathAnim?.isRunning == true) return
        val sx =
            ObjectAnimator.ofFloat(frameImageView, View.SCALE_X, 1f, 1.032f, 1f).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 10000L
                interpolator = AccelerateDecelerateInterpolator()
            }
        val sy =
            ObjectAnimator.ofFloat(frameImageView, View.SCALE_Y, 1f, 1.032f, 1f).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 10000L
                interpolator = AccelerateDecelerateInterpolator()
            }
        breathAnim = AnimatorSet().apply {
            playTogether(sx, sy)
            start()
        }
    }

    private fun stopBreathAnimation() {
        breathAnim?.cancel()
        breathAnim = null
        frameImageView.scaleX = 1f
        frameImageView.scaleY = 1f
    }

    private fun startHaloAnimations() {
        if (haloAnim1?.isRunning == true) return
        haloAnim1 = createHaloAnimator(binding.callVoiceHalo1, 0L).also { it.start() }
        haloAnim2 = createHaloAnimator(binding.callVoiceHalo2, 1300L).also { it.start() }
    }

    private fun createHaloAnimator(target: View, delayMs: Long): AnimatorSet {
        val sx =
            ObjectAnimator.ofFloat(target, View.SCALE_X, 0.96f, 1.52f).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 2600L
                startDelay = delayMs
                interpolator = DecelerateInterpolator()
            }
        val sy =
            ObjectAnimator.ofFloat(target, View.SCALE_Y, 0.96f, 1.52f).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 2600L
                startDelay = delayMs
                interpolator = DecelerateInterpolator()
            }
        val al =
            ObjectAnimator.ofFloat(target, View.ALPHA, 0.68f, 0f).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 2600L
                startDelay = delayMs
                interpolator = DecelerateInterpolator()
            }
        return AnimatorSet().apply { playTogether(sx, sy, al) }
    }

    private fun stopHaloAnimations() {
        haloAnim1?.cancel()
        haloAnim2?.cancel()
        haloAnim1 = null
        haloAnim2 = null
        binding.callVoiceHalo1.alpha = 0.16f
        binding.callVoiceHalo1.scaleX = 1.04f
        binding.callVoiceHalo1.scaleY = 1.04f
        binding.callVoiceHalo2.alpha = 0f
    }

    private fun stopAllAnimations() {
        stopHaloAnimations()
        stopBreathAnimation()
        binding.callEqView.setActive(false)
        binding.callEqView.stopAnim()
    }

    private fun setMoreTrayOpen(open: Boolean) {
        if (isMoreTrayOpen == open) return
        isMoreTrayOpen = open
        if (open) {
            // 展开更多托盘时轻柔隐藏字幕与 Toast，避免与托盘图标文字重叠。
            binding.callSubtitleHost.animate().alpha(0f).setDuration(140L).start()
            binding.callOverlayRoot.removeCallbacks(hideToastRunnable)
            binding.callToast.isVisible = false
            binding.callMoreTray.isVisible = true
            binding.callMoreTray.alpha = 0f
            binding.callMoreTray.translationY = 10f * density
            binding.callMoreTray
                .animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(200L)
                .start()
        } else {
            binding.callSubtitleHost.animate().alpha(1f).setDuration(180L).start()
            binding.callMoreTray
                .animate()
                .alpha(0f)
                .translationY(8f * density)
                .setDuration(160L)
                .withEndAction { binding.callMoreTray.isVisible = false }
                .start()
        }
    }

    private fun toggleCurrentQuote() {
        val song = currentSong ?: return
        val line = currentLine
        if (line == null || line.text.isBlank()) {
            showToast(context.getString(R.string.msg_call_no_lyric_line))
            return
        }
        val quote =
            SavedLyricQuote(
                songUid = song.uid.toString(),
                albumUid = song.album.uid.toString(),
                songTitle = song.name.resolve(context),
                speakerName = currentSpeaker,
                timeMs = line.timeMs,
                text = line.text.trim(),
                savedAtMs = System.currentTimeMillis(),
            )
        scope.launch {
            val saved = quoteStore.toggle(quote)
            syncQuoteLikeVisual()
            // 轻微心跳弹动
            binding.callQuoteLikeIcon.scaleX = 0.85f
            binding.callQuoteLikeIcon.scaleY = 0.85f
            org.oxycblt.auxio.ui.Spatial.FAST.scale(binding.callQuoteLikeIcon, 1f)
            showToast(
                context.getString(
                    if (saved) R.string.msg_call_quote_saved else R.string.msg_call_quote_removed
                )
            )
        }
    }

    private fun syncQuoteLikeVisual() {
        val song = currentSong
        val line = currentLine
        val saved =
            song != null && line != null && quoteStore.isSaved(song.uid.toString(), line.timeMs)
        binding.callQuoteLikeIcon.setImageResource(
            if (saved) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24
        )
        val gold = Color.rgb(245, 198, 120)
        binding.callQuoteLikeIcon.imageTintList =
            ColorStateList.valueOf(if (saved) gold else Color.WHITE)
        binding.callQuoteLikeIcon.background =
            circleDrawable(if (saved) ColorUtils.setAlphaComponent(gold, 62) else Color.argb(34, 255, 255, 255))
    }

    private fun addCurrentBookmark() {
        val song = currentSong ?: return
        val posMs = currentPositionMs
        val note = currentLine?.text?.trim().orEmpty()
        bookmarkStore.add(
            albumUid = song.album.uid.toString(),
            songUid = song.uid.toString(),
            positionMs = posMs,
            note = note,
        )
        val timeText = (posMs / 1000L).formatDurationSecs(true)
        showToast(context.getString(R.string.fmt_call_bookmarked, timeText))
    }

    private fun captureSnapshot() {
        // 快门闪白反馈
        binding.callFlashOverlay.alpha = 0.45f
        binding.callFlashOverlay.animate().alpha(0f).setDuration(260L).start()

        val drawable: Drawable? = frameImageView.drawable
        val timerText = binding.callTimer.text?.toString().orEmpty()
        val lyricText = currentLine?.text?.trim().orEmpty()
        scope.launch {
            val ok =
                CallSnapshotExporter.exportToGallery(
                    context = context,
                    drawable = drawable,
                    focus = currentFocus,
                    speakerName = currentSpeaker,
                    timerText = timerText,
                    lyricText = lyricText,
                )
            showToast(
                context.getString(
                    if (ok) R.string.msg_call_snapshot_saved else R.string.msg_call_snapshot_failed
                )
            )
        }
    }

    private fun showToast(message: String) {
        binding.callOverlayRoot.removeCallbacks(hideToastRunnable)
        binding.callToast.text = message
        binding.callToast.isVisible = true
        binding.callToast.alpha = 0f
        binding.callToast.animate().alpha(1f).setDuration(180L).start()
        binding.callOverlayRoot.postDelayed(hideToastRunnable, 2400L)
    }

    /** 被叫方名：优先男主名（characters），无男主名才回落 CV 名，再兜底艺术家名（报告 7.1）。 */
    private fun resolveSpeakerName(song: Song): String {
        val meta = DoujinAggregator.metaOf(song.album)
        val character = meta?.albumCharacterNames?.joinToString("・")?.trim().orEmpty()
        if (character.isNotEmpty()) return character
        val cv = meta?.cv?.joinToString(" / ")?.trim().orEmpty()
        if (cv.isNotEmpty()) return cv
        return song.artists.resolveNames(context)
    }

    private fun updateHaloDrawables() {
        val haloDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(accentColor, 48))
                setStroke((1.5f * density).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(accentColor, 145))
            }
        binding.callVoiceHalo1.background = haloDrawable
        binding.callVoiceHalo2.background = haloDrawable.constantState?.newDrawable()?.mutate()
    }

    private fun pillDrawable(fill: Int, stroke: Int, radiusPx: Float) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            setStroke((1f * density).toInt().coerceAtLeast(1), stroke)
        }

    private fun circleDrawable(fill: Int) =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }
}

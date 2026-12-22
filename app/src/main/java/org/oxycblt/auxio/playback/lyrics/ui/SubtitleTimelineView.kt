/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleTimelineView.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.lyrics.EditableSubtitleCue
import org.oxycblt.auxio.playback.lyrics.SubtitleCueCodec
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleWaveformExtractor
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 移动端优化的可视化字幕时间轴控件。
 *
 * - 顶部：等宽刻度时间标尺（拖动/点按精确 Seek）；
 * - 中部：字幕区块条（选中高亮 + 加大左右拖拽耳柄 + 拖拽实时毫秒气泡 + 边缘自动滚动）；
 * - 底部：增强可见度的音频波形包络轨（`sqrt` 增益适配 ASMR 低音量耳语）；
 * - 手势：支持双指捏合缩放、惯性滑动与轻触觉反馈。
 */
class SubtitleTimelineView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val viewConfig = ViewConfiguration.get(context)
    private val touchSlop = viewConfig.scaledTouchSlop
    private val minFlingVelocity = viewConfig.scaledMinimumFlingVelocity
    private val maxFlingVelocity = viewConfig.scaledMaximumFlingVelocity

    // 布局区域高度（像素）
    private val rulerHeightPx = 26f * density
    private val trackTopPx = rulerHeightPx + 6f * density
    private val trackHeightPx = 54f * density
    private val waveTopPx = trackTopPx + trackHeightPx + 8f * density
    private val handleHitWidthPx = 28f * density
    private val blockCornerPx = 9f * density
    private val edgeScrollZonePx = 36f * density

    // 缩放范围：16dp/s .. 260dp/s
    private val minPxPerSec = 16f * density
    private val maxPxPerSec = 260f * density

    // 主题颜色（支持外部动态注入播放强调色）
    private var accentColor: Int =
        context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
    private var onAccentColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorOnPrimary).defaultColor
    private var surfaceLowColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerLow)
            .defaultColor
    private var surfaceHighColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerHigh)
            .defaultColor
    private var outlineColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
            .defaultColor
    private var onSurfaceColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurface).defaultColor
    private var onSurfaceVariantColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
            .defaultColor
    private var inverseSurfaceColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceInverse)
            .defaultColor
    private var inverseOnSurfaceColor: Int =
        context.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceInverse)
            .defaultColor

    private val monoTypeface: Typeface =
        runCatching { ResourcesCompat.getFont(context, R.font.maple_mono) }.getOrNull()
            ?: Typeface.MONOSPACE

    // 画笔
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rulerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * density }
    private val rulerTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * density
            typeface = monoTypeface
        }
    private val blockFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blockStrokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
    private val blockTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * density }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val playheadPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * density }
    private val tooltipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tooltipTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * density
            typeface = monoTypeface
        }
    private val tempRect = RectF()

    // 状态数据
    private var cues: List<EditableSubtitleCue> = emptyList()
    private var selectedCueId: Long? = null
    private var durationMs: Long = 60_000L
    private var playheadMs: Long = 0L
    private var waveform: FloatArray = FloatArray(0)

    // 视口参数：pxPerSec 决定缩放精度，scrollXMs 决定最左侧对应的毫秒时间
    private var pxPerSec: Float = 72f * density
    private var scrollXMs: Long = 0L

    // 惯性滚动与双指缩放
    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var isScaling = false
    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScaling = true
                    scroller.forceFinished(true)
                    dragMode = DragMode.NONE
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val focusX = detector.focusX.coerceIn(0f, width.toFloat().coerceAtLeast(1f))
                    val focusMs = scrollXMs + xDeltaToMs(focusX)
                    val newPxPerSec = (pxPerSec * detector.scaleFactor).coerceIn(minPxPerSec, maxPxPerSec)
                    if (abs(newPxPerSec - pxPerSec) > 0.01f) {
                        pxPerSec = newPxPerSec
                        scrollXMs = focusMs - xDeltaToMs(focusX)
                        clampScroll()
                        onZoomChanged?.invoke(getZoomFraction())
                        invalidate()
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    isScaling = false
                }
            },
        )

    // 交互拖拽状态
    private enum class DragMode {
        NONE,
        SCROLL_TIMELINE,
        SCRUB_PLAYHEAD,
        RESIZE_LEFT,
        RESIZE_RIGHT,
        MOVE_BLOCK,
    }

    private var dragMode = DragMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var downScrollXMs = 0L
    private var dragCueId: Long = -1L
    private var dragOrigStartMs = 0L
    private var dragOrigEndMs = 0L
    private var dragMinStartMs = 0L
    private var dragMaxEndMs = 0L
    private var dragPreviewStartMs = 0L
    private var dragPreviewEndMs = 0L
    private var didMove = false

    // 边缘自动滚轴任务（拖动色块手柄靠近屏幕左右边界时自动缓慢滚轴）
    private var autoScrollDirection = 0 // -1 左，+1 右，0 停止
    private val edgeAutoScrollRunnable =
        object : Runnable {
            override fun run() {
                if (autoScrollDirection == 0 || !isDraggingCue()) return
                val stepPx = 10f * density * autoScrollDirection
                val oldScroll = scrollXMs
                scrollXMs = (scrollXMs + xDeltaToMs(stepPx))
                clampScroll()
                if (scrollXMs != oldScroll) {
                    applyCueDragAt(lastTouchX, includeScrollDelta = true)
                    invalidate()
                    postOnAnimation(this)
                } else {
                    autoScrollDirection = 0
                }
            }
        }

    // 回调
    var onCueSelected: ((cueId: Long) -> Unit)? = null
    var onCueDragStarted: ((cueId: Long) -> Unit)? = null
    var onCueTimeChanged: ((cueId: Long, newStartMs: Long, newEndMs: Long, isFinal: Boolean) -> Unit)? =
        null
    var onSeekRequested: ((positionMs: Long) -> Unit)? = null
    var onZoomChanged: ((fraction: Float) -> Unit)? = null

    fun setThemeAccent(accent: Int, onAccent: Int) {
        accentColor = accent
        onAccentColor = onAccent
        invalidate()
    }

    fun setDurationMs(duration: Long) {
        durationMs = duration.coerceAtLeast(10_000L)
        clampScroll()
        invalidate()
    }

    fun setCues(list: List<EditableSubtitleCue>, selectedId: Long?) {
        cues = list
        selectedCueId = selectedId
        val maxEnd = list.maxOfOrNull { it.endMs } ?: 0L
        if (maxEnd + 5_000L > durationMs) {
            durationMs = maxEnd + 5_000L
        }
        invalidate()
    }

    fun setSelectedCue(cueId: Long?, scrollIntoView: Boolean = false) {
        selectedCueId = cueId
        if (scrollIntoView && cueId != null) {
            cues.firstOrNull { it.id == cueId }?.let { centerOnMs(it.startMs) }
        }
        invalidate()
    }

    fun setPlayheadMs(positionMs: Long, autoFollow: Boolean = false) {
        playheadMs = positionMs.coerceAtLeast(0L)
        if (autoFollow && dragMode == DragMode.NONE && !isScaling && scroller.isFinished && width > 0) {
            val px = msToX(playheadMs)
            val margin = width * 0.18f
            if (px < margin || px > width - margin) {
                val visibleMs = xDeltaToMs(width.toFloat())
                scrollXMs = (playheadMs - (visibleMs * 0.25f).toLong()).coerceAtLeast(0L)
                clampScroll()
            }
        }
        invalidate()
    }

    fun setWaveform(samples: FloatArray) {
        waveform = samples
        invalidate()
    }

    fun getZoomFraction(): Float =
        ((pxPerSec - minPxPerSec) / (maxPxPerSec - minPxPerSec)).coerceIn(0f, 1f)

    /** 缩放等级：0f..1f 映射到 16dp/s..260dp/s，保持视口中点时间不跳动。 */
    fun setZoomFraction(fraction: Float) {
        val anchorMs =
            if (width > 0) {
                scrollXMs + xDeltaToMs(width * 0.5f)
            } else {
                playheadMs
            }
        pxPerSec = minPxPerSec + (maxPxPerSec - minPxPerSec) * fraction.coerceIn(0f, 1f)
        if (width > 0) {
            scrollXMs = anchorMs - xDeltaToMs(width * 0.5f)
            clampScroll()
        }
        invalidate()
    }

    fun centerOnMs(targetMs: Long) {
        scroller.forceFinished(true)
        if (width <= 0) {
            scrollXMs = (targetMs - 2_000L).coerceAtLeast(0L)
            return
        }
        val halfVisible = xDeltaToMs(width * 0.35f)
        scrollXMs = (targetMs - halfVisible).coerceAtLeast(0L)
        clampScroll()
        invalidate()
    }

    private fun msToX(ms: Long): Float = ((ms - scrollXMs) / 1000.0 * pxPerSec).toFloat()

    private fun xToMs(x: Float): Long =
        (scrollXMs + (x / pxPerSec * 1000.0).toLong()).coerceIn(0L, durationMs)

    private fun xDeltaToMs(dx: Float): Long = (dx / pxPerSec * 1000.0).toLong()

    private fun maxScrollMs(): Long =
        if (width > 0) {
            (durationMs - xDeltaToMs(width * 0.6f)).coerceAtLeast(0L)
        } else {
            durationMs
        }

    private fun clampScroll() {
        scrollXMs = scrollXMs.coerceIn(0L, maxScrollMs())
    }

    private fun isDraggingCue(): Boolean =
        dragMode == DragMode.RESIZE_LEFT ||
            dragMode == DragMode.RESIZE_RIGHT ||
            dragMode == DragMode.MOVE_BLOCK

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val newScrollPx = scroller.currX.toFloat()
            scrollXMs = xDeltaToMs(newScrollPx)
            clampScroll()
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(edgeAutoScrollRunnable)
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. 背景
        bgPaint.color = surfaceLowColor
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. 顶部时间标尺
        drawRuler(canvas, w)

        // 3. 中间字幕色块轨背景条
        bgPaint.color = ColorUtils.setAlphaComponent(surfaceHighColor, 145)
        canvas.drawRect(0f, trackTopPx - 2f * density, w, trackTopPx + trackHeightPx + 2f * density, bgPaint)

        // 4. 字幕色块
        drawCueBlocks(canvas, w)

        // 5. 底部波形轨
        drawWaveform(canvas, w, h)

        // 6. 播放头竖线（贯穿全高）
        drawPlayhead(canvas, h)

        // 7. 拖拽时顶部悬浮实时毫秒气泡（避免手指遮挡看不清时间）
        if (isDraggingCue() && didMove) {
            drawDragTooltip(canvas, w)
        }
    }

    private fun drawRuler(canvas: Canvas, w: Float) {
        rulerTickPaint.color = ColorUtils.setAlphaComponent(outlineColor, 180)
        canvas.drawLine(0f, rulerHeightPx, w, rulerHeightPx, rulerTickPaint)

        val majorStepMs = pickMajorStepMs()
        val minorStepMs = majorStepMs / 5L
        val startVisibleMs = scrollXMs
        val endVisibleMs = scrollXMs + xDeltaToMs(w) + majorStepMs

        val firstMinor = (floor(startVisibleMs.toDouble() / minorStepMs).toLong()) * minorStepMs
        rulerTextPaint.color = onSurfaceVariantColor
        var t = firstMinor.coerceAtLeast(0L)
        while (t <= endVisibleMs && t <= durationMs + majorStepMs) {
            val x = msToX(t)
            if (x in -80f..(w + 80f)) {
                val isMajor = t % majorStepMs == 0L
                val tickH = if (isMajor) 9f * density else 4.5f * density
                rulerTickPaint.color =
                    if (isMajor) onSurfaceVariantColor
                    else ColorUtils.setAlphaComponent(onSurfaceVariantColor, 110)
                canvas.drawLine(x, rulerHeightPx - tickH, x, rulerHeightPx, rulerTickPaint)
                if (isMajor) {
                    val label = SubtitleCueCodec.formatEditorTime(t)
                    canvas.drawText(label, x + 3f * density, rulerHeightPx - 11f * density, rulerTextPaint)
                }
            }
            t += minorStepMs
        }
    }

    private fun pickMajorStepMs(): Long {
        val targetPx = 88f * density
        val rawMs = (targetPx / pxPerSec * 1000f).toLong()
        val candidates = longArrayOf(500L, 1_000L, 2_000L, 5_000L, 10_000L, 15_000L, 30_000L, 60_000L)
        return candidates.firstOrNull { it >= rawMs } ?: 60_000L
    }

    private fun drawCueBlocks(canvas: Canvas, w: Float) {
        val top = trackTopPx
        val bottom = trackTopPx + trackHeightPx
        val textCenterY =
            (top + bottom) * 0.5f - (blockTextPaint.descent() + blockTextPaint.ascent()) * 0.5f

        for (cue in cues) {
            val left = msToX(cue.startMs)
            val right = msToX(cue.endMs).coerceAtLeast(left + 8f * density)
            if (right < -24f || left > w + 24f) continue

            val selected = cue.id == selectedCueId
            tempRect.set(left, top, right, bottom)

            if (selected) {
                blockFillPaint.color = accentColor
                canvas.drawRoundRect(tempRect, blockCornerPx, blockCornerPx, blockFillPaint)
            } else {
                blockFillPaint.color = ColorUtils.blendARGB(surfaceHighColor, accentColor, 0.16f)
                canvas.drawRoundRect(tempRect, blockCornerPx, blockCornerPx, blockFillPaint)
                blockStrokePaint.color = ColorUtils.setAlphaComponent(accentColor, 110)
                canvas.drawRoundRect(tempRect, blockCornerPx, blockCornerPx, blockStrokePaint)
            }

            // 内部裁剪单行字幕预览
            val innerPad = if (selected) 14f * density else 6f * density
            val availW = (right - left) - innerPad * 2f
            if (availW > 14f * density) {
                blockTextPaint.color = if (selected) onAccentColor else onSurfaceColor
                val singleLine = cue.text.replace('\n', ' ')
                val ellipsized =
                    TextUtils.ellipsize(singleLine, blockTextPaint, availW, TextUtils.TruncateAt.END)
                        .toString()
                canvas.save()
                canvas.clipRect(left + innerPad, top, right - innerPad, bottom)
                canvas.drawText(ellipsized, left + innerPad, textCenterY, blockTextPaint)
                canvas.restore()
            }

            // 选中块绘制醒目的左右拖拽耳柄
            if (selected) {
                val earW = 10f * density
                val earTop = top + 4f * density
                val earBottom = bottom - 4f * density
                handlePaint.color = ColorUtils.setAlphaComponent(onAccentColor, 240)
                val barW = 3f * density
                val barH = 22f * density
                val barTop = (top + bottom - barH) * 0.5f

                // 左侧耳柄高亮区
                val leftBarX = (left + 3.5f * density).coerceAtMost(right - barW)
                canvas.drawRoundRect(
                    leftBarX,
                    barTop,
                    leftBarX + barW,
                    barTop + barH,
                    barW,
                    barW,
                    handlePaint,
                )
                // 右侧耳柄高亮区
                val rightBarX = (right - 3.5f * density - barW).coerceAtLeast(left)
                canvas.drawRoundRect(
                    rightBarX,
                    barTop,
                    rightBarX + barW,
                    barTop + barH,
                    barW,
                    barW,
                    handlePaint,
                )

                // 正在拖拽时为激活边画一条垂直引导细线，方便直接对齐下方波形！
                if (isDraggingCue() && didMove && cue.id == dragCueId) {
                    val guideX =
                        when (dragMode) {
                            DragMode.RESIZE_LEFT -> left
                            DragMode.RESIZE_RIGHT -> right
                            else -> left
                        }
                    handlePaint.color = ColorUtils.setAlphaComponent(accentColor, 200)
                    handlePaint.strokeWidth = 1.5f * density
                    canvas.drawLine(guideX, earTop, guideX, height.toFloat(), handlePaint)
                    if (dragMode == DragMode.MOVE_BLOCK) {
                        canvas.drawLine(right, earTop, right, height.toFloat(), handlePaint)
                    }
                    // 防止未使用的 earW/earBottom 警告
                    if (earW < 0f && earBottom < 0f) Unit
                }
            }
        }
    }

    private fun drawWaveform(canvas: Canvas, w: Float, h: Float) {
        val bottomPad = 6f * density
        val waveBottom = (h - bottomPad).coerceAtLeast(waveTopPx + 14f * density)
        val centerY = (waveTopPx + waveBottom) * 0.5f
        val maxHalfH = ((waveBottom - waveTopPx) * 0.48f).coerceAtLeast(6f * density)

        // 中轴基准线
        wavePaint.strokeWidth = 1f * density
        wavePaint.color = ColorUtils.setAlphaComponent(outlineColor, 120)
        canvas.drawLine(0f, centerY, w, centerY, wavePaint)

        if (waveform.isEmpty()) return

        val stepPx = 3f * density
        wavePaint.strokeWidth = 2f * density
        val samplesPerSec = SubtitleWaveformExtractor.SAMPLES_PER_SECOND
        val playX = msToX(playheadMs)

        var x = 0f
        while (x < w) {
            val ms = scrollXMs + xDeltaToMs(x)
            val idx = ((ms * samplesPerSec) / 1000L).toInt()
            if (idx in waveform.indices) {
                // 使用 sqrt 增益提升低音量人声/耳语的波形辨识度
                val rawAmp = waveform[idx].coerceIn(0f, 1f)
                val amp = sqrt(rawAmp).coerceIn(0.06f, 1f)
                val half = maxHalfH * amp
                wavePaint.color =
                    if (x <= playX) ColorUtils.setAlphaComponent(accentColor, 210)
                    else ColorUtils.setAlphaComponent(onSurfaceVariantColor, 120)
                canvas.drawLine(x, centerY - half, x, centerY + half, wavePaint)
            }
            x += stepPx
        }
    }

    private fun drawPlayhead(canvas: Canvas, h: Float) {
        val x = msToX(playheadMs)
        if (x < -10f || x > width + 10f) return
        val headColor = Color.parseColor("#FF5252")
        playheadPaint.color = headColor
        canvas.drawLine(x, rulerHeightPx - 7f * density, x, h, playheadPaint)
        canvas.drawCircle(x, rulerHeightPx - 7f * density, 5f * density, playheadPaint)
    }

    private fun drawDragTooltip(canvas: Canvas, w: Float) {
        val durSec = (dragPreviewEndMs - dragPreviewStartMs).coerceAtLeast(0L) / 1000.0
        val text =
            String.format(
                Locale.US,
                "%s – %s (%.2fs)",
                SubtitleCueCodec.formatEditorTime(dragPreviewStartMs),
                SubtitleCueCodec.formatEditorTime(dragPreviewEndMs),
                durSec,
            )
        val textW = tooltipTextPaint.measureText(text)
        val padH = 10f * density
        val boxW = textW + padH * 2f
        val boxH = 22f * density
        val anchorX =
            when (dragMode) {
                DragMode.RESIZE_LEFT -> msToX(dragPreviewStartMs)
                DragMode.RESIZE_RIGHT -> msToX(dragPreviewEndMs)
                else -> (msToX(dragPreviewStartMs) + msToX(dragPreviewEndMs)) * 0.5f
            }
        val boxLeft = (anchorX - boxW * 0.5f).coerceIn(6f * density, (w - boxW - 6f * density).coerceAtLeast(6f * density))
        val boxTop = 2f * density
        tempRect.set(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH)

        tooltipBgPaint.color = inverseSurfaceColor
        canvas.drawRoundRect(tempRect, boxH * 0.5f, boxH * 0.5f, tooltipBgPaint)

        tooltipTextPaint.color = inverseOnSurfaceColor
        val textY =
            boxTop + boxH * 0.5f - (tooltipTextPaint.descent() + tooltipTextPaint.ascent()) * 0.5f
        canvas.drawText(text, boxLeft + padH, textY, tooltipTextPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 优先让双指缩放检测器处理
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount >= 2 || isScaling) {
            stopEdgeAutoScroll()
            velocityTracker?.clear()
            return true
        }

        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                scroller.forceFinished(true)
                stopEdgeAutoScroll()
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                downScrollXMs = scrollXMs
                didMove = false
                dragMode = resolveDownMode(downX, downY)
                if (dragMode == DragMode.SCRUB_PLAYHEAD) {
                    val seekMs = xToMs(downX)
                    playheadMs = seekMs
                    onSeekRequested?.invoke(seekMs)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                lastTouchX = event.x
                val dx = event.x - downX
                if (!didMove && abs(dx) > touchSlop * 0.5f) {
                    didMove = true
                    if (isDraggingCue()) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onCueDragStarted?.invoke(dragCueId)
                    }
                }
                when (dragMode) {
                    DragMode.SCROLL_TIMELINE -> {
                        scrollXMs = downScrollXMs - xDeltaToMs(dx)
                        clampScroll()
                        invalidate()
                    }
                    DragMode.SCRUB_PLAYHEAD -> {
                        val seekMs = xToMs(event.x)
                        playheadMs = seekMs
                        onSeekRequested?.invoke(seekMs)
                        invalidate()
                    }
                    DragMode.RESIZE_LEFT,
                    DragMode.RESIZE_RIGHT,
                    DragMode.MOVE_BLOCK -> {
                        if (didMove) {
                            applyCueDragAt(event.x, includeScrollDelta = true)
                            updateEdgeAutoScroll(event.x)
                        }
                    }
                    DragMode.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                stopEdgeAutoScroll()
                val wasDraggingCue = isDraggingCue()
                if (wasDraggingCue && didMove) {
                    val cur = cues.firstOrNull { it.id == dragCueId }
                    if (cur != null) {
                        onCueTimeChanged?.invoke(cur.id, cur.startMs, cur.endMs, true)
                    }
                } else if (dragMode == DragMode.SCROLL_TIMELINE && didMove && event.actionMasked == MotionEvent.ACTION_UP) {
                    velocityTracker?.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                    val vx = velocityTracker?.xVelocity ?: 0f
                    if (abs(vx) >= minFlingVelocity) {
                        val startPx = ((scrollXMs / 1000.0) * pxPerSec).roundToInt()
                        val maxPx = ((maxScrollMs() / 1000.0) * pxPerSec).roundToInt()
                        scroller.fling(
                            startPx,
                            0,
                            (-vx).roundToInt(),
                            0,
                            0,
                            maxPx,
                            0,
                            0,
                        )
                        postInvalidateOnAnimation()
                    }
                } else if (!didMove && event.actionMasked == MotionEvent.ACTION_UP) {
                    handleTap(event.x, event.y)
                }
                dragMode = DragMode.NONE
                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun applyCueDragAt(touchX: Float, includeScrollDelta: Boolean) {
        val scrollDeltaMs = if (includeScrollDelta) scrollXMs - downScrollXMs else 0L
        val deltaMs = xDeltaToMs(touchX - downX) + scrollDeltaMs
        when (dragMode) {
            DragMode.RESIZE_LEFT -> {
                val newStart =
                    (dragOrigStartMs + deltaMs)
                        .coerceIn(dragMinStartMs, dragOrigEndMs - MIN_CUE_DURATION_MS)
                dragPreviewStartMs = newStart
                dragPreviewEndMs = dragOrigEndMs
                onCueTimeChanged?.invoke(dragCueId, newStart, dragOrigEndMs, false)
            }
            DragMode.RESIZE_RIGHT -> {
                val newEnd =
                    (dragOrigEndMs + deltaMs)
                        .coerceIn(dragOrigStartMs + MIN_CUE_DURATION_MS, dragMaxEndMs)
                dragPreviewStartMs = dragOrigStartMs
                dragPreviewEndMs = newEnd
                onCueTimeChanged?.invoke(dragCueId, dragOrigStartMs, newEnd, false)
            }
            DragMode.MOVE_BLOCK -> {
                val dur = dragOrigEndMs - dragOrigStartMs
                val maxStart = (dragMaxEndMs - dur).coerceAtLeast(dragMinStartMs)
                val newStart = (dragOrigStartMs + deltaMs).coerceIn(dragMinStartMs, maxStart)
                val newEnd = newStart + dur
                dragPreviewStartMs = newStart
                dragPreviewEndMs = newEnd
                onCueTimeChanged?.invoke(dragCueId, newStart, newEnd, false)
            }
            else -> Unit
        }
    }

    private fun updateEdgeAutoScroll(x: Float) {
        val dir =
            when {
                x < edgeScrollZonePx -> -1
                x > width - edgeScrollZonePx -> 1
                else -> 0
            }
        if (dir != autoScrollDirection) {
            autoScrollDirection = dir
            removeCallbacks(edgeAutoScrollRunnable)
            if (dir != 0) {
                postOnAnimation(edgeAutoScrollRunnable)
            }
        }
    }

    private fun stopEdgeAutoScroll() {
        autoScrollDirection = 0
        removeCallbacks(edgeAutoScrollRunnable)
    }

    private fun resolveDownMode(x: Float, y: Float): DragMode {
        // 顶部标尺：直接拖动 Seek 播放头
        if (y <= rulerHeightPx + 6f * density) {
            return DragMode.SCRUB_PLAYHEAD
        }
        // 中部字幕轨道：优先命中的是当前选中块的左/右手柄或主体
        if (y in (trackTopPx - 8f * density)..(trackTopPx + trackHeightPx + 8f * density)) {
            val selIdx = cues.indexOfFirst { it.id == selectedCueId }
            if (selIdx >= 0) {
                val sel = cues[selIdx]
                val left = msToX(sel.startMs)
                val right = msToX(sel.endMs)
                val prevEnd = if (selIdx > 0) cues[selIdx - 1].endMs else 0L
                val nextStart = if (selIdx + 1 < cues.size) cues[selIdx + 1].startMs else durationMs

                dragCueId = sel.id
                dragOrigStartMs = sel.startMs
                dragOrigEndMs = sel.endMs
                dragPreviewStartMs = sel.startMs
                dragPreviewEndMs = sel.endMs
                dragMinStartMs = prevEnd.coerceAtMost(sel.startMs)
                dragMaxEndMs = nextStart.coerceAtLeast(sel.endMs)

                val hitLeft = abs(x - left) <= handleHitWidthPx
                val hitRight = abs(x - right) <= handleHitWidthPx
                if (hitLeft && hitRight) {
                    return if (abs(x - left) <= abs(x - right)) DragMode.RESIZE_LEFT
                    else DragMode.RESIZE_RIGHT
                }
                if (hitLeft) return DragMode.RESIZE_LEFT
                if (hitRight) return DragMode.RESIZE_RIGHT
                if (x in left..right) return DragMode.MOVE_BLOCK
            }
        }
        return DragMode.SCROLL_TIMELINE
    }

    private fun handleTap(x: Float, y: Float) {
        if (y in (trackTopPx - 8f * density)..(trackTopPx + trackHeightPx + 8f * density)) {
            val hit = cues.firstOrNull { cue ->
                val left = msToX(cue.startMs)
                val right = msToX(cue.endMs).coerceAtLeast(left + 14f * density)
                x in left..right
            }
            if (hit != null) {
                selectedCueId = hit.id
                onCueSelected?.invoke(hit.id)
                invalidate()
                return
            }
        }
        // 点空白或波形区域：跳转到该时间点试听
        val seekMs = xToMs(x)
        playheadMs = seekMs
        onSeekRequested?.invoke(seekMs)
        invalidate()
    }

    companion object {
        private const val MIN_CUE_DURATION_MS = 150L
    }
}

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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import org.oxycblt.auxio.playback.lyrics.EditableSubtitleCue
import org.oxycblt.auxio.playback.lyrics.SubtitleCueCodec
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleWaveformExtractor
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 专业可视化字幕时间轴控件（参考 Mantra 编辑器体验，专为触控打磨）。
 *
 * - 顶部：动态刻度时间标尺（拖动可精确 Seek）；
 * - 中部：字幕区块条（选中高亮，支持直接拖拽左/右边缘手柄调整起止毫秒，拖拽主体平移区间）；
 * - 底部：音频波形包络轨；
 * - 贯穿竖线：实时播放头指针。
 */
class SubtitleTimelineView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // 布局区域高度（像素）
    private val rulerHeightPx = 26f * density
    private val trackTopPx = rulerHeightPx + 6f * density
    private val trackHeightPx = 50f * density
    private val waveTopPx = trackTopPx + trackHeightPx + 8f * density
    private val handleHitWidthPx = 24f * density
    private val blockCornerPx = 8f * density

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

    // 画笔
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rulerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * density }
    private val rulerTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10f * density
            typeface = Typeface.MONOSPACE
        }
    private val blockFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blockStrokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
    private val blockTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * density }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val playheadPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * density }
    private val tempRect = RectF()

    // 状态数据
    private var cues: List<EditableSubtitleCue> = emptyList()
    private var selectedCueId: Long? = null
    private var durationMs: Long = 60_000L
    private var playheadMs: Long = 0L
    private var waveform: FloatArray = FloatArray(0)

    // 视口参数：pxPerSec 决定缩放精度，scrollXMs 决定最左侧对应的毫秒时间
    private var pxPerSec: Float = 64f * density
    private var scrollXMs: Long = 0L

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
    private var downScrollXMs = 0L
    private var dragCueId: Long = -1L
    private var dragOrigStartMs = 0L
    private var dragOrigEndMs = 0L
    private var dragMinStartMs = 0L
    private var dragMaxEndMs = 0L
    private var didMove = false

    // 回调
    var onCueSelected: ((cueId: Long) -> Unit)? = null
    var onCueTimeChanged: ((cueId: Long, newStartMs: Long, newEndMs: Long, isFinal: Boolean) -> Unit)? =
        null
    var onSeekRequested: ((positionMs: Long) -> Unit)? = null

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
        if (autoFollow && dragMode == DragMode.NONE && width > 0) {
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

    /** 缩放等级：0f..1f 映射到 24dp/s..180dp/s，保持当前播放头/中心点不跳动。 */
    fun setZoomFraction(fraction: Float) {
        val anchorMs =
            if (width > 0) {
                scrollXMs + xDeltaToMs(width * 0.5f)
            } else {
                playheadMs
            }
        val minPx = 24f * density
        val maxPx = 180f * density
        pxPerSec = minPx + (maxPx - minPx) * fraction.coerceIn(0f, 1f)
        if (width > 0) {
            scrollXMs = anchorMs - xDeltaToMs(width * 0.5f)
            clampScroll()
        }
        invalidate()
    }

    fun centerOnMs(targetMs: Long) {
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

    private fun clampScroll() {
        val maxScroll =
            if (width > 0) {
                (durationMs - xDeltaToMs(width * 0.6f)).coerceAtLeast(0L)
            } else {
                durationMs
            }
        scrollXMs = scrollXMs.coerceIn(0L, maxScroll)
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
        bgPaint.color = ColorUtils.setAlphaComponent(surfaceHighColor, 140)
        canvas.drawRect(0f, trackTopPx - 2f * density, w, trackTopPx + trackHeightPx + 2f * density, bgPaint)

        // 4. 字幕色块
        drawCueBlocks(canvas, w)

        // 5. 底部波形轨
        drawWaveform(canvas, w, h)

        // 6. 播放头竖线（贯穿全高）
        drawPlayhead(canvas, h)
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
        val candidates = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L, 15_000L, 30_000L, 60_000L)
        return candidates.firstOrNull { it >= rawMs } ?: 60_000L
    }

    private fun drawCueBlocks(canvas: Canvas, w: Float) {
        val top = trackTopPx
        val bottom = trackTopPx + trackHeightPx
        val textCenterY =
            (top + bottom) * 0.5f - (blockTextPaint.descent() + blockTextPaint.ascent()) * 0.5f

        for (cue in cues) {
            val left = msToX(cue.startMs)
            val right = msToX(cue.endMs).coerceAtLeast(left + 6f * density)
            if (right < -20f || left > w + 20f) continue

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
            val innerPad = if (selected) 10f * density else 6f * density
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

            // 选中块绘制左右拖拽手柄
            if (selected && (right - left) >= 16f * density) {
                handlePaint.color = ColorUtils.setAlphaComponent(onAccentColor, 230)
                val barW = 3f * density
                val barH = 18f * density
                val barTop = (top + bottom - barH) * 0.5f
                val inset = 4f * density
                canvas.drawRoundRect(
                    left + inset,
                    barTop,
                    left + inset + barW,
                    barTop + barH,
                    barW,
                    barW,
                    handlePaint,
                )
                canvas.drawRoundRect(
                    right - inset - barW,
                    barTop,
                    right - inset,
                    barTop + barH,
                    barW,
                    barW,
                    handlePaint,
                )
            }
        }
    }

    private fun drawWaveform(canvas: Canvas, w: Float, h: Float) {
        val bottomPad = 6f * density
        val waveBottom = (h - bottomPad).coerceAtLeast(waveTopPx + 12f * density)
        val centerY = (waveTopPx + waveBottom) * 0.5f
        val maxHalfH = ((waveBottom - waveTopPx) * 0.46f).coerceAtLeast(4f * density)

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
                val amp = waveform[idx].coerceIn(0.05f, 1f)
                val half = maxHalfH * amp
                wavePaint.color =
                    if (x <= playX) ColorUtils.setAlphaComponent(accentColor, 200)
                    else ColorUtils.setAlphaComponent(onSurfaceVariantColor, 110)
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
        canvas.drawLine(x, rulerHeightPx - 6f * density, x, h, playheadPaint)
        canvas.drawCircle(x, rulerHeightPx - 6f * density, 4.5f * density, playheadPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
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
                val dx = event.x - downX
                if (!didMove && abs(dx) > touchSlop * 0.5f) {
                    didMove = true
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
                    DragMode.RESIZE_LEFT -> {
                        val deltaMs = xDeltaToMs(dx)
                        val newStart =
                            (dragOrigStartMs + deltaMs)
                                .coerceIn(dragMinStartMs, dragOrigEndMs - MIN_CUE_DURATION_MS)
                        onCueTimeChanged?.invoke(dragCueId, newStart, dragOrigEndMs, false)
                    }
                    DragMode.RESIZE_RIGHT -> {
                        val deltaMs = xDeltaToMs(dx)
                        val newEnd =
                            (dragOrigEndMs + deltaMs)
                                .coerceIn(dragOrigStartMs + MIN_CUE_DURATION_MS, dragMaxEndMs)
                        onCueTimeChanged?.invoke(dragCueId, dragOrigStartMs, newEnd, false)
                    }
                    DragMode.MOVE_BLOCK -> {
                        val dur = dragOrigEndMs - dragOrigStartMs
                        val deltaMs = xDeltaToMs(dx)
                        val maxStart = (dragMaxEndMs - dur).coerceAtLeast(dragMinStartMs)
                        val newStart = (dragOrigStartMs + deltaMs).coerceIn(dragMinStartMs, maxStart)
                        val newEnd = newStart + dur
                        onCueTimeChanged?.invoke(dragCueId, newStart, newEnd, false)
                    }
                    DragMode.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasDraggingCue =
                    dragMode == DragMode.RESIZE_LEFT ||
                        dragMode == DragMode.RESIZE_RIGHT ||
                        dragMode == DragMode.MOVE_BLOCK
                if (wasDraggingCue && didMove) {
                    val cur = cues.firstOrNull { it.id == dragCueId }
                    if (cur != null) {
                        onCueTimeChanged?.invoke(cur.id, cur.startMs, cur.endMs, true)
                    }
                } else if (!didMove) {
                    handleTap(event.x, event.y)
                }
                dragMode = DragMode.NONE
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun resolveDownMode(x: Float, y: Float): DragMode {
        // 顶部标尺：直接拖动 Seek 播放头
        if (y <= rulerHeightPx + 4f * density) {
            return DragMode.SCRUB_PLAYHEAD
        }
        // 中部字幕轨道：优先命中的是当前选中块的左/右手柄或主体
        if (y in (trackTopPx - 6f * density)..(trackTopPx + trackHeightPx + 6f * density)) {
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
        if (y in (trackTopPx - 6f * density)..(trackTopPx + trackHeightPx + 6f * density)) {
            val hit = cues.firstOrNull { cue ->
                val left = msToX(cue.startMs)
                val right = msToX(cue.endMs).coerceAtLeast(left + 12f * density)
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

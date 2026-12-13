/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CropImageView.kt is part of Auxio.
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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.Px
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus
import org.oxycblt.auxio.playback.lyrics.clampFocus
import org.oxycblt.auxio.playback.lyrics.focusSpan

/**
 * 图片框专用取景 View（报告 1.7：不复用 ZoomableImageView，避免破坏特典查看器手势）。
 *
 * 内部用 [Matrix] 把「焦点中心 + 缩放」对应的原图子矩形铺满整个 View，支持单指拖动与双指缩放，
 * 边界由 [clampFocus] 夹紧保证永不露空白边。自带取景框细白描边、四角 L 型角标，以及拖动/缩放时的
 * 三分九宫格参考线。
 */
class CropImageView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val matrix = Matrix()
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 210)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
    private val cornerPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeCap = Paint.Cap.SQUARE
        }
    private val gridPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 110)
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }

    private var bitmap: Bitmap? = null
    private var focus = LyricFrameFocus()
    private var imageAspect = 1f
    private var isInteracting = false

    private var lastX = 0f
    private var lastY = 0f
    private var pinchDist = 0f
    private var pointerCount = 0

    var onFocusChanged: ((LyricFrameFocus) -> Unit)? = null

    init {
        setWillNotDraw(false)
    }

    fun setImage(bitmap: Bitmap?, initial: LyricFrameFocus = LyricFrameFocus()) {
        this.bitmap = bitmap
        imageAspect =
            if (bitmap != null && bitmap.height > 0) {
                bitmap.width.toFloat() / bitmap.height.toFloat()
            } else {
                1f
            }
        this.focus = clampFocus(initial, frameAspect(), imageAspect)
        updateMatrix()
        invalidate()
    }

    fun getFocus(): LyricFrameFocus = focus

    fun setFocus(next: LyricFrameFocus) {
        focus = clampFocus(next, frameAspect(), imageAspect)
        updateMatrix()
        invalidate()
    }

    fun normalizedRect() = focus.normalizedRect(frameAspect(), imageAspect)

    private fun frameAspect(): Float {
        val h = height
        return if (h > 0) width.toFloat() / h.toFloat() else 0f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        focus = clampFocus(focus, frameAspect(), imageAspect)
        updateMatrix()
    }

    private fun updateMatrix() {
        val bmp = bitmap
        if (bmp == null || width <= 0 || height <= 0) return
        val aspect = frameAspect()
        if (aspect <= 0f) return
        val rect = focus.normalizedRect(aspect, imageAspect)
        val srcL = rect.left * bmp.width
        val srcT = rect.top * bmp.height
        val srcW = (rect.width() * bmp.width).coerceAtLeast(1f)
        val srcH = (rect.height() * bmp.height).coerceAtLeast(1f)
        val scale = max(width.toFloat() / srcW, height.toFloat() / srcH)
        val scaledSrcW = srcW * scale
        val scaledSrcH = srcH * scale
        val dx = -srcL * scale + (width - scaledSrcW) * 0.5f
        val dy = -srcT * scale + (height - scaledSrcH) * 0.5f
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        canvas.drawBitmap(bmp, matrix, paint)

        // 拖动/缩放时显示三分九宫格参考线
        if (isInteracting) {
            val thirdW = w / 3f
            val thirdH = h / 3f
            canvas.drawLine(thirdW, 0f, thirdW, h, gridPaint)
            canvas.drawLine(thirdW * 2f, 0f, thirdW * 2f, h, gridPaint)
            canvas.drawLine(0f, thirdH, w, thirdH, gridPaint)
            canvas.drawLine(0f, thirdH * 2f, w, thirdH * 2f, gridPaint)
        }

        // 取景框细白描边（叠加极淡暗影底，浅色主题下边缘依然锐利）
        val halfBorder = borderPaint.strokeWidth * 0.5f
        val shadowBorder =
            Paint(borderPaint).apply {
                color = ColorUtils.setAlphaComponent(Color.BLACK, 96)
                strokeWidth = 3f * density
            }
        canvas.drawRect(halfBorder, halfBorder, w - halfBorder, h - halfBorder, shadowBorder)
        canvas.drawRect(halfBorder, halfBorder, w - halfBorder, h - halfBorder, borderPaint)

        // 四角 L 型加粗取景角标
        val cornerLen = (18f * density).coerceAtMost(minOf(w, h) * 0.2f)
        val inset = cornerPaint.strokeWidth * 0.5f
        // 左上
        canvas.drawLine(inset, inset, inset + cornerLen, inset, cornerPaint)
        canvas.drawLine(inset, inset, inset, inset + cornerLen, cornerPaint)
        // 右上
        canvas.drawLine(w - inset - cornerLen, inset, w - inset, inset, cornerPaint)
        canvas.drawLine(w - inset, inset, w - inset, inset + cornerLen, cornerPaint)
        // 左下
        canvas.drawLine(inset, h - inset, inset + cornerLen, h - inset, cornerPaint)
        canvas.drawLine(inset, h - inset - cornerLen, inset, h - inset, cornerPaint)
        // 右下
        canvas.drawLine(w - inset - cornerLen, h - inset, w - inset, h - inset, cornerPaint)
        canvas.drawLine(w - inset, h - inset - cornerLen, w - inset, h - inset, cornerPaint)

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = bitmap ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isInteracting = true
                lastX = event.getX(0)
                lastY = event.getY(0)
                pinchDist = 0f
                pointerCount = event.pointerCount
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                pointerCount = event.pointerCount
                if (pointerCount >= 2) pinchDist = distance(event)
                lastX = event.getX(0)
                lastY = event.getY(0)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointerCount >= 2 && event.pointerCount >= 2) {
                    val dist = distance(event)
                    if (pinchDist > 0f && dist > 0f) {
                        val factor = dist / pinchDist
                        focus =
                            clampFocus(
                                focus.copy(zoom = focus.zoom * factor),
                                frameAspect(),
                                imageAspect,
                            )
                        notifyFocus()
                    }
                    pinchDist = dist
                } else {
                    val dx = event.getX(0) - lastX
                    val dy = event.getY(0) - lastY
                    lastX = event.getX(0)
                    lastY = event.getY(0)
                    pan(dx, dy)
                }
                updateMatrix()
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pointerCount = event.pointerCount - 1
                pinchDist = 0f
                if (pointerCount >= 1) {
                    val idx =
                        if (event.getPointerId(0) == event.getPointerId(event.actionIndex)) 1 else 0
                    if (idx < event.pointerCount) {
                        lastX = event.getX(idx)
                        lastY = event.getY(idx)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                isInteracting = false
                pointerCount = 0
                pinchDist = 0f
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun pan(@Px dx: Float, @Px dy: Float) {
        if (width <= 0 || height <= 0) return
        if (abs(dx) < 0.5f && abs(dy) < 0.5f) return
        val (spanX, spanY) = focusSpan(frameAspect(), focus.zoom, imageAspect)
        val normPerPxX = (spanX * 2f) / width.toFloat()
        val normPerPxY = (spanY * 2f) / height.toFloat()
        focus =
            clampFocus(
                focus.copy(
                    fx = focus.fx - dx * normPerPxX,
                    fy = focus.fy - dy * normPerPxY,
                ),
                frameAspect(),
                imageAspect,
            )
        notifyFocus()
    }

    private fun distance(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        return hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
    }

    private fun notifyFocus() = onFocusChanged?.invoke(focus)

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FrameMatrixImageView.kt is part of Auxio.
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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import org.oxycblt.auxio.playback.lyrics.LyricFrameFocus

/**
 * 沉浸歌词图片框专用展示 View：使用 [Matrix] 按「焦点中心 + 缩放」实时取景，
 * 无需 Coil Transformation 重复裁剪/解码大图，转屏或切换比例时自动重算不偏移。
 * 支持 [bottomFadePx] 底边 Alpha 羽化，让上下样式的清晰画面如景深失焦般融入下方模糊氛围底。
 */
class FrameMatrixImageView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    AppCompatImageView(context, attrs, defStyleAttr) {

    private val drawMatrix = Matrix()
    private var focus = LyricFrameFocus()

    private val fadePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }

    /** 底边羽化高度（px）。> 0 时在底边绘制平滑透明度渐隐，使画面无缝融入下层模糊底。 */
    var bottomFadePx: Float = 0f
        set(value) {
            val clamped = value.coerceAtLeast(0f)
            if (field == clamped) return
            field = clamped
            updateFadeShader()
            invalidate()
        }

    init {
        scaleType = ScaleType.MATRIX
    }

    fun setFocus(next: LyricFrameFocus) {
        focus = next
        applyFocusMatrix()
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        applyFocusMatrix()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyFocusMatrix()
        updateFadeShader()
    }

    private fun updateFadeShader() {
        val h = height.toFloat()
        val fade = bottomFadePx.coerceAtMost(h)
        if (h <= 0f || fade <= 0f) {
            fadePaint.shader = null
            return
        }
        val startY = (h - fade).coerceAtLeast(0f)
        // 平滑三段 Alpha 曲线，模拟镜头景深失焦，避免底边出现硬切感。
        fadePaint.shader =
            LinearGradient(
                0f,
                startY,
                0f,
                h,
                intArrayOf(Color.BLACK, Color.argb(165, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
    }

    override fun onDraw(canvas: Canvas) {
        val fade = bottomFadePx
        if (fade <= 0f || width <= 0 || height <= 0) {
            super.onDraw(canvas)
            return
        }
        val save = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.onDraw(canvas)
        val startY = (height.toFloat() - fade).coerceAtLeast(0f)
        canvas.drawRect(0f, startY, width.toFloat(), height.toFloat(), fadePaint)
        canvas.restoreToCount(save)
    }

    private fun applyFocusMatrix() {
        val d = drawable ?: return
        val vw = width
        val vh = height
        val dw = d.intrinsicWidth
        val dh = d.intrinsicHeight
        if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return

        val viewAspect = vw.toFloat() / vh.toFloat()
        val imageAspect = dw.toFloat() / dh.toFloat()
        val rect = focus.normalizedRect(viewAspect, imageAspect)
        val srcL = rect.left * dw
        val srcT = rect.top * dh
        val srcW = (rect.width() * dw).coerceAtLeast(1f)
        val srcH = (rect.height() * dh).coerceAtLeast(1f)

        val scale = max(vw.toFloat() / srcW, vh.toFloat() / srcH)
        val scaledSrcW = srcW * scale
        val scaledSrcH = srcH * scale
        val dx = -srcL * scale + (vw - scaledSrcW) * 0.5f
        val dy = -srcT * scale + (vh - scaledSrcH) * 0.5f

        drawMatrix.setScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
        imageMatrix = drawMatrix
    }
}

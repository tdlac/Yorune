/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CallEqView.kt is part of Auxio.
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

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * 通话态顶部 3 根极细说话音柱：播放且有声时柔和律动，暂停或静默时立刻停动画归静（防掉电）。
 */
class CallEqView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val barPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

    private var phase = 0f
    private var active = false
    private var animator: ValueAnimator? = null

    fun setBarColor(color: Int) {
        barPaint.color = color
        invalidate()
    }

    fun setActive(running: Boolean) {
        if (active == running) return
        active = running
        if (running && isAttachedToWindow) {
            startAnim()
        } else {
            stopAnim()
            invalidate()
        }
    }

    private fun startAnim() {
        if (animator?.isRunning == true) return
        animator =
            ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
                duration = 1200L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    fun stopAnim() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) startAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val barW = 2.2f * density
        val gap = 2.6f * density
        val totalW = barW * 3f + gap * 2f
        val startX = (w - totalW) * 0.5f
        val minH = 3f * density
        val maxH = h * 0.88f

        for (i in 0 until 3) {
            val fraction =
                if (!active) 0f
                else ((sin(phase + i * 1.15f) + 1f) * 0.5f)
            val bh = minH + (maxH - minH) * fraction
            val x = startX + i * (barW + gap)
            val top = (h - bh) * 0.5f
            barPaint.alpha = if (active) (150 + (105 * fraction).toInt()) else 100
            canvas.drawRoundRect(x, top, x + barW, top + bh, barW * 0.5f, barW * 0.5f, barPaint)
        }
    }
}

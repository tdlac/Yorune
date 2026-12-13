/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CollapsedProgressLineView.kt is part of Auxio.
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
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * 沉浸歌词页控件收敛态专用贴底细进度线（2dp，无滑块圆点）。
 * 下层自带极淡暗底托衬，确保亮色画面/浅色主题下均具备清晰对比度。
 */
class CollapsedProgressLineView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val lineHeightPx = 2.5f * density

    private val backdropPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.BLACK, 28)
            style = Paint.Style.FILL
        }
    private val trackPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 46)
            style = Paint.Style.FILL
        }
    private val activePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field == clamped) return
            field = clamped
            invalidate()
        }

    fun setColors(activeColor: Int, trackColor: Int, backdropColor: Int) {
        activePaint.color = activeColor
        trackPaint.color = trackColor
        backdropPaint.color = backdropColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val top = (h - lineHeightPx).coerceAtLeast(0f)
        // 极淡暗底（略高出 2dp）防止亮图/浅底上细线发虚
        canvas.drawRect(0f, (top - 2f * density).coerceAtLeast(0f), w, h, backdropPaint)
        canvas.drawRect(0f, top, w, h, trackPaint)
        if (progress > 0f) {
            canvas.drawRect(0f, top, w * progress, h, activePaint)
        }
    }
}

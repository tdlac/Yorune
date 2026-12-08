/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ColorPickerView.kt is part of Auxio.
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
 
package org.oxycblt.auxio.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import kotlin.math.max
import kotlin.math.roundToInt
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 一个不依赖第三方库的 HSV 调色盘：上方是饱和度/明度平面，下方是色相条。
 *
 * 之所以手写：仓库里唯一的取色 UI 是强调色的预设色卡网格，而悬浮歌词要的是任意颜色。引入现成的取色 库会带来额外的许可证条目，且它的视觉和 Material3 Expressive 对不上。
 *
 * 交互契约：[setColor] 只播种不回调，避免初始化时把用户尚未确认的值写进预览；只有手指真正动过才触发 [onPick]。
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class ColorPickerView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {
    /** 当前色相 (0-360)。 */
    var hue: Float = 0f
        private set

    /** 当前饱和度 (0-1)。 */
    var saturation: Float = 0f
        private set

    /** 当前明度 (0-1)。 */
    var value: Float = 1f
        private set

    /** 颜色发生变化时回调，参数是不带透明度的 RGB。 */
    var onPick: ((Int) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val planeRect = RectF()
    private val hueRect = RectF()
    private val density = resources.displayMetrics.density
    private val thumbRadius = density * 10f
    private val planeInset =
        max(resources.getDimension(R.dimen.spacing_tiny), thumbRadius + density * 2f)
    private val hueStripHeight = density * 18f
    private val planeRadius = density * 12f
    private val stroke = density
    private val haloColor = 0x44000000
    private val borderColor by lazy {
        ColorUtils.setAlphaComponent(
            context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor,
            180,
        )
    }

    init {
        isSaveEnabled = false
    }

    /**
     * 播种当前颜色，不触发 [onPick]。
     *
     * @param argb 任意 ARGB，alpha 被忽略。
     */
    fun setColor(argb: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        invalidate()
    }

    /** 当前选中的 RGB（alpha 恒为 FF）。 */
    fun currentColor(): Int = Color.HSVToColor(hsvOf()) and 0x00FFFFFF

    private fun hsvOf() = floatArrayOf(hue, saturation, value)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = (density * 220f).roundToInt()
        val desiredHeight = (density * 210f).roundToInt()
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val bottomPad = max(planeInset * 0.5f, stroke * 4f)
        hueRect.set(planeInset, h - bottomPad - hueStripHeight, w - planeInset, h - bottomPad)
        planeRect.set(planeInset, planeInset * 0.6f, w - planeInset, hueRect.top - thumbRadius * 1.6f)
    }

    override fun onDraw(canvas: Canvas) {
        val hueRadius = hueStripHeight / 2f

        // 色相条：七段彩虹，两端同色保证 0 与 360 视觉上相接。
        paint.style = Paint.Style.FILL
        paint.shader =
            LinearGradient(
                hueRect.left,
                0f,
                hueRect.right,
                0f,
                intArrayOf(
                    Color.RED,
                    Color.YELLOW,
                    Color.GREEN,
                    Color.CYAN,
                    Color.BLUE,
                    Color.MAGENTA,
                    Color.RED,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        canvas.drawRoundRect(hueRect, hueRadius, hueRadius, paint)
        paint.shader = null
        borderPaint.color = borderColor
        borderPaint.strokeWidth = stroke
        canvas.drawRoundRect(hueRect, hueRadius, hueRadius, borderPaint)

        val hueX = hueRect.left + hueRect.width() * (hue / 360f).coerceIn(0f, 1f)
        val hueThumbR = hueStripHeight / 2f + stroke * 1.5f
        paint.color = haloColor
        canvas.drawCircle(hueX, hueRect.centerY(), hueThumbR + stroke, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(hueX, hueRect.centerY(), hueThumbR, paint)
        paint.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        canvas.drawCircle(hueX, hueRect.centerY(), hueThumbR - stroke * 2.5f, paint)

        // 明度/饱和度平面：底色取当前色相的全饱和色，再叠两层渐变。
        paint.shader =
            LinearGradient(
                planeRect.left,
                0f,
                planeRect.right,
                0f,
                Color.WHITE,
                Color.HSVToColor(floatArrayOf(hue, 1f, 1f)),
                Shader.TileMode.CLAMP,
            )
        canvas.drawRoundRect(planeRect, planeRadius, planeRadius, paint)
        paint.shader =
            LinearGradient(
                0f,
                planeRect.top,
                0f,
                planeRect.bottom,
                Color.TRANSPARENT,
                Color.BLACK,
                Shader.TileMode.CLAMP,
            )
        canvas.drawRoundRect(planeRect, planeRadius, planeRadius, paint)
        paint.shader = null
        canvas.drawRoundRect(planeRect, planeRadius, planeRadius, borderPaint)

        val thumbX = planeRect.left + planeRect.width() * saturation.coerceIn(0f, 1f)
        val thumbY = planeRect.bottom - planeRect.height() * value.coerceIn(0f, 1f)
        paint.color = haloColor
        canvas.drawCircle(thumbX, thumbY, thumbRadius + stroke * 1.2f, paint)
        paint.color = Color.HSVToColor(hsvOf())
        canvas.drawCircle(thumbX, thumbY, thumbRadius - stroke, paint)
        borderPaint.color = ContextCompat.getColor(context, android.R.color.white)
        borderPaint.strokeWidth = stroke * 2.5f
        canvas.drawCircle(thumbX, thumbY, thumbRadius, borderPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE -> {
                val handled = applyTouch(event.x, event.y)
                // 调色盘嵌在弹窗的滚动容器里，不拦住父容器就拖不出连续的颜色。
                if (handled) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return handled || super.onTouchEvent(event)
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
            else -> return super.onTouchEvent(event)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun applyTouch(x: Float, y: Float): Boolean {
        if (y >= hueRect.top - stroke * 4f) {
            hue =
                ((x - hueRect.left) / hueRect.width() * 360f).coerceIn(0f, 360f).let {
                    if (it == 360f) 0f else it
                }
            emit()
            return true
        }
        if (y < planeRect.top - stroke * 4f) return false
        saturation = ((x - planeRect.left) / planeRect.width()).coerceIn(0f, 1f)
        value = (1f - (y - planeRect.top) / planeRect.height()).coerceIn(0f, 1f)
        emit()
        return true
    }

    private fun emit() {
        invalidate()
        onPick?.invoke(currentColor())
    }
}

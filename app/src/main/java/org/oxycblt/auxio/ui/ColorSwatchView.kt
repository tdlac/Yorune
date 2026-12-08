/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ColorSwatchView.kt is part of Auxio.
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
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import kotlin.math.roundToInt
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 应用内唯一的取色色块：对比描边套着实心圆，选中时外圈换成主色并叠一个对勾。
 *
 * 之所以是 View 而不是 Material 的图标按钮：后者的容器会被压成透明，色块没处可画。做成公共 View 是 为了让 XML
 * 里排好的色板行和代码里生成的色板行共用同一套画法，不必各写一份 LayerDrawable。
 *
 * @author tdlac
 */
class ColorSwatchView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    AppCompatImageView(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val selectedRingInset = (4f * density).roundToInt()
    private val unselectedRingInset = (1f * density).roundToInt().coerceAtLeast(1)
    private val overlayInset =
        (SWATCH_OVERLAY_INSET_DP * density).roundToInt()

    init {
        scaleType = ScaleType.FIT_XY
        isClickable = true
        isFocusable = true
        val padding = resources.getDimensionPixelSize(R.dimen.spacing_tiny)
        setPadding(padding, padding, padding, padding)
        val touchable = resources.getDimensionPixelSize(R.dimen.size_touchable_small)
        minimumWidth = touchable
        minimumHeight = touchable
        val borderless = TypedValue()
        if (
            context.theme.resolveAttribute(
                AppCompatR.attr.selectableItemBackgroundBorderless,
                borderless,
                true,
            ) && borderless.resourceId != 0
        ) {
            setBackgroundResource(borderless.resourceId)
        }
    }

    /**
     * 重画这块色。
     *
     * @param color 填充色，alpha 原样使用。
     * @param selected 选中态：外圈变成主色，中间叠一个对勾。
     * @param overlayIconRes 中间图标的覆盖值；为空时选中用对勾、未选中不叠图标。
     * @param label 同时作为无障碍描述与长按提示，为空则保留已有的描述。
     */
    fun setColor(
        color: Int,
        selected: Boolean = false,
        overlayIconRes: Int? = null,
        label: String? = null,
    ) {
        if (label != null) {
            contentDescription = label
            TooltipCompat.setTooltipText(this, label)
        }
        setImageDrawable(buildSwatch(color, selected, overlayIconRes))
    }

    private fun buildSwatch(color: Int, selected: Boolean, overlayIconRes: Int?): Drawable {
        val outlineColor = context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor
        val ring =
            if (selected) {
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(
                        (2f * density).roundToInt().coerceAtLeast(2),
                        context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor,
                    )
                }
            } else {
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(outlineColor, 190))
                }
            }
        val fill =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (selected) {
                    setStroke(
                        (0.75f * density).roundToInt().coerceAtLeast(1),
                        ColorUtils.setAlphaComponent(outlineColor, 120),
                    )
                }
            }

        val inset = if (selected) selectedRingInset else unselectedRingInset
        val layers = mutableListOf<Drawable>(ring, InsetDrawable(fill, inset))
        val overlay = overlayIconRes ?: if (selected) R.drawable.ic_check_24 else null
        if (overlay != null) {
            val icon =
                ContextCompat.getDrawable(context, overlay)!!.mutate().apply {
                    setTint(
                        if (ColorUtils.calculateLuminance(color) >= 0.5f) Color.BLACK
                        else Color.WHITE
                    )
                }
            layers += InsetDrawable(icon, overlayInset)
        }
        return LayerDrawable(layers.toTypedArray())
    }

    companion object {
        private const val SWATCH_OVERLAY_INSET_DP = 10f

        /**
         * 往一个横向色板行末尾追加一颗色块，尺寸与 XML 里的色块一致。
         *
         * @param parent 色板行。
         * @param color 初始填充色；选中态与点击由调用方随后 [setColor] 决定。
         * @return 追加进去的色块
         */
        fun attach(parent: ViewGroup, color: Int): ColorSwatchView {
            val swatch = ColorSwatchView(parent.context)
            val size = parent.resources.getDimensionPixelSize(R.dimen.size_touchable_small)
            val margin = parent.resources.getDimensionPixelSize(R.dimen.spacing_tiny)
            swatch.layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = margin }
            parent.addView(swatch)
            swatch.setColor(color)
            return swatch
        }
    }
}

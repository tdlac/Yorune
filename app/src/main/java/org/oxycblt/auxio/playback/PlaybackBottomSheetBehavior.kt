/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackBottomSheetBehavior.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import org.oxycblt.auxio.R
import org.oxycblt.auxio.ui.BaseBottomSheetBehavior
import org.oxycblt.auxio.ui.CornerScale
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.replaceSystemBarInsetsCompat
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * The [BaseBottomSheetBehavior] for the playback bottom sheet. This bottom sheet
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaybackBottomSheetBehavior<V : View>(context: Context, attributeSet: AttributeSet?) :
    BaseBottomSheetBehavior<V>(context, attributeSet) {
    /**
     * 迷你条卡片的两层背景：一张不透明垫底，一张带描边的真背景。
     *
     * 不用 LayerDrawable：它的 setLayerInset / setLayerSize 只改状态、不会弄脏图层边界缓存， 而缓存只在自身 bounds
     * 变化时重算，逐帧改内缩根本不生效。这里自己拿着两张 shape， 边界由 [setInsets] 直接算给它们。
     */
    private class CardLayers(
        private val obscuring: MaterialShapeDrawable,
        private val shaped: MaterialShapeDrawable,
        private val surfaceBackdropColor: Int,
        private val maxFloatingWidthPx: Int,
    ) : Drawable(), Drawable.Callback {
        private var sideInset = 0
        private var bottomInset = 0
        private var safeLeft = 0
        private var safeRight = 0
        private var cardRatio = 0f
        private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val solidBackdropPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceBackdropColor }

        fun setInsets(side: Int, bottom: Int, left: Int, right: Int, ratio: Float) {
            if (
                sideInset == side &&
                    bottomInset == bottom &&
                    safeLeft == left &&
                    safeRight == right &&
                    cardRatio == ratio
            ) {
                return
            }
            sideInset = side
            bottomInset = bottom
            safeLeft = left
            safeRight = right
            cardRatio = ratio
            applyBounds(bounds)
            invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            applyBounds(bounds)
        }

        private fun applyBounds(bounds: Rect) {
            val baseLeft = bounds.left + safeLeft + sideInset
            val baseRight = bounds.right - safeRight - sideInset
            val availWidth = (baseRight - baseLeft).coerceAtLeast(0)
            val centeredExtra =
                if (maxFloatingWidthPx > 0 && availWidth > maxFloatingWidthPx && cardRatio > 0f) {
                    (((availWidth - maxFloatingWidthPx) / 2f) * cardRatio).toInt()
                } else {
                    0
                }
            for (layer in arrayOf(obscuring, shaped)) {
                layer.setBounds(
                    baseLeft + centeredExtra,
                    bounds.top,
                    baseRight - centeredExtra,
                    bounds.bottom - bottomInset,
                )
                layer.callback = callback
            }
            val cardBottom = (bounds.bottom - bottomInset).toFloat()
            val fadeTop = bounds.top.toFloat()
            backdropPaint.shader =
                LinearGradient(
                    0f,
                    fadeTop,
                    0f,
                    cardBottom,
                    intArrayOf(
                        Color.argb(
                            0,
                            Color.red(surfaceBackdropColor),
                            Color.green(surfaceBackdropColor),
                            Color.blue(surfaceBackdropColor),
                        ),
                        surfaceBackdropColor,
                    ),
                    null,
                    Shader.TileMode.CLAMP,
                )
        }

        override fun draw(canvas: Canvas) {
            if (cardRatio > 0.01f && bottomInset > 0) {
                val maskAlpha = (cardRatio * 255f).toInt().coerceIn(0, 255)
                val cardBottom = (bounds.bottom - bottomInset).toFloat()
                val isCenteredWide =
                    maxFloatingWidthPx > 0 &&
                        (bounds.width() - safeLeft - safeRight - sideInset * 2) > maxFloatingWidthPx
                val maskLeft =
                    if (isCenteredWide) shaped.bounds.left.toFloat() else bounds.left.toFloat()
                val maskRight =
                    if (isCenteredWide) shaped.bounds.right.toFloat() else bounds.right.toFloat()
                backdropPaint.alpha = maskAlpha
                solidBackdropPaint.alpha = maskAlpha
                canvas.drawRect(
                    maskLeft,
                    bounds.top.toFloat(),
                    maskRight,
                    cardBottom,
                    backdropPaint,
                )
                canvas.drawRect(
                    maskLeft,
                    cardBottom,
                    maskRight,
                    bounds.bottom.toFloat(),
                    solidBackdropPaint,
                )
            }
            obscuring.draw(canvas)
            shaped.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            obscuring.alpha = alpha
            shaped.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            obscuring.colorFilter = colorFilter
            shaped.colorFilter = colorFilter
        }

        override fun getOutline(outline: Outline) {
            val b = shaped.bounds
            if (b.width() > 0 && b.height() > 0) {
                outline.setRoundRect(b, shaped.topLeftCornerResolvedSize)
            } else {
                shaped.getOutline(outline)
            }
        }

        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

        override fun invalidateDrawable(who: Drawable) = invalidateSelf()

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) =
            scheduleSelf(what, `when`)

        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
    }

    lateinit var sheetBackgroundDrawable: MaterialShapeDrawable
    private var sheetCardLayers: CardLayers? = null
    private val cardSideInset = context.getDimenPixels(R.dimen.spacing_small)
    private val cardFloatInset = context.getDimenPixels(R.dimen.spacing_medium)
    private val cardStrokeWidth = 0.85f * context.resources.displayMetrics.density
    private val maxFloatingWidthPx = (640f * context.resources.displayMetrics.density).toInt()
    private var safeInsetLeft = 0
    private var safeInsetRight = 0

    fun makeBackgroundDrawable(context: Context) {
        sheetBackgroundDrawable =
            MaterialShapeDrawable.createWithElevationOverlay(context).apply {
                fillColor = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow)
                // 收起态是浮起的卡片，四角都要圆；展开时由 setCardRatio 把描边收掉。
                val cornerScale = uiSettings.cornerScale
                shapeAppearanceModel =
                    if (cornerScale != CornerScale.NONE) {
                        // 半径仍从原样式取，只是把「只圆上两角」的 overlay 换成四角，并按全局圆角尺度缩放。
                        val baseCornerSize =
                            MaterialShapeDrawable(
                                    ShapeAppearanceModel.builder(
                                            context,
                                            R.style.ShapeAppearance_Auxio_BottomSheet,
                                            MR.style.ShapeAppearanceOverlay_Material3_Corner_Top,
                                        )
                                        .build()
                                )
                                .topLeftCornerResolvedSize
                        val scaledCornerSize = cornerScale.scaleRadius(baseCornerSize)
                        ShapeAppearanceModel.Builder()
                            .setAllCorners(CornerFamily.ROUNDED, scaledCornerSize)
                            .build()
                    } else {
                        ShapeAppearanceModel.Builder().build()
                    }
                val hairlineAlpha = if (context.isNight) 32 else 24
                val onSurface = context.getAttrColorCompat(MR.attr.colorOnSurface).defaultColor
                setStrokeColor(
                    ColorStateList.valueOf(ColorUtils.setAlphaComponent(onSurface, hairlineAlpha))
                )
            }
    }

    /**
     * 方向 B 细化稿的迷你条：收起时整块 sheet 内缩成一张浮起的卡片，随展开进度回到通栏。
     *
     * sheet 视图始终和屏幕等高、收起时整体下移出屏（实测 0,2290-1200,4898），画布底边在屏幕外 两千多像素，所以底部内缩必须按「可见底边」算，按画布底算等于没缩。
     *
     * @param ratio 1 表示完全收起，0 表示面板已经接管屏幕。
     */
    fun setCardRatio(ratio: Float) {
        val layers = sheetCardLayers ?: return
        // 这张 drawable 就是 sheet 的 background，它的 callback 即 sheet 本身。
        val sheet = layers.callback as? View ?: return
        val parentHeight = (sheet.parent as? View)?.height ?: return
        val cardBottom = parentHeight - sheet.top - (cardFloatInset * ratio).toInt()
        layers.setInsets(
            (cardSideInset * ratio).toInt(),
            (layers.bounds.height() - cardBottom).coerceAtLeast(0),
            safeInsetLeft,
            safeInsetRight,
            ratio,
        )
        sheetBackgroundDrawable.strokeWidth = cardStrokeWidth * ratio
        sheet.invalidateOutline()
    }

    init {
        isHideable = true
    }

    override fun getIdealBarHeight(context: Context) =
        context.getDimenPixels(R.dimen.size_touchable_large)

    // Hack around issue where the playback sheet will try to intercept nested scrolling events
    // before the queue sheet.
    override fun onInterceptTouchEvent(parent: CoordinatorLayout, child: V, event: MotionEvent) =
        super.onInterceptTouchEvent(parent, child, event) && state != STATE_EXPANDED

    // Note: This is an extension to Auxio's vendored BottomSheetBehavior
    override fun isHideableWhenDragging() = false

    override fun createBackground(context: Context, uiSettings: UISettings): Drawable {
        // Resolve the host activity's page surface color (not the playback overlay's warm surface)
        // so the bottom fade beneath the floating mini bar blends seamlessly with the library page.
        val hostSurfaceColor =
            (context as? android.view.ContextThemeWrapper)?.baseContext
                ?.getAttrColorCompat(MR.attr.colorSurface)?.defaultColor
                ?: context.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        return CardLayers(
                // Add another colored background so that there is always an obscuring
                // element even as the actual "background" element is faded out.
                MaterialShapeDrawable(sheetBackgroundDrawable.shapeAppearanceModel).apply {
                    fillColor = sheetBackgroundDrawable.fillColor
                },
                sheetBackgroundDrawable,
                hostSurfaceColor,
                maxFloatingWidthPx,
            )
            .also { sheetCardLayers = it }
    }

    override fun applyWindowInsets(child: View, insets: WindowInsets): WindowInsets {
        super.applyWindowInsets(child, insets)
        // Keep expandedOffset at 0 so the expanded playback sheet covers the status bar area
        // completely (preventing underlying page content from bleeding through y=0..bars.top).
        // PlaybackPanelFragment consumes bars.top as internal top padding.
        val bars = insets.systemBarInsetsCompat
        safeInsetLeft = bars.left
        safeInsetRight = bars.right
        expandedOffset = 0
        return insets.replaceSystemBarInsetsCompat(
            bars.left,
            bars.top,
            bars.right,
            bars.bottom,
        )
    }
}

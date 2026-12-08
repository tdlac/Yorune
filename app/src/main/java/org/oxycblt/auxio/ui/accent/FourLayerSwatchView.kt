/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FourLayerSwatchView.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.R as AppCompatR
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import kotlin.math.min
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * Renders an Editorial Mini-UI Palette Tile reflecting the 60-30-10 spatial proportions of the
 * 4 color layers (Canvas background, Container cards, Primary playback accent, Secondary pill).
 * Avoids any allocation during [onDraw].
 */
class FourLayerSwatchView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    private var canvasColor: Int = Color.TRANSPARENT
    private var containerColor: Int = Color.TRANSPARENT
    private var primaryColor: Int = Color.TRANSPARENT
    private var secondaryColor: Int = Color.TRANSPARENT
    private var outerStrokeColor: Int = Color.TRANSPARENT
    private var innerStrokeColor: Int = Color.TRANSPARENT
    private var inkPrimaryColor: Int = Color.TRANSPARENT
    private var inkSecondaryColor: Int = Color.TRANSPARENT
    private var trackBgColor: Int = Color.TRANSPARENT

    private var hasData = false
    private var isDynamicMode = false
    private var dynamicIconTint: Int = Color.TRANSPARENT

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val tileRect = RectF()
    private val topCardRect = RectF()
    private val titleBarRect = RectF()
    private val subBarRect = RectF()
    private val secPillRect = RectF()
    private val playStripRect = RectF()
    private val trackBgRect = RectF()
    private val trackActiveRect = RectF()

    private val dynamicDrawable by lazy {
        ContextCompat.getDrawable(context, R.drawable.ic_accent_dynamic_24)?.mutate()
    }

    fun bindFourLayer(
        layers: AccentPalette.AccentLayerSeeds,
        selected: Boolean = false,
        isCustom: Boolean = false,
        label: String? = null,
    ) {
        this.isDynamicMode = false
        applyResolvedColors(
            canvas = layers.canvas,
            container = layers.container,
            primary = layers.primary,
            secondary = layers.secondary,
        )
        if (label != null) {
            contentDescription = label
        }
        invalidate()
    }

    fun bindDynamic(selected: Boolean = false, label: String? = null) {
        this.isDynamicMode = true
        val canvas = context.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        val container = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
        val primary = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val secondary = context.getAttrColorCompat(MR.attr.colorSecondary).defaultColor
        applyResolvedColors(
            canvas = canvas,
            container = container,
            primary = primary,
            secondary = secondary,
        )
        dynamicIconTint = primary
        if (label != null) {
            contentDescription = label
        }
        invalidate()
    }

    private fun applyResolvedColors(canvas: Int, container: Int, primary: Int, secondary: Int) {
        hasData = true
        canvasColor = canvas
        containerColor = container
        primaryColor = primary
        secondaryColor = secondary

        val isLightCanvas = ColorUtils.calculateLuminance(canvas) > 0.45
        outerStrokeColor =
            if (isLightCanvas) ColorUtils.blendARGB(canvas, Color.BLACK, 0.10f)
            else ColorUtils.blendARGB(canvas, Color.WHITE, 0.14f)

        val isLightContainer = ColorUtils.calculateLuminance(container) > 0.45
        innerStrokeColor =
            if (isLightContainer) ColorUtils.blendARGB(container, Color.BLACK, 0.08f)
            else ColorUtils.blendARGB(container, Color.WHITE, 0.10f)

        val inkBase = if (isLightContainer) 0xFF1F1F1F.toInt() else 0xFFF2F2F2.toInt()
        inkPrimaryColor = ColorUtils.setAlphaComponent(inkBase, 140)
        inkSecondaryColor = ColorUtils.setAlphaComponent(inkBase, 68)
        trackBgColor = ColorUtils.setAlphaComponent(inkBase, 46)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultW = (112f * density).toInt()
        val defaultH = (56f * density).toInt()
        setMeasuredDimension(
            resolveSize(defaultW, widthMeasureSpec),
            resolveSize(defaultH, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasData) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val outerStroke = (0.75f * density).coerceAtLeast(1f)
        val halfStroke = outerStroke * 0.5f
        tileRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
        val tileRadius = (min(w, h) * 0.20f).coerceIn(6f * density, 10f * density)

        // Layer 1: Canvas background
        fillPaint.color = canvasColor
        canvas.drawRoundRect(tileRect, tileRadius, tileRadius, fillPaint)
        strokePaint.color = outerStrokeColor
        strokePaint.strokeWidth = outerStroke
        canvas.drawRoundRect(tileRect, tileRadius, tileRadius, strokePaint)

        // Inner layout metrics scaled cleanly for both 56dp picker tiles and 36dp template chips
        val pad = (h * 0.10f).coerceIn(3f * density, 5.5f * density)
        val gap = (h * 0.07f).coerceIn(2f * density, 4f * density)
        val innerLeft = pad
        val innerRight = w - pad
        val innerTop = pad
        val innerBottom = h - pad
        val innerHeight = (innerBottom - innerTop - gap).coerceAtLeast(1f)
        val topCardH = innerHeight * 0.60f
        val playStripH = innerHeight * 0.40f
        val innerRadius = (tileRadius * 0.60f).coerceIn(4f * density, 6f * density)

        // Layer 2: Upper Container surface card
        topCardRect.set(innerLeft, innerTop, innerRight, innerTop + topCardH)
        fillPaint.color = containerColor
        canvas.drawRoundRect(topCardRect, innerRadius, innerRadius, fillPaint)
        strokePaint.color = innerStrokeColor
        strokePaint.strokeWidth = (0.5f * density).coerceAtLeast(0.75f)
        canvas.drawRoundRect(topCardRect, innerRadius, innerRadius, strokePaint)

        // Abstract title/subtitle bars & Layer 4 secondary badge inside top card
        val cardPadH = (topCardRect.height() * 0.22f).coerceAtLeast(3f * density)
        val barH1 = (topCardRect.height() * 0.16f).coerceIn(2f * density, 3.5f * density)
        val barH2 = (topCardRect.height() * 0.12f).coerceIn(1.5f * density, 2.5f * density)
        val barGap = (topCardRect.height() * 0.12f).coerceAtLeast(1.5f * density)
        val barsTotalH = barH1 + barGap + barH2
        val barsTop = topCardRect.centerY() - barsTotalH * 0.5f

        val pillW = (topCardRect.width() * 0.22f).coerceIn(10f * density, 18f * density)
        val pillH = (topCardRect.height() * 0.46f).coerceIn(5f * density, 10f * density)
        val pillRight = topCardRect.right - cardPadH
        val pillLeft = pillRight - pillW
        val pillTop = topCardRect.centerY() - pillH * 0.5f

        val barsLeft = topCardRect.left + cardPadH
        val barsMaxRight = (pillLeft - cardPadH * 0.8f).coerceAtLeast(barsLeft + 6f * density)
        val barsAvailW = barsMaxRight - barsLeft

        titleBarRect.set(barsLeft, barsTop, barsLeft + barsAvailW * 0.78f, barsTop + barH1)
        fillPaint.color = inkPrimaryColor
        canvas.drawRoundRect(titleBarRect, barH1 * 0.5f, barH1 * 0.5f, fillPaint)

        subBarRect.set(
            barsLeft,
            barsTop + barH1 + barGap,
            barsLeft + barsAvailW * 0.48f,
            barsTop + barsTotalH,
        )
        fillPaint.color = inkSecondaryColor
        canvas.drawRoundRect(subBarRect, barH2 * 0.5f, barH2 * 0.5f, fillPaint)

        if (isDynamicMode) {
            dynamicDrawable?.let { d ->
                val iconSize = (topCardRect.height() * 0.56f).toInt().coerceAtLeast(10)
                val cx = (pillLeft + pillRight) * 0.5f
                val cy = topCardRect.centerY()
                val half = iconSize / 2
                d.setTint(dynamicIconTint)
                d.setBounds(
                    (cx - half).toInt(),
                    (cy - half).toInt(),
                    (cx + half).toInt(),
                    (cy + half).toInt(),
                )
                d.draw(canvas)
            }
        } else {
            secPillRect.set(pillLeft, pillTop, pillRight, pillTop + pillH)
            fillPaint.color = secondaryColor
            canvas.drawRoundRect(secPillRect, pillH * 0.5f, pillH * 0.5f, fillPaint)
        }

        // Layer 2 + Layer 3: Lower miniature playback strip with Primary track & play dot
        val stripTop = topCardRect.bottom + gap
        playStripRect.set(innerLeft, stripTop, innerRight, stripTop + playStripH)
        fillPaint.color = containerColor
        canvas.drawRoundRect(playStripRect, innerRadius, innerRadius, fillPaint)

        val dotRadius = (playStripH * 0.30f).coerceIn(2.5f * density, 5f * density)
        val dotCx = playStripRect.right - cardPadH - dotRadius
        val dotCy = playStripRect.centerY()
        fillPaint.color = primaryColor
        canvas.drawCircle(dotCx, dotCy, dotRadius, fillPaint)

        val trackLeft = playStripRect.left + cardPadH
        val trackRight = (dotCx - dotRadius - cardPadH * 0.7f).coerceAtLeast(trackLeft + 8f * density)
        val trackH = (playStripH * 0.20f).coerceIn(2f * density, 3.2f * density)
        val trackTop = playStripRect.centerY() - trackH * 0.5f
        trackBgRect.set(trackLeft, trackTop, trackRight, trackTop + trackH)
        fillPaint.color = trackBgColor
        canvas.drawRoundRect(trackBgRect, trackH * 0.5f, trackH * 0.5f, fillPaint)

        trackActiveRect.set(
            trackLeft,
            trackTop,
            trackLeft + (trackRight - trackLeft) * 0.56f,
            trackTop + trackH,
        )
        fillPaint.color = primaryColor
        canvas.drawRoundRect(trackActiveRect, trackH * 0.5f, trackH * 0.5f, fillPaint)
    }
}

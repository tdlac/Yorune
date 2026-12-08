/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FourLayerPreviewBinder.kt is part of Auxio.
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

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.R as MR
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ViewFourLayerPreviewBinding
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * Shared binder for [ViewFourLayerPreviewBinding] used in both [AccentCustomizeDialog] and
 * [CustomColorDialog] to render a live 4-layer theme preview.
 */
object FourLayerPreviewBinder {

    fun bindLayers(
        binding: ViewFourLayerPreviewBinding,
        layers: AccentPalette.AccentLayerSeeds,
        dark: Boolean,
        black: Boolean = false,
        subtitleOverride: String? = null,
        showLegend: Boolean = true,
    ) {
        val palette = AccentPalette.deriveScheme(layers, dark = dark, black = black)
        val density = binding.root.resources.displayMetrics.density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)

        binding.previewCanvasCard.setCardBackgroundColor(palette.surface)
        binding.previewCanvasCard.strokeColor = palette.outlineVariant

        binding.previewContainerCard.setCardBackgroundColor(palette.surfaceContainerLow)
        binding.previewContainerCard.strokeColor = palette.outlineVariant

        binding.previewCoverBadge.backgroundTintList =
            ColorStateList.valueOf(palette.primaryContainer)
        binding.previewCoverIcon.imageTintList =
            ColorStateList.valueOf(palette.onPrimaryContainer)

        binding.previewTitle.setTextColor(palette.onSurface)
        binding.previewSubtitle.setTextColor(palette.onSurfaceVariant)
        binding.previewSubtitle.text =
            subtitleOverride ?: binding.root.context.getString(R.string.accent_preview_subtitle)

        binding.previewSecondaryChip.backgroundTintList =
            ColorStateList.valueOf(palette.secondaryContainer)
        binding.previewSecondaryChip.setTextColor(palette.onSecondaryContainer)

        binding.previewPlaybackBar.setCardBackgroundColor(palette.playbackSurface)
        binding.previewPlaybackBar.strokeColor = palette.playbackOutline
        binding.previewPlaybackTrackBg.backgroundTintList =
            ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(palette.playbackOnSurfaceVariant, 56)
            )
        binding.previewPlaybackTrack.backgroundTintList =
            ColorStateList.valueOf(palette.playbackAccent)
        binding.previewPlaybackLabel.setTextColor(palette.playbackOnSurfaceVariant)
        binding.previewPlayBtn.backgroundTintList = ColorStateList.valueOf(palette.playbackAccent)
        binding.previewPlayIcon.imageTintList = ColorStateList.valueOf(palette.playbackOnAccent)

        binding.previewLegendRow.isVisible = showLegend
        if (showLegend) {
            bindDot(binding.legendDotCanvas, palette.surface, palette.outlineVariant, strokePx)
            bindDot(
                binding.legendDotContainer,
                palette.surfaceContainerLow,
                palette.outlineVariant,
                strokePx,
            )
            bindDot(binding.legendDotPrimary, palette.primary, palette.outlineVariant, strokePx)
            bindDot(binding.legendDotSecondary, palette.secondary, palette.outlineVariant, strokePx)
        }
    }

    fun bindDynamic(binding: ViewFourLayerPreviewBinding) {
        val ctx = binding.root.context
        val surface = ctx.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        val container = ctx.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
        val outline = ctx.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor
        val onSurface = ctx.getAttrColorCompat(MR.attr.colorOnSurface).defaultColor
        val onVariant = ctx.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor
        val primary = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val onPrimary = ctx.getAttrColorCompat(MR.attr.colorOnPrimary).defaultColor
        val primaryContainer = ctx.getAttrColorCompat(MR.attr.colorPrimaryContainer).defaultColor
        val onPrimaryContainer = ctx.getAttrColorCompat(MR.attr.colorOnPrimaryContainer).defaultColor
        val secContainer = ctx.getAttrColorCompat(MR.attr.colorSecondaryContainer).defaultColor
        val onSecContainer = ctx.getAttrColorCompat(MR.attr.colorOnSecondaryContainer).defaultColor

        binding.previewCanvasCard.setCardBackgroundColor(surface)
        binding.previewCanvasCard.strokeColor = outline
        binding.previewContainerCard.setCardBackgroundColor(container)
        binding.previewContainerCard.strokeColor = outline
        binding.previewCoverBadge.backgroundTintList = ColorStateList.valueOf(primaryContainer)
        binding.previewCoverIcon.imageTintList = ColorStateList.valueOf(onPrimaryContainer)
        binding.previewTitle.setTextColor(onSurface)
        binding.previewSubtitle.setTextColor(onVariant)
        binding.previewSubtitle.text = ctx.getString(R.string.accent_preview_dynamic_desc)
        binding.previewSecondaryChip.backgroundTintList = ColorStateList.valueOf(secContainer)
        binding.previewSecondaryChip.setTextColor(onSecContainer)

        binding.previewPlaybackBar.setCardBackgroundColor(container)
        binding.previewPlaybackBar.strokeColor = outline
        binding.previewPlaybackTrackBg.backgroundTintList =
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(onVariant, 56))
        binding.previewPlaybackTrack.backgroundTintList = ColorStateList.valueOf(primary)
        binding.previewPlaybackLabel.setTextColor(onVariant)
        binding.previewPlayBtn.backgroundTintList = ColorStateList.valueOf(primary)
        binding.previewPlayIcon.imageTintList = ColorStateList.valueOf(onPrimary)
        binding.previewLegendRow.isVisible = false
    }

    fun bindDot(view: View, fillColor: Int, strokeColor: Int, strokeWidthPx: Int) {
        view.background =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fillColor)
                setStroke(strokeWidthPx, strokeColor)
            }
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricTrackSheetDialog.kt is part of Auxio.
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

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemLyricTrackOptionBinding
import org.oxycblt.auxio.databinding.SheetLyricTrackBinding
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.LyricBundle
import org.oxycblt.auxio.playback.lyrics.LyricDisplayMode
import org.oxycblt.auxio.playback.lyrics.LyricTrack
import org.oxycblt.auxio.playback.lyrics.ResolvedLyric
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.isNight

/** Bottom sheet allowing the user to switch between bilingual and single-language lyric tracks. */
@AndroidEntryPoint
class LyricTrackSheetDialog : ViewBindingBottomSheetDialogFragment<SheetLyricTrackBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()

    override fun onCreateBinding(inflater: LayoutInflater) =
        SheetLyricTrackBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        dialog
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.playback_surface))
    }

    override fun onBindingCreated(binding: SheetLyricTrackBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playbackModel.currentLyricBundle.collect { render() } }
                launch { playbackModel.resolvedLyric.collect { render() } }
                launch { playbackModel.playbackAccent.collect { render() } }
            }
        }
        render()
    }

    private fun render() {
        val binding = binding ?: return
        val bundle = playbackModel.currentLyricBundle.value
        val resolved = playbackModel.resolvedLyric.value
        val container = binding.lyricTrackOptionsContainer
        container.removeAllViews()

        if (bundle.isEmpty) {
            dismissAllowingStateLoss()
            return
        }

        val ctx = binding.root.context
        val isNight = ctx.isNight
        val rawAccent =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        val surfaceBg = ContextCompat.getColor(ctx, R.color.playback_surface)
        val accent =
            AccentPalette.playbackColorsForSurface(rawAccent, dark = isNight, background = surfaceBg)
                .accent
        val outline =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                .defaultColor
        val mutedIcon =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                .defaultColor
        val cardSurface = ContextCompat.getColor(ctx, R.color.playback_surface_container)
        val pillSurface = ContextCompat.getColor(ctx, R.color.playback_surface_high)

        val options = buildOptions(bundle, resolved)
        val inflater = LayoutInflater.from(ctx)
        val density = ctx.resources.displayMetrics.density

        for (option in options) {
            val itemBinding = ItemLyricTrackOptionBinding.inflate(inflater, container, false)
            itemBinding.lyricTrackTitle.text = option.title
            itemBinding.lyricTrackSubtitle.text = option.subtitle
            itemBinding.lyricTrackBadge.text = option.badge

            val selected = option.selected
            itemBinding.lyricTrackCard.strokeColor = if (selected) accent else outline
            itemBinding.lyricTrackCard.strokeWidth = ((if (selected) 1.5f else 1f) * density).toInt()
            itemBinding.lyricTrackCard.setCardBackgroundColor(
                if (selected) ColorUtils.blendARGB(cardSurface, accent, 0.12f) else cardSurface
            )

            itemBinding.lyricTrackIconBg.background =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(
                        if (selected) ColorUtils.setAlphaComponent(accent, 36)
                        else ColorUtils.setAlphaComponent(mutedIcon, 22)
                    )
                }
            itemBinding.lyricTrackIcon.imageTintList =
                ColorStateList.valueOf(if (selected) accent else mutedIcon)

            itemBinding.lyricTrackBadge.setTextColor(if (selected) accent else mutedIcon)
            itemBinding.lyricTrackBadge.background =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f * density
                    setColor(
                        if (selected) ColorUtils.setAlphaComponent(accent, 32) else pillSurface
                    )
                }

            itemBinding.lyricTrackCard.setOnClickListener {
                option.onClick()
                dismiss()
            }
            container.addView(itemBinding.root)
        }
    }

    private data class TrackOption(
        val title: String,
        val subtitle: String,
        val badge: String,
        val selected: Boolean,
        val onClick: () -> Unit,
    )

    private fun buildOptions(bundle: LyricBundle, resolved: ResolvedLyric): List<TrackOption> {
        val ctx = requireContext()
        val (primary, secondary) = bundle.pairPrimaryAndSecondary()
        val options = mutableListOf<TrackOption>()

        if (primary != null && secondary != null) {
            val priName = primary.language.displayName(ctx)
            val secName = secondary.language.displayName(ctx)
            val pairSubtitle =
                listOfNotNull(primary.fileName, secondary.fileName)
                    .joinToString(" + ")
                    .ifBlank { ctx.getString(R.string.fmt_lyric_bilingual_pair, priName, secName) }
            val pairBadge =
                "${primary.ext.uppercase(Locale.ROOT)} + ${secondary.ext.uppercase(Locale.ROOT)}"

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.lbl_lyric_mode_bilingual),
                    subtitle = pairSubtitle,
                    badge = pairBadge,
                    selected =
                        resolved.effectiveMode == LyricDisplayMode.BILINGUAL &&
                            resolved.activeTrack == null,
                    onClick = { playbackModel.setLyricDisplayMode(LyricDisplayMode.BILINGUAL) },
                )
            )

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.fmt_lyric_only_track, priName),
                    subtitle = primary.fileName ?: priName,
                    badge = primary.ext.uppercase(Locale.ROOT),
                    selected = resolved.activeTrack?.id == primary.id,
                    onClick = { playbackModel.setLyricDisplayMode(LyricDisplayMode.ORIGINAL_ONLY) },
                )
            )

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.fmt_lyric_only_track, secName),
                    subtitle = secondary.fileName ?: secName,
                    badge = secondary.ext.uppercase(Locale.ROOT),
                    selected = resolved.activeTrack?.id == secondary.id,
                    onClick = {
                        playbackModel.setLyricDisplayMode(LyricDisplayMode.TRANSLATION_ONLY)
                    },
                )
            )

            // Extra 3rd+ tracks if any
            for (extra in bundle.tracks) {
                if (extra.id == primary.id || extra.id == secondary.id) continue
                options.add(singleTrackOption(extra, resolved))
            }
        } else {
            for (track in bundle.tracks) {
                options.add(singleTrackOption(track, resolved))
            }
        }
        return options
    }

    private fun singleTrackOption(track: LyricTrack, resolved: ResolvedLyric): TrackOption {
        val ctx = requireContext()
        val langName = track.language.displayName(ctx)
        return TrackOption(
            title = ctx.getString(R.string.fmt_lyric_only_track, langName),
            subtitle = track.fileName ?: langName,
            badge = track.ext.uppercase(Locale.ROOT),
            selected = resolved.activeTrack?.id == track.id,
            onClick = { playbackModel.selectLyricTrack(track.id) },
        )
    }

    companion object {
        const val TAG = "LyricTrackSheetDialog"

        fun newInstance() = LyricTrackSheetDialog()
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackCustomizeSheet.kt is part of Auxio.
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

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.SheetPlaybackCustomizeBinding
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.ui.accent.PlaybackAccent
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.systemBarInsetsCompat

/** In-place editor for the playback panel layout and its configurable content. */
@AndroidEntryPoint
class PlaybackCustomizeSheet :
    ViewBindingBottomSheetDialogFragment<SheetPlaybackCustomizeBinding>() {
    @Inject lateinit var playbackSettings: PlaybackSettings
    private val playbackModel: PlaybackViewModel by activityViewModels()

    override fun onCreateBinding(inflater: LayoutInflater) =
        SheetPlaybackCustomizeBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        dialog
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.playback_surface))
    }

    override fun onBindingCreated(
        binding: SheetPlaybackCustomizeBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.playbackCustomizeReset.setOnClickListener { confirmReset() }
        binding.playbackPresetCover.setOnClickListener {
            playbackSettings.layoutPreset = PlaybackLayoutPreset.COVER_FIRST
        }
        binding.playbackPresetLyrics.setOnClickListener {
            playbackSettings.layoutPreset = PlaybackLayoutPreset.LYRICS_FIRST
        }
        binding.playbackBottomActionsEntry.setOnClickListener { showActionsEditor() }
        binding.playbackCoverAccentEntry.setOnClickListener {
            binding.playbackCoverAccentSwitch.toggle()
        }
        binding.playbackCoverAccentSwitch.isChecked = playbackModel.coverAccentEnabled.value
        binding.playbackCoverAccentSwitch.setOnCheckedChangeListener { _, enabled ->
            playbackSettings.coverAccentEnabled = enabled
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playbackModel.layoutPreset.collect { render() } }
                launch { playbackModel.bottomActions.collect { render() } }
                launch {
                    playbackModel.coverAccentEnabled.collect { enabled ->
                        if (binding.playbackCoverAccentSwitch.isChecked != enabled) {
                            binding.playbackCoverAccentSwitch.isChecked = enabled
                        }
                    }
                }
                launch { playbackModel.playbackAccent.collect { render() } }
            }
        }
        render()
    }

    private fun render() {
        val binding = binding ?: return
        val preset =
            if (playbackModel.layoutPreset.value == PlaybackLayoutPreset.LYRICS_FIRST) {
                PlaybackLayoutPreset.LYRICS_FIRST
            } else {
                PlaybackLayoutPreset.COVER_FIRST
            }
        val actions = playbackModel.bottomActions.value
        val isNight = requireContext().isNight
        val rawAccent =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        val ctx = binding.root.context
        val surfaceBg = ContextCompat.getColor(ctx, R.color.playback_surface)
        val accent =
            AccentPalette.playbackColorsForSurface(rawAccent, dark = isNight, background = surfaceBg)
                .accent
        val outline =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutline).defaultColor
        val mutedIcon =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                .defaultColor
        val baseCardBg = ContextCompat.getColor(ctx, R.color.playback_surface_container)
        val unselectedIconBg = ContextCompat.getColor(ctx, R.color.playback_surface_high)

        stylePresetCard(
            card = binding.playbackPresetCover,
            iconBg = binding.playbackPresetCoverIconBg,
            icon = binding.playbackPresetCoverIcon,
            selected = preset == PlaybackLayoutPreset.COVER_FIRST,
            accent = accent,
            outline = outline,
            mutedIcon = mutedIcon,
            baseCardBg = baseCardBg,
            unselectedIconBg = unselectedIconBg,
        )
        stylePresetCard(
            card = binding.playbackPresetLyrics,
            iconBg = binding.playbackPresetLyricsIconBg,
            icon = binding.playbackPresetLyricsIcon,
            selected = preset == PlaybackLayoutPreset.LYRICS_FIRST,
            accent = accent,
            outline = outline,
            mutedIcon = mutedIcon,
            baseCardBg = baseCardBg,
            unselectedIconBg = unselectedIconBg,
        )

        binding.playbackLyricsFirstHint.isVisible = false

        binding.playbackBottomActionsSummary.text =
            getString(
                R.string.fmt_playback_actions_summary,
                actions.size,
                actions.joinToString(" · ") { getString(it.labelRes) }.ifEmpty { "—" },
            )
        PlaybackAccent.applyForSurface(binding.root, rawAccent, dark = isNight)
    }

    private fun stylePresetCard(
        card: MaterialCardView,
        iconBg: View,
        icon: ImageView,
        selected: Boolean,
        accent: Int,
        outline: Int,
        mutedIcon: Int,
        baseCardBg: Int,
        unselectedIconBg: Int,
    ) {
        val density = resources.displayMetrics.density
        card.strokeWidth = if (selected) (1.5f * density).toInt().coerceAtLeast(1) else 1.dp
        card.strokeColor = if (selected) accent else outline
        card.setCardBackgroundColor(
            if (selected) {
                ColorUtils.compositeColors(ColorUtils.setAlphaComponent(accent, 22), baseCardBg)
            } else {
                baseCardBg
            }
        )
        iconBg.background =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (selected) ColorUtils.setAlphaComponent(accent, 38) else unselectedIconBg
                )
            }
        icon.imageTintList = ColorStateList.valueOf(if (selected) accent else mutedIcon)
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_customize_playback)
            .setMessage(R.string.lbl_restore_playback_defaults_confirm)
            .setNegativeButton(R.string.lbl_cancel, null)
            .setPositiveButton(R.string.lbl_reset) { _, _ ->
                playbackSettings.layoutPreset = PlaybackLayoutPreset.DEFAULT
                playbackSettings.bottomActions = PlaybackBottomAction.DEFAULT
                playbackSettings.coverAccentEnabled = false
            }
            .show()
    }

    private fun showActionsEditor() {
        if (childFragmentManager.findFragmentByTag(PlaybackActionsDialog.TAG) == null) {
            PlaybackActionsDialog().show(childFragmentManager, PlaybackActionsDialog.TAG)
        }
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        const val TAG = "playback_customize"
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EqualizerFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.equalizer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import com.google.android.material.chip.Chip
import com.google.android.material.slider.Slider
import com.google.android.material.transition.MaterialFadeThrough
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlin.math.roundToInt
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ChipEqualizerPresetBinding
import org.oxycblt.auxio.databinding.FragmentEqualizerBinding
import org.oxycblt.auxio.databinding.ItemEqualizerBandBinding
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * Per-output equalizer controls. The effect itself lives with the playback service, so this page
 * only drives it and renders what the audio output reports.
 */
@AndroidEntryPoint
class EqualizerFragment : ViewBindingFragment<FragmentEqualizerBinding>() {
    private val model: EqualizerViewModel by viewModels()

    private val bandRows = mutableListOf<BandRow>()
    private var bandSignature: List<Pair<Int, Int>> = emptyList()
    private var renderedPresets: List<String> = emptyList()
    private var boundState: EqualizerState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentEqualizerBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentEqualizerBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.equalizerToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.equalizerToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        binding.equalizerToolbar.inflateMenu(R.menu.equalizer)
        binding.equalizerToolbar.setOnMenuItemClickListener(::onMenuItemClick)

        binding.equalizerEnabled.setOnCheckedChangeListener { _, checked ->
            // Guard against the callback fired while syncing the switch with the state.
            if (boundState?.enabled != checked) {
                model.setEnabled(checked)
            }
        }

        val baseBottomPadding = resources.getDimensionPixelSize(R.dimen.spacing_large)
        binding.equalizerScroll.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.systemBarInsetsCompat
            view.applySafeReadingInsets(insets, includeBottom = false)
            view.updatePadding(bottom = baseBottomPadding + bars.bottom)
            insets
        }

        collectImmediately(model.state, ::render)
    }

    override fun onDestroyBinding(binding: FragmentEqualizerBinding) {
        super.onDestroyBinding(binding)
        binding.equalizerToolbar.setOnMenuItemClickListener(null)
        binding.equalizerAsmrPresets.removeAllViews()
        binding.equalizerPresets.removeAllViews()
        binding.equalizerBands.removeAllViews()
        bandRows.clear()
        bandSignature = emptyList()
        renderedPresets = emptyList()
        boundState = null
    }

    private fun onMenuItemClick(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_equalizer_reset -> {
                model.reset()
                true
            }
            else -> false
        }

    private fun render(state: EqualizerState) {
        val binding = requireBinding()
        boundState = state
        val available = state.bands.isNotEmpty()

        binding.equalizerEnabled.isEnabled = available
        binding.equalizerEnabled.isChecked = state.enabled

        binding.equalizerAsmrPresetsHeader.isVisible = available
        binding.equalizerAsmrPresetsScroll.isVisible = available
        binding.equalizerPresetsHeader.isVisible = state.presetNames.isNotEmpty()
        binding.equalizerPresets.isVisible = state.presetNames.isNotEmpty()
        binding.equalizerBandsHeader.isVisible = available
        binding.equalizerBands.isVisible = available

        binding.equalizerStatus.isVisible = !available
        if (!available) {
            binding.equalizerStatus.text =
                getString(
                    if (state.unsupported) R.string.msg_equalizer_unsupported
                    else R.string.msg_equalizer_unavailable
                )
        }

        renderAsmrPresets(state)
        renderPresets(state)
        if (available) {
            renderBands(state.bands)
        }
    }

    private fun renderAsmrPresets(state: EqualizerState) {
        val binding = requireBinding()
        if (binding.equalizerAsmrPresets.childCount == 0) {
            AsmrEqualizerPreset.entries.forEach { preset ->
                val chip =
                    ChipEqualizerPresetBinding.inflate(
                            layoutInflater,
                            binding.equalizerAsmrPresets,
                            false,
                        )
                        .root
                chip.text = getString(preset.labelRes)
                chip.tag = preset.id
                chip.setOnClickListener { model.selectAsmrPreset(preset) }
                binding.equalizerAsmrPresets.addView(chip)
            }
        }

        for (index in 0 until binding.equalizerAsmrPresets.childCount) {
            val chip = binding.equalizerAsmrPresets.getChildAt(index) as? Chip ?: continue
            chip.isChecked = chip.tag == state.asmrPresetId
        }
    }

    private fun renderPresets(state: EqualizerState) {
        val binding = requireBinding()
        if (state.presetNames != renderedPresets) {
            renderedPresets = state.presetNames
            binding.equalizerPresets.removeAllViews()
            state.presetNames.forEachIndexed { index, name ->
                val chip =
                    ChipEqualizerPresetBinding.inflate(
                            layoutInflater,
                            binding.equalizerPresets,
                            false,
                        )
                        .root
                chip.text = name
                chip.setOnClickListener { model.selectPreset(index) }
                binding.equalizerPresets.addView(chip)
            }
        }

        for (index in 0 until binding.equalizerPresets.childCount) {
            (binding.equalizerPresets.getChildAt(index) as? Chip)?.isChecked =
                index == state.presetIndex
        }
    }

    private fun renderBands(bands: List<EqualizerBand>) {
        val binding = requireBinding()
        val signature = bands.map { it.index to it.centerHz }
        if (signature != bandSignature) {
            bandSignature = signature
            bandRows.clear()
            binding.equalizerBands.removeAllViews()
            bands.forEach { band ->
                val rowBinding =
                    ItemEqualizerBandBinding.inflate(layoutInflater, binding.equalizerBands, false)
                binding.equalizerBands.addView(rowBinding.root)
                bandRows += BandRow(rowBinding, band)
            }
            return
        }

        bands.forEachIndexed { index, band -> bandRows.getOrNull(index)?.update(band) }
    }

    private fun formatFrequency(centerHz: Int): String =
        if (centerHz < 1000) {
            getString(R.string.fmt_equalizer_hz, centerHz)
        } else {
            getString(
                R.string.fmt_equalizer_khz,
                String.format(Locale.US, "%.1f", centerHz / 1000.0),
            )
        }

    private fun formatLevel(level: Int): String {
        val amount =
            if (level % 100 == 0) {
                (level / 100).toString()
            } else {
                String.format(Locale.US, "%.1f", level / 100.0)
            }
        return getString(R.string.fmt_equalizer_db, if (level > 0) "+$amount" else amount)
    }

    private inner class BandRow(
        private val binding: ItemEqualizerBandBinding,
        band: EqualizerBand,
    ) {
        private val bandIndex = band.index
        private val step = stepFor(band)
        private var dragging = false

        init {
            val slider = binding.bandSlider
            binding.bandLabel.text = formatFrequency(band.centerHz)
            slider.contentDescription = binding.bandLabel.text
            if (band.levelMax > band.levelMin) {
                slider.valueFrom = band.levelMin.toFloat()
                slider.valueTo = band.levelMax.toFloat()
                slider.stepSize = step.toFloat()
            } else {
                slider.isEnabled = false
                slider.valueFrom = 0f
                slider.valueTo = 1f
                slider.stepSize = 1f
            }
            slider.value = snap(band.level)
            binding.bandLevel.text = formatLevel(slider.value.roundToInt())

            slider.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    binding.bandLevel.text = formatLevel(value.roundToInt())
                    model.setBandLevel(bandIndex, value.roundToInt())
                }
            }
            slider.addOnSliderTouchListener(
                object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) {
                        dragging = true
                    }

                    override fun onStopTrackingTouch(slider: Slider) {
                        dragging = false
                    }
                }
            )
        }

        fun update(band: EqualizerBand) {
            if (dragging) return
            val snapped = snap(band.level)
            if (binding.bandSlider.value != snapped) {
                binding.bandSlider.value = snapped
            }
            binding.bandLevel.text = formatLevel(snapped.roundToInt())
        }

        private fun snap(level: Int): Float {
            val from = binding.bandSlider.valueFrom
            val steps = ((level - from) / step).roundToInt()
            return (from + steps * step).coerceIn(
                binding.bandSlider.valueFrom,
                binding.bandSlider.valueTo,
            )
        }

        private fun stepFor(band: EqualizerBand): Int {
            val span = band.levelMax - band.levelMin
            return when {
                span > 0 && span % 100 == 0 -> 100
                span > 0 && span % 10 == 0 -> 10
                else -> 1
            }
        }
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackSpeedDialogFragment.kt is part of Auxio.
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

import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.oxycblt.auxio.databinding.DialogPlaybackSpeedBinding
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.collectImmediately

@AndroidEntryPoint
class PlaybackSpeedDialogFragment : ViewBindingMaterialDialogFragment<DialogPlaybackSpeedBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogPlaybackSpeedBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.90f)
    }

    override fun onBindingCreated(
        binding: DialogPlaybackSpeedBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.speedCloseBtn.setOnClickListener { dismiss() }
        binding.speedDoneBtn.setOnClickListener { dismiss() }
        binding.speedResetBtn.setOnClickListener { playbackModel.setPlaybackSpeed(1.0f) }

        binding.speedSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                playbackModel.setPlaybackSpeed(snapSpeed(value))
            }
        }

        listOf(
                binding.speedPreset075 to 0.75f,
                binding.speedPreset100 to 1.0f,
                binding.speedPreset125 to 1.25f,
                binding.speedPreset150 to 1.5f,
                binding.speedPreset200 to 2.0f,
            )
            .forEach { (btn, speed) ->
                btn.setOnClickListener { playbackModel.setPlaybackSpeed(speed) }
            }

        collectImmediately(playbackModel.playbackSpeed, ::renderSpeed)
    }

    private fun renderSpeed(speed: Float) {
        val binding = binding ?: return
        val snapped = snapSpeed(speed)
        binding.speedValueText.text = formatPlaybackSpeed(snapped)
        if (abs(binding.speedSlider.value - snapped) > 0.001f) {
            binding.speedSlider.value = snapped
        }
        binding.speedResetBtn.isEnabled = abs(snapped - 1.0f) > 0.001f
    }

    private fun snapSpeed(raw: Float): Float {
        val steps = (raw.coerceIn(0.5f, 2.0f) / 0.05f).roundToInt()
        return (steps * 0.05f).coerceIn(0.5f, 2.0f)
    }

    companion object {
        const val TAG = "playback_speed_dialog"

        fun formatPlaybackSpeed(speed: Float): String {
            val rounded = (speed * 100f).roundToInt()
            return if (rounded % 10 == 0) {
                String.format(Locale.US, "%.1f×", rounded / 100f)
            } else {
                String.format(Locale.US, "%.2f×", rounded / 100f)
            }
        }
    }
}

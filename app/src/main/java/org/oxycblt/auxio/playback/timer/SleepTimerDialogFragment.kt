/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SleepTimerDialogFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.timer

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.NumberPicker
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSleepTimerBinding
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.ui.performCausalHaptic
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast

@AndroidEntryPoint
class SleepTimerDialogFragment : ViewBindingMaterialDialogFragment<DialogSleepTimerBinding>() {

    @Inject lateinit var sleepTimerState: SleepTimerState
    @Inject lateinit var playbackManager: PlaybackStateManager

    // A NumberPicker absorbs typed digits only when its editor loses focus; hold them meanwhile.
    private var pendingMinutes: Int? = null
    private var pendingItems: Int? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogSleepTimerBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.90f)
        updateDialogState()
    }

    override fun onBindingCreated(binding: DialogSleepTimerBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.sleepTimerCloseBtn.setOnClickListener { dismiss() }
        binding.sleepTimerCancelBtn.setOnClickListener { dismiss() }
        binding.sleepTimerStartBtn.setOnClickListener {
            it.performCausalHaptic(strong = true)
            onCommit()
            dismiss()
        }
        binding.sleepTimerStopBtn.setOnClickListener {
            it.performCausalHaptic(strong = false)
            onStopTimer()
            dismiss()
        }

        binding.pickerMinutes.apply {
            minValue = 0
            maxValue = 180
            wrapSelectorWheel = false
        }
        binding.pickerItems.apply {
            minValue = 0
            maxValue = 40
            wrapSelectorWheel = false
        }

        val currentConfig = sleepTimerState.config.value
        if (currentConfig.enableAfterMins && currentConfig.sleepAfterMin > 0) {
            binding.pickerMinutes.value = currentConfig.sleepAfterMin.coerceIn(0, 180)
            binding.pickerItems.value = 0
        } else if (currentConfig.enableAfterItems && currentConfig.sleepAfterItems > 0) {
            binding.pickerMinutes.value = 0
            binding.pickerItems.value = currentConfig.sleepAfterItems.coerceIn(0, 40)
        } else {
            binding.pickerMinutes.value = 0
            binding.pickerItems.value = 0
        }

        binding.pickerMinutes.setOnValueChangedListener { _, _, newVal ->
            pendingMinutes = null
            if (newVal > 0 && enteredItems(binding) != 0) {
                binding.pickerItems.value = 0
            }
            updateDialogState()
        }

        binding.pickerItems.setOnValueChangedListener { _, _, newVal ->
            pendingItems = null
            if (newVal > 0 && enteredMinutes(binding) != 0) {
                binding.pickerMinutes.value = 0
            }
            updateDialogState()
        }

        watchInput(binding.pickerMinutes) { pendingMinutes = it }
        watchInput(binding.pickerItems) { pendingItems = it }

        listOf(
                binding.preset15 to 15,
                binding.preset30 to 30,
                binding.preset60 to 60,
                binding.preset90 to 90,
            )
            .forEach { (button, minutes) ->
                // Compact single-line pill label ("15分" / "15m") so 4 chips never wrap.
                button.text = getString(R.string.fmt_sleep_preset_minutes_short, minutes)
                button.setOnClickListener { applyPreset(minutes) }
            }

        viewLifecycleOwner.lifecycleScope.launch {
            sleepTimerState.remainingSeconds.collect { updateStatusText() }
        }
        updateDialogState()
    }

    private fun updateStatusText() {
        val binding = binding ?: return
        val ctx = requireContext()
        val currentConfig = sleepTimerState.config.value
        val remainingSecs = sleepTimerState.remainingSeconds.value

        val isActive = currentConfig.isActive
        binding.sleepTimerStatusCard.setCardBackgroundColor(
            ctx.getAttrColorCompat(
                    if (isActive) {
                        com.google.android.material.R.attr.colorPrimaryContainer
                    } else {
                        com.google.android.material.R.attr.colorSurfaceContainerHigh
                    }
                )
                .defaultColor
        )
        binding.sleepTimerStatus.setTextColor(
            ctx.getAttrColorCompat(
                    if (isActive) {
                        com.google.android.material.R.attr.colorOnPrimaryContainer
                    } else {
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    }
                )
                .defaultColor
        )
        binding.sleepTimerStatus.text =
            when {
                currentConfig.enableAfterMins && currentConfig.sleepAfterMin > 0 -> {
                    val mins =
                        if (remainingSecs > 0) (remainingSecs + 59) / 60
                        else currentConfig.sleepAfterMin
                    resources.getQuantityString(R.plurals.fmt_minutes_remaining, mins, mins)
                }
                currentConfig.enableAfterItems && currentConfig.sleepAfterItems > 0 -> {
                    resources.getQuantityString(
                        R.plurals.fmt_songs_remaining,
                        currentConfig.sleepAfterItems,
                        currentConfig.sleepAfterItems,
                    )
                }
                else -> getString(R.string.msg_sleep_timer_inactive)
            }
    }

    private fun updateDialogState() {
        val binding = binding ?: return
        val currentConfig = sleepTimerState.config.value
        val selectedMins = enteredMinutes(binding)
        val selectedItems = enteredItems(binding)
        val isInputActive = selectedMins > 0 || selectedItems > 0

        updateStatusText()
        val posBtn = binding.sleepTimerStartBtn
        val stopBtn = binding.sleepTimerStopBtn

        if (!currentConfig.isActive) {
            stopBtn.isVisible = false
            stopBtn.isEnabled = false
            posBtn.setText(R.string.lbl_start)
            posBtn.isEnabled = isInputActive
        } else {
            stopBtn.isVisible = true
            stopBtn.isEnabled = true
            posBtn.setText(R.string.lbl_update)
            val isUnchanged =
                if (currentConfig.enableAfterMins) {
                    selectedMins == currentConfig.sleepAfterMin && selectedItems == 0
                } else {
                    selectedItems == currentConfig.sleepAfterItems && selectedMins == 0
                }
            posBtn.isEnabled = isInputActive && !isUnchanged
        }
    }

    private fun onCommit() {
        val binding = binding ?: return
        dialog?.currentFocus?.clearFocus()
        val mins = enteredMinutes(binding)
        val items = enteredItems(binding)
        val currentIndex = playbackManager.index

        if (mins > 0) {
            sleepTimerState.updateSleepTimer(
                SleepTimerConfig(enableAfterMins = true, sleepAfterMin = mins),
                currentIndex,
            )
            requireContext()
                .showToast(
                    resources.getQuantityString(R.plurals.fmt_sleep_timer_set_mins, mins, mins)
                )
        } else if (items > 0) {
            sleepTimerState.updateSleepTimer(
                SleepTimerConfig(enableAfterItems = true, sleepAfterItems = items),
                currentIndex,
                playbackManager.queue.map { it.uid },
            )
            requireContext()
                .showToast(
                    resources.getQuantityString(R.plurals.fmt_sleep_timer_set_items, items, items)
                )
        } else {
            sleepTimerState.cancel()
        }
    }

    private fun applyPreset(minutes: Int) {
        sleepTimerState.updateSleepTimer(
            SleepTimerConfig(enableAfterMins = true, sleepAfterMin = minutes)
        )
        requireContext()
            .showToast(
                resources.getQuantityString(R.plurals.fmt_sleep_timer_set_mins, minutes, minutes)
            )
        dismiss()
    }

    private fun onStopTimer() {
        sleepTimerState.cancel()
        requireContext().showToast(R.string.msg_sleep_timer_stopped)
    }

    private fun enteredMinutes(binding: DialogSleepTimerBinding) =
        pendingMinutes ?: binding.pickerMinutes.value

    private fun enteredItems(binding: DialogSleepTimerBinding) =
        pendingItems ?: binding.pickerItems.value

    private fun watchInput(picker: NumberPicker, onEntered: (Int?) -> Unit) {
        picker.findInput()?.addTextChangedListener { text ->
            onEntered(text?.toString()?.toIntOrNull()?.coerceIn(picker.minValue, picker.maxValue))
            updateDialogState()
        }
    }

    private fun NumberPicker.findInput(): EditText? = findInput(this)

    private fun findInput(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val found = findInput(view.getChildAt(index))
                if (found != null) return found
            }
        }
        return null
    }

    override fun onDestroyBinding(binding: DialogSleepTimerBinding) {
        super.onDestroyBinding(binding)
        pendingMinutes = null
        pendingItems = null
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val TAG = "sleep_timer_dialog"
    }
}

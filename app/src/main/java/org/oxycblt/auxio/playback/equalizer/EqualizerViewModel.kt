/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EqualizerViewModel.kt is part of Auxio.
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

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Exposes the equalizer the playback service keeps attached to its audio session. */
@HiltViewModel
class EqualizerViewModel @Inject constructor(private val controller: EqualizerController) :
    ViewModel() {
    val state: StateFlow<EqualizerState> = controller.state

    fun setEnabled(enabled: Boolean) = controller.setEnabled(enabled)

    fun selectPreset(index: Int) = controller.selectPreset(index)

    fun selectAsmrPreset(preset: AsmrEqualizerPreset) = controller.selectAsmrPreset(preset)

    fun setBandLevel(bandIndex: Int, level: Int) = controller.setBandLevel(bandIndex, level)

    fun reset() = controller.reset()
}

/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * AudioPreferenceFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings.categories

import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.equalizer.EqualizerController
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.settings.ui.WrappedDialogPreference
import org.oxycblt.auxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Audio output and normalization settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AudioPreferenceFragment : BasePreferenceFragment(R.xml.preferences_audio) {
    @Inject lateinit var equalizerController: EqualizerController

    override fun onResume() {
        super.onResume()

        val preference = findPreference<Preference>(getString(R.string.set_key_equalizer)) ?: return
        val state = equalizerController.state.value
        preference.summary =
            when {
                !state.attached || state.unsupported -> getString(R.string.set_equalizer_desc)
                !state.enabled -> getString(R.string.set_equalizer_off)
                state.presetIndex != null ->
                    state.presetNames.getOrNull(state.presetIndex)
                        ?: getString(R.string.set_equalizer_custom)
                else -> getString(R.string.set_equalizer_custom)
            }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == getString(R.string.set_key_equalizer)) {
            L.d("Navigating to equalizer")
            findNavController().navigateSafe(AudioPreferenceFragmentDirections.equalizerSettings())
            return true
        }

        return super.onPreferenceTreeClick(preference)
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        if (preference.key == getString(R.string.set_key_pre_amp)) {
            L.d("Navigating to pre-amp dialog")
            findNavController().navigateSafe(AudioPreferenceFragmentDirections.preAmpSettings())
        }
    }
}

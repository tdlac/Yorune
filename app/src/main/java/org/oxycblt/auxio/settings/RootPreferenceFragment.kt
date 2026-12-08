/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * RootPreferenceFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings

import android.os.Bundle
import android.view.View
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.settings.ui.LibraryStatusPreference
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.navigateSafe
import timber.log.Timber as L

/**
 * The [androidx.preference.PreferenceFragmentCompat] that displays the root settings list.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class RootPreferenceFragment : BasePreferenceFragment(R.xml.preferences_root) {
    private val musicModel: MusicViewModel by activityViewModels()
    @Inject lateinit var webDavSettings: WebDavSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enterTransition = MaterialFadeThrough()
        returnTransition = MaterialFadeThrough()
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        findPreference<LibraryStatusPreference>(getString(R.string.set_key_library_status))
            ?.onRefresh =
            {
                L.d("Refreshing library from status card")
                if (webDavSettings.isConfigured) {
                    musicModel.requestWebDavSync(forceRescan = false)
                } else {
                    musicModel.refresh()
                }
            }

        collectImmediately(musicModel.statistics, ::updateLibraryStatus)
    }

    private fun updateLibraryStatus(statistics: MusicViewModel.Statistics?) {
        val preference =
            findPreference<LibraryStatusPreference>(getString(R.string.set_key_library_status))
                ?: return
        preference.summary =
            getString(
                R.string.fmt_library_status,
                statistics?.songs ?: 0,
                statistics?.albums ?: 0,
                statistics?.artists ?: 0,
            )
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            getString(R.string.set_key_ui) -> {
                L.d("Navigating to appearance preferences")
                findNavController().navigateSafe(RootPreferenceFragmentDirections.uiPreferences())
            }
            getString(R.string.set_key_playback) -> {
                L.d("Navigating to playback preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.playbackPreferences())
            }
            getString(R.string.set_key_audio) -> {
                L.d("Navigating to audio preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.audioPreferences())
            }
            getString(R.string.set_key_library) -> {
                L.d("Navigating to library preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.libraryPreferences())
            }
            getString(R.string.set_key_lyrics) -> {
                L.d("Navigating to lyrics preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.lyricsPreferences())
            }
            getString(R.string.set_key_data) -> {
                L.d("Navigating to data preferences")
                findNavController().navigateSafe(RootPreferenceFragmentDirections.dataPreferences())
            }
            getString(R.string.set_key_stats_prefs) -> {
                L.d("Navigating to listening statistics")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.statsPreferences())
            }
            getString(R.string.set_key_about_prefs) -> {
                L.d("Navigating to about")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.aboutPreferences())
            }
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }
}

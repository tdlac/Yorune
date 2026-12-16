/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricsPreferenceFragment.kt is part of Auxio.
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

import android.content.SharedPreferences
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.lyrics.FloatingLyricsManager
import org.oxycblt.auxio.playback.lyrics.FloatingLyricsStyle
import org.oxycblt.auxio.playback.lyrics.StatusBarLyricsManager
import org.oxycblt.auxio.playback.lyrics.StatusBarLyricsStyleDialog
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.settings.ui.BodyClickSwitchPreference
import org.oxycblt.auxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Lyrics surface settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class LyricsPreferenceFragment : BasePreferenceFragment(R.xml.preferences_lyrics) {
    @Inject lateinit var floatingLyricsManager: FloatingLyricsManager
    @Inject lateinit var statusBarLyricsManager: StatusBarLyricsManager
    @Inject lateinit var playbackSettings: PlaybackSettings

    // 样式弹窗是 dialog destination，底下的本页不会重新 resume，只看 onResume 会一直显示旧值。
    private val floatingLyricsPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith(getString(R.string.set_key_floating_lyrics))) {
                updateFloatingLyricsSummary()
            }
        }

    override fun onSetupPreference(preference: Preference) {
        if (preference.key == getString(R.string.set_key_floating_lyrics)) {
            val switchPref = preference as? BodyClickSwitchPreference ?: return
            switchPref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    val enabling = newValue as? Boolean ?: false
                    if (enabling && !floatingLyricsManager.canDrawOverlays()) {
                        floatingLyricsManager.requestOverlayPermission(requireContext())
                        false
                    } else {
                        true
                    }
                }
            // 开关只负责开/关，点行身直接进样式弹窗；即使功能是关的也允许进去调，
            // 预览走 FloatingLyricsManager.previewStyle，不依赖开关状态。
            switchPref.onBodyClick = {
                L.d("Navigating to floating lyrics style dialog")
                findNavController()
                    .navigateSafe(LyricsPreferenceFragmentDirections.floatingLyricsStyleSettings())
            }
        } else if (preference.key == getString(R.string.set_key_statusbar_overlay_lyrics)) {
            val switchPref = preference as? BodyClickSwitchPreference ?: return
            switchPref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    val enabling = newValue as? Boolean ?: false
                    if (enabling && !statusBarLyricsManager.canDrawOverlays()) {
                        statusBarLyricsManager.requestOverlayPermission(requireContext())
                        false
                    } else {
                        statusBarLyricsManager.attach()
                        true
                    }
                }
            switchPref.onBodyClick = {
                if (!statusBarLyricsManager.canDrawOverlays()) {
                    statusBarLyricsManager.requestOverlayPermission(requireContext())
                } else if (
                    childFragmentManager.findFragmentByTag(StatusBarLyricsStyleDialog.TAG) == null
                ) {
                    statusBarLyricsManager.attach()
                    StatusBarLyricsStyleDialog.newInstance()
                        .show(childFragmentManager, StatusBarLyricsStyleDialog.TAG)
                }
            }
        } else if (preference.key == getString(R.string.set_key_subtitle_ai)) {
            preference.onPreferenceClickListener =
                Preference.OnPreferenceClickListener {
                    L.d("Navigating to subtitle AI settings fragment")
                    findNavController()
                        .navigateSafe(LyricsPreferenceFragmentDirections.subtitleAiSettings())
                    true
                }
        }
    }

    override fun onResume() {
        super.onResume()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(floatingLyricsPreferenceListener)
        updateFloatingLyricsSummary()
    }

    override fun onPause() {
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(floatingLyricsPreferenceListener)
        super.onPause()
    }

    /** 把当前样式回显到入口行的副标题上，用户不必点进去就知道自己现在是什么外观。 */
    private fun updateFloatingLyricsSummary() {
        val preference =
            preferenceManager.findPreference<Preference>(
                getString(R.string.set_key_floating_lyrics)
            ) ?: return
        val style = playbackSettings.floatingLyricsStyle
        preference.summary =
            if (style == FloatingLyricsStyle.DEFAULT) {
                getString(R.string.set_floating_lyrics_desc)
            } else {
                getString(
                    R.string.fmt_floating_lyrics_style_summary,
                    getString(R.string.fmt_floating_lyrics_font_size, style.fontSizeSp),
                    style.textOpacityPercent,
                    style.backgroundOpacityPercent,
                )
            }
    }
}

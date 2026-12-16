/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * UIPreferenceFragment.kt is part of Auxio.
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

import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.CompactMetaField
import org.oxycblt.auxio.playback.PlaybackBottomAction
import org.oxycblt.auxio.playback.PlaybackLayoutPreset
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.effectiveLyricsFirstActions
import org.oxycblt.auxio.playback.labelRes
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.settings.ui.IntListPreference
import org.oxycblt.auxio.settings.ui.WrappedDialogPreference
import org.oxycblt.auxio.ui.CornerScale
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Appearance settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class UIPreferenceFragment : BasePreferenceFragment(R.xml.preferences_ui) {
    private val musicModel: MusicViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var privacyStore: org.oxycblt.auxio.privacy.PrivacyStore
    private var initialCornerScale: CornerScale? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        // Capture cornerScale (including legacy set_key_round_mode fallback) before
        // setPreferencesFromResource allows IntListPreference to persist its XML default.
        initialCornerScale = uiSettings.cornerScale
        super.onCreatePreferences(savedInstanceState, rootKey)
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        collectImmediately(
            playbackModel.layoutPreset,
            playbackModel.bottomActions,
            playbackModel.compactMetaFields,
        ) { preset, actions, fields ->
            updatePlaybackSummaries(preset, actions, fields)
        }
        collectImmediately(
            privacyStore.appIcon,
            privacyStore.hiddenAlbumIds,
        ) { icon, hiddenIds ->
            findPreference<Preference>("yorune_app_icon")?.summary = getString(icon.labelRes)
            findPreference<Preference>("yorune_hidden_works")?.summary =
                if (hiddenIds.isEmpty()) {
                    getString(R.string.msg_hidden_works_empty)
                } else {
                    getString(R.string.fmt_hidden_works_count, hiddenIds.size)
                }
        }
    }

    private fun updatePlaybackSummaries(
        preset: PlaybackLayoutPreset,
        actions: List<PlaybackBottomAction>,
        fields: List<CompactMetaField>,
    ) {
        findPreference<Preference>(getString(R.string.set_key_compact_meta_fields))?.summary =
            getString(
                R.string.fmt_compact_meta_summary,
                fields.size,
                fields.take(3).joinToString(" · ") { getString(it.labelRes) },
            )

        val presetLabel =
            getString(
                if (preset == PlaybackLayoutPreset.LYRICS_FIRST) {
                    R.string.set_playback_layout_lyrics
                } else {
                    R.string.set_playback_layout_cover
                }
            )
        findPreference<Preference>(getString(R.string.set_key_customize_playback))?.summary =
            getString(R.string.fmt_customize_playback_summary, presetLabel, actions.size)
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        when (preference.key) {
            getString(R.string.set_key_accent) -> {
                L.d("Navigating to accent dialog")
                findNavController().navigateSafe(UIPreferenceFragmentDirections.accentSettings())
            }
            getString(R.string.set_key_home_tabs) -> {
                L.d("Navigating to home tab dialog")
                findNavController().navigateSafe(UIPreferenceFragmentDirections.tabSettings())
            }
            getString(R.string.set_key_home_modules) -> {
                L.d("Navigating to home module dialog")
                findNavController().navigateSafe(UIPreferenceFragmentDirections.homeModules())
            }
            getString(R.string.set_key_playback_bottom_actions) -> {
                L.d("Navigating to playback actions dialog")
                findNavController().navigateSafe(UIPreferenceFragmentDirections.playbackActions())
            }
            getString(R.string.set_key_compact_meta_fields) -> {
                L.d("Navigating to compact metadata fields dialog")
                findNavController().navigateSafe(UIPreferenceFragmentDirections.compactMetaFields())
            }
        }
    }

    override fun onSetupPreference(preference: Preference) {
        when (preference.key) {
            getString(R.string.set_key_theme) -> {
                L.d("Configuring theme setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        L.d("Theme changed, recreating")
                        requireActivity().recreate()
                        true
                    }
            }
            getString(R.string.set_key_customize_playback) -> {
                preference.setOnPreferenceClickListener {
                    if (
                        parentFragmentManager.findFragmentByTag(
                            org.oxycblt.auxio.playback.PlaybackCustomizeSheet.TAG
                        ) == null
                    ) {
                        org.oxycblt.auxio.playback
                            .PlaybackCustomizeSheet()
                            .show(
                                parentFragmentManager,
                                org.oxycblt.auxio.playback.PlaybackCustomizeSheet.TAG,
                            )
                    }
                    true
                }
            }
            getString(R.string.set_key_accent) -> {
                L.d("Configuring accent setting")
                preference.summary = getString(uiSettings.accent.name)
            }
            getString(R.string.set_key_black_theme) -> {
                L.d("Configuring black theme setting")
                val isExplicitLight =
                    uiSettings.theme == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                preference.isEnabled = !isExplicitLight
                if (isExplicitLight) {
                    preference.summary = getString(R.string.set_black_mode_light_disabled)
                }
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        val activity = requireActivity()
                        if (activity.isNight) {
                            L.d("Black theme changed in night mode, recreating")
                            activity.recreate()
                        }

                        true
                    }
            }
            getString(R.string.set_key_cover_mode) -> {
                L.d("Configuring cover mode setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        L.d("Cover mode changed, reloading music")
                        musicModel.refresh()
                        true
                    }
            }
            getString(R.string.set_key_cover_aspect_mode),
            getString(R.string.set_key_square_covers) -> {
                L.d("Configuring cover aspect ratio setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        L.d("Cover aspect mode changed, resetting image memory cache")
                        imageLoader.memoryCache?.clear()
                        true
                    }
            }
            getString(R.string.set_key_font_scale) -> {
                L.d("Configuring font scale setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        L.d("Font scale changed, recreating")
                        requireActivity().recreate()
                        true
                    }
            }
            getString(R.string.set_key_corner_scale) -> {
                L.d("Configuring corner scale setting")
                val listPref = preference as? IntListPreference
                val resolved =
                    initialCornerScale.also { initialCornerScale = null } ?: uiSettings.cornerScale
                if (listPref != null) {
                    val targetIndex = listPref.values.indexOf(resolved.intCode)
                    if (targetIndex >= 0 && listPref.getValueIndex() != targetIndex) {
                        listPref.setValueIndex(targetIndex)
                    }
                }
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        L.d("Corner scale changed, resetting image memory cache and recreating")
                        imageLoader.memoryCache?.clear()
                        requireActivity().recreate()
                        true
                    }
            }
            "yorune_lockscreen_privacy" -> {
                val sw = preference as? androidx.preference.SwitchPreferenceCompat
                sw?.isChecked = privacyStore.lockscreenPrivacy.value
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, newValue ->
                        privacyStore.setLockscreenPrivacy(newValue as Boolean)
                        true
                    }
            }
            "yorune_recents_blur" -> {
                val sw = preference as? androidx.preference.SwitchPreferenceCompat
                sw?.isChecked = privacyStore.recentsBlur.value
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, newValue ->
                        privacyStore.setRecentsBlur(newValue as Boolean)
                        true
                    }
            }
            "yorune_app_icon" -> {
                preference.setOnPreferenceClickListener {
                    if (
                        parentFragmentManager.findFragmentByTag(
                            org.oxycblt.auxio.privacy.AppIconDialogFragment.TAG
                        ) == null
                    ) {
                        org.oxycblt.auxio.privacy
                            .AppIconDialogFragment()
                            .show(
                                parentFragmentManager,
                                org.oxycblt.auxio.privacy.AppIconDialogFragment.TAG,
                            )
                    }
                    true
                }
            }
            "yorune_hidden_works" -> {
                preference.setOnPreferenceClickListener {
                    if (
                        parentFragmentManager.findFragmentByTag(
                            org.oxycblt.auxio.privacy.HiddenWorksDialogFragment.TAG
                        ) == null
                    ) {
                        org.oxycblt.auxio.privacy
                            .HiddenWorksDialogFragment()
                            .show(
                                parentFragmentManager,
                                org.oxycblt.auxio.privacy.HiddenWorksDialogFragment.TAG,
                            )
                    }
                    true
                }
            }
        }
    }
}

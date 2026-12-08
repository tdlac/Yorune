/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryPreferenceFragment.kt is part of Auxio.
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
import android.view.View
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.settings.ui.WrappedDialogPreference
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.webdav.WebDavSyncProgress
import org.oxycblt.auxio.webdav.WebDavSyncState
import timber.log.Timber as L

/**
 * Music library sources, rescanning, and tag interpretation settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class LibraryPreferenceFragment : BasePreferenceFragment(R.xml.preferences_library) {
    private val musicModel: MusicViewModel by activityViewModels()
    @Inject lateinit var webDavSettings: WebDavSettings

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                musicModel.webDavSyncState.collect { state -> handleWebDavSyncState(state) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateSyncPreferences()
        handleWebDavSyncState(musicModel.webDavSyncState.value)
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        when (preference.key) {
            getString(R.string.set_key_music_dirs) -> {
                findNavController()
                    .navigateSafe(LibraryPreferenceFragmentDirections.musicLocationsSettings())
            }
            getString(R.string.set_key_webdav) -> {
                findNavController()
                    .navigateSafe(LibraryPreferenceFragmentDirections.webdavSettings())
            }
            getString(R.string.set_key_separators) -> {
                L.d("Navigating to separator dialog")
                findNavController()
                    .navigateSafe(LibraryPreferenceFragmentDirections.separatorsSettings())
            }
        }
    }

    override fun onSetupPreference(preference: Preference) {
        if (preference.key == getString(R.string.set_key_with_hidden)) {
            L.d("Configuring ignore hidden files setting")
            preference.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, _ ->
                    L.d("Ignore hidden files setting changed, reloading music")
                    musicModel.refresh()
                    true
                }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            getString(R.string.set_key_reindex) -> {
                if (webDavSettings.isConfigured) {
                    musicModel.requestWebDavSync(forceRescan = false)
                } else {
                    musicModel.refresh()
                }
            }
            getString(R.string.set_key_rescan) -> {
                if (webDavSettings.isConfigured) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.msg_webdav_full_rescan_confirm)
                        .setPositiveButton(R.string.lbl_webdav_full_rescan) { _, _ ->
                            musicModel.requestWebDavSync(forceRescan = true)
                        }
                        .setNegativeButton(R.string.lbl_cancel, null)
                        .show()
                } else {
                    musicModel.rescan()
                }
            }
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }

    private fun handleWebDavSyncState(state: WebDavSyncState?) {
        if (!webDavSettings.isConfigured) return
        val reindexPref = findPreference<Preference>(getString(R.string.set_key_reindex))
        val rescanPref = findPreference<Preference>(getString(R.string.set_key_rescan))

        when (state) {
            is WebDavSyncState.Indexing -> {
                reindexPref?.isEnabled = false
                rescanPref?.isEnabled = false
                val progressText =
                    when (val p = state.progress) {
                        is WebDavSyncProgress.Scanning ->
                            getString(R.string.lbl_webdav_scanning_format, p.dirs, p.files)
                        is WebDavSyncProgress.Comparing ->
                            getString(R.string.lbl_webdav_comparing_format, p.current, p.total)
                        is WebDavSyncProgress.Parsing ->
                            getString(R.string.lbl_webdav_parsing_format, p.updatedCount)
                    }
                reindexPref?.summary = progressText
            }
            is WebDavSyncState.Completed -> {
                reindexPref?.isEnabled = true
                rescanPref?.isEnabled = true
                reindexPref?.setSummary(R.string.set_webdav_reindex_desc)
                rescanPref?.setSummary(R.string.set_webdav_rescan_desc)
            }
            null -> {
                reindexPref?.isEnabled = true
                rescanPref?.isEnabled = true
                reindexPref?.setSummary(R.string.set_webdav_reindex_desc)
                rescanPref?.setSummary(R.string.set_webdav_rescan_desc)
            }
        }
    }

    private fun updateSyncPreferences() {
        val cloudPref = findPreference<Preference>(getString(R.string.set_key_webdav))
        val enabled = webDavSettings.enabledCloudProviders
        val activeNames = mutableListOf<String>()
        if (webDavSettings.isCloud139Authorized && org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139.key in enabled) {
            activeNames.add(getString(R.string.lbl_cloud_provider_139))
        }
        if (webDavSettings.isQuarkAuthorized && org.oxycblt.auxio.settings.RemoteBackendMode.QUARK.key in enabled) {
            activeNames.add(getString(R.string.lbl_cloud_provider_quark))
        }
        if (webDavSettings.isWebDavConfigured && org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV.key in enabled) {
            activeNames.add(getString(R.string.lbl_cloud_provider_webdav))
        }
        if (webDavSettings.isSmbConfigured && org.oxycblt.auxio.settings.RemoteBackendMode.SMB.key in enabled) {
            activeNames.add(getString(R.string.lbl_cloud_provider_smb))
        }
        cloudPref?.summary =
            when {
                activeNames.isNotEmpty() ->
                    getString(R.string.fmt_cloud_storage_pref_summary, activeNames.joinToString(" · "))
                webDavSettings.isConfigured ->
                    getString(
                        R.string.fmt_cloud_storage_pref_summary,
                        when (webDavSettings.backendMode) {
                            org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139 ->
                                getString(R.string.lbl_cloud_provider_139)
                            org.oxycblt.auxio.settings.RemoteBackendMode.QUARK ->
                                getString(R.string.lbl_cloud_provider_quark)
                            org.oxycblt.auxio.settings.RemoteBackendMode.SMB ->
                                getString(R.string.lbl_cloud_provider_smb)
                            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV ->
                                getString(R.string.lbl_cloud_provider_webdav)
                        },
                    )
                else -> getString(R.string.set_cloud_storage_desc)
            }

        val reindexPref = findPreference<Preference>(getString(R.string.set_key_reindex))
        val rescanPref = findPreference<Preference>(getString(R.string.set_key_rescan))
        if (webDavSettings.isConfigured) {
            reindexPref?.setTitle(R.string.set_webdav_reindex)
            reindexPref?.setSummary(R.string.set_webdav_reindex_desc)
            rescanPref?.setTitle(R.string.set_webdav_rescan)
            rescanPref?.setSummary(R.string.set_webdav_rescan_desc)
        } else {
            reindexPref?.setTitle(R.string.set_reindex)
            reindexPref?.setSummary(R.string.set_reindex_desc)
            rescanPref?.setTitle(R.string.set_rescan)
            rescanPref?.setSummary(R.string.set_rescan_desc)
        }
    }
}

/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AboutFragment.kt is part of Auxio.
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

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.getSystemService
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialFadeThrough
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentAboutBinding
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.Diagnostics
import org.oxycblt.auxio.util.ProjectLinks
import org.oxycblt.auxio.util.UpdatePrompt
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.openInBrowser
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] that displays information about Yorune, its GPLv3 attribution,
 * and the current music library statistics.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AboutFragment : ViewBindingFragment<FragmentAboutBinding>() {
    private val musicModel: MusicViewModel by activityViewModels()
    private var diagnosticsLauncher: ActivityResultLauncher<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentAboutBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentAboutBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        diagnosticsLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument(MIME_ZIP)) { uri ->
                if (uri == null) {
                    L.w("No URI returned from file picker")
                    return@registerForActivityResult
                }
                exportDiagnostics(uri)
            }
        binding.aboutToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.aboutToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        binding.aboutContents.setOnApplyWindowInsetsListener { view, insets ->
            view.applySafeReadingInsets(insets, includeBottom = true)
            insets
        }

        val fullVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        binding.aboutVersionBadge.text = "v${BuildConfig.VERSION_NAME}"
        binding.aboutVersion.text = fullVersion
        binding.aboutVersionRow.setOnClickListener { copyVersionInfo(fullVersion) }

        binding.aboutDiagnostics.setOnClickListener {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            requireNotNull(diagnosticsLauncher) { "Diagnostics launcher was not available" }
                .launch("yorune_diagnostics_$stamp.zip")
        }

        binding.aboutGplLicense.setOnClickListener {
            requireContext().openInBrowser(ProjectLinks.GPL_V3)
        }
        binding.aboutUpstreamCode.setOnClickListener {
            requireContext().openInBrowser(ProjectLinks.UPSTREAM_SOURCE)
        }
        binding.aboutThirdPartyLicenses.setOnClickListener { showThirdPartyNotices() }
        binding.aboutSource.setOnClickListener { requireContext().openInBrowser(ProjectLinks.SOURCE) }
        binding.aboutDocumentation.setOnClickListener {
            requireContext().openInBrowser(ProjectLinks.DOCUMENTATION)
        }
        binding.aboutIssues.setOnClickListener { requireContext().openInBrowser(ProjectLinks.ISSUES) }
        binding.aboutCheckUpdate.setOnClickListener { checkForUpdatesManually() }

        // VIEWMODEL SETUP
        collectImmediately(musicModel.statistics, ::updateStatistics)
    }

    /** Force a check that bypasses throttling and always gives visible feedback. */
    private fun checkForUpdatesManually() {
        val row = requireBinding().aboutCheckUpdate
        row.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val result =
                runCatching { UpdatePrompt.check(requireContext(), manual = true) }
                    .getOrElse { UpdatePrompt.Result.Unavailable }
            if (isAdded) {
                row.isEnabled = true
                when (result) {
                    is UpdatePrompt.Result.Available ->
                        UpdatePrompt.showDialog(requireContext(), result.info)
                    UpdatePrompt.Result.UpToDate -> requireContext().showToast(R.string.lng_update_none)
                    UpdatePrompt.Result.Unavailable ->
                        requireContext().showToast(R.string.err_update_check_failed)
                    UpdatePrompt.Result.Skipped -> Unit
                }
            }
        }
    }

    private fun copyVersionInfo(fullVersion: String) {
        val context = requireContext()
        val clipboard = context.getSystemService<ClipboardManager>() ?: return
        val summary = "Yorune $fullVersion — ${BuildConfig.APPLICATION_ID}"
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.lbl_version), summary))
        context.showToast(R.string.lng_version_copied)
    }

    private fun showThirdPartyNotices() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_third_party_licenses)
            .setMessage(R.string.lng_third_party_notices)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Pack the diagnostic logs into [uri], telling the user which way it went. */
    private fun exportDiagnostics(uri: Uri) {
        val context = requireContext().applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            val written =
                runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            Diagnostics.export(context, stream)
                        } ?: false
                    }
                    .getOrElse {
                        L.e(it, "Diagnostics export threw")
                        false
                    }
            L.i("Diagnostics export to $uri ${if (written) "succeeded" else "failed"}")
            launch(Dispatchers.Main) {
                context.showToast(
                    if (written) R.string.lng_diagnostics_exported
                    else R.string.err_diagnostics_export_failed
                )
            }
        }
    }

    private fun updateStatistics(statistics: MusicViewModel.Statistics?) {
        val binding = requireBinding()
        binding.aboutSongCount.text = getString(R.string.fmt_lib_song_count, statistics?.songs ?: 0)
        binding.aboutAlbumCount.text =
            getString(R.string.fmt_lib_album_count, statistics?.albums ?: 0)
        binding.aboutArtistCount.text =
            getString(R.string.fmt_lib_artist_count, statistics?.artists ?: 0)
        binding.aboutGenreCount.text =
            getString(R.string.fmt_lib_genre_count, statistics?.genres ?: 0)
        binding.aboutTotalDuration.text =
            getString(
                R.string.fmt_lib_total_duration,
                (statistics?.durationMs ?: 0).formatDurationMs(false),
            )
        binding.aboutTotalSize.text =
            getString(
                R.string.fmt_lib_total_size,
                Formatter.formatFileSize(context, statistics?.totalSizeBytes ?: 0L),
            )
    }

    private companion object {
        const val MIME_ZIP = "application/zip"
    }
}

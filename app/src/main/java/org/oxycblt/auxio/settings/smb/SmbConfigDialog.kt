/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbConfigDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.settings.smb

import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSmbConfigBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavSyncProgress
import org.oxycblt.auxio.webdav.WebDavSyncState
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.smb.SmbConnConfig
import org.oxycblt.auxio.webdav.smb.SmbFolderPickerDialog
import org.oxycblt.auxio.webdav.smb.SmbUrl
import timber.log.Timber as L

/** 局域网 SMB / NAS 直连配置弹窗（居中 28dp 模态卡片）。 */
@AndroidEntryPoint
class SmbConfigDialog : ViewBindingMaterialDialogFragment<DialogSmbConfigBinding>() {

    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var smbClient: SmbClient
    @Inject lateinit var musicRepository: MusicRepository

    override fun onCreateBinding(inflater: LayoutInflater) = DialogSmbConfigBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f)
    }

    override fun onBindingCreated(binding: DialogSmbConfigBinding, savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            binding.smbHost.setText(webDavSettings.smbHost)
            binding.smbPort.setText(webDavSettings.smbPort.toString())
            binding.smbShare.setText(webDavSettings.smbShare)
            binding.smbUsername.setText(webDavSettings.smbUsername)
            binding.smbPassword.setText(webDavSettings.smbPassword)
            binding.smbDomain.setText(webDavSettings.smbDomain)
            binding.smbGuestSwitch.isChecked = webDavSettings.smbGuest
            binding.smbRootPath.text = webDavSettings.smbRootPath
        } else {
            binding.smbRootPath.text =
                savedInstanceState.getString(KEY_ROOT_PATH) ?: webDavSettings.smbRootPath
        }

        updateGuestUi(binding)
        binding.smbGuestSwitch.setOnCheckedChangeListener { _, _ -> updateGuestUi(binding) }

        binding.smbCloseBtn.setOnClickListener { dismiss() }
        binding.smbCancelBtn.setOnClickListener { dismiss() }
        binding.smbSaveBtn.setOnClickListener {
            if (saveChanges(binding, autoSyncOnModeChange = true)) {
                dismiss()
            }
        }
        binding.smbRootRow.setOnClickListener { openFolderPicker(binding) }
        binding.smbRootPickBtn.setOnClickListener { openFolderPicker(binding) }
        binding.smbTestBtn.setOnClickListener { testConnection(binding) }
        binding.smbSyncBtn.setOnClickListener { startSync(binding, forceRescan = false) }
        binding.smbFullRescanBtn.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.msg_webdav_full_rescan_confirm)
                .setPositiveButton(R.string.lbl_webdav_full_rescan) { _, _ ->
                    startSync(binding, forceRescan = true)
                }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            musicRepository.webDavSyncState.collect { state -> updateSyncStateUi(binding, state) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding?.smbRootPath?.text?.toString()?.let { outState.putString(KEY_ROOT_PATH, it) }
    }

    private fun updateGuestUi(binding: DialogSmbConfigBinding) {
        val guest = binding.smbGuestSwitch.isChecked
        binding.smbCredentialsContainer.isVisible = !guest
    }

    private fun readFormConfig(binding: DialogSmbConfigBinding): SmbConnConfig {
        val host = binding.smbHost.text?.toString().orEmpty().trim().removePrefix("smb://").trimEnd('/')
        val port =
            binding.smbPort.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: 445
        val share = binding.smbShare.text?.toString().orEmpty().trim().trim('/', '\\')
        val guest = binding.smbGuestSwitch.isChecked
        val user = if (guest) "" else binding.smbUsername.text?.toString().orEmpty().trim()
        val pass = if (guest) "" else binding.smbPassword.text?.toString().orEmpty()
        val domain = if (guest) "" else binding.smbDomain.text?.toString().orEmpty().trim()
        return SmbConnConfig(
            host = host,
            port = port,
            share = share,
            username = user,
            password = pass,
            domain = domain,
            guest = guest,
        )
    }

    private fun validateForm(binding: DialogSmbConfigBinding, cfg: SmbConnConfig): Boolean {
        if (cfg.host.isEmpty()) {
            showStatus(binding, getString(R.string.msg_smb_host_required))
            return false
        }
        if (cfg.share.isEmpty()) {
            showStatus(binding, getString(R.string.msg_smb_share_required))
            return false
        }
        return true
    }

    private fun saveChanges(
        binding: DialogSmbConfigBinding,
        autoSyncOnModeChange: Boolean = false,
    ): Boolean {
        val cfg = readFormConfig(binding)
        if (!validateForm(binding, cfg)) return false
        val rootPath = SmbUrl.normalizeRootPath(binding.smbRootPath.text?.toString().orEmpty())
        val wasEnabled = RemoteBackendMode.SMB.key in webDavSettings.enabledCloudProviders
        webDavSettings.saveSmbConfig(
            host = cfg.host,
            port = cfg.port,
            share = cfg.share,
            username = cfg.username,
            password = cfg.password,
            domain = cfg.domain,
            guest = cfg.guest,
            rootPath = rootPath,
        )
        smbClient.closeCachedConnection()
        webDavSettings.setCloudProviderEnabled(RemoteBackendMode.SMB.key, true)
        if (autoSyncOnModeChange || !wasEnabled) {
            musicRepository.onCloudSourcesChanged(
                newlyEnabledMode = if (autoSyncOnModeChange) RemoteBackendMode.SMB else null
            )
        }
        return true
    }

    private fun openFolderPicker(binding: DialogSmbConfigBinding) {
        val cfg = readFormConfig(binding)
        if (!validateForm(binding, cfg)) return
        val initialPath = SmbUrl.normalizeRootPath(binding.smbRootPath.text?.toString().orEmpty())
        SmbFolderPickerDialog.show(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            client = smbClient,
            connConfig = cfg,
            initialPath = initialPath,
        ) { pickedPath ->
            binding.smbRootPath.text = pickedPath
            if (webDavSettings.isSmbConfigured) {
                webDavSettings.setSmbRootPath(pickedPath)
            }
        }
    }

    private fun testConnection(binding: DialogSmbConfigBinding) {
        val cfg = readFormConfig(binding)
        if (!validateForm(binding, cfg)) return
        val rootPath = SmbUrl.normalizeRootPath(binding.smbRootPath.text?.toString().orEmpty())

        binding.smbTestBtn.isEnabled = false
        showStatus(binding, getString(R.string.msg_smb_testing))

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val count = smbClient.testConnection(cfg, rootPath)
                showStatus(binding, getString(R.string.msg_smb_test_success, count))
            } catch (e: Exception) {
                L.w(e, "SMB connection test failed")
                showStatus(
                    binding,
                    getString(R.string.msg_smb_test_failed, e.message ?: e.javaClass.simpleName),
                )
            } finally {
                binding.smbTestBtn.isEnabled = true
            }
        }
    }

    private fun startSync(binding: DialogSmbConfigBinding, forceRescan: Boolean) {
        if (!saveChanges(binding, autoSyncOnModeChange = false)) return
        musicRepository.requestWebDavSync(
            forceRescan = forceRescan,
            targetMode = RemoteBackendMode.SMB,
        )
        requireContext().showToast(getString(R.string.msg_smb_sync_started))
    }

    private fun updateSyncStateUi(binding: DialogSmbConfigBinding, state: WebDavSyncState?) {
        when (state) {
            null -> {
                binding.smbTestBtn.isEnabled = true
                binding.smbSyncBtn.isEnabled = true
                binding.smbFullRescanBtn.isEnabled = true
                binding.smbSyncProgress.isVisible = false
            }
            is WebDavSyncState.Indexing -> {
                binding.smbTestBtn.isEnabled = false
                binding.smbSyncBtn.isEnabled = false
                binding.smbFullRescanBtn.isEnabled = false
                binding.smbSyncProgress.isVisible = true
                when (val p = state.progress) {
                    is WebDavSyncProgress.Scanning -> {
                        binding.smbSyncProgress.isIndeterminate = true
                        showStatus(
                            binding,
                            getString(R.string.fmt_webdav_progress_dirs_files, p.dirs, p.files),
                        )
                    }
                    is WebDavSyncProgress.Comparing -> {
                        binding.smbSyncProgress.isIndeterminate = p.total <= 0
                        if (p.total > 0) {
                            binding.smbSyncProgress.max = p.total
                            binding.smbSyncProgress.setProgressCompat(p.current, true)
                        }
                        showStatus(
                            binding,
                            "${getString(R.string.lbl_webdav_progress_comparing)} ${p.current}/${p.total}",
                        )
                    }
                    is WebDavSyncProgress.Parsing -> {
                        binding.smbSyncProgress.isIndeterminate = p.total <= 0
                        if (p.total > 0) {
                            binding.smbSyncProgress.max = p.total
                            binding.smbSyncProgress.setProgressCompat(p.current, true)
                        }
                        showStatus(
                            binding,
                            "${getString(R.string.lbl_webdav_progress_parsing)} ${p.current}/${p.total}",
                        )
                    }
                }
            }
            is WebDavSyncState.Completed -> {
                binding.smbTestBtn.isEnabled = true
                binding.smbSyncBtn.isEnabled = true
                binding.smbFullRescanBtn.isEnabled = true
                binding.smbSyncProgress.isVisible = false
                val err = state.error
                if (err != null) {
                    showStatus(
                        binding,
                        getString(R.string.msg_webdav_sync_failed, err.localizedMessage ?: "Unknown error"),
                    )
                } else if (state.totalSongs == 0) {
                    showStatus(binding, getString(R.string.msg_webdav_no_audio))
                } else {
                    showStatus(
                        binding,
                        "${getString(R.string.lbl_webdav_progress_done)} (${state.totalSongs})",
                    )
                }
            }
        }
    }

    private fun showStatus(binding: DialogSmbConfigBinding, text: String) {
        binding.smbStatusText.text = text
        binding.smbStatusText.isVisible = text.isNotBlank()
    }

    companion object {
        private const val KEY_ROOT_PATH = "smb_root_path"

        fun newInstance() = SmbConfigDialog()
    }
}

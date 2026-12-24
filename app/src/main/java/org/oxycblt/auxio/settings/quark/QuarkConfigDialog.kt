/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkConfigDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.settings.quark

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
import org.oxycblt.auxio.databinding.DialogQuarkConfigBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavSyncProgress
import org.oxycblt.auxio.webdav.WebDavSyncState
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkFolderPickerDialog
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.quark.QuarkWebLoginDialog
import timber.log.Timber as L

/** 夸克网盘直连配置弹窗（居中 28dp 模态卡片）。 */
@AndroidEntryPoint
class QuarkConfigDialog : ViewBindingMaterialDialogFragment<DialogQuarkConfigBinding>() {

    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var quarkClient: QuarkClient
    @Inject lateinit var musicRepository: MusicRepository

    override fun onCreateBinding(inflater: LayoutInflater) = DialogQuarkConfigBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f)
    }

    override fun onBindingCreated(binding: DialogQuarkConfigBinding, savedInstanceState: Bundle?) {
        binding.quarkRootPath.text =
            savedInstanceState?.getString(KEY_ROOT_PATH) ?: webDavSettings.quarkRootPath

        renderAuthState(binding)

        binding.quarkCloseBtn.setOnClickListener { dismiss() }
        binding.quarkCancelBtn.setOnClickListener { dismiss() }
        binding.quarkSaveBtn.setOnClickListener {
            if (saveChanges(binding, autoSyncOnModeChange = true)) {
                dismiss()
            }
        }

        binding.quarkWebLoginBtn.setOnClickListener {
            QuarkWebLoginDialog.show(
                context = requireContext(),
                onCookieCaptured = { cookie -> verifyAndSaveCookie(binding, cookie) },
            )
        }
        binding.quarkPasteCookieBtn.setOnClickListener {
            QuarkWebLoginDialog.showManualPasteDialog(
                context = requireContext(),
                onCookieCaptured = { cookie -> verifyAndSaveCookie(binding, cookie) },
            )
        }
        binding.quarkLogoutBtn.setOnClickListener {
            webDavSettings.clearQuarkAuth()
            webDavSettings.setCloudProviderEnabled(RemoteBackendMode.QUARK.key, false)
            quarkClient.clearDirectoryCaches()
            QuarkWebLoginDialog.clearQuarkCookies()
            musicRepository.onCloudSourcesChanged(clearedMode = RemoteBackendMode.QUARK)
            renderAuthState(binding)
            showStatus(binding, getString(R.string.msg_quark_logged_out))
        }

        binding.quarkRootRow.setOnClickListener { openFolderPicker(binding) }
        binding.quarkRootPickBtn.setOnClickListener { openFolderPicker(binding) }
        binding.quarkTestBtn.setOnClickListener { testConnection(binding) }
        binding.quarkSyncBtn.setOnClickListener { startSync(binding, forceRescan = false) }
        binding.quarkFullRescanBtn.setOnClickListener {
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
        binding?.quarkRootPath?.text?.toString()?.let { outState.putString(KEY_ROOT_PATH, it) }
    }

    private fun renderAuthState(binding: DialogQuarkConfigBinding) {
        val authorized = webDavSettings.isQuarkAuthorized
        if (!authorized) {
            binding.quarkAuthStatus.setText(R.string.lbl_quark_status_unconfigured)
            binding.quarkNonVipHint.isVisible = false
            binding.quarkLogoutBtn.isVisible = false
        } else {
            val nick =
                webDavSettings.quarkNickname.ifBlank {
                    getString(R.string.lbl_quark_default_user)
                }
            val vip = webDavSettings.quarkVipLabel.ifBlank { getString(R.string.lbl_logged_in) }
            binding.quarkAuthStatus.text = getString(R.string.fmt_quark_status_signed_in, nick, vip)
            binding.quarkNonVipHint.isVisible = vip == "普通用户"
            binding.quarkLogoutBtn.isVisible = true
        }
    }

    private fun verifyAndSaveCookie(binding: DialogQuarkConfigBinding, cookie: String) {
        showStatus(binding, getString(R.string.msg_quark_verifying_account))
        binding.quarkWebLoginBtn.isEnabled = false
        binding.quarkPasteCookieBtn.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val info = quarkClient.fetchAccountInfo(overrideCookie = cookie)
                val wasEnabled = RemoteBackendMode.QUARK.key in webDavSettings.enabledCloudProviders
                webDavSettings.saveQuarkAuth(
                    cookie = cookie,
                    nickname = info.nickname,
                    vipLabel = info.vipLabel,
                )
                webDavSettings.setCloudProviderEnabled(RemoteBackendMode.QUARK.key, true)
                quarkClient.clearDirectoryCaches()
                musicRepository.onCloudSourcesChanged(
                    newlyEnabledMode = if (wasEnabled) null else RemoteBackendMode.QUARK
                )
                renderAuthState(binding)
                showStatus(
                    binding,
                    getString(R.string.msg_quark_login_success, info.nickname, info.vipLabel),
                )
            } catch (e: Exception) {
                L.w(e, "Failed to verify Quark cookie")
                showStatus(
                    binding,
                    getString(R.string.msg_quark_login_failed, e.message ?: e.javaClass.simpleName),
                )
            } finally {
                binding.quarkWebLoginBtn.isEnabled = true
                binding.quarkPasteCookieBtn.isEnabled = true
            }
        }
    }

    private fun openFolderPicker(binding: DialogQuarkConfigBinding) {
        if (!webDavSettings.isQuarkAuthorized) {
            showStatus(binding, getString(R.string.msg_quark_auth_required))
            return
        }
        val initialPath = QuarkUrl.normalizeRootPath(binding.quarkRootPath.text?.toString().orEmpty())
        QuarkFolderPickerDialog.show(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            quarkClient = quarkClient,
            initialPath = initialPath,
        ) { pickedPath ->
            binding.quarkRootPath.text = pickedPath
            webDavSettings.setQuarkRootPath(pickedPath)
        }
    }

    private fun testConnection(binding: DialogQuarkConfigBinding) {
        if (!webDavSettings.isQuarkAuthorized) {
            showStatus(binding, getString(R.string.msg_quark_auth_required))
            return
        }
        val rootPath = QuarkUrl.normalizeRootPath(binding.quarkRootPath.text?.toString().orEmpty())
        binding.quarkTestBtn.isEnabled = false
        showStatus(binding, getString(R.string.msg_quark_testing))

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val (info, count) = quarkClient.testConnection(rootPath = rootPath)
                webDavSettings.saveQuarkAuth(
                    cookie = webDavSettings.quarkCookie,
                    nickname = info.nickname,
                    vipLabel = info.vipLabel,
                )
                renderAuthState(binding)
                showStatus(
                    binding,
                    getString(R.string.msg_quark_test_success, info.nickname, info.vipLabel, count),
                )
            } catch (e: Exception) {
                L.w(e, "Quark connection test failed")
                showStatus(
                    binding,
                    getString(R.string.msg_quark_test_failed, e.message ?: e.javaClass.simpleName),
                )
            } finally {
                binding.quarkTestBtn.isEnabled = true
            }
        }
    }

    private fun saveChanges(
        binding: DialogQuarkConfigBinding,
        autoSyncOnModeChange: Boolean = false,
    ): Boolean {
        if (!webDavSettings.isQuarkAuthorized) {
            showStatus(binding, getString(R.string.msg_quark_auth_required))
            return false
        }
        val rootPath = QuarkUrl.normalizeRootPath(binding.quarkRootPath.text?.toString().orEmpty())
        val wasEnabled = RemoteBackendMode.QUARK.key in webDavSettings.enabledCloudProviders
        webDavSettings.setQuarkRootPath(rootPath)
        webDavSettings.setCloudProviderEnabled(RemoteBackendMode.QUARK.key, true)
        if (autoSyncOnModeChange || !wasEnabled) {
            musicRepository.onCloudSourcesChanged(
                newlyEnabledMode = if (autoSyncOnModeChange) RemoteBackendMode.QUARK else null
            )
        }
        return true
    }

    private fun startSync(binding: DialogQuarkConfigBinding, forceRescan: Boolean) {
        if (!saveChanges(binding, autoSyncOnModeChange = false)) return
        musicRepository.requestWebDavSync(
            forceRescan = forceRescan,
            targetMode = RemoteBackendMode.QUARK,
        )
        requireContext().showToast(getString(R.string.msg_quark_sync_started))
    }

    private fun updateSyncStateUi(binding: DialogQuarkConfigBinding, state: WebDavSyncState?) {
        when (state) {
            null -> {
                binding.quarkTestBtn.isEnabled = true
                binding.quarkSyncBtn.isEnabled = true
                binding.quarkFullRescanBtn.isEnabled = true
                binding.quarkSyncProgress.isVisible = false
            }
            is WebDavSyncState.Indexing -> {
                binding.quarkTestBtn.isEnabled = false
                binding.quarkSyncBtn.isEnabled = false
                binding.quarkFullRescanBtn.isEnabled = false
                binding.quarkSyncProgress.isVisible = true
                when (val p = state.progress) {
                    is WebDavSyncProgress.Scanning -> {
                        binding.quarkSyncProgress.isIndeterminate = true
                        showStatus(
                            binding,
                            getString(R.string.fmt_webdav_progress_dirs_files, p.dirs, p.files),
                        )
                    }
                    is WebDavSyncProgress.Comparing -> {
                        binding.quarkSyncProgress.isIndeterminate = p.total <= 0
                        if (p.total > 0) {
                            binding.quarkSyncProgress.max = p.total
                            binding.quarkSyncProgress.setProgressCompat(p.current, true)
                        }
                        showStatus(
                            binding,
                            "${getString(R.string.lbl_webdav_progress_comparing)} ${p.current}/${p.total}",
                        )
                    }
                    is WebDavSyncProgress.Parsing -> {
                        binding.quarkSyncProgress.isIndeterminate = p.total <= 0
                        if (p.total > 0) {
                            binding.quarkSyncProgress.max = p.total
                            binding.quarkSyncProgress.setProgressCompat(p.current, true)
                        }
                        showStatus(
                            binding,
                            "${getString(R.string.lbl_webdav_progress_parsing)} ${p.current}/${p.total}",
                        )
                    }
                }
            }
            is WebDavSyncState.Completed -> {
                binding.quarkTestBtn.isEnabled = true
                binding.quarkSyncBtn.isEnabled = true
                binding.quarkFullRescanBtn.isEnabled = true
                binding.quarkSyncProgress.isVisible = false
                val err = state.error
                if (err != null) {
                    showStatus(
                        binding,
                        getString(
                            R.string.msg_webdav_sync_failed,
                            err.localizedMessage ?: "Unknown error",
                        ),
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

    private fun showStatus(binding: DialogQuarkConfigBinding, message: String) {
        binding.quarkStatusText.text = message
        binding.quarkStatusText.isVisible = message.isNotBlank()
    }

    companion object {
        private const val KEY_ROOT_PATH = "root_path"

        fun newInstance() = QuarkConfigDialog()
    }
}

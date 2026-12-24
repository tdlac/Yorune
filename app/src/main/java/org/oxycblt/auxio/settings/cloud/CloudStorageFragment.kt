/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CloudStorageFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.settings.cloud

import android.os.Bundle
import android.view.LayoutInflater
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentCloudStorageBinding
import org.oxycblt.auxio.databinding.ItemCloudSourceBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavConfigDialog
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.settings.quark.QuarkConfigDialog
import org.oxycblt.auxio.settings.smb.SmbConfigDialog
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * 独立「云端存储」多源并行管理页面。
 *
 * 将 WebDAV/AList 与中国移动云盘直连从原先的 2-Tab 互斥弹窗拆分为独立卡片列表，
 * 支持多源并行启用，并为未来接入夸克、SMB 等直连源预留统一扩展点。
 */
@AndroidEntryPoint
class CloudStorageFragment : ViewBindingFragment<FragmentCloudStorageBinding>() {

    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var musicRepository: MusicRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    enum class CloudProvider(
        val key: String,
        @StringRes val titleRes: Int,
        @StringRes val protocolRes: Int,
        @DrawableRes val iconRes: Int,
        val supported: Boolean,
        val backendMode: RemoteBackendMode? = null,
    ) {
        CLOUD139(
            key = RemoteBackendMode.CLOUD139.key,
            titleRes = R.string.lbl_cloud_provider_139,
            protocolRes = R.string.lbl_cloud_protocol_direct,
            iconRes = R.drawable.ic_folder_special_24,
            supported = true,
            backendMode = RemoteBackendMode.CLOUD139,
        ),
        WEBDAV(
            key = RemoteBackendMode.WEBDAV.key,
            titleRes = R.string.lbl_cloud_provider_webdav,
            protocolRes = R.string.lbl_cloud_protocol_webdav,
            iconRes = R.drawable.ic_folder_special_24,
            supported = true,
            backendMode = RemoteBackendMode.WEBDAV,
        ),
        QUARK(
            key = RemoteBackendMode.QUARK.key,
            titleRes = R.string.lbl_cloud_provider_quark,
            protocolRes = R.string.lbl_cloud_protocol_direct,
            iconRes = R.drawable.ic_folder_special_24,
            supported = true,
            backendMode = RemoteBackendMode.QUARK,
        ),
        SMB(
            key = RemoteBackendMode.SMB.key,
            titleRes = R.string.lbl_cloud_provider_smb,
            protocolRes = R.string.lbl_cloud_protocol_smb,
            iconRes = R.drawable.ic_folder_special_24,
            supported = true,
            backendMode = RemoteBackendMode.SMB,
        ),
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentCloudStorageBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentCloudStorageBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.cloudStorageToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.cloudStorageToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        binding.cloudStorageScroll.setOnApplyWindowInsetsListener { v, insets ->
            v.applySafeReadingInsets(insets, includeBottom = true)
            insets
        }
        binding.cloudAddSourceBtn.setOnClickListener { showAddProviderDialog() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                webDavSettings.configFlow.collect { renderSources() }
            }
        }
        renderSources()
    }

    override fun onResume() {
        super.onResume()
        renderSources()
    }

    private fun renderSources() {
        val binding = binding ?: return
        val enabled = webDavSettings.enabledCloudProviders
        val activeMode = webDavSettings.backendMode

        val configuredProviders =
            listOf(
                CloudProvider.CLOUD139,
                CloudProvider.QUARK,
                CloudProvider.WEBDAV,
                CloudProvider.SMB,
            )
        val enabledCount =
            configuredProviders.count { provider ->
                provider.key in enabled && isProviderConfigured(provider)
            }

        binding.cloudSummaryTitle.text =
            if (enabledCount > 0) {
                getString(R.string.fmt_cloud_enabled_count, enabledCount)
            } else {
                getString(R.string.lbl_cloud_none_enabled)
            }

        val container = binding.cloudSourcesContainer
        container.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())

        for (provider in configuredProviders) {
            val itemBinding = ItemCloudSourceBinding.inflate(inflater, container, false)
            bindSourceCard(itemBinding, provider, enabled, activeMode)
            container.addView(itemBinding.root)
        }
    }

    private fun bindSourceCard(
        card: ItemCloudSourceBinding,
        provider: CloudProvider,
        enabledSet: Set<String>,
        activeMode: RemoteBackendMode,
    ) {
        val configured = isProviderConfigured(provider)
        val isEnabled = configured && provider.key in enabledSet
        val isActive = configured && provider.backendMode == activeMode

        card.cloudSourceIcon.setImageResource(provider.iconRes)
        card.cloudSourceTitle.setText(provider.titleRes)
        card.cloudSourceProtocol.setText(provider.protocolRes)
        card.cloudSourceSubtitle.text = buildProviderSubtitle(provider, configured)

        card.cloudSourceSwitch.setOnCheckedChangeListener(null)
        card.cloudSourceSwitch.isChecked = isEnabled
        card.cloudSourceSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !configured) {
                card.cloudSourceSwitch.isChecked = false
                openProviderConfig(provider)
                return@setOnCheckedChangeListener
            }
            webDavSettings.setCloudProviderEnabled(provider.key, checked)
            musicRepository.onCloudSourcesChanged(
                newlyEnabledMode = if (checked) provider.backendMode else null
            )
            renderSources()
        }

        card.cloudSourceStatus.text =
            when {
                !configured -> getString(R.string.lbl_cloud_status_unconfigured)
                isActive && isEnabled -> getString(R.string.lbl_cloud_status_active)
                isEnabled -> getString(R.string.lbl_cloud_status_parallel_enabled)
                else -> getString(R.string.lbl_cloud_status_paused)
            }

        card.cloudSourcePrimaryBtn.isVisible = isEnabled && !isActive
        card.cloudSourcePrimaryBtn.setOnClickListener {
            provider.backendMode?.let { mode ->
                webDavSettings.setCloudProviderEnabled(provider.key, true)
                webDavSettings.setBackendMode(mode)
                requireContext().showToast(
                    getString(R.string.msg_cloud_switched_active, getString(provider.titleRes))
                )
                renderSources()
            }
        }

        card.cloudSourceConfigBtn.setText(
            if (configured) R.string.lbl_cloud_configure else R.string.lbl_cloud_connect
        )
        card.cloudSourceConfigBtn.setOnClickListener { openProviderConfig(provider) }
    }

    private fun isProviderConfigured(provider: CloudProvider): Boolean =
        when (provider) {
            CloudProvider.CLOUD139 -> webDavSettings.isCloud139Authorized
            CloudProvider.QUARK -> webDavSettings.isQuarkAuthorized
            CloudProvider.WEBDAV -> webDavSettings.isWebDavConfigured
            CloudProvider.SMB -> webDavSettings.isSmbConfigured
        }

    private fun buildProviderSubtitle(provider: CloudProvider, configured: Boolean): String =
        when (provider) {
            CloudProvider.CLOUD139 ->
                if (configured) {
                    val root = webDavSettings.cloud139RootPath.ifBlank { "/" }
                    getString(R.string.fmt_cloud_139_summary, root)
                } else {
                    getString(R.string.desc_cloud_139_unconfigured)
                }
            CloudProvider.QUARK ->
                if (configured) {
                    val nick =
                        webDavSettings.quarkNickname.ifBlank {
                            getString(R.string.lbl_quark_default_user)
                        }
                    val vip =
                        webDavSettings.quarkVipLabel.ifBlank { getString(R.string.lbl_logged_in) }
                    val root = webDavSettings.quarkRootPath.ifBlank { "/" }
                    getString(R.string.fmt_cloud_quark_summary, nick, vip, root)
                } else {
                    getString(R.string.desc_cloud_quark_unconfigured)
                }
            CloudProvider.WEBDAV ->
                if (configured) {
                    webDavSettings.serverUrl.trim()
                } else {
                    getString(R.string.desc_cloud_webdav_unconfigured)
                }
            CloudProvider.SMB ->
                if (configured) {
                    val root = webDavSettings.smbRootPath.ifBlank { "/" }
                    getString(
                        R.string.fmt_cloud_smb_summary,
                        webDavSettings.smbHost.trim(),
                        webDavSettings.smbShare.trim(),
                        root,
                    )
                } else {
                    getString(R.string.desc_cloud_smb_unconfigured)
                }
        }

    private fun openProviderConfig(provider: CloudProvider) {
        val mode = provider.backendMode ?: return
        when (mode) {
            RemoteBackendMode.SMB ->
                SmbConfigDialog.newInstance().show(parentFragmentManager, "smb_source_config")
            RemoteBackendMode.QUARK ->
                QuarkConfigDialog.newInstance().show(parentFragmentManager, "quark_source_config")
            else ->
                WebDavConfigDialog.newInstance(mode)
                    .show(parentFragmentManager, "cloud_source_config")
        }
    }

    private fun showAddProviderDialog() {
        val providers = CloudProvider.entries
        val labels =
            providers
                .map { provider ->
                    val name = getString(provider.titleRes)
                    val protocol = getString(provider.protocolRes)
                    if (provider.supported) {
                        "$name · $protocol"
                    } else {
                        "$name · $protocol（${getString(R.string.lbl_cloud_coming_soon)}）"
                    }
                }
                .toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_cloud_add_source)
            .setItems(labels) { _, which ->
                val chosen = providers[which]
                if (chosen.supported) {
                    openProviderConfig(chosen)
                } else {
                    requireContext().showToast(
                        getString(R.string.msg_cloud_provider_coming_soon, getString(chosen.titleRes))
                    )
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }
}

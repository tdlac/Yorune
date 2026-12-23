/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * WebDavConfigDialog.kt is part of Auxio.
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

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogWebdavBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.service.WebDavDataSource
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavSyncProgress
import org.oxycblt.auxio.webdav.WebDavSyncState
import org.oxycblt.auxio.webdav.cloud139.Cloud139AuthClient
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139FolderPickerDialog
import org.oxycblt.auxio.webdav.cloud139.Cloud139WebLoginDialog
import timber.log.Timber as L

@AndroidEntryPoint
class WebDavConfigDialog : ViewBindingMaterialDialogFragment<DialogWebdavBinding>() {

    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var cloud139Client: Cloud139Client
    @Inject lateinit var musicRepository: MusicRepository

    private var selectedMode: RemoteBackendMode = RemoteBackendMode.WEBDAV
    private var awaitingBrowserReturn: Boolean = false
    private var authRequestInFlight: Boolean = false

    override fun onCreateBinding(inflater: LayoutInflater) = DialogWebdavBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f)
    }

    override fun onBindingCreated(binding: DialogWebdavBinding, savedInstanceState: Bundle?) {
        selectedMode =
            savedInstanceState?.getString(KEY_SELECTED_MODE)?.let {
                RemoteBackendMode.fromKey(it)
            }
                ?: arguments?.getString(ARG_INITIAL_MODE)?.let { RemoteBackendMode.fromKey(it) }
                ?: webDavSettings.backendMode
        awaitingBrowserReturn =
            savedInstanceState?.getBoolean(KEY_AWAITING_BROWSER_RETURN, false) ?: false

        binding.webdavCloseBtn.setOnClickListener { dismiss() }
        binding.webdavCancelBtn.setOnClickListener { dismiss() }
        binding.webdavSaveBtn.setOnClickListener {
            saveChanges()
            dismiss()
        }

        binding.webdavModeWebdav.setOnClickListener {
            if (selectedMode != RemoteBackendMode.WEBDAV) {
                selectedMode = RemoteBackendMode.WEBDAV
                applyModeUi(binding)
            }
        }
        binding.webdavModeCloud139.setOnClickListener {
            if (selectedMode != RemoteBackendMode.CLOUD139) {
                selectedMode = RemoteBackendMode.CLOUD139
                applyModeUi(binding)
            }
        }

        if (savedInstanceState == null) {
            binding.webdavUrl.setText(webDavSettings.serverUrl)
            binding.webdavUsername.setText(webDavSettings.username)
            binding.webdavPassword.setText(webDavSettings.password)
            binding.webdavRootPath.text = webDavSettings.cloud139RootPath
        } else {
            binding.webdavRootPath.text =
                savedInstanceState.getString(KEY_ROOT_PATH) ?: webDavSettings.cloud139RootPath
        }
        applyModeUi(binding)

        binding.webdavLoginBtn.setOnClickListener { openCloud139WebLogin() }
        binding.webdavReauthBtn.setOnClickListener {
            loginOrCheckAuth(forcedAuth = true, silentOnPending = false)
        }
        binding.webdavLogoutBtn.setOnClickListener { confirmLogout() }
        binding.webdavRootCard.setOnClickListener { openCloud139FolderPicker() }
        binding.webdavRootPickBtn.setOnClickListener { openCloud139FolderPicker() }
        binding.webdavTestBtn.setOnClickListener { testConnection() }
        binding.webdavSyncBtn.setOnClickListener { startSync(forceRescan = false) }
        binding.webdavFullRescanBtn.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.msg_webdav_full_rescan_confirm)
                .setPositiveButton(R.string.lbl_webdav_full_rescan) { _, _ ->
                    startSync(forceRescan = true)
                }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            musicRepository.webDavSyncState.collect { state -> updateSyncStateUi(state) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SELECTED_MODE, selectedMode.key)
        outState.putBoolean(KEY_AWAITING_BROWSER_RETURN, awaitingBrowserReturn)
        binding?.webdavRootPath?.text?.toString()?.let { outState.putString(KEY_ROOT_PATH, it) }
    }

    override fun onResume() {
        super.onResume()
        if (
            awaitingBrowserReturn &&
                selectedMode == RemoteBackendMode.CLOUD139 &&
                !webDavSettings.isCloud139Authorized &&
                webDavSettings.cloud139AuthUuid.isNotBlank() &&
                !authRequestInFlight
        ) {
            awaitingBrowserReturn = false
            loginOrCheckAuth(forcedAuth = false, silentOnPending = true)
        }
    }

    private fun applyModeUi(binding: DialogWebdavBinding) {
        val cloud139 = selectedMode == RemoteBackendMode.CLOUD139
        val fullAuthorized = cloud139 && webDavSettings.hasCloud139WriteCredential
        val legacyAiOnly =
            cloud139 && !fullAuthorized && webDavSettings.cloud139AccessToken.isNotBlank()
        val authorized = fullAuthorized || legacyAiOnly

        binding.webdavModeBadge.setText(
            if (cloud139) R.string.lbl_webdav_badge_cloud139 else R.string.lbl_webdav_badge_webdav
        )
        styleModeTab(binding.webdavModeWebdav, selected = !cloud139)
        styleModeTab(binding.webdavModeCloud139, selected = cloud139)

        binding.webdavCredentialsContainer.isVisible = !cloud139
        binding.webdavAuthCard.isVisible = cloud139
        binding.webdavLoginBtn.isVisible = cloud139 && !fullAuthorized
        binding.webdavReauthBtn.isVisible = false
        binding.webdavRootContainer.isVisible = fullAuthorized
        binding.webdavLogoutBtn.isVisible = authorized

        val showSyncActions = !cloud139 || fullAuthorized
        binding.webdavSyncActionsRow.isVisible = showSyncActions

        if (cloud139) {
            val ctx = requireContext()
            val primaryColor =
                ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
            val mutedColor =
                ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutline).defaultColor
            val errorColor =
                ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorError).defaultColor

            val dotColor =
                when {
                    fullAuthorized -> primaryColor
                    legacyAiOnly -> errorColor
                    else -> mutedColor
                }
            binding.webdavAuthDot.background = makeDotDrawable(dotColor)
            binding.webdavAuthTitle.setTextColor(dotColor)
            binding.webdavAuthTitle.setText(
                when {
                    fullAuthorized -> R.string.lbl_cloud139_auth_title_ok
                    legacyAiOnly -> R.string.lbl_cloud139_auth_title_upgrade
                    else -> R.string.lbl_cloud139_auth_title_none
                }
            )
            // 仅旧版 AI 空间升级警告需要额外说明，正常已授权/未授权态由标题和登录按钮表达
            if (legacyAiOnly) {
                binding.webdavAuthStatus.setText(R.string.msg_cloud139_status_legacy_upgrade)
                binding.webdavAuthStatus.isVisible = true
            } else {
                binding.webdavAuthStatus.isVisible = false
            }
            binding.webdavLoginBtn.setText(
                if (legacyAiOnly) {
                    R.string.lbl_cloud139_upgrade_full_login
                } else {
                    R.string.lbl_cloud139_login
                }
            )
            if (fullAuthorized && binding.webdavRootPath.text.isNullOrBlank()) {
                binding.webdavRootPath.text = webDavSettings.cloud139RootPath
            }
        }
    }

    private fun styleModeTab(button: MaterialButton, selected: Boolean) {
        val ctx = requireContext()
        if (selected) {
            val bg =
                ctx.getAttrColorCompat(com.google.android.material.R.attr.colorPrimaryContainer)
                    .defaultColor
            val fg =
                ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnPrimaryContainer)
                    .defaultColor
            button.backgroundTintList = ColorStateList.valueOf(bg)
            button.setTextColor(fg)
            button.setIconResource(R.drawable.ic_check_20)
            button.iconTint = ColorStateList.valueOf(fg)
        } else {
            val fg =
                ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                    .defaultColor
            button.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            button.setTextColor(fg)
            button.icon = null
        }
    }

    private fun makeDotDrawable(color: Int) =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    private fun openCloud139WebLogin() {
        Cloud139WebLoginDialog.show(
            context = requireContext(),
            title = getString(R.string.lbl_cloud139_login),
            onTokenCaptured = { token ->
                val wasEnabled =
                    RemoteBackendMode.CLOUD139.key in webDavSettings.enabledCloudProviders
                webDavSettings.saveCloud139WriteCredential(token)
                webDavSettings.setCloudProviderEnabled(RemoteBackendMode.CLOUD139.key, true)
                musicRepository.onCloudSourcesChanged(
                    newlyEnabledMode = if (wasEnabled) null else RemoteBackendMode.CLOUD139
                )
                if (isAdded) {
                    requireBinding().webdavRootPath.text = webDavSettings.cloud139RootPath
                    applyModeUi(requireBinding())
                    context?.showToast(R.string.msg_cloud139_auth_success)
                }
            },
        )
    }

    private fun persistCurrentMode() {
        webDavSettings.setCloudProviderEnabled(selectedMode.key, true)
        if (selectedMode == RemoteBackendMode.CLOUD139 && webDavSettings.isCloud139Authorized) {
            val rootPath = requireBinding().webdavRootPath.text?.toString().orEmpty()
            webDavSettings.setCloud139RootPath(rootPath)
        }
    }

    private fun loginOrCheckAuth(forcedAuth: Boolean = false, silentOnPending: Boolean = false) {
        if (authRequestInFlight) return
        val binding = requireBinding()
        authRequestInFlight = true
        binding.webdavLoginBtn.isEnabled = false
        binding.webdavReauthBtn.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                when (val result = cloud139Client.loginOrCheckAuth(forcedAuth = forcedAuth)) {
                    is Cloud139AuthClient.AuthResult.NeedsUserAuth -> {
                        awaitingBrowserReturn = true
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.authPageUrl)))
                        }.onFailure { error ->
                            awaitingBrowserReturn = false
                            showCloud139Error(error.message.orEmpty())
                        }
                        context?.showToast(R.string.msg_cloud139_auth_open_browser)
                    }
                    is Cloud139AuthClient.AuthResult.Authorized -> {
                        awaitingBrowserReturn = false
                        if (isAdded) {
                            requireBinding().webdavRootPath.text = webDavSettings.cloud139RootPath
                        }
                        context?.showToast(R.string.msg_cloud139_auth_success)
                    }
                    is Cloud139AuthClient.AuthResult.Error -> {
                        if (result.code == Cloud139AuthClient.RESULT_CODE_AUTH_PENDING) {
                            if (!silentOnPending && isAdded) {
                                showAuthPendingRetryDialog()
                            }
                        } else {
                            showCloud139Error(result.message)
                        }
                    }
                }
            } finally {
                authRequestInFlight = false
                if (isAdded) {
                    requireBinding().webdavLoginBtn.isEnabled = true
                    requireBinding().webdavReauthBtn.isEnabled = true
                    applyModeUi(requireBinding())
                }
            }
        }
    }

    private fun showAuthPendingRetryDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_cloud139_auth_pending_title)
            .setMessage(R.string.msg_cloud139_auth_pending_dialog)
            .setPositiveButton(R.string.lbl_cloud139_reopen_auth) { _, _ ->
                loginOrCheckAuth(forcedAuth = true, silentOnPending = false)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun openCloud139FolderPicker() {
        if (!webDavSettings.isCloud139Authorized) {
            context?.showToast(R.string.msg_cloud139_login_required)
            return
        }
        val binding = requireBinding()
        val currentPath =
            binding.webdavRootPath.text?.toString()?.trim().orEmpty().ifEmpty {
                webDavSettings.cloud139RootPath
            }
        Cloud139FolderPickerDialog.show(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            cloud139Client = cloud139Client,
            initialPath = currentPath,
            onSelected = { selectedPath ->
                if (isAdded) {
                    requireBinding().webdavRootPath.text = selectedPath
                }
                webDavSettings.setCloud139RootPath(selectedPath)
            },
        )
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.msg_cloud139_logout_confirm)
            .setPositiveButton(R.string.lbl_cloud139_logout) { _, _ ->
                awaitingBrowserReturn = false
                Cloud139WebLoginDialog.clearCookies()
                viewLifecycleOwner.lifecycleScope.launch {
                    val hadIdaasToken = webDavSettings.cloud139AccessToken.isNotBlank()
                    val remoteUnbound = cloud139Client.logout()
                    webDavSettings.setCloudProviderEnabled(RemoteBackendMode.CLOUD139.key, false)
                    musicRepository.onCloudSourcesChanged(clearedMode = RemoteBackendMode.CLOUD139)
                    if (isAdded) {
                        context?.showToast(
                            if (!hadIdaasToken || remoteUnbound) {
                                R.string.msg_cloud139_signed_out
                            } else {
                                R.string.msg_cloud139_signed_out_local
                            }
                        )
                        applyModeUi(requireBinding())
                    }
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showCloud139Error(detail: String) {
        val message =
            getString(R.string.msg_cloud139_error_format, detail.ifEmpty { "Unknown error" })
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun testConnection() {
        if (selectedMode == RemoteBackendMode.CLOUD139) {
            loginOrCheckAuth()
            return
        }
        val binding = requireBinding()
        val url = binding.webdavUrl.text?.toString()?.trim().orEmpty()
        val username = binding.webdavUsername.text?.toString()?.trim().orEmpty()
        val password = binding.webdavPassword.text?.toString().orEmpty()

        if (
            url.isEmpty() ||
                (!url.startsWith("http://", ignoreCase = true) &&
                    !url.startsWith("https://", ignoreCase = true))
        ) {
            binding.webdavUrlLayout.error = getString(R.string.msg_webdav_url_empty)
            return
        }
        binding.webdavUrlLayout.error = null

        binding.webdavTestBtn.isEnabled = false
        binding.webdavTestBtn.text = getString(R.string.msg_webdav_testing)

        viewLifecycleOwner.lifecycleScope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val client = WebDavDataSource.defaultOkHttpClient
                        val authHeader =
                            if (username.isNotEmpty()) {
                                Credentials.basic(username, password)
                            } else {
                                null
                            }

                        L.d("Testing WebDAV connection to $url with username: $username")

                        val propfindBuilder =
                            Request.Builder()
                                .url(url)
                                .method("PROPFIND", ByteArray(0).toRequestBody(null))
                                .header("Depth", "0")
                        if (authHeader != null) {
                            propfindBuilder.header("Authorization", authHeader)
                        }

                        val response =
                            try {
                                client.newCall(propfindBuilder.build()).execute()
                            } catch (e: IOException) {
                                L.w(e, "WebDAV PROPFIND failed, attempting fallback to HEAD/GET")
                                val headBuilder = Request.Builder().url(url).head()
                                if (authHeader != null) {
                                    headBuilder.header("Authorization", authHeader)
                                }
                                client.newCall(headBuilder.build()).execute()
                            }

                        response.use { resp ->
                            L.d("WebDAV response code: ${resp.code}")
                            if (resp.code == 405) {
                                val headBuilder = Request.Builder().url(url).head()
                                if (authHeader != null) {
                                    headBuilder.header("Authorization", authHeader)
                                }
                                client.newCall(headBuilder.build()).execute().use { it.code }
                            } else {
                                resp.code
                            }
                        }
                    }
                }

            if (!isAdded) return@launch

            binding.webdavTestBtn.isEnabled = true
            binding.webdavTestBtn.text = getString(R.string.lbl_webdav_test_connection)

            result.fold(
                onSuccess = { statusCode ->
                    when (statusCode) {
                        in 200..299 -> context?.showToast(R.string.msg_webdav_success)
                        401 -> context?.showToast(R.string.msg_webdav_auth_failed)
                        403 -> {
                            val msg =
                                getString(R.string.msg_webdav_error_format, "HTTP 403 Forbidden")
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                        404 -> {
                            val msg =
                                getString(R.string.msg_webdav_error_format, "HTTP 404 Not Found")
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                        else -> {
                            val msg =
                                getString(R.string.msg_webdav_error_format, "HTTP $statusCode")
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onFailure = { error ->
                    L.e(error, "WebDAV connection test failed completely")
                    val detail =
                        "${error.javaClass.simpleName}: ${error.localizedMessage ?: "Unknown error"}"
                    val msg = getString(R.string.msg_webdav_error_format, detail)
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                },
            )
        }
    }

    private fun saveChanges() {
        val wasEnabled = selectedMode.key in webDavSettings.enabledCloudProviders
        persistCurrentMode()
        if (selectedMode == RemoteBackendMode.WEBDAV) {
            val binding = requireBinding()
            val url = binding.webdavUrl.text?.toString()?.trim().orEmpty()
            val username = binding.webdavUsername.text?.toString()?.trim().orEmpty()
            val password = binding.webdavPassword.text?.toString().orEmpty()
            webDavSettings.setCredentialsSync(url, username, password)
        }
        musicRepository.onCloudSourcesChanged(
            newlyEnabledMode = if (!wasEnabled) selectedMode else null
        )
        context?.showToast(
            if (selectedMode == RemoteBackendMode.CLOUD139) {
                R.string.msg_cloud139_saved
            } else {
                R.string.msg_webdav_saved
            }
        )
    }

    private fun startSync(forceRescan: Boolean) {
        if (selectedMode == RemoteBackendMode.CLOUD139) {
            if (!webDavSettings.isCloud139Authorized) {
                context?.showToast(R.string.msg_cloud139_login_required)
                return
            }
            persistCurrentMode()
            musicRepository.requestWebDavSync(forceRescan, targetMode = RemoteBackendMode.CLOUD139)
            return
        }

        val binding = requireBinding()
        val url = binding.webdavUrl.text?.toString()?.trim().orEmpty()
        val username = binding.webdavUsername.text?.toString()?.trim().orEmpty()
        val password = binding.webdavPassword.text?.toString().orEmpty()

        if (
            url.isEmpty() ||
                (!url.startsWith("http://", ignoreCase = true) &&
                    !url.startsWith("https://", ignoreCase = true))
        ) {
            binding.webdavUrlLayout.error = getString(R.string.msg_webdav_url_empty)
            return
        }
        binding.webdavUrlLayout.error = null

        webDavSettings.setCredentialsSync(url, username, password)
        webDavSettings.setCloudProviderEnabled(RemoteBackendMode.WEBDAV.key, true)
        musicRepository.requestWebDavSync(forceRescan, targetMode = RemoteBackendMode.WEBDAV)
    }

    private fun updateSyncStateUi(state: WebDavSyncState?) {
        if (!isAdded) return
        val binding = requireBinding()
        val ctx = requireContext()
        val primaryColor =
            ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val errorColor =
            ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorError).defaultColor

        when (state) {
            null -> {
                binding.webdavTestBtn.isEnabled = true
                binding.webdavSyncBtn.isEnabled = true
                binding.webdavFullRescanBtn.isEnabled = true
                binding.webdavProgressCard.isVisible = false
            }
            is WebDavSyncState.Indexing -> {
                binding.webdavTestBtn.isEnabled = false
                binding.webdavSyncBtn.isEnabled = false
                binding.webdavFullRescanBtn.isEnabled = false
                binding.webdavProgressCard.isVisible = true
                binding.webdavProgress.isVisible = true
                binding.webdavProgressDot.background = makeDotDrawable(primaryColor)

                when (val progress = state.progress) {
                    is WebDavSyncProgress.Scanning -> {
                        binding.webdavStatusText.setText(R.string.lbl_webdav_progress_scanning)
                        binding.webdavProgressPercent.isVisible = false
                        binding.webdavProgress.isIndeterminate = true
                        binding.webdavMetricsRow.isVisible = true
                        binding.webdavMetricLeft.text =
                            getString(
                                R.string.fmt_webdav_progress_dirs_files,
                                progress.dirs,
                                progress.files,
                            )
                        binding.webdavMetricRight.text = ""
                    }
                    is WebDavSyncProgress.Comparing -> {
                        binding.webdavStatusText.setText(R.string.lbl_webdav_progress_comparing)
                        val pct =
                            if (progress.total > 0) {
                                ((progress.current * 100) / progress.total).coerceIn(0, 100)
                            } else {
                                0
                            }
                        binding.webdavProgressPercent.isVisible = progress.total > 0
                        binding.webdavProgressPercent.text = "$pct%"
                        binding.webdavProgress.isIndeterminate = progress.total <= 0
                        if (progress.total > 0) {
                            binding.webdavProgress.setProgressCompat(pct, true)
                        }
                        binding.webdavMetricsRow.isVisible = true
                        binding.webdavMetricLeft.text =
                            getString(
                                R.string.fmt_webdav_progress_count,
                                progress.current,
                                progress.total,
                            )
                        binding.webdavMetricRight.text = ""
                    }
                    is WebDavSyncProgress.Parsing -> {
                        binding.webdavStatusText.setText(R.string.lbl_webdav_progress_parsing)
                        val pct =
                            if (progress.total > 0) {
                                ((progress.current * 100) / progress.total).coerceIn(0, 100)
                            } else {
                                0
                            }
                        binding.webdavProgressPercent.isVisible = progress.total > 0
                        binding.webdavProgressPercent.text = "$pct%"
                        binding.webdavProgress.isIndeterminate = progress.total <= 0
                        if (progress.total > 0) {
                            binding.webdavProgress.setProgressCompat(pct, true)
                        }
                        binding.webdavMetricsRow.isVisible = true
                        binding.webdavMetricLeft.text =
                            if (progress.total > 0) {
                                getString(
                                    R.string.fmt_webdav_progress_count,
                                    progress.current,
                                    progress.total,
                                )
                            } else {
                                ""
                            }
                        binding.webdavMetricRight.text =
                            getString(R.string.fmt_webdav_progress_updated, progress.updatedCount)
                    }
                }
            }
            is WebDavSyncState.Completed -> {
                binding.webdavTestBtn.isEnabled = true
                binding.webdavSyncBtn.isEnabled = true
                binding.webdavFullRescanBtn.isEnabled = true
                binding.webdavProgressCard.isVisible = true
                binding.webdavProgress.isVisible = false

                if (state.error != null) {
                    binding.webdavProgressDot.background = makeDotDrawable(errorColor)
                    binding.webdavStatusText.text =
                        getString(
                            R.string.msg_webdav_sync_failed,
                            state.error.localizedMessage ?: "Unknown error",
                        )
                    binding.webdavProgressPercent.isVisible = false
                    binding.webdavMetricsRow.isVisible = false
                } else if (state.totalSongs == 0) {
                    binding.webdavProgressDot.background = makeDotDrawable(primaryColor)
                    binding.webdavStatusText.setText(R.string.msg_webdav_no_audio)
                    binding.webdavProgressPercent.isVisible = false
                    binding.webdavMetricsRow.isVisible = false
                } else {
                    binding.webdavProgressDot.background = makeDotDrawable(primaryColor)
                    binding.webdavStatusText.setText(R.string.lbl_webdav_progress_done)
                    binding.webdavProgressPercent.isVisible = true
                    binding.webdavProgressPercent.text = "100%"
                    binding.webdavMetricsRow.isVisible = true
                    binding.webdavMetricLeft.text =
                        getString(
                            R.string.msg_webdav_sync_incremental,
                            state.totalSongs,
                            state.updated,
                            state.unchanged,
                            state.scanDurationSec,
                        )
                    binding.webdavMetricRight.text =
                        getString(R.string.fmt_webdav_progress_elapsed, state.scanDurationSec)
                }
            }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ARG_INITIAL_MODE = "initial_mode"
        private const val KEY_SELECTED_MODE = "cloud139_selected_mode"
        private const val KEY_AWAITING_BROWSER_RETURN = "cloud139_awaiting_browser_return"
        private const val KEY_ROOT_PATH = "cloud139_root_path"

        fun newInstance(mode: RemoteBackendMode) =
            WebDavConfigDialog().apply {
                arguments = Bundle().apply { putString(ARG_INITIAL_MODE, mode.key) }
            }
    }
}

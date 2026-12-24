/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleAiSettingsFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.settings.lyrics

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentSubtitleAiSettingsBinding
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleAiSettings
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTranslator
import org.oxycblt.auxio.playback.lyrics.ai.TingwuClient
import org.oxycblt.auxio.playback.lyrics.ai.TingwuWebLoginDialog
import org.oxycblt.auxio.playback.lyrics.ai.TranslateApiPreset
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * 独立二级设置页：「字幕识别与 AI 翻译」。
 *
 * 集中配置通义听悟网页端登录与参数、OpenAI 兼容翻译 API（内置常用服务商地址预设、模型拉取与连通性测试），
 * 以及 App 私有字幕库的占用统计与清理。
 */
@AndroidEntryPoint
class SubtitleAiSettingsFragment : ViewBindingFragment<FragmentSubtitleAiSettingsBinding>() {

    @Inject lateinit var settings: SubtitleAiSettings
    @Inject lateinit var tingwuClient: TingwuClient
    @Inject lateinit var translator: SubtitleTranslator
    @Inject lateinit var subtitleStore: LocalSubtitleStore
    @Inject lateinit var lyricRepository: LyricRepository

    private var suppressPresetCallback = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentSubtitleAiSettingsBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentSubtitleAiSettingsBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.subtitleAiToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.subtitleAiToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        binding.subtitleAiScroll.setOnApplyWindowInsetsListener { v, insets ->
            v.applySafeReadingInsets(insets, includeBottom = true)
            insets
        }

        setupTingwuSection(binding)
        setupTranslateSection(binding)
        setupStoreSection(binding)
    }

    override fun onResume() {
        super.onResume()
        val binding = binding ?: return
        refreshTingwuStatus(binding)
        refreshStoreStats(binding)
    }

    private fun setupTingwuSection(binding: FragmentSubtitleAiSettingsBinding) {
        refreshTingwuStatus(binding)

        binding.btnTingwuLogin.setOnClickListener {
            TingwuWebLoginDialog.show(
                context = requireContext(),
                settings = settings,
                onLoginSuccess = { refreshTingwuStatus(binding) },
            )
        }

        binding.btnTingwuVerify.setOnClickListener {
            binding.btnTingwuVerify.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) { tingwuClient.checkAuth() }
                binding.btnTingwuVerify.isEnabled = true
                if (ok) {
                    requireContext()
                        .showToast(requireContext().getString(R.string.msg_tingwu_auth_valid, msg))
                } else {
                    requireContext()
                        .showToast(
                            requireContext().getString(R.string.err_tingwu_auth_check_failed, msg)
                        )
                }
                refreshTingwuStatus(binding)
            }
        }

        binding.btnTingwuLogout.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.lbl_tingwu_logout))
                .setMessage(getString(R.string.msg_tingwu_logout_confirm))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    settings.clearTingwuLogin()
                    TingwuWebLoginDialog.clearWebViewCookies()
                    refreshTingwuStatus(binding)
                    requireContext().showToast(getString(R.string.msg_tingwu_logged_out))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        val langCheckedId =
            when (settings.tingwuSourceLang) {
                "cn" -> R.id.chip_lang_cn
                "en" -> R.id.chip_lang_en
                "cant" -> R.id.chip_lang_cant
                else -> R.id.chip_lang_ja
            }
        binding.tingwuLangGroup.check(langCheckedId)
        binding.tingwuLangGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            settings.tingwuSourceLang =
                when (id) {
                    R.id.chip_lang_cn -> "cn"
                    R.id.chip_lang_en -> "en"
                    R.id.chip_lang_cant -> "cant"
                    else -> "ja"
                }
        }

        binding.switchTingwuAutoTranslate.isChecked = settings.tingwuAutoTranslate
        binding.switchTingwuAutoTranslate.setOnCheckedChangeListener { _, isChecked ->
            settings.tingwuAutoTranslate = isChecked
        }

        binding.switchTingwuAutoDelete.isChecked = settings.tingwuAutoDeleteCloud
        binding.switchTingwuAutoDelete.setOnCheckedChangeListener { _, isChecked ->
            settings.tingwuAutoDeleteCloud = isChecked
        }
    }

    private fun refreshTingwuStatus(binding: FragmentSubtitleAiSettingsBinding) {
        val loggedIn = settings.isTingwuLoggedIn
        binding.tingwuStatusBadge.text =
            getString(if (loggedIn) R.string.lbl_logged_in else R.string.lbl_not_logged_in)
        binding.btnTingwuLogin.text =
            getString(if (loggedIn) R.string.lbl_tingwu_relogin else R.string.lbl_tingwu_login)
        binding.btnTingwuVerify.isVisible = loggedIn
        binding.btnTingwuLogout.isVisible = loggedIn
    }

    private fun setupTranslateSection(binding: FragmentSubtitleAiSettingsBinding) {
        val ctx = requireContext()
        val group = binding.translatePresetGroup
        group.removeAllViews()

        val savedPreset = settings.translatePreset
        for (preset in TranslateApiPreset.entries) {
            val chip =
                Chip(ctx, null, com.google.android.material.R.attr.chipStyle).apply {
                    id = View.generateViewId()
                    text = preset.displayName(requireContext())
                    isCheckable = true
                    tag = preset
                    setEnsureMinTouchTargetSize(false)
                }
            group.addView(chip)
            if (preset == savedPreset) {
                suppressPresetCallback = true
                group.check(chip.id)
                suppressPresetCallback = false
            }
        }

        binding.editBaseUrl.setText(settings.translateBaseUrl)
        binding.editApiKey.setText(settings.translateApiKey)
        binding.editModel.setText(settings.translateModel)
        binding.editCustomPrompt.setText(settings.translateCustomPrompt)

        group.setOnCheckedStateChangeListener { chipGroup, checkedIds ->
            if (suppressPresetCallback) return@setOnCheckedStateChangeListener
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val chip = chipGroup.findViewById<Chip>(id) ?: return@setOnCheckedStateChangeListener
            val preset = chip.tag as? TranslateApiPreset ?: return@setOnCheckedStateChangeListener
            settings.translatePreset = preset
            if (preset != TranslateApiPreset.CUSTOM) {
                binding.editBaseUrl.setText(preset.baseUrl)
                binding.editModel.setText(preset.defaultModel)
                settings.translateBaseUrl = preset.baseUrl
                settings.translateModel = preset.defaultModel
            }
        }

        binding.btnFetchModels.setOnClickListener {
            val baseUrl = binding.editBaseUrl.text?.toString().orEmpty().trim()
            val apiKey = binding.editApiKey.text?.toString().orEmpty().trim()
            if (baseUrl.isEmpty()) {
                requireContext().showToast(getString(R.string.err_ai_base_url_empty))
                return@setOnClickListener
            }
            binding.btnFetchModels.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res =
                    withContext(Dispatchers.IO) { translator.fetchModels(baseUrl, apiKey) }
                binding.btnFetchModels.isEnabled = true
                res.onSuccess { models ->
                    if (models.isEmpty()) {
                        requireContext()
                            .showToast(requireContext().getString(R.string.msg_ai_no_models_returned))
                    } else {
                        val arr = models.toTypedArray()
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(getString(R.string.fmt_ai_choose_model_title, models.size))
                            .setItems(arr) { _, which ->
                                binding.editModel.setText(arr[which])
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }.onFailure { err ->
                    requireContext()
                        .showToast(
                            err.message
                                ?: requireContext().getString(R.string.err_ai_fetch_models_generic)
                        )
                }
            }
        }

        binding.btnResetPrompt.setOnClickListener {
            binding.editCustomPrompt.setText("")
            settings.translateCustomPrompt = ""
            requireContext().showToast(getString(R.string.msg_ai_prompt_restored))
        }

        binding.btnSaveApi.setOnClickListener {
            val ok = saveTranslateInputs(binding)
            if (ok) {
                requireContext().showToast(getString(R.string.msg_ai_config_saved))
            } else {
                requireContext().showToast(getString(R.string.err_secure_storage_api_key_failed))
            }
        }

        binding.btnTestApi.setOnClickListener {
            val ok = saveTranslateInputs(binding)
            if (!ok) {
                requireContext().showToast(getString(R.string.err_secure_storage_api_key_failed))
                return@setOnClickListener
            }
            val baseUrl = settings.translateBaseUrl
            val apiKey = settings.translateApiKey
            val model = settings.translateModel
            binding.btnTestApi.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        translator.testConnection(baseUrl, apiKey, model)
                    }
                binding.btnTestApi.isEnabled = true
                res.onSuccess { reply ->
                    requireContext()
                        .showToast(requireContext().getString(R.string.msg_ai_test_success, reply))
                }.onFailure { err ->
                    requireContext()
                        .showToast(
                            requireContext()
                                .getString(
                                    R.string.err_ai_test_failed,
                                    err.message ?: err.javaClass.simpleName
                                )
                        )
                }
            }
        }
    }

    private fun saveTranslateInputs(binding: FragmentSubtitleAiSettingsBinding): Boolean {
        settings.translateBaseUrl = binding.editBaseUrl.text?.toString().orEmpty().trim()
        val keySaved =
            settings.saveTranslateApiKey(binding.editApiKey.text?.toString().orEmpty().trim())
        settings.translateModel = binding.editModel.text?.toString().orEmpty().trim()
        settings.translateCustomPrompt = binding.editCustomPrompt.text?.toString().orEmpty()
        return keySaved
    }

    private fun setupStoreSection(binding: FragmentSubtitleAiSettingsBinding) {
        refreshStoreStats(binding)
        binding.btnClearSubtitleStore.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.lbl_clear_private_subtitles))
                .setMessage(getString(R.string.msg_clear_private_subtitles_confirm))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    subtitleStore.clearAll()
                    lyricRepository.clearMemoryCache()
                    refreshStoreStats(binding)
                    requireContext().showToast(getString(R.string.msg_private_subtitles_cleared))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun refreshStoreStats(binding: FragmentSubtitleAiSettingsBinding) {
        val stats = subtitleStore.stats()
        val sizeStr = formatBytes(stats.totalBytes)
        binding.subtitleStoreSummary.text =
            getString(R.string.fmt_private_subtitles_summary, stats.songCount, sizeStr)
        binding.btnClearSubtitleStore.isEnabled = stats.songCount > 0
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "${bytes} B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.ROOT, "%.2f MB", mb)
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricTrackSheetDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemLyricTrackOptionBinding
import org.oxycblt.auxio.databinding.SheetLyricTrackBinding
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.LyricBundle
import org.oxycblt.auxio.playback.lyrics.LyricDisplayMode
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.lyrics.LyricTrack
import org.oxycblt.auxio.playback.lyrics.ResolvedLyric
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleAiSettings
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTaskManager
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTaskPhase
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTaskState
import org.oxycblt.auxio.playback.lyrics.ai.TingwuWebLoginDialog
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.AccentThemer
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.showToast

/**
 * 字幕轨道切换与单曲 AI 字幕工具底部抽屉：
 * - 上半区：双语 / 仅原文 / 仅译文轨道切换；
 * - 下半区：通义听悟生成字幕、AI 翻译当前字幕、后台进度与取消、管理 App 私有字幕。
 */
@AndroidEntryPoint
class LyricTrackSheetDialog : ViewBindingBottomSheetDialogFragment<SheetLyricTrackBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()

    @Inject lateinit var subtitleTaskManager: SubtitleTaskManager
    @Inject lateinit var subtitleAiSettings: SubtitleAiSettings
    @Inject lateinit var localSubtitleStore: LocalSubtitleStore
    @Inject lateinit var lyricRepository: LyricRepository

    override fun onCreateBinding(inflater: LayoutInflater) =
        SheetLyricTrackBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        dialog
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.playback_surface))
    }

    override fun onBindingCreated(binding: SheetLyricTrackBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // Beta 风险提示仅首次打开展示一次，后续不再常驻占用视觉空间
        val showFirstNotice = !subtitleAiSettings.tingwuBetaNoticeShown
        binding.lyricAiRiskNotice.isVisible = showFirstNotice
        if (showFirstNotice) {
            subtitleAiSettings.tingwuBetaNoticeShown = true
        }

        binding.btnLyricAiCancel.setOnClickListener {
            subtitleTaskManager.cancelTask()
        }

        binding.btnLyricTingwu.setOnClickListener {
            val song = playbackModel.song.value ?: return@setOnClickListener
            if (!subtitleAiSettings.isTingwuLoggedIn) {
                TingwuWebLoginDialog.show(
                    context = requireContext(),
                    settings = subtitleAiSettings,
                    onLoginSuccess = {
                        subtitleTaskManager.startTingwu(song)
                    },
                )
            } else {
                subtitleTaskManager.startTingwu(song)
            }
        }

        binding.btnLyricTranslate.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val song = playbackModel.song.value ?: return@setOnClickListener
            if (!subtitleAiSettings.isTranslateConfigured) {
                ctx.showToast(ctx.getString(R.string.msg_ai_api_key_required))
                return@setOnClickListener
            }
            subtitleTaskManager.startTranslate(song)
        }

        binding.btnLyricDeletePrivate.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val song = playbackModel.song.value ?: return@setOnClickListener
            MaterialAlertDialogBuilder(ctx)
                .setTitle(ctx.getString(R.string.lbl_delete_private_subtitles))
                .setMessage(ctx.getString(R.string.msg_delete_private_subtitles_confirm))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    localSubtitleStore.deleteSong(song)
                    viewLifecycleOwner.lifecycleScope.launch {
                        lyricRepository.reloadSong(song, updateCurrent = true)
                        render()
                    }
                    ctx.showToast(ctx.getString(R.string.msg_private_subtitles_deleted))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // 时间轴偏移微调（-0.5s / -0.1s / +0.1s / +0.5s / 归零）
        fun nudgeOffset(deltaMs: Long) {
            val song = playbackModel.song.value ?: return
            val next = lyricRepository.getSongOffsetMs(song) + deltaMs
            viewLifecycleOwner.lifecycleScope.launch {
                lyricRepository.setSongOffsetMs(song, next, updateCurrent = true)
                renderTuneSection()
            }
        }
        binding.btnOffsetMinus500.setOnClickListener { nudgeOffset(-500L) }
        binding.btnOffsetMinus100.setOnClickListener { nudgeOffset(-100L) }
        binding.btnOffsetPlus100.setOnClickListener { nudgeOffset(100L) }
        binding.btnOffsetPlus500.setOnClickListener { nudgeOffset(500L) }
        binding.btnLyricOffsetReset.setOnClickListener {
            val song = playbackModel.song.value ?: return@setOnClickListener
            viewLifecycleOwner.lifecycleScope.launch {
                lyricRepository.setSongOffsetMs(song, 0L, updateCurrent = true)
                renderTuneSection()
            }
        }

        // 打开全屏可视化时间轴与句子编辑器
        binding.btnOpenSubtitleEditor.setOnClickListener {
            val fm = parentFragmentManager
            dismiss()
            if (fm.findFragmentByTag(SubtitleEditorDialogFragment.TAG) == null) {
                SubtitleEditorDialogFragment.newInstance()
                    .show(fm, SubtitleEditorDialogFragment.TAG)
            }
        }

        // 长句重切分（纯本地 0 Token，仅保存于 App 私有库）
        binding.btnLyricResplit.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val song = playbackModel.song.value ?: return@setOnClickListener
            val labels =
                arrayOf(
                    ctx.getString(R.string.lbl_resplit_compact),
                    ctx.getString(R.string.lbl_resplit_standard),
                    ctx.getString(R.string.lbl_resplit_loose),
                )
            val limits = intArrayOf(20, 26, 34)
            MaterialAlertDialogBuilder(ctx)
                .setTitle(ctx.getString(R.string.lbl_resplit_density_title))
                .setItems(labels) { _, which ->
                    val maxChars = limits[which]
                    binding.btnLyricResplit.isEnabled = false
                    viewLifecycleOwner.lifecycleScope.launch {
                        val outcome =
                            lyricRepository.resplitSongSubtitles(
                                song = song,
                                maxChars = maxChars,
                                updateCurrent = true,
                            )
                        binding.btnLyricResplit.isEnabled = true
                        if (outcome.changed) {
                            ctx.showToast(
                                ctx.getString(
                                    R.string.msg_resplit_done,
                                    outcome.originalLines,
                                    outcome.resultLines,
                                )
                            )
                            render()
                        } else {
                            ctx.showToast(ctx.getString(R.string.msg_resplit_already_short))
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playbackModel.song.collect { render() } }
                launch { playbackModel.currentLyricBundle.collect { render() } }
                launch { playbackModel.resolvedLyric.collect { render() } }
                launch { playbackModel.playbackAccent.collect { render() } }
                launch { subtitleTaskManager.state.collect { renderAiSection(it) } }
            }
        }
        render()
    }

    private fun render() {
        val binding = binding ?: return
        val song = playbackModel.song.value
        if (song == null) {
            dismissAllowingStateLoss()
            return
        }
        val bundle = playbackModel.currentLyricBundle.value
        val resolved = playbackModel.resolvedLyric.value
        val container = binding.lyricTrackOptionsContainer
        container.removeAllViews()

        val ctx = binding.root.context
        val isNight = ctx.isNight
        val rawAccent =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        val surfaceBg = ContextCompat.getColor(ctx, R.color.playback_surface)
        val accent =
            AccentPalette.playbackColorsForSurface(rawAccent, dark = isNight, background = surfaceBg)
                .accent
        val outline =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                .defaultColor
        val mutedIcon =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                .defaultColor
        val cardSurface = ContextCompat.getColor(ctx, R.color.playback_surface_container)
        val pillSurface = ContextCompat.getColor(ctx, R.color.playback_surface_high)

        val options = if (bundle.isNotEmpty) buildOptions(bundle, resolved) else emptyList()
        container.isVisible = options.isNotEmpty()
        val inflater = LayoutInflater.from(ctx)
        val density = ctx.resources.displayMetrics.density

        for (option in options) {
            val itemBinding = ItemLyricTrackOptionBinding.inflate(inflater, container, false)
            itemBinding.lyricTrackTitle.text = option.title
            itemBinding.lyricTrackSubtitle.text = option.subtitle
            itemBinding.lyricTrackBadge.text = option.badge

            val selected = option.selected
            itemBinding.lyricTrackCard.strokeColor = if (selected) accent else outline
            itemBinding.lyricTrackCard.strokeWidth = ((if (selected) 1.5f else 1f) * density).toInt()
            itemBinding.lyricTrackCard.setCardBackgroundColor(
                if (selected) ColorUtils.blendARGB(cardSurface, accent, 0.12f) else cardSurface
            )

            itemBinding.lyricTrackIconBg.background =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(
                        if (selected) ColorUtils.setAlphaComponent(accent, 36)
                        else ColorUtils.setAlphaComponent(mutedIcon, 22)
                    )
                }
            itemBinding.lyricTrackIcon.imageTintList =
                ColorStateList.valueOf(if (selected) accent else mutedIcon)

            itemBinding.lyricTrackBadge.setTextColor(if (selected) accent else mutedIcon)
            itemBinding.lyricTrackBadge.background =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f * density
                    setColor(
                        if (selected) ColorUtils.setAlphaComponent(accent, 32) else pillSurface
                    )
                }

            itemBinding.lyricTrackCard.setOnClickListener {
                option.onClick()
                dismiss()
            }
            container.addView(itemBinding.root)
        }

        renderAiSection(subtitleTaskManager.state.value)
        renderTuneSection()
    }

    private fun renderTuneSection() {
        val binding = binding ?: return
        val song = playbackModel.song.value ?: return
        val bundle = playbackModel.currentLyricBundle.value
        val hasLyrics = bundle.isNotEmpty
        binding.lyricTuneCard.isVisible = hasLyrics
        if (!hasLyrics) return

        val ctx = binding.root.context
        val isNight = ctx.isNight
        val rawAccent =
            playbackModel.playbackAccent.value ?: AccentThemer.playbackAccent(uiSettings, isNight)
        val surfaceBg = ContextCompat.getColor(ctx, R.color.playback_surface)
        val accent =
            AccentPalette.playbackColorsForSurface(rawAccent, dark = isNight, background = surfaceBg)
                .accent
        val mutedText =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                .defaultColor
        val pillSurface = ContextCompat.getColor(ctx, R.color.playback_surface_high)
        val density = ctx.resources.displayMetrics.density

        val offsetMs = lyricRepository.getSongOffsetMs(song)
        val sec = offsetMs / 1000.0
        val text =
            when {
                offsetMs > 0L -> String.format(Locale.ROOT, "+%.1fs", sec)
                offsetMs < 0L -> String.format(Locale.ROOT, "%.1fs", sec)
                else -> "0.0s"
            }
        val active = offsetMs != 0L
        binding.lyricOffsetValueBadge.text = text
        binding.lyricOffsetValueBadge.setTextColor(if (active) accent else mutedText)
        binding.lyricOffsetValueBadge.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f * density
                setColor(if (active) ColorUtils.setAlphaComponent(accent, 32) else pillSurface)
            }
        binding.btnLyricOffsetReset.isVisible = active
        binding.btnLyricResplit.isEnabled = !subtitleTaskManager.state.value.isRunning
    }

    private fun renderAiSection(taskState: SubtitleTaskState) {
        val binding = binding ?: return
        val song = playbackModel.song.value ?: return
        val bundle = playbackModel.currentLyricBundle.value
        val meta = localSubtitleStore.getMeta(song)
        val isThisSong = taskState.songUid == song.uid.toString()
        val ctx = binding.root.context

        // 来源小字
        if (meta != null && (meta.hasSource || meta.hasTranslation)) {
            val parts = mutableListOf<String>()
            if (meta.hasSource) {
                parts.add(
                    when (meta.sourceKind) {
                        LocalSubtitleStore.SOURCE_KIND_TINGWU ->
                            ctx.getString(R.string.lbl_subtitle_source_tingwu)
                        LocalSubtitleStore.SOURCE_KIND_CLOUD_COPY ->
                            ctx.getString(R.string.lbl_subtitle_source_cloud_copy)
                        LocalSubtitleStore.SOURCE_KIND_SPLIT ->
                            ctx.getString(R.string.lbl_subtitle_source_split)
                        else -> ctx.getString(R.string.lbl_subtitle_source_app)
                    }
                )
            }
            if (meta.hasTranslation) {
                val modelSuffix =
                    meta.translationModel.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                parts.add(ctx.getString(R.string.lbl_subtitle_ai_translation, modelSuffix))
            }
            binding.lyricAiMetaLabel.text =
                ctx.getString(R.string.fmt_private_subtitles_meta, parts.joinToString(" + "))
            binding.lyricAiMetaLabel.isVisible = true
            binding.btnLyricDeletePrivate.isVisible = !taskState.isRunning
        } else {
            binding.lyricAiMetaLabel.isVisible = false
            binding.btnLyricDeletePrivate.isVisible = false
        }

        // 运行中进度条
        binding.lyricAiProgressBox.isVisible = taskState.isRunning
        if (taskState.isRunning) {
            val prefix = if (isThisSong) "" else "[${taskState.songTitle}] "
            binding.lyricAiStatusText.text = "$prefix${taskState.statusText}"
        }

        // 结果/错误提示
        val showFeedback =
            !taskState.isRunning &&
                isThisSong &&
                (taskState.phase == SubtitleTaskPhase.ERROR ||
                    taskState.phase == SubtitleTaskPhase.SUCCESS)
        binding.lyricAiFeedbackText.isVisible = showFeedback
        if (showFeedback) {
            if (taskState.phase == SubtitleTaskPhase.ERROR) {
                binding.lyricAiFeedbackText.text = taskState.errorMessage ?: taskState.statusText
                binding.lyricAiFeedbackText.setTextColor(
                    ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorError).defaultColor
                )
            } else {
                binding.lyricAiFeedbackText.text = taskState.statusText
                binding.lyricAiFeedbackText.setTextColor(
                    ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
                )
            }
        }

        // 操作按钮可用态
        binding.btnLyricTingwu.isEnabled = !taskState.isRunning
        binding.btnLyricTranslate.isEnabled = !taskState.isRunning && bundle.isNotEmpty
    }

    private data class TrackOption(
        val title: String,
        val subtitle: String,
        val badge: String,
        val selected: Boolean,
        val onClick: () -> Unit,
    )

    private fun buildOptions(bundle: LyricBundle, resolved: ResolvedLyric): List<TrackOption> {
        val ctx = requireContext()
        val (primary, secondary) = bundle.pairPrimaryAndSecondary()
        val options = mutableListOf<TrackOption>()

        if (primary != null && secondary != null) {
            val priName = primary.language.displayName(ctx)
            val secName = secondary.language.displayName(ctx)
            val pairSubtitle =
                listOfNotNull(primary.fileName, secondary.fileName)
                    .joinToString(" + ")
                    .ifBlank { ctx.getString(R.string.fmt_lyric_bilingual_pair, priName, secName) }
            val pairBadge =
                "${primary.ext.uppercase(Locale.ROOT)} + ${secondary.ext.uppercase(Locale.ROOT)}"

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.lbl_lyric_mode_bilingual),
                    subtitle = pairSubtitle,
                    badge = pairBadge,
                    selected =
                        resolved.effectiveMode == LyricDisplayMode.BILINGUAL &&
                            resolved.activeTrack == null,
                    onClick = { playbackModel.setLyricDisplayMode(LyricDisplayMode.BILINGUAL) },
                )
            )

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.fmt_lyric_only_track, priName),
                    subtitle = primary.fileName ?: priName,
                    badge = primary.ext.uppercase(Locale.ROOT),
                    selected = resolved.activeTrack?.id == primary.id,
                    onClick = { playbackModel.setLyricDisplayMode(LyricDisplayMode.ORIGINAL_ONLY) },
                )
            )

            options.add(
                TrackOption(
                    title = ctx.getString(R.string.fmt_lyric_only_track, secName),
                    subtitle = secondary.fileName ?: secName,
                    badge = secondary.ext.uppercase(Locale.ROOT),
                    selected = resolved.activeTrack?.id == secondary.id,
                    onClick = {
                        playbackModel.setLyricDisplayMode(LyricDisplayMode.TRANSLATION_ONLY)
                    },
                )
            )

            for (extra in bundle.tracks) {
                if (extra.id == primary.id || extra.id == secondary.id) continue
                options.add(singleTrackOption(extra, resolved))
            }
        } else {
            for (track in bundle.tracks) {
                options.add(singleTrackOption(track, resolved))
            }
        }
        return options
    }

    private fun singleTrackOption(track: LyricTrack, resolved: ResolvedLyric): TrackOption {
        val ctx = requireContext()
        val langName = track.language.displayName(ctx)
        return TrackOption(
            title = ctx.getString(R.string.fmt_lyric_only_track, langName),
            subtitle = track.fileName ?: langName,
            badge = track.ext.uppercase(Locale.ROOT),
            selected = resolved.activeTrack?.id == track.id,
            onClick = { playbackModel.selectLyricTrack(track.id) },
        )
    }

    companion object {
        const val TAG = "LyricTrackSheetDialog"

        fun newInstance() = LyricTrackSheetDialog()
    }
}

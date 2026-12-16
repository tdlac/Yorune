/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleEditorDialogFragment.kt is part of Auxio.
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

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSubtitleEditorBinding
import org.oxycblt.auxio.databinding.ItemSubtitleEditorCueBinding
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.lyrics.EditableSubtitleCue
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.lyrics.SubtitleCueCodec
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleSplitter
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleWaveformExtractor
import org.oxycblt.auxio.playback.service.WebDavCache
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Song

/**
 * 全屏可视化字幕时间轴编辑器（参考 Mantra 编辑器体验）。
 *
 * 上方为可编辑起止时间与句子内容的字幕列表，下方为播放控制 + 可拖拽边缘手柄与缩放的可视化时间轴与波形轨，
 * 保存后仅写入 App 私有字幕库（[LocalSubtitleStore]）并实时热刷新播放端歌词。
 */
@AndroidEntryPoint
class SubtitleEditorDialogFragment : DialogFragment() {

    private val playbackModel: PlaybackViewModel by activityViewModels()

    @Inject lateinit var lyricRepository: LyricRepository
    @Inject lateinit var localSubtitleStore: LocalSubtitleStore
    @Inject lateinit var webDavCache: WebDavCache

    private var _binding: DialogSubtitleEditorBinding? = null
    private val binding: DialogSubtitleEditorBinding
        get() = _binding!!

    private enum class EditTarget {
        SOURCE,
        TRANSLATION,
    }

    private var editingSong: Song? = null
    private var editTarget: EditTarget = EditTarget.SOURCE
    private var hasBothTracks: Boolean = false
    private var isDirty: Boolean = false
    private var nextCueId: Long = 10_000L

    private val cues = mutableListOf<EditableSubtitleCue>()
    private var selectedCueId: Long? = null
    private lateinit var adapter: CueAdapter
    private lateinit var layoutManager: LinearLayoutManager

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = Dialog(requireContext(), theme)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogSubtitleEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setWindowAnimations(R.style.Animation_Auxio_FullscreenDialog)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes =
                window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        } else {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                }
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Android 15+ Edge-to-Edge 安全区避让（系统栏 + 挖孔 + 软键盘）
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.subtitleEditorHeader.updatePadding(
                left = sys.left + dp(12),
                top = sys.top + dp(8),
                right = sys.right + dp(12),
            )
            binding.subtitleEditorBottomPanel.updatePadding(
                left = sys.left,
                right = sys.right,
                bottom = maxOf(sys.bottom, ime.bottom),
            )
            insets
        }

        val song = playbackModel.song.value
        if (song == null) {
            dismissAllowingStateLoss()
            return
        }
        editingSong = song

        setupRecycler()
        setupControls(song)
        loadCuesForSong(song)
        observePlayback(song)
    }

    override fun onDestroyView() {
        _binding?.root?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        _binding = null
        super.onDestroyView()
    }

    private fun setupRecycler() {
        layoutManager = LinearLayoutManager(requireContext())
        binding.editorCueRecycler.layoutManager = layoutManager
        binding.editorCueRecycler.itemAnimator = null
        adapter =
            CueAdapter(
                onSelect = { cueId, seekToCue ->
                    selectCue(cueId, scrollList = false, scrollTimeline = true)
                    if (seekToCue) {
                        cues.firstOrNull { it.id == cueId }?.let {
                            playbackModel.seekToMs(it.startMs)
                        }
                    }
                },
                onTextEdited = { cueId, newText ->
                    val idx = cues.indexOfFirst { it.id == cueId }
                    if (idx >= 0 && cues[idx].text != newText) {
                        cues[idx] = cues[idx].copy(text = newText)
                        isDirty = true
                        binding.editorTimelineView.setCues(cues, selectedCueId)
                    }
                },
                onEditTime = { cueId, isStart ->
                    showEditTimeDialog(cueId, isStart)
                },
                onSplitCue = { cueId ->
                    splitCueAtIndex(cueId)
                },
                onDeleteCue = { cueId ->
                    deleteCueById(cueId)
                },
            )
        binding.editorCueRecycler.adapter = adapter
    }

    private fun setupControls(song: Song) {
        binding.btnEditorClose.setOnClickListener { confirmClose() }

        binding.btnEditorSave.setOnClickListener { saveChangesAndClose() }

        binding.btnEditorAddCue.setOnClickListener { addNewCueAtPlayhead() }

        binding.btnEditorTrackSwitch.setOnClickListener {
            if (!hasBothTracks) return@setOnClickListener
            val nextTarget =
                if (editTarget == EditTarget.SOURCE) EditTarget.TRANSLATION else EditTarget.SOURCE
            if (isDirty) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("切换编辑轨道")
                    .setMessage("当前轨道有未保存的修改，是否先保存后再切换？")
                    .setPositiveButton("保存并切换") { _, _ ->
                        saveCurrentTrackAsync(closeAfter = false) {
                            editTarget = nextTarget
                            loadCuesForSong(song)
                        }
                    }
                    .setNeutralButton("放弃修改") { _, _ ->
                        isDirty = false
                        editTarget = nextTarget
                        loadCuesForSong(song)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                editTarget = nextTarget
                loadCuesForSong(song)
            }
        }

        binding.btnEditorPlayPause.setOnClickListener { playbackModel.togglePlaying() }
        binding.btnEditorRewind.setOnClickListener {
            val curMs = playbackModel.positionDs.value * 100L
            playbackModel.seekToMs((curMs - 2_000L).coerceAtLeast(0L))
        }
        binding.btnEditorForward.setOnClickListener {
            val curMs = playbackModel.positionDs.value * 100L
            val maxMs = song.durationMs.coerceAtLeast(curMs + 2_000L)
            playbackModel.seekToMs((curMs + 2_000L).coerceAtMost(maxMs))
        }

        binding.editorZoomSlider.addOnChangeListener { _, value, _ ->
            binding.editorTimelineView.setZoomFraction(value)
        }

        val timeline = binding.editorTimelineView
        timeline.setDurationMs(song.durationMs)
        timeline.setZoomFraction(binding.editorZoomSlider.value)

        timeline.onCueSelected = { cueId ->
            selectCue(cueId, scrollList = true, scrollTimeline = false)
            cues.firstOrNull { it.id == cueId }?.let { playbackModel.seekToMs(it.startMs) }
        }
        timeline.onCueTimeChanged = { cueId, newStart, newEnd, isFinal ->
            val idx = cues.indexOfFirst { it.id == cueId }
            if (idx >= 0) {
                cues[idx] = cues[idx].copy(startMs = newStart, endMs = newEnd)
                isDirty = true
                timeline.setCues(cues, selectedCueId)
                adapter.notifyItemChanged(idx, PAYLOAD_TIME)
                if (isFinal) {
                    updateSubtitleHeader()
                }
            }
        }
        timeline.onSeekRequested = { posMs ->
            playbackModel.seekToMs(posMs)
        }

        // 异步提取轻量波形（本地曲目直读；已离线下载或已播放过的远端曲目直接复用 Media3 本地缓存分片）
        viewLifecycleOwner.lifecycleScope.launch {
            val wave =
                SubtitleWaveformExtractor.extractForSong(
                    context = requireContext(),
                    uri = song.uri,
                    durationMs = song.durationMs,
                    webDavCache = webDavCache,
                )
            if (_binding != null && wave.isNotEmpty()) {
                binding.editorTimelineView.setWaveform(wave)
            }
        }
    }

    private fun observePlayback(song: Song) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    playbackModel.isPlaying.collectLatest { playing ->
                        binding.btnEditorPlayPause.setIconResource(
                            if (playing) R.drawable.ic_pause_rounded_24
                            else R.drawable.ic_play_arrow_rounded_24
                        )
                    }
                }
                launch {
                    playbackModel.positionDs.collectLatest { posDs ->
                        val posMs = posDs * 100L
                        binding.editorPlayheadTime.text = SubtitleCueCodec.formatEditorTime(posMs)
                        binding.editorTimelineView.setPlayheadMs(
                            positionMs = posMs,
                            autoFollow = playbackModel.isPlaying.value,
                        )
                    }
                }
            }
        }
        // 初始化当前位置
        val initMs = playbackModel.positionDs.value * 100L
        binding.editorPlayheadTime.text = SubtitleCueCodec.formatEditorTime(initMs)
        binding.editorTimelineView.setPlayheadMs(initMs, autoFollow = false)
        binding.editorTimelineView.centerOnMs(initMs)
        binding.editorTimelineView.setDurationMs(song.durationMs)
    }

    private fun loadCuesForSong(song: Song) {
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded =
                withContext(Dispatchers.IO) {
                    val bundle = lyricRepository.getLyricBundle(song)
                    val (primary, secondary) = bundle.pairPrimaryAndSecondary()
                    hasBothTracks = primary != null && secondary != null

                    val offsetMs = lyricRepository.getSongOffsetMs(song)
                    val isTrans = editTarget == EditTarget.TRANSLATION && secondary != null

                    // 若私有库有精确 SRT 原文/译文文件，优先直接解析以完整保留 endMs
                    val privateParsed: List<EditableSubtitleCue>? =
                        if (isTrans) {
                            val transFile =
                                File(
                                    File(
                                        File(requireContext().filesDir, LocalSubtitleStore.DIR_NAME),
                                        localSubtitleStore.stableKey(song),
                                    ),
                                    "translated.zh.srt",
                                )
                            if (transFile.isFile && transFile.length() > 0) {
                                runCatching {
                                        SubtitleCueCodec.parseFromRaw(
                                            transFile.readText(StandardCharsets.UTF_8),
                                            "srt",
                                            song.durationMs,
                                        )
                                    }
                                    .getOrNull()
                            } else null
                        } else {
                            localSubtitleStore.readSourceRaw(song)?.let { raw ->
                                SubtitleCueCodec.parseFromRaw(raw.content, raw.ext, song.durationMs)
                            }
                        }

                    if (!privateParsed.isNullOrEmpty()) {
                        privateParsed
                    } else {
                        val track = if (isTrans) secondary else primary
                        if (track == null) {
                            emptyList()
                        } else {
                            // 还原单曲偏移，确保编辑器里改的是原始时间轴，不二次叠加
                            val unshifted =
                                if (offsetMs != 0L) {
                                    SubtitleSplitter.applyOffset(track.lyric, -offsetMs)
                                } else {
                                    track.lyric
                                }
                            SubtitleCueCodec.fromLyric(unshifted, song.durationMs)
                        }
                    }
                }

            if (_binding == null) return@launch
            cues.clear()
            cues.addAll(loaded)
            nextCueId = (cues.maxOfOrNull { it.id } ?: 0L) + 100L
            isDirty = false

            binding.btnEditorTrackSwitch.isVisible = hasBothTracks
            binding.btnEditorTrackSwitch.text =
                if (editTarget == EditTarget.TRANSLATION) "当前：AI 译文" else "当前：原文轨"

            val curMs = playbackModel.positionDs.value * 100L
            val initialSelected =
                cues.firstOrNull { curMs in it.startMs..it.endMs }?.id ?: cues.firstOrNull()?.id
            selectedCueId = initialSelected

            @android.annotation.SuppressLint("NotifyDataSetChanged")
            adapter.notifyDataSetChanged()
            binding.editorTimelineView.setCues(cues, selectedCueId)
            initialSelected?.let { selId ->
                val idx = cues.indexOfFirst { it.id == selId }
                if (idx >= 0) {
                    layoutManager.scrollToPositionWithOffset(idx, dp(32))
                    binding.editorTimelineView.centerOnMs(cues[idx].startMs)
                }
            }
            updateSubtitleHeader()
        }
    }

    private fun selectCue(cueId: Long?, scrollList: Boolean, scrollTimeline: Boolean) {
        val oldId = selectedCueId
        if (oldId == cueId) {
            if (scrollTimeline && cueId != null) {
                binding.editorTimelineView.setSelectedCue(cueId, scrollIntoView = true)
            }
            return
        }
        selectedCueId = cueId
        val oldIdx = cues.indexOfFirst { it.id == oldId }
        val newIdx = cues.indexOfFirst { it.id == cueId }
        if (oldIdx >= 0) adapter.notifyItemChanged(oldIdx, PAYLOAD_SELECTION)
        if (newIdx >= 0) {
            adapter.notifyItemChanged(newIdx, PAYLOAD_SELECTION)
            if (scrollList) {
                layoutManager.scrollToPositionWithOffset(newIdx, dp(48))
            }
        }
        binding.editorTimelineView.setSelectedCue(cueId, scrollIntoView = scrollTimeline)
    }

    private fun addNewCueAtPlayhead() {
        val song = editingSong ?: return
        val curMs = (playbackModel.positionDs.value * 100L).coerceAtLeast(0L)
        val durationMs = song.durationMs.coerceAtLeast(curMs + 3_000L)
        val nextCue = cues.firstOrNull { it.startMs > curMs }
        val endMs =
            if (nextCue != null) {
                minOf(curMs + 3_000L, (nextCue.startMs - 50L).coerceAtLeast(curMs + 500L))
            } else {
                minOf(curMs + 3_000L, durationMs)
            }
        val newCue =
            EditableSubtitleCue(
                id = nextCueId++,
                startMs = curMs,
                endMs = endMs.coerceAtLeast(curMs + 300L),
                text = "",
            )
        val insertIdx = cues.indexOfFirst { it.startMs > curMs }.let { if (it < 0) cues.size else it }
        cues.add(insertIdx, newCue)
        isDirty = true
        selectedCueId = newCue.id
        adapter.notifyItemInserted(insertIdx)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        binding.editorTimelineView.centerOnMs(curMs)
        layoutManager.scrollToPositionWithOffset(insertIdx, dp(32))
        updateSubtitleHeader()
    }

    private fun splitCueAtIndex(cueId: Long) {
        val idx = cues.indexOfFirst { it.id == cueId }
        if (idx < 0) return
        val cue = cues[idx]
        val dur = cue.endMs - cue.startMs
        if (dur < 400L) {
            requireContext().showToast("该句时长过短，无法继续拆分")
            return
        }
        val playMs = playbackModel.positionDs.value * 100L
        val splitMs =
            if (playMs in (cue.startMs + 180L)..(cue.endMs - 180L)) {
                playMs
            } else {
                cue.startMs + dur / 2L
            }
        val text = cue.text.trim()
        val (leftText, rightText) =
            if (text.length >= 2) {
                val mid = text.length / 2
                text.substring(0, mid).trim() to text.substring(mid).trim()
            } else {
                text to ""
            }
        val first = cue.copy(endMs = splitMs - 10L, text = leftText)
        val second =
            EditableSubtitleCue(
                id = nextCueId++,
                startMs = splitMs,
                endMs = cue.endMs,
                text = rightText,
            )
        cues[idx] = first
        cues.add(idx + 1, second)
        isDirty = true
        selectedCueId = second.id
        adapter.notifyItemChanged(idx)
        adapter.notifyItemInserted(idx + 1)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        updateSubtitleHeader()
    }

    private fun deleteCueById(cueId: Long) {
        val idx = cues.indexOfFirst { it.id == cueId }
        if (idx < 0) return
        cues.removeAt(idx)
        isDirty = true
        if (selectedCueId == cueId) {
            selectedCueId = cues.getOrNull(idx)?.id ?: cues.getOrNull(idx - 1)?.id
        }
        adapter.notifyItemRemoved(idx)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        updateSubtitleHeader()
    }

    private fun showEditTimeDialog(cueId: Long, isStart: Boolean) {
        val idx = cues.indexOfFirst { it.id == cueId }
        if (idx < 0) return
        val cue = cues[idx]
        val currentMs = if (isStart) cue.startMs else cue.endMs
        val prevEnd = if (idx > 0) cues[idx - 1].endMs else 0L
        val nextStart =
            if (idx + 1 < cues.size) cues[idx + 1].startMs
            else (editingSong?.durationMs ?: Long.MAX_VALUE)

        val ctx = requireContext()
        val pad = dp(20)
        val container =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, dp(8), pad, 0)
            }
        val input =
            EditText(ctx).apply {
                setText(SubtitleCueCodec.formatEditorTime(currentMs))
                setSelection(text.length)
                isSingleLine = true
            }
        container.addView(input)

        val btnRow =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
        fun addNudge(label: String, delta: Long) {
            btnRow.addView(
                MaterialButton(
                        ctx,
                        null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle,
                    )
                    .apply {
                        text = label
                        textSize = 12f
                        minWidth = 0
                        minimumWidth = 0
                        setPadding(dp(8), 0, dp(8), 0)
                        setOnClickListener {
                            val parsed = SubtitleCueCodec.parseEditorTime(input.text.toString()) ?: currentMs
                            val next = (parsed + delta).coerceAtLeast(0L)
                            input.setText(SubtitleCueCodec.formatEditorTime(next))
                        }
                    },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                },
            )
        }
        addNudge("-0.5s", -500L)
        addNudge("-0.1s", -100L)
        addNudge("+0.1s", 100L)
        addNudge("+0.5s", 500L)
        container.addView(btnRow)

        val usePlayheadBtn =
            MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                .apply {
                    text = "设为当前播放位置"
                    setOnClickListener {
                        val posMs = playbackModel.positionDs.value * 100L
                        input.setText(SubtitleCueCodec.formatEditorTime(posMs))
                    }
                }
        container.addView(usePlayheadBtn)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isStart) "修改开始时间" else "修改结束时间")
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val parsed = SubtitleCueCodec.parseEditorTime(input.text.toString())
                if (parsed == null) {
                    ctx.showToast("时间格式无效，示例：00:12.350")
                    return@setPositiveButton
                }
                val updated =
                    if (isStart) {
                        val clamped =
                            parsed.coerceIn(
                                prevEnd.coerceAtMost(cue.endMs - 150L),
                                (cue.endMs - 150L).coerceAtLeast(0L),
                            )
                        cue.copy(startMs = clamped)
                    } else {
                        val clamped =
                            parsed.coerceIn(
                                cue.startMs + 150L,
                                nextStart.coerceAtLeast(cue.startMs + 150L),
                            )
                        cue.copy(endMs = clamped)
                    }
                cues[idx] = updated
                isDirty = true
                adapter.notifyItemChanged(idx, PAYLOAD_TIME)
                binding.editorTimelineView.setCues(cues, selectedCueId)
                binding.editorTimelineView.centerOnMs(updated.startMs)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClose() {
        if (!isDirty) {
            dismiss()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("放弃未保存的修改？")
            .setMessage("你对字幕时间轴或句子内容做了修改，离开前是否保存？")
            .setPositiveButton("保存并退出") { _, _ -> saveChangesAndClose() }
            .setNeutralButton("不保存退出") { _, _ -> dismiss() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveChangesAndClose() {
        saveCurrentTrackAsync(closeAfter = true)
    }

    private fun saveCurrentTrackAsync(closeAfter: Boolean, onSaved: (() -> Unit)? = null) {
        val song = editingSong ?: return
        binding.btnEditorSave.isEnabled = false
        val snapshot = cues.toList()
        viewLifecycleOwner.lifecycleScope.launch {
            val srtText = SubtitleCueCodec.toSrt(snapshot)
            withContext(Dispatchers.IO) {
                val meta = localSubtitleStore.getMeta(song)
                if (editTarget == EditTarget.TRANSLATION) {
                    localSubtitleStore.saveTranslation(
                        song = song,
                        srtContent = srtText,
                        model = meta?.translationModel.orEmpty(),
                    )
                } else {
                    val kind =
                        meta?.sourceKind?.takeIf { it.isNotBlank() }
                            ?: LocalSubtitleStore.SOURCE_KIND_LOCAL_COPY
                    val lang = meta?.sourceLang?.takeIf { it.isNotBlank() } ?: "ja"
                    localSubtitleStore.saveSource(
                        song = song,
                        ext = "srt",
                        content = srtText,
                        sourceKind = kind,
                        sourceLang = lang,
                    )
                }
                lyricRepository.reloadSong(song, updateCurrent = true)
            }
            if (_binding == null) return@launch
            isDirty = false
            binding.btnEditorSave.isEnabled = true
            requireContext().showToast("字幕修改已保存至 App 私有库")
            onSaved?.invoke()
            if (closeAfter) {
                dismiss()
            }
        }
    }

    private fun updateSubtitleHeader() {
        binding.editorEmptyView.isVisible = cues.isEmpty()
        binding.editorSubtitle.text = "共 ${cues.size} 条 · 拖动下方色块边缘可精确调轴"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // --- 字幕条目列表适配器 ---

    private inner class CueAdapter(
        private val onSelect: (cueId: Long, seekToCue: Boolean) -> Unit,
        private val onTextEdited: (cueId: Long, newText: String) -> Unit,
        private val onEditTime: (cueId: Long, isStart: Boolean) -> Unit,
        private val onSplitCue: (cueId: Long) -> Unit,
        private val onDeleteCue: (cueId: Long) -> Unit,
    ) : RecyclerView.Adapter<CueAdapter.CueVH>() {

        inner class CueVH(val b: ItemSubtitleEditorCueBinding) : RecyclerView.ViewHolder(b.root) {
            var boundCueId: Long = -1L
            var suppressWatcher: Boolean = false
            val watcher =
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) =
                        Unit

                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                        Unit

                    override fun afterTextChanged(s: Editable?) {
                        if (!suppressWatcher && boundCueId >= 0L) {
                            onTextEdited(boundCueId, s?.toString().orEmpty())
                        }
                    }
                }

            init {
                b.cueTextInput.addTextChangedListener(watcher)
                b.cueTextInput.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && boundCueId >= 0L) {
                        onSelect(boundCueId, false)
                    }
                }
                b.cueTextInput.setOnClickListener {
                    if (boundCueId >= 0L) onSelect(boundCueId, false)
                }
                b.cueCard.setOnClickListener {
                    if (boundCueId >= 0L) onSelect(boundCueId, true)
                }
                b.cueStartTime.setOnClickListener {
                    if (boundCueId >= 0L) onEditTime(boundCueId, true)
                }
                b.cueEndTime.setOnClickListener {
                    if (boundCueId >= 0L) onEditTime(boundCueId, false)
                }
                b.btnCueSplit.setOnClickListener {
                    if (boundCueId >= 0L) onSplitCue(boundCueId)
                }
                b.btnCueDelete.setOnClickListener {
                    if (boundCueId >= 0L) onDeleteCue(boundCueId)
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CueVH {
            val b =
                ItemSubtitleEditorCueBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                )
            return CueVH(b)
        }

        override fun getItemCount(): Int = cues.size

        override fun onBindViewHolder(holder: CueVH, position: Int) {
            val cue = cues[position]
            holder.boundCueId = cue.id
            bindTime(holder, cue)
            bindSelection(holder, cue.id == selectedCueId)
            holder.suppressWatcher = true
            if (holder.b.cueTextInput.text?.toString() != cue.text) {
                holder.b.cueTextInput.setText(cue.text)
            }
            holder.suppressWatcher = false
        }

        override fun onBindViewHolder(holder: CueVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
                return
            }
            val cue = cues[position]
            holder.boundCueId = cue.id
            if (PAYLOAD_TIME in payloads) bindTime(holder, cue)
            if (PAYLOAD_SELECTION in payloads) bindSelection(holder, cue.id == selectedCueId)
        }

        private fun bindTime(holder: CueVH, cue: EditableSubtitleCue) {
            holder.b.cueStartTime.text = SubtitleCueCodec.formatEditorTime(cue.startMs)
            holder.b.cueEndTime.text = SubtitleCueCodec.formatEditorTime(cue.endMs)
        }

        private fun bindSelection(holder: CueVH, selected: Boolean) {
            val ctx = holder.b.root.context
            holder.b.cueSelectedBar.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            holder.b.cueCard.strokeColor =
                if (selected) {
                    ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
                } else {
                    ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                        .defaultColor
                }
        }
    }

    companion object {
        const val TAG = "SubtitleEditorDialogFragment"
        private const val PAYLOAD_TIME = "payload_time"
        private const val PAYLOAD_SELECTION = "payload_selection"

        fun newInstance() = SubtitleEditorDialogFragment()
    }
}

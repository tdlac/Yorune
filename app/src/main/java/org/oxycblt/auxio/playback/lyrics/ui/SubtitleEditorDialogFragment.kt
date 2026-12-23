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
import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSubtitleBatchShiftBinding
import org.oxycblt.auxio.databinding.DialogSubtitleEditorBinding
import org.oxycblt.auxio.databinding.DialogSubtitleTimeEditBinding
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
 * 移动端优化的全屏可视化字幕时间轴编辑器。
 *
 * - 上方为可编辑起止时间与句子内容的字幕列表；
 * - 软键盘弹起时自动收起底部时间轴，仅保留精简播控 + 完成输入栏，避免列表被挤压；
 * - 底部提供「起点/终点→此处」一键打轴、±0.1s/±0.5s 精准步进、合并下句、批量平移、双指缩放时间轴与加高波形；
 * - 全流程支持撤销/重做，保存后写入 App 私有字幕库（[LocalSubtitleStore]）并实时热刷新播放端歌词。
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

    private enum class NudgeTarget {
        BOTH,
        START,
        END,
    }

    private data class EditorSnapshot(
        val cues: List<EditableSubtitleCue>,
        val selectedCueId: Long?,
    )

    private var editingSong: Song? = null
    private var editTarget: EditTarget = EditTarget.SOURCE
    private var nudgeTarget: NudgeTarget = NudgeTarget.BOTH
    private var hasBothTracks: Boolean = false
    private var isDirty: Boolean = false
    private var nextCueId: Long = 10_000L
    private var syncingZoomSlider: Boolean = false

    private val cues = mutableListOf<EditableSubtitleCue>()
    private var selectedCueId: Long? = null
    private val undoStack = ArrayDeque<EditorSnapshot>()
    private val redoStack = ArrayDeque<EditorSnapshot>()
    private var preFocusTextSnapshot: EditorSnapshot? = null
    private var preFocusCueId: Long? = null

    private lateinit var adapter: CueAdapter
    private lateinit var layoutManager: LinearLayoutManager

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = ComponentDialog(requireContext(), theme)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    confirmClose()
                }
            },
        )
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
        val isNight =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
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

        // Android 15+ Edge-to-Edge 安全区避让 + 软键盘弹起时自动折叠底部时间轴释放列表空间
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = ime.bottom > sys.bottom + dp(24)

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
            binding.editorImeBar.isVisible = imeVisible
            binding.editorTimelineSection.isVisible = !imeVisible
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
                onTextFocusChanged = { cueId, hasFocus ->
                    if (hasFocus) {
                        preFocusCueId = cueId
                        preFocusTextSnapshot = captureSnapshot()
                        selectCue(cueId, scrollList = false, scrollTimeline = true)
                    } else if (preFocusCueId == cueId) {
                        val before = preFocusTextSnapshot
                        if (before != null && before.cues != cues) {
                            pushUndoSnapshot(before)
                        }
                        preFocusCueId = null
                        preFocusTextSnapshot = null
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
        binding.btnEditorUndo.setOnClickListener { performUndo() }
        binding.btnEditorRedo.setOnClickListener { performRedo() }
        updateUndoRedoButtons()

        binding.btnEditorTrackSwitch.setOnClickListener {
            if (!hasBothTracks) return@setOnClickListener
            val nextTarget =
                if (editTarget == EditTarget.SOURCE) EditTarget.TRANSLATION else EditTarget.SOURCE
            if (isDirty) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(getString(R.string.lbl_editor_switch_track))
                    .setMessage(getString(R.string.msg_editor_switch_track_unsaved))
                    .setPositiveButton(getString(R.string.lbl_editor_save_and_switch)) { _, _ ->
                        saveCurrentTrackAsync(closeAfter = false) {
                            editTarget = nextTarget
                            loadCuesForSong(song)
                        }
                    }
                    .setNeutralButton(getString(R.string.lbl_editor_discard_changes)) { _, _ ->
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

        // 软键盘精简栏控制
        binding.btnImePlayPause.setOnClickListener { playbackModel.togglePlaying() }
        binding.btnImeRewind.setOnClickListener { seekByDelta(song, -2_000L) }
        binding.btnImeDone.setOnClickListener { hideKeyboardAndClearFocus() }

        // 选中句快捷调轴条
        binding.btnEditorSetStartHere.setOnClickListener { setSelectedBoundaryToPlayhead(isStart = true) }
        binding.btnEditorSetEndHere.setOnClickListener { setSelectedBoundaryToPlayhead(isStart = false) }
        binding.btnEditorNudgeTarget.setOnClickListener { cycleNudgeTarget() }
        binding.btnEditorNudgeM500.setOnClickListener { nudgeSelectedCue(-500L) }
        binding.btnEditorNudgeM100.setOnClickListener { nudgeSelectedCue(-100L) }
        binding.btnEditorNudgeP100.setOnClickListener { nudgeSelectedCue(100L) }
        binding.btnEditorNudgeP500.setOnClickListener { nudgeSelectedCue(500L) }
        binding.btnEditorMergeNext.setOnClickListener { mergeSelectedWithNext() }
        binding.btnEditorAddCue.setOnClickListener { addNewCueAtPlayhead() }
        binding.btnEditorBatchShift.setOnClickListener { showBatchShiftDialog() }
        updateNudgeTargetButton()

        // 播放控制
        binding.btnEditorPlayPause.setOnClickListener { playbackModel.togglePlaying() }
        binding.btnEditorRewind.setOnClickListener { seekByDelta(song, -2_000L) }
        binding.btnEditorForward.setOnClickListener { seekByDelta(song, 2_000L) }

        // 缩放滑杆与时间轴双指缩放双向同步
        binding.editorZoomSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !syncingZoomSlider) {
                binding.editorTimelineView.setZoomFraction(value)
            }
        }

        val timeline = binding.editorTimelineView
        timeline.setDurationMs(song.durationMs)
        timeline.setZoomFraction(binding.editorZoomSlider.value)

        timeline.onZoomChanged = { fraction ->
            syncingZoomSlider = true
            binding.editorZoomSlider.value = fraction.coerceIn(0f, 1f)
            syncingZoomSlider = false
        }
        timeline.onCueSelected = { cueId ->
            selectCue(cueId, scrollList = true, scrollTimeline = false)
            cues.firstOrNull { it.id == cueId }?.let { playbackModel.seekToMs(it.startMs) }
        }
        timeline.onCueDragStarted = {
            pushUndoSnapshot()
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

        // 异步提取轻量波形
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

    private fun seekByDelta(song: Song, deltaMs: Long) {
        val curMs = playbackModel.positionDs.value * 100L
        val maxMs = song.durationMs.coerceAtLeast(curMs + 2_000L)
        playbackModel.seekToMs((curMs + deltaMs).coerceIn(0L, maxMs))
    }

    private fun hideKeyboardAndClearFocus() {
        val focused = dialog?.currentFocus ?: binding.root.findFocus()
        focused?.clearFocus()
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun observePlayback(song: Song) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    playbackModel.isPlaying.collectLatest { playing ->
                        val iconRes =
                            if (playing) R.drawable.ic_pause_rounded_24
                            else R.drawable.ic_play_arrow_rounded_24
                        binding.btnEditorPlayPause.setIconResource(iconRes)
                        binding.btnImePlayPause.setIconResource(iconRes)
                    }
                }
                launch {
                    playbackModel.positionDs.collectLatest { posDs ->
                        val posMs = posDs * 100L
                        val formatted = SubtitleCueCodec.formatEditorTime(posMs)
                        binding.editorPlayheadTime.text = formatted
                        binding.editorImeTime.text = formatted
                        binding.editorTimelineView.setPlayheadMs(
                            positionMs = posMs,
                            autoFollow = playbackModel.isPlaying.value,
                        )
                    }
                }
            }
        }
        val initMs = playbackModel.positionDs.value * 100L
        val formatted = SubtitleCueCodec.formatEditorTime(initMs)
        binding.editorPlayheadTime.text = formatted
        binding.editorImeTime.text = formatted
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
            undoStack.clear()
            redoStack.clear()
            preFocusTextSnapshot = null
            preFocusCueId = null
            updateUndoRedoButtons()

            binding.btnEditorTrackSwitch.isVisible = hasBothTracks
            binding.btnEditorTrackSwitch.text =
                getString(
                    if (editTarget == EditTarget.TRANSLATION) R.string.lbl_editor_track_translation
                    else R.string.lbl_editor_track_original
                )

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
            updateSelectionActionStates()
        }
    }

    // --- 撤销 / 重做 ---

    private fun captureSnapshot(): EditorSnapshot =
        EditorSnapshot(cues = cues.map { it.copy() }, selectedCueId = selectedCueId)

    private fun pushUndoSnapshot(snapshot: EditorSnapshot = captureSnapshot()) {
        undoStack.addLast(snapshot)
        while (undoStack.size > MAX_UNDO_STEPS) {
            undoStack.removeFirst()
        }
        redoStack.clear()
        updateUndoRedoButtons()
    }

    private fun performUndo() {
        if (undoStack.isEmpty()) return
        hideKeyboardAndClearFocus()
        redoStack.addLast(captureSnapshot())
        val prev = undoStack.removeLast()
        applySnapshot(prev)
        updateUndoRedoButtons()
    }

    private fun performRedo() {
        if (redoStack.isEmpty()) return
        hideKeyboardAndClearFocus()
        undoStack.addLast(captureSnapshot())
        val next = redoStack.removeLast()
        applySnapshot(next)
        updateUndoRedoButtons()
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun applySnapshot(snapshot: EditorSnapshot) {
        cues.clear()
        cues.addAll(snapshot.cues.map { it.copy() })
        selectedCueId = snapshot.selectedCueId
        isDirty = true
        adapter.notifyDataSetChanged()
        binding.editorTimelineView.setCues(cues, selectedCueId)
        selectedCueId?.let { id ->
            val idx = cues.indexOfFirst { it.id == id }
            if (idx >= 0) {
                binding.editorTimelineView.centerOnMs(cues[idx].startMs)
            }
        }
        updateSubtitleHeader()
        updateSelectionActionStates()
    }

    private fun updateUndoRedoButtons() {
        val canUndo = undoStack.isNotEmpty()
        val canRedo = redoStack.isNotEmpty()
        binding.btnEditorUndo.isEnabled = canUndo
        binding.btnEditorUndo.alpha = if (canUndo) 1f else 0.32f
        binding.btnEditorRedo.isEnabled = canRedo
        binding.btnEditorRedo.alpha = if (canRedo) 1f else 0.32f
    }

    // --- 选中句快捷打轴 / 步进微调 / 合并 ---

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
        updateSelectionActionStates()
        updateSubtitleHeader()
    }

    private fun updateSelectionActionStates() {
        val selIdx = cues.indexOfFirst { it.id == selectedCueId }
        val hasSelection = selIdx >= 0
        val canMergeNext = selIdx >= 0 && selIdx + 1 < cues.size

        binding.btnEditorSetStartHere.isEnabled = hasSelection
        binding.btnEditorSetEndHere.isEnabled = hasSelection
        binding.btnEditorNudgeTarget.isEnabled = hasSelection
        binding.btnEditorNudgeM500.isEnabled = hasSelection
        binding.btnEditorNudgeM100.isEnabled = hasSelection
        binding.btnEditorNudgeP100.isEnabled = hasSelection
        binding.btnEditorNudgeP500.isEnabled = hasSelection
        binding.btnEditorMergeNext.isEnabled = canMergeNext
        binding.btnEditorBatchShift.isEnabled = cues.isNotEmpty()
    }

    private fun cycleNudgeTarget() {
        nudgeTarget =
            when (nudgeTarget) {
                NudgeTarget.BOTH -> NudgeTarget.START
                NudgeTarget.START -> NudgeTarget.END
                NudgeTarget.END -> NudgeTarget.BOTH
            }
        updateNudgeTargetButton()
    }

    private fun updateNudgeTargetButton() {
        binding.btnEditorNudgeTarget.setText(
            when (nudgeTarget) {
                NudgeTarget.BOTH -> R.string.lbl_editor_nudge_both
                NudgeTarget.START -> R.string.lbl_editor_nudge_start
                NudgeTarget.END -> R.string.lbl_editor_nudge_end
            }
        )
    }

    private fun setSelectedBoundaryToPlayhead(isStart: Boolean) {
        val idx = cues.indexOfFirst { it.id == selectedCueId }
        if (idx < 0) return
        val cue = cues[idx]
        val curMs = (playbackModel.positionDs.value * 100L).coerceAtLeast(0L)
        val prevEnd = if (idx > 0) cues[idx - 1].endMs else 0L
        val nextStart =
            if (idx + 1 < cues.size) cues[idx + 1].startMs
            else (editingSong?.durationMs ?: (curMs + 10_000L)).coerceAtLeast(curMs + 1_500L)

        val updated =
            if (isStart) {
                val maxStart = (nextStart - MIN_CUE_MS).coerceAtLeast(prevEnd)
                val newStart = curMs.coerceIn(prevEnd.coerceAtMost(maxStart), maxStart)
                val newEnd =
                    if (cue.endMs < newStart + MIN_CUE_MS) {
                        (newStart + 1_500L).coerceAtMost(nextStart.coerceAtLeast(newStart + MIN_CUE_MS))
                    } else {
                        cue.endMs
                    }
                cue.copy(startMs = newStart, endMs = newEnd)
            } else {
                val minEnd = cue.startMs + MIN_CUE_MS
                val newEnd = curMs.coerceIn(minEnd, nextStart.coerceAtLeast(minEnd))
                cue.copy(endMs = newEnd)
            }

        if (updated == cue) return
        pushUndoSnapshot()
        cues[idx] = updated
        isDirty = true
        adapter.notifyItemChanged(idx, PAYLOAD_TIME)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        binding.editorTimelineView.centerOnMs(if (isStart) updated.startMs else updated.endMs)
        updateSubtitleHeader()
    }

    private fun nudgeSelectedCue(deltaMs: Long) {
        val idx = cues.indexOfFirst { it.id == selectedCueId }
        if (idx < 0) return
        val cue = cues[idx]
        val prevEnd = if (idx > 0) cues[idx - 1].endMs else 0L
        val maxEndLimit =
            if (idx + 1 < cues.size) cues[idx + 1].startMs
            else (editingSong?.durationMs ?: Long.MAX_VALUE).coerceAtLeast(cue.endMs + 10_000L)

        val updated =
            when (nudgeTarget) {
                NudgeTarget.BOTH -> {
                    val dur = (cue.endMs - cue.startMs).coerceAtLeast(MIN_CUE_MS)
                    val maxStart = (maxEndLimit - dur).coerceAtLeast(prevEnd)
                    val newStart = (cue.startMs + deltaMs).coerceIn(prevEnd.coerceAtMost(maxStart), maxStart)
                    cue.copy(startMs = newStart, endMs = newStart + dur)
                }
                NudgeTarget.START -> {
                    val maxStart = (cue.endMs - MIN_CUE_MS).coerceAtLeast(prevEnd)
                    val newStart = (cue.startMs + deltaMs).coerceIn(prevEnd.coerceAtMost(maxStart), maxStart)
                    cue.copy(startMs = newStart)
                }
                NudgeTarget.END -> {
                    val minEnd = cue.startMs + MIN_CUE_MS
                    val newEnd = (cue.endMs + deltaMs).coerceIn(minEnd, maxEndLimit.coerceAtLeast(minEnd))
                    cue.copy(endMs = newEnd)
                }
            }

        if (updated == cue) return
        pushUndoSnapshot()
        cues[idx] = updated
        isDirty = true
        adapter.notifyItemChanged(idx, PAYLOAD_TIME)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        updateSubtitleHeader()
    }

    private fun mergeSelectedWithNext() {
        val idx = cues.indexOfFirst { it.id == selectedCueId }
        if (idx < 0 || idx + 1 >= cues.size) return
        val cur = cues[idx]
        val next = cues[idx + 1]
        pushUndoSnapshot()
        val mergedText =
            listOf(cur.text.trim(), next.text.trim())
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        cues[idx] = cur.copy(endMs = next.endMs.coerceAtLeast(cur.startMs + MIN_CUE_MS), text = mergedText)
        cues.removeAt(idx + 1)
        isDirty = true
        adapter.notifyItemChanged(idx)
        adapter.notifyItemRemoved(idx + 1)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        updateSubtitleHeader()
        updateSelectionActionStates()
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
        pushUndoSnapshot()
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
        updateSelectionActionStates()
    }

    private fun splitCueAtIndex(cueId: Long) {
        val idx = cues.indexOfFirst { it.id == cueId }
        if (idx < 0) return
        val cue = cues[idx]
        val dur = cue.endMs - cue.startMs
        if (dur < 400L) {
            requireContext().showToast(getString(R.string.err_editor_cue_too_short))
            return
        }
        pushUndoSnapshot()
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
        updateSelectionActionStates()
    }

    private fun deleteCueById(cueId: Long) {
        val idx = cues.indexOfFirst { it.id == cueId }
        if (idx < 0) return
        pushUndoSnapshot()
        cues.removeAt(idx)
        isDirty = true
        if (selectedCueId == cueId) {
            selectedCueId = cues.getOrNull(idx)?.id ?: cues.getOrNull(idx - 1)?.id
        }
        adapter.notifyItemRemoved(idx)
        binding.editorTimelineView.setCues(cues, selectedCueId)
        updateSubtitleHeader()
        updateSelectionActionStates()
    }

    // --- MD3 28dp 居中模态卡：精确修改起止时间 ---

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
        val b = DialogSubtitleTimeEditBinding.inflate(layoutInflater)
        val modal = createCenteredModalDialog(b.root)

        b.timeEditTitle.text =
            getString(
                if (isStart) R.string.lbl_editor_edit_start_time else R.string.lbl_editor_edit_end_time
            )
        b.timeEditInput.setText(SubtitleCueCodec.formatEditorTime(currentMs))
        b.timeEditInput.setSelection(b.timeEditInput.text?.length ?: 0)

        fun updateRangeHint() {
            val parsed = SubtitleCueCodec.parseEditorTime(b.timeEditInput.text?.toString().orEmpty()) ?: currentMs
            val previewStart = if (isStart) parsed else cue.startMs
            val previewEnd = if (isStart) cue.endMs else parsed
            val durSec = (previewEnd - previewStart).coerceAtLeast(0L) / 1000.0
            val minRange = if (isStart) prevEnd else cue.startMs + MIN_CUE_MS
            val maxRange = if (isStart) (cue.endMs - MIN_CUE_MS).coerceAtLeast(prevEnd) else nextStart
            val maxLabel =
                if (maxRange == Long.MAX_VALUE) getString(R.string.lbl_editor_end_of_song)
                else SubtitleCueCodec.formatEditorTime(maxRange)
            b.timeEditHintRange.text =
                String.format(
                    Locale.US,
                    getString(R.string.fmt_editor_range_hint),
                    durSec,
                    SubtitleCueCodec.formatEditorTime(minRange),
                    maxLabel,
                )
        }
        updateRangeHint()

        b.timeEditInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    b.timeEditInputLayout.error = null
                    updateRangeHint()
                }
            }
        )

        fun nudgeInput(deltaMs: Long) {
            val parsed = SubtitleCueCodec.parseEditorTime(b.timeEditInput.text?.toString().orEmpty()) ?: currentMs
            val next = (parsed + deltaMs).coerceAtLeast(0L)
            b.timeEditInput.setText(SubtitleCueCodec.formatEditorTime(next))
            b.timeEditInput.setSelection(b.timeEditInput.text?.length ?: 0)
        }

        b.btnTimeM1000.setOnClickListener { nudgeInput(-1_000L) }
        b.btnTimeM500.setOnClickListener { nudgeInput(-500L) }
        b.btnTimeM100.setOnClickListener { nudgeInput(-100L) }
        b.btnTimeP100.setOnClickListener { nudgeInput(100L) }
        b.btnTimeP500.setOnClickListener { nudgeInput(500L) }
        b.btnTimeP1000.setOnClickListener { nudgeInput(1_000L) }
        b.btnTimeUsePlayhead.setOnClickListener {
            val posMs = playbackModel.positionDs.value * 100L
            b.timeEditInput.setText(SubtitleCueCodec.formatEditorTime(posMs))
            b.timeEditInput.setSelection(b.timeEditInput.text?.length ?: 0)
        }

        b.btnTimeEditClose.setOnClickListener { modal.dismiss() }
        b.btnTimeCancel.setOnClickListener { modal.dismiss() }
        b.btnTimeConfirm.setOnClickListener {
            val parsed = SubtitleCueCodec.parseEditorTime(b.timeEditInput.text?.toString().orEmpty())
            if (parsed == null) {
                b.timeEditInputLayout.error = getString(R.string.err_editor_invalid_time_format)
                return@setOnClickListener
            }
            val updated =
                if (isStart) {
                    val clamped =
                        parsed.coerceIn(
                            prevEnd.coerceAtMost((cue.endMs - MIN_CUE_MS).coerceAtLeast(0L)),
                            (cue.endMs - MIN_CUE_MS).coerceAtLeast(0L),
                        )
                    cue.copy(startMs = clamped)
                } else {
                    val clamped =
                        parsed.coerceIn(
                            cue.startMs + MIN_CUE_MS,
                            nextStart.coerceAtLeast(cue.startMs + MIN_CUE_MS),
                        )
                    cue.copy(endMs = clamped)
                }
            if (updated != cue) {
                pushUndoSnapshot()
                cues[idx] = updated
                isDirty = true
                adapter.notifyItemChanged(idx, PAYLOAD_TIME)
                binding.editorTimelineView.setCues(cues, selectedCueId)
                binding.editorTimelineView.centerOnMs(if (isStart) updated.startMs else updated.endMs)
                updateSubtitleHeader()
            }
            modal.dismiss()
        }

        modal.show()
    }

    // --- MD3 28dp 居中模态卡：批量平移时间轴 ---

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun showBatchShiftDialog() {
        if (cues.isEmpty()) return
        val selIdx = cues.indexOfFirst { it.id == selectedCueId }
        val b = DialogSubtitleBatchShiftBinding.inflate(layoutInflater)
        val modal = createCenteredModalDialog(b.root)

        if (selIdx < 0) {
            b.chipShiftFromSelected.isEnabled = false
        } else {
            b.chipShiftFromSelected.text =
                getString(R.string.fmt_editor_shift_from_selected, selIdx + 1)
        }

        fun currentDeltaMs(): Long =
            b.shiftMsInput.text?.toString()?.trim()?.toLongOrNull() ?: 0L

        fun updatePreview() {
            val fromSelected = b.chipShiftFromSelected.isChecked && selIdx >= 0
            val startIdx = if (fromSelected) selIdx else 0
            val count = cues.size - startIdx
            val delta = currentDeltaMs()
            val firstCue = cues[startIdx]
            val minBoundary = if (startIdx > 0) cues[startIdx - 1].endMs else 0L
            val newStart = (firstCue.startMs + delta).coerceAtLeast(minBoundary)
            val sign = if (delta >= 0) "+" else ""
            b.shiftPreviewText.text =
                getString(
                    R.string.fmt_editor_shift_preview,
                    count,
                    sign,
                    delta,
                    SubtitleCueCodec.formatEditorTime(firstCue.startMs),
                    SubtitleCueCodec.formatEditorTime(newStart),
                )
        }

        fun setDelta(delta: Long) {
            b.shiftMsInput.setText(delta.toString())
            b.shiftMsInput.setSelection(b.shiftMsInput.text?.length ?: 0)
        }

        b.shiftScopeGroup.setOnCheckedStateChangeListener { _, _ -> updatePreview() }
        b.shiftMsInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = updatePreview()
            }
        )

        b.btnShiftM2000.setOnClickListener { setDelta(currentDeltaMs() - 2_000L) }
        b.btnShiftM500.setOnClickListener { setDelta(currentDeltaMs() - 500L) }
        b.btnShiftM100.setOnClickListener { setDelta(currentDeltaMs() - 100L) }
        b.btnShiftReset.setOnClickListener { setDelta(0L) }
        b.btnShiftP100.setOnClickListener { setDelta(currentDeltaMs() + 100L) }
        b.btnShiftP500.setOnClickListener { setDelta(currentDeltaMs() + 500L) }
        b.btnShiftP2000.setOnClickListener { setDelta(currentDeltaMs() + 2_000L) }

        b.btnShiftClose.setOnClickListener { modal.dismiss() }
        b.btnShiftCancel.setOnClickListener { modal.dismiss() }
        b.btnShiftApply.setOnClickListener {
            val delta = currentDeltaMs()
            if (delta == 0L) {
                modal.dismiss()
                return@setOnClickListener
            }
            val fromSelected = b.chipShiftFromSelected.isChecked && selIdx >= 0
            val startIdx = if (fromSelected) selIdx else 0
            pushUndoSnapshot()

            var prevEnd = if (startIdx > 0) cues[startIdx - 1].endMs else 0L
            for (i in startIdx until cues.size) {
                val c = cues[i]
                val dur = (c.endMs - c.startMs).coerceAtLeast(MIN_CUE_MS)
                val newStart = (c.startMs + delta).coerceAtLeast(prevEnd)
                val newEnd = (newStart + dur).coerceAtLeast(newStart + MIN_CUE_MS)
                cues[i] = c.copy(startMs = newStart, endMs = newEnd)
                prevEnd = newEnd
            }

            isDirty = true
            adapter.notifyDataSetChanged()
            binding.editorTimelineView.setCues(cues, selectedCueId)
            binding.editorTimelineView.centerOnMs(cues[startIdx].startMs)
            updateSubtitleHeader()
            requireContext().showToast(
                getString(R.string.fmt_editor_batch_shift_done, cues.size - startIdx)
            )
            modal.dismiss()
        }

        updatePreview()
        modal.show()
    }

    private fun createCenteredModalDialog(contentView: View): Dialog {
        val ctx = requireContext()
        val modal = Dialog(ctx)
        modal.requestWindowFeature(Window.FEATURE_NO_TITLE)
        modal.setContentView(contentView)
        modal.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = resources.displayMetrics
            val targetWidth = minOf((dm.widthPixels * 0.92f).toInt(), dp(420))
            win.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
        }
        return modal
    }

    // --- 退出与保存 ---

    private fun confirmClose() {
        if (!isDirty) {
            dismiss()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.lbl_editor_discard_unsaved_title))
            .setMessage(getString(R.string.msg_editor_discard_unsaved))
            .setPositiveButton(getString(R.string.lbl_editor_save_and_exit)) { _, _ -> saveChangesAndClose() }
            .setNeutralButton(getString(R.string.lbl_editor_exit_without_saving)) { _, _ -> dismiss() }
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
            requireContext().showToast(getString(R.string.lng_editor_saved_to_private_store))
            onSaved?.invoke()
            if (closeAfter) {
                dismiss()
            }
        }
    }

    private fun updateSubtitleHeader() {
        binding.editorEmptyView.isVisible = cues.isEmpty()
        val selIdx = cues.indexOfFirst { it.id == selectedCueId }
        binding.editorSubtitle.text =
            if (selIdx >= 0) {
                getString(R.string.fmt_editor_header_selected, selIdx + 1, cues.size)
            } else {
                getString(R.string.fmt_editor_header_total, cues.size)
            }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // --- 字幕条目列表适配器 ---

    private inner class CueAdapter(
        private val onSelect: (cueId: Long, seekToCue: Boolean) -> Unit,
        private val onTextFocusChanged: (cueId: Long, hasFocus: Boolean) -> Unit,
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
                    if (boundCueId >= 0L) {
                        onTextFocusChanged(boundCueId, hasFocus)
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
        private const val MIN_CUE_MS = 150L
        private const val MAX_UNDO_STEPS = 50

        fun newInstance() = SubtitleEditorDialogFragment()
    }
}

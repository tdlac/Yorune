/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioClipDialogs.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.clip

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogClipEditorBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.playback.msToDs
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.showToast

/** Centered MD3 modal for selecting a >=10s clip range on the currently playing track. */
@AndroidEntryPoint
class CreateClipDialogFragment : ViewBindingMaterialDialogFragment<DialogClipEditorBinding>() {
    @Inject lateinit var clipStore: AudioClipStore
    @Inject lateinit var playbackManager: PlaybackStateManager

    private var trackDurationMs = 0L

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogClipEditorBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {}

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.90f)
    }

    override fun onBindingCreated(binding: DialogClipEditorBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val song = playbackManager.currentSong
        if (song == null || song.durationMs < AudioClipStore.MIN_CLIP_DURATION_MS) {
            requireContext().showToast(R.string.msg_clip_track_too_short)
            dismiss()
            return
        }
        trackDurationMs = song.durationMs
        val maxSec = (trackDurationMs / 1000L).toFloat().coerceAtLeast(10f)
        val nowSec =
            (playbackManager.progression.calculateElapsedPositionMs() / 1000L)
                .toFloat()
                .coerceIn(0f, (maxSec - 10f).coerceAtLeast(0f))
        val endSec = (nowSec + 30f).coerceAtMost(maxSec)

        binding.clipTitleInput.setText(song.name.resolve(requireContext()))
        binding.clipRangeSlider.valueFrom = 0f
        binding.clipRangeSlider.valueTo = maxSec
        binding.clipRangeSlider.setValues(nowSec, endSec)
        updateRangeText(binding)

        binding.clipRangeSlider.addOnChangeListener { _, _, _ -> updateRangeText(binding) }
        binding.clipSetStartNow.setOnClickListener {
            val cur =
                (playbackManager.progression.calculateElapsedPositionMs() / 1000L)
                    .toFloat()
                    .coerceIn(0f, maxSec)
            val currentEnd = binding.clipRangeSlider.values.getOrElse(1) { maxSec }
            val nextEnd = maxOf(currentEnd, (cur + 10f).coerceAtMost(maxSec))
            val nextStart = cur.coerceAtMost((nextEnd - 10f).coerceAtLeast(0f))
            binding.clipRangeSlider.setValues(nextStart, nextEnd)
            updateRangeText(binding)
        }
        binding.clipSetEndNow.setOnClickListener {
            val cur =
                (playbackManager.progression.calculateElapsedPositionMs() / 1000L)
                    .toFloat()
                    .coerceIn(0f, maxSec)
            val currentStart = binding.clipRangeSlider.values.getOrElse(0) { 0f }
            val nextStart = minOf(currentStart, (cur - 10f).coerceAtLeast(0f))
            val nextEnd = cur.coerceAtLeast((nextStart + 10f).coerceAtMost(maxSec))
            binding.clipRangeSlider.setValues(nextStart, nextEnd)
            updateRangeText(binding)
        }

        binding.clipCloseBtn.setOnClickListener { dismiss() }
        binding.clipCancelBtn.setOnClickListener { dismiss() }
        binding.clipSaveBtn.setOnClickListener {
            val vals = binding.clipRangeSlider.values
            val startMs = ((vals.getOrElse(0) { 0f }) * 1000f).toLong()
            val endMs = ((vals.getOrElse(1) { 0f }) * 1000f).toLong()
            if (endMs - startMs < AudioClipStore.MIN_CLIP_DURATION_MS) {
                requireContext().showToast(R.string.msg_clip_min_duration_hint)
                return@setOnClickListener
            }
            val title = binding.clipTitleInput.text?.toString().orEmpty()
            clipStore.addClip(
                songUid = song.uid.toString(),
                albumUid = song.album.uid.toString(),
                title = title,
                startMs = startMs,
                endMs = endMs,
            )
            requireContext().showToast(R.string.msg_clip_saved)
            dismiss()
        }
    }

    private fun updateRangeText(binding: DialogClipEditorBinding) {
        val vals = binding.clipRangeSlider.values
        val startMs = ((vals.getOrElse(0) { 0f }) * 1000f).toLong()
        val endMs = ((vals.getOrElse(1) { 0f }) * 1000f).toLong()
        val durMs = (endMs - startMs).coerceAtLeast(0L)
        binding.clipRangeText.text =
            "${startMs.formatDurationMs(true)} – ${endMs.formatDurationMs(true)}  (${durMs.formatDurationMs(true)})"
        binding.clipSaveBtn.isEnabled = durMs >= AudioClipStore.MIN_CLIP_DURATION_MS
    }

    companion object {
        const val TAG = "create_clip_dialog"
    }
}

/** Lists saved clips, supporting one-tap play, continuous playlist playback, and A-B single-clip loop. */
@AndroidEntryPoint
class ClipPlaylistDialogFragment : DialogFragment() {
    @Inject lateinit var clipStore: AudioClipStore
    @Inject lateinit var musicRepository: MusicRepository
    private val playbackModel: PlaybackViewModel by activityViewModels()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val clips = clipStore.clips.value
        if (clips.isEmpty()) {
            return MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.lbl_clip_playlist)
                .setMessage(R.string.msg_clip_playlist_empty)
                .setPositiveButton(R.string.lbl_clip_create) { _, _ ->
                    if (parentFragmentManager.findFragmentByTag(CreateClipDialogFragment.TAG) == null) {
                        CreateClipDialogFragment()
                            .show(parentFragmentManager, CreateClipDialogFragment.TAG)
                    }
                }
                .setNegativeButton(R.string.lbl_close, null)
                .create()
        }

        val labels =
            clips
                .map { c ->
                    "${c.title}\n${c.startMs.formatDurationMs(true)} – ${c.endMs.formatDurationMs(true)}"
                }
                .toTypedArray()

        return MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lbl_clip_playlist)
            .setItems(labels) { _, which ->
                showClipActionDialog(clips, which)
            }
            .setPositiveButton(R.string.lbl_clip_play_all) { _, _ ->
                playClips(clips, startIndex = 0, loopSingle = false)
            }
            .setNeutralButton(R.string.lbl_clip_create) { _, _ ->
                if (parentFragmentManager.findFragmentByTag(CreateClipDialogFragment.TAG) == null) {
                    CreateClipDialogFragment()
                        .show(parentFragmentManager, CreateClipDialogFragment.TAG)
                }
            }
            .setNegativeButton(R.string.lbl_close, null)
            .create()
    }

    private fun showClipActionDialog(clips: List<AudioClip>, index: Int) {
        val ctx = requireContext()
        val clip = clips[index]
        val options =
            arrayOf(
                ctx.getString(R.string.lbl_clip_play_from_here),
                ctx.getString(R.string.lbl_clip_loop_ab),
                ctx.getString(R.string.lbl_delete),
            )
        MaterialAlertDialogBuilder(ctx)
            .setTitle(clip.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> playClips(clips, startIndex = index, loopSingle = false)
                    1 -> playClips(listOf(clip), startIndex = 0, loopSingle = true)
                    2 -> {
                        clipStore.deleteClip(clip.id)
                        ctx.showToast(R.string.msg_clip_deleted)
                    }
                }
            }
            .show()
    }

    private fun playClips(clips: List<AudioClip>, startIndex: Int, loopSingle: Boolean) {
        val target = clips.getOrNull(startIndex) ?: return
        val song =
            musicRepository.library?.songs?.firstOrNull { it.uid.toString() == target.songUid }
        if (song == null) {
            requireContext().showToast(R.string.msg_clip_source_missing)
            return
        }
        clipStore.startSession(clips, startIndex, loopSingle)
        playbackModel.play(song, PlaySong.ByItself)
        playbackModel.seekTo(target.startMs.msToDs())
        requireContext()
            .showToast(
                getString(
                    if (loopSingle) R.string.fmt_clip_looping_ab else R.string.fmt_clip_playing,
                    target.title,
                )
            )
    }

    companion object {
        const val TAG = "clip_playlist_dialog"
    }
}

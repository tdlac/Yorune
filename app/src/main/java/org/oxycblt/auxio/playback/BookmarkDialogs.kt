/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BookmarkDialogs.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogBookmarkListBinding
import org.oxycblt.auxio.databinding.DialogBookmarkNoteBinding
import org.oxycblt.auxio.databinding.ItemBookmarkBinding
import org.oxycblt.auxio.databinding.ItemBookmarkHeaderBinding
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.BookmarkStore.Bookmark
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song

/**
 * Lists the scene bookmarks of one work, grouped by track.
 *
 * The work is identified by UID rather than a live [Album] reference, so a configuration change or
 * a library refresh cannot leave the dialog pointing at a stale object.
 */
@AndroidEntryPoint
class BookmarkListDialogFragment : DialogFragment() {
    @Inject lateinit var bookmarkStore: BookmarkStore
    @Inject lateinit var musicRepository: MusicRepository

    private val playbackModel: PlaybackViewModel by activityViewModels()

    private var album: Album? = null
    private var binding: DialogBookmarkListBinding? = null
    private var adapter: BookmarkAdapter? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogBookmarkListBinding.inflate(layoutInflater)
        this.binding = binding
        val albumUid = requireArguments().getString(ARG_ALBUM_UID).orEmpty()
        album = musicRepository.library?.albums?.firstOrNull { it.uid.toString() == albumUid }

        val adapter = BookmarkAdapter(onJump = ::jumpTo, onDelete = ::delete)
        this.adapter = adapter
        binding.bookmarkList.layoutManager = LinearLayoutManager(requireContext())
        binding.bookmarkList.adapter = adapter
        refresh()

        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_scene_bookmarks)
            .setView(binding.root)
            .setNegativeButton(R.string.lbl_close, null)
            .create()
    }

    private fun refresh() {
        val binding = binding ?: return
        val album = album
        if (album == null) {
            binding.bookmarkEmpty.isVisible = true
            binding.bookmarkList.isVisible = false
            return
        }
        val bySong = bookmarkStore.bookmarksOf(album.uid.toString()).groupBy { it.songUid }
        val rows = mutableListOf<Row>()
        // Display order is the work's natural track order, so a bookmark reads in scene sequence.
        album.songs.forEach { song ->
            val marks = bySong[song.uid.toString()] ?: return@forEach
            rows.add(Row.Header(song.name.resolve(requireContext())))
            marks.sortedBy { it.positionMs }.forEach { rows.add(Row.Entry(it, song)) }
        }
        adapter?.submit(rows)
        binding.bookmarkEmpty.isVisible = rows.isEmpty()
        binding.bookmarkList.isVisible = rows.isNotEmpty()

        // Let the dialog shrink for a couple of bookmarks and scroll once it would overflow.
        val heightDp = rows.sumOf { if (it is Row.Header) HEADER_HEIGHT_DP else ENTRY_HEIGHT_DP }
        val heightPx =
            (heightDp.coerceIn(0, MAX_LIST_HEIGHT_DP) * resources.displayMetrics.density).toInt()
        binding.bookmarkList.updateLayoutParams { height = heightPx }
    }

    private fun jumpTo(entry: Row.Entry) {
        val album = album ?: return
        playbackModel.resume(album, entry.song, entry.bookmark.positionMs)
        dismiss()
    }

    private fun delete(entry: Row.Entry) {
        val album = album ?: return
        val albumUid = album.uid.toString()
        val deleted = entry.bookmark
        bookmarkStore.remove(albumUid, deleted.id)
        refresh()
        binding?.root?.let { root ->
            com.google.android.material.snackbar.Snackbar.make(
                    root,
                    R.string.msg_bookmark_deleted,
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT,
                )
                .setAction(R.string.lbl_undo) {
                    bookmarkStore.restore(albumUid, deleted)
                    refresh()
                }
                .show()
        }
    }

    companion object {
        const val TAG = "bookmark_list_dialog"
        private const val ARG_ALBUM_UID = "album_uid"
        private const val HEADER_HEIGHT_DP = 36
        private const val ENTRY_HEIGHT_DP = 64
        private const val MAX_LIST_HEIGHT_DP = 380

        fun newInstance(albumUid: String) =
            BookmarkListDialogFragment().apply { arguments = bundleOf(ARG_ALBUM_UID to albumUid) }
    }
}

/**
 * Asks for an optional note and stores a bookmark at the position captured when the dialog opened.
 */
@AndroidEntryPoint
class BookmarkNoteDialogFragment : DialogFragment() {
    @Inject lateinit var bookmarkStore: BookmarkStore

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogBookmarkNoteBinding.inflate(layoutInflater)
        val args = requireArguments()
        val albumUid = args.getString(ARG_ALBUM_UID).orEmpty()
        val songUid = args.getString(ARG_SONG_UID).orEmpty()
        val positionMs = args.getLong(ARG_POSITION_MS)

        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.action_bookmark_add)
            .setView(binding.root)
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                bookmarkStore.add(
                    albumUid,
                    songUid,
                    positionMs,
                    binding.bookmarkNoteInput.text?.toString().orEmpty(),
                )
                requireContext().showToast(R.string.msg_bookmark_added)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .create()
    }

    companion object {
        const val TAG = "bookmark_note_dialog"
        private const val ARG_ALBUM_UID = "album_uid"
        private const val ARG_SONG_UID = "song_uid"
        private const val ARG_POSITION_MS = "position_ms"

        fun newInstance(albumUid: String, songUid: String, positionMs: Long) =
            BookmarkNoteDialogFragment().apply {
                arguments =
                    bundleOf(
                        ARG_ALBUM_UID to albumUid,
                        ARG_SONG_UID to songUid,
                        ARG_POSITION_MS to positionMs,
                    )
            }
    }
}

private sealed class Row {
    data class Header(val title: String) : Row()

    data class Entry(val bookmark: Bookmark, val song: Song) : Row()
}

private class BookmarkAdapter(
    private val onJump: (Row.Entry) -> Unit,
    private val onDelete: (Row.Entry) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val items = mutableListOf<Row>()

    fun submit(newItems: List<Row>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int) =
        if (items[position] is Row.Header) TYPE_HEADER else TYPE_ENTRY

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ItemBookmarkHeaderBinding.inflate(inflater, parent, false))
        } else {
            EntryHolder(ItemBookmarkBinding.inflate(inflater, parent, false), onJump, onDelete)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = items[position]) {
            is Row.Header -> (holder as HeaderHolder).bind(row)
            is Row.Entry -> (holder as EntryHolder).bind(row)
        }
    }

    private class HeaderHolder(private val binding: ItemBookmarkHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.Header) {
            binding.bookmarkHeader.text = row.title
        }
    }

    private class EntryHolder(
        private val binding: ItemBookmarkBinding,
        private val onJump: (Row.Entry) -> Unit,
        private val onDelete: (Row.Entry) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row.Entry) {
            binding.bookmarkPosition.text = row.bookmark.positionMs.formatDurationMs(true)
            binding.bookmarkNote.text = row.bookmark.note
            binding.bookmarkNote.isVisible = row.bookmark.note.isNotBlank()
            binding.root.setOnClickListener { onJump(row) }
            binding.bookmarkDelete.setOnClickListener { onDelete(row) }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ENTRY = 1
    }
}

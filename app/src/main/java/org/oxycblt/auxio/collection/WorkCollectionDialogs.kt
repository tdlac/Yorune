/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WorkCollectionDialogs.kt is part of Auxio.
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

package org.oxycblt.auxio.collection

import android.app.Dialog
import android.os.Bundle
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music

/** Multi-select dialog to add/remove a work from Listen Later or custom Work Collections. */
@AndroidEntryPoint
class WorkCollectionPickerDialogFragment : DialogFragment() {
    @Inject lateinit var collectionStore: WorkCollectionStore
    @Inject lateinit var musicRepository: MusicRepository

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val albumUidStr = arguments?.getString(ARG_ALBUM_UID).orEmpty()
        val album =
            musicRepository.library?.albums?.firstOrNull { it.uid.toString() == albumUidStr }
        if (album == null) {
            return MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.lbl_work_collections)
                .setPositiveButton(R.string.lbl_ok, null)
                .create()
        }

        val collections = collectionStore.collections.value
        val labels =
            collections
                .map { col -> "${col.name} (${col.albumIds.size})" }
                .toTypedArray()
        val checked =
            BooleanArray(collections.size) { i ->
                collectionStore.isInCollection(collections[i].id, album)
            }

        return MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lbl_work_collections)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val col = collections[which]
                val currentlyIn = collectionStore.isInCollection(col.id, album)
                if (currentlyIn != isChecked) {
                    collectionStore.toggleAlbum(col.id, album)
                }
            }
            .setNeutralButton(R.string.lbl_new_work_collection) { _, _ ->
                showCreateCollectionDialog(album)
            }
            .setPositiveButton(R.string.lbl_done, null)
            .create()
    }

    private fun showCreateCollectionDialog(album: Album) {
        val ctx = requireContext()
        val input =
            EditText(ctx).apply {
                hint = ctx.getString(R.string.hint_work_collection_name)
                setSingleLine(true)
            }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container =
            FrameLayout(ctx).apply {
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lbl_new_work_collection)
            .setView(container)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isNotEmpty()) {
                    val created = collectionStore.createCollection(name)
                    if (created != null) {
                        collectionStore.toggleAlbum(created.id, album)
                        ctx.showToast(
                            ctx.getString(R.string.fmt_added_to_work_collection, created.name)
                        )
                    }
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    companion object {
        const val TAG = "work_collection_picker"
        private const val ARG_ALBUM_UID = "album_uid"

        fun newInstance(albumUid: Music.UID) =
            WorkCollectionPickerDialogFragment().apply {
                arguments = bundleOf(ARG_ALBUM_UID to albumUid.toString())
            }
    }
}

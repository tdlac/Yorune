/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EditMetadataDialogFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.detail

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
import org.oxycblt.auxio.util.showToast

/** Non-destructive local display-title override editor for works and tracks. */
@AndroidEntryPoint
class EditMetadataDialogFragment : DialogFragment() {
    @Inject lateinit var metadataStore: CustomMetadataStore

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val isAlbum = arguments?.getBoolean(ARG_IS_ALBUM, true) ?: true
        val uid = arguments?.getString(ARG_UID).orEmpty()
        val originalTitle = arguments?.getString(ARG_ORIGINAL_TITLE).orEmpty()
        val existingOverride =
            if (isAlbum) metadataStore.albumTitleOverride(uid)
            else metadataStore.songTitleOverride(uid)

        val input =
            EditText(ctx).apply {
                setText(existingOverride ?: originalTitle)
                hint = originalTitle
                setSingleLine(true)
            }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container =
            FrameLayout(ctx).apply {
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }

        return MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isAlbum) R.string.lbl_edit_work_title else R.string.lbl_edit_song_title)
            .setView(container)
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val text = input.text?.toString()?.trim().orEmpty()
                val value = if (text == originalTitle) null else text.ifEmpty { null }
                if (isAlbum) {
                    metadataStore.setAlbumTitle(uid, value)
                } else {
                    metadataStore.setSongTitle(uid, value)
                }
                ctx.showToast(R.string.msg_metadata_override_saved)
            }
            .setNeutralButton(R.string.lbl_reset) { _, _ ->
                if (isAlbum) {
                    metadataStore.setAlbumTitle(uid, null)
                } else {
                    metadataStore.setSongTitle(uid, null)
                }
                ctx.showToast(R.string.msg_metadata_override_reset)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .create()
    }

    companion object {
        const val TAG = "edit_metadata_dialog"
        private const val ARG_IS_ALBUM = "is_album"
        private const val ARG_UID = "uid"
        private const val ARG_ORIGINAL_TITLE = "original_title"

        fun forAlbum(uid: String, originalTitle: String) =
            EditMetadataDialogFragment().apply {
                arguments =
                    bundleOf(
                        ARG_IS_ALBUM to true,
                        ARG_UID to uid,
                        ARG_ORIGINAL_TITLE to originalTitle,
                    )
            }

        fun forSong(uid: String, originalTitle: String) =
            EditMetadataDialogFragment().apply {
                arguments =
                    bundleOf(
                        ARG_IS_ALBUM to false,
                        ARG_UID to uid,
                        ARG_ORIGINAL_TITLE to originalTitle,
                    )
            }
    }
}

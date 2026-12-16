/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PrivacyDialogs.kt is part of Auxio.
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

package org.oxycblt.auxio.privacy

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.util.showToast

/** Discreet launcher icon picker dialog. */
@AndroidEntryPoint
class AppIconDialogFragment : DialogFragment() {
    @Inject lateinit var privacyStore: PrivacyStore

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val options = AppIconOption.entries
        val labels = options.map { getString(it.labelRes) }.toTypedArray()
        val currentIdx = options.indexOf(privacyStore.appIcon.value).coerceAtLeast(0)
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.set_app_icon)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val selected = options[which]
                if (selected != privacyStore.appIcon.value) {
                    val ok = privacyStore.setAppIcon(selected)
                    requireContext()
                        .showToast(
                            if (ok) R.string.msg_app_icon_changed else R.string.msg_app_icon_failed
                        )
                }
                dialog.dismiss()
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .create()
    }

    companion object {
        const val TAG = "app_icon_dialog"
    }
}

/** Displays manually hidden works and allows restoring them individually or all at once. */
@AndroidEntryPoint
class HiddenWorksDialogFragment : DialogFragment() {
    @Inject lateinit var privacyStore: PrivacyStore
    @Inject lateinit var musicRepository: MusicRepository

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val hiddenIds = privacyStore.hiddenAlbumIds.value.toList()
        if (hiddenIds.isEmpty()) {
            return MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.set_hidden_works)
                .setMessage(R.string.msg_hidden_works_empty)
                .setPositiveButton(R.string.lbl_ok, null)
                .create()
        }
        val library = musicRepository.library
        val albumMap = library?.albums?.associateBy { it.uid.toString() }.orEmpty()
        val labels =
            hiddenIds
                .map { id -> albumMap[id]?.name?.resolve(ctx) ?: id }
                .toTypedArray()

        return MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.set_hidden_works)
            .setItems(labels) { _, which ->
                privacyStore.unhideAlbum(hiddenIds[which])
                ctx.showToast(R.string.msg_work_restored)
            }
            .setNeutralButton(R.string.lbl_restore_all) { _, _ ->
                privacyStore.clearHiddenAlbums()
                ctx.showToast(R.string.msg_work_restored)
            }
            .setNegativeButton(R.string.lbl_close, null)
            .create()
    }

    companion object {
        const val TAG = "hidden_works_dialog"
    }
}

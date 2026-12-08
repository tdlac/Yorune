/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinFetchDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogDoujinFetchBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow
import org.oxycblt.musikr.Album

/**
 * 手机端按 RJ 号补资料的入口：填号 → 抓 DLsite 所需字段 → 直接持久化保存到手机本地索引。
 *
 * 不依赖云盘写权限（移动云盘 / AList 离线或只读均可稳定抓取并持久保留）。
 */
object DoujinFetchDialog {

    fun show(
        host: Fragment,
        loader: DoujinMetaLoader,
        album: Album,
        initialCode: String,
        onFetched: (DoujinMeta) -> Unit,
        onCoverReady: (coverUrl: String) -> Unit = {},
    ) {
        val context = host.context ?: return
        val binding = DialogDoujinFetchBinding.inflate(LayoutInflater.from(context))
        binding.doujinFetchCode.setText(initialCode)
        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.show()
        applyCenteredModalWindow(dialog, binding.root, maxWidthDp = 420, widthFraction = 0.90f)

        binding.doujinFetchClose.setOnClickListener { dialog.dismiss() }
        binding.doujinFetchCancel.setOnClickListener { dialog.dismiss() }
        val start = binding.doujinFetchStart

        start.setOnClickListener {
            val code = binding.doujinFetchCode.text?.toString().orEmpty().trim()
            if (code.isEmpty()) {
                binding.doujinFetchStatus.isVisible = true
                binding.doujinFetchStatus.setText(R.string.msg_doujin_fetch_empty_code)
                return@setOnClickListener
            }

            start.isEnabled = false
            binding.doujinFetchStatus.isVisible = true
            binding.doujinFetchStatus.text = ""
            host.viewLifecycleOwner.lifecycleScope.launch {
                var coverUrl: String? = null
                val meta =
                    loader.writeBack(
                        album = album,
                        code = code,
                        log = { line ->
                            binding.doujinFetchStatus.post { binding.doujinFetchStatus.text = line }
                        },
                        onCoverReady = { url -> coverUrl = url },
                        cloud139WriteTarget = DoujinMetaLoader.Cloud139WriteTarget.LOCAL_ONLY,
                    )
                start.isEnabled = true
                if (meta != null) {
                    dialog.dismiss()
                    onFetched(meta)
                    coverUrl?.let { onCoverReady(it) }
                }
            }
        }
    }
}

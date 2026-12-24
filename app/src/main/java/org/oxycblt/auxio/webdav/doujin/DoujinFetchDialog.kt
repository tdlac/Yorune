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
        val appContext = context.applicationContext
        val binding = DialogDoujinFetchBinding.inflate(LayoutInflater.from(context))
        binding.doujinFetchCode.setText(initialCode)
        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.show()
        applyCenteredModalWindow(dialog, binding.root, maxWidthDp = 420, widthFraction = 0.90f)

        var isFetching = false
        var dismissedToBackground = false

        fun dismissDialog() {
            if (isFetching) {
                dismissedToBackground = true
                android.widget.Toast.makeText(
                        appContext,
                        appContext.getString(R.string.msg_doujin_fetch_background),
                        android.widget.Toast.LENGTH_SHORT,
                    )
                    .show()
            }
            dialog.dismiss()
        }

        binding.doujinFetchClose.setOnClickListener { dismissDialog() }
        binding.doujinFetchCancel.setOnClickListener { dismissDialog() }
        dialog.setOnCancelListener {
            if (isFetching) {
                dismissedToBackground = true
                android.widget.Toast.makeText(
                        appContext,
                        appContext.getString(R.string.msg_doujin_fetch_background),
                        android.widget.Toast.LENGTH_SHORT,
                    )
                    .show()
            }
        }
        val start = binding.doujinFetchStart

        start.setOnClickListener {
            val code = binding.doujinFetchCode.text?.toString().orEmpty().trim()
            if (code.isEmpty()) {
                binding.doujinFetchStatus.isVisible = true
                binding.doujinFetchStatus.setText(R.string.msg_doujin_fetch_empty_code)
                return@setOnClickListener
            }

            isFetching = true
            start.isEnabled = false
            binding.doujinFetchCancel.text = context.getString(R.string.lbl_doujin_fetch_background)
            binding.doujinFetchStatus.isVisible = true
            binding.doujinFetchStatus.text = context.getString(R.string.msg_doujin_fetch_running)
            var lastLogLine: String? = null
            loader.launchBackgroundFetch(
                album = album,
                code = code,
                log = { line ->
                    lastLogLine = line
                    if (!dismissedToBackground) {
                        binding.doujinFetchStatus.post { binding.doujinFetchStatus.text = line }
                    }
                },
                onComplete = { meta, coverUrl ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        isFetching = false
                        if (!dismissedToBackground && dialog.isShowing) {
                            start.isEnabled = true
                            binding.doujinFetchCancel.setText(R.string.lbl_cancel)
                            if (meta != null) {
                                dialog.dismiss()
                            } else {
                                binding.doujinFetchStatus.isVisible = true
                                val reason =
                                    lastLogLine?.takeIf { it.isNotBlank() }
                                        ?: appContext.getString(R.string.err_dlsite_fetch_network)
                                binding.doujinFetchStatus.text = reason
                                android.widget.Toast.makeText(
                                        appContext,
                                        reason,
                                        android.widget.Toast.LENGTH_SHORT,
                                    )
                                    .show()
                            }
                        }
                        if (meta != null) {
                            onFetched(meta)
                            coverUrl?.let { onCoverReady(it) }
                            if (dismissedToBackground) {
                                android.widget.Toast.makeText(
                                        appContext,
                                        appContext.getString(
                                            R.string.msg_doujin_fetch_updated,
                                            meta.title.ifBlank { meta.productId },
                                        ),
                                        android.widget.Toast.LENGTH_SHORT,
                                    )
                                    .show()
                            }
                        } else if (dismissedToBackground) {
                            val reason =
                                lastLogLine?.takeIf { it.isNotBlank() }
                                    ?: appContext.getString(R.string.err_dlsite_fetch_network)
                            android.widget.Toast.makeText(
                                    appContext,
                                    appContext.getString(
                                        R.string.err_doujin_fetch_failed,
                                        code,
                                        reason,
                                    ),
                                    android.widget.Toast.LENGTH_SHORT,
                                )
                                .show()
                        }
                    }
                },
            )
        }
    }
}

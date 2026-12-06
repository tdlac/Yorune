/*
 * Copyright (c) 2026 Auxio Project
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

import android.content.Context
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogDoujinFetchBinding
import org.oxycblt.auxio.webdav.cloud139.Cloud139WebLoginDialog
import org.oxycblt.musikr.Album

/**
 * 手机端按 RJ 号补资料的入口：填号 → 抓 DLsite → 写回云盘 dlsite.json。
 *
 * - 使用 AList / WebDAV 模式时，沿用原有直接 WebDAV PUT 流程，不弹出任何额外选项。
 * - 仅当使用中国移动云盘直连模式且尚未配置同步盘写入凭据时，才在点击开始抓取后弹出写入方式选择
 *   （内置 WebView 登录取 Cookie 回写同步盘 / 手动粘贴 Cookie 回写同步盘 / 仅保存到手机本地）。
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
        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.lbl_doujin_fetch_title)
                .setView(binding.root)
                .setPositiveButton(R.string.lbl_doujin_fetch_start, null)
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)

        fun executeFetch(
            code: String,
            writeTarget: DoujinMetaLoader.Cloud139WriteTarget,
        ) {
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
                            // 抓取在 IO 线程上跑，进度话得回到主线程才能贴到界面上
                            binding.doujinFetchStatus.post { binding.doujinFetchStatus.text = line }
                        },
                        onCoverReady = { url -> coverUrl = url },
                        cloud139WriteTarget = writeTarget,
                    )
                start.isEnabled = true
                if (meta != null) {
                    dialog.dismiss()
                    onFetched(meta)
                    coverUrl?.let { onCoverReady(it) }
                } else if (
                    loader.isCloud139Album(album) &&
                        writeTarget == DoujinMetaLoader.Cloud139WriteTarget.PERSONAL_NEW &&
                        !loader.hasCloud139WriteCredential()
                ) {
                    // 同步盘写入凭据失效被清空时，直接再给出选择弹窗方便用户重新登录或改存本地
                    showCloud139WriteChoiceDialog(
                        context = context,
                        loader = loader,
                        onChosen = { nextTarget -> executeFetch(code, nextTarget) },
                    )
                }
            }
        }

        start.setOnClickListener {
            val code = binding.doujinFetchCode.text?.toString().orEmpty().trim()
            if (code.isEmpty()) {
                binding.doujinFetchStatus.isVisible = true
                binding.doujinFetchStatus.text = "先填一个作品号"
                return@setOnClickListener
            }

            // 仅在移动云盘直连模式且还没有同步盘写入凭据时，才弹出选择；AList/WebDAV 模式完全无感
            if (loader.isCloud139Album(album) && !loader.hasCloud139WriteCredential()) {
                showCloud139WriteChoiceDialog(
                    context = context,
                    loader = loader,
                    onChosen = { chosenTarget -> executeFetch(code, chosenTarget) },
                )
            } else {
                executeFetch(code, DoujinMetaLoader.Cloud139WriteTarget.PERSONAL_NEW)
            }
        }
    }

    private fun showCloud139WriteChoiceDialog(
        context: Context,
        loader: DoujinMetaLoader,
        onChosen: (DoujinMetaLoader.Cloud139WriteTarget) -> Unit,
    ) {
        val options =
            arrayOf(
                "内置浏览器登录移动云盘并回写同步盘（推荐）",
                "手动粘贴 Cookie 并回写同步盘",
                "仅保存到手机本地（不回写云盘）",
            )
        MaterialAlertDialogBuilder(context)
            .setTitle("选择 dlsite.json 写入方式")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        Cloud139WebLoginDialog.show(
                            context = context,
                            onTokenCaptured = { token ->
                                loader.saveCloud139WriteCredential(token)
                                onChosen(DoujinMetaLoader.Cloud139WriteTarget.PERSONAL_NEW)
                            },
                        )
                    }
                    1 -> {
                        Cloud139WebLoginDialog.showManualPasteDialog(
                            context = context,
                            onTokenCaptured = { token ->
                                loader.saveCloud139WriteCredential(token)
                                onChosen(DoujinMetaLoader.Cloud139WriteTarget.PERSONAL_NEW)
                            },
                        )
                    }
                    2 -> {
                        onChosen(DoujinMetaLoader.Cloud139WriteTarget.LOCAL_ONLY)
                    }
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DownloadManageFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDownloadManageBinding
import org.oxycblt.auxio.databinding.ItemDownloadManageBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.applySafeReadingInsets
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.musikr.Album

/**
 * The central offline-download page: every album that is on-device or in-flight, with a per-row
 * cancel/delete action. Before this page existed a download was only visible on its own album, so
 * there was no way to see or reclaim the whole set at once.
 */
@AndroidEntryPoint
class DownloadManageFragment : ViewBindingFragment<FragmentDownloadManageBinding>() {
    private val model: DownloadManageViewModel by viewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    @Inject lateinit var webDavDownload: WebDavDownload

    private lateinit var adapter: ManageAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDownloadManageBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentDownloadManageBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.downloadManageToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.downloadManageToolbar.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemBarInsetsCompat
            v.setPadding(bars.left, v.paddingTop, bars.right, v.paddingBottom)
            insets
        }
        binding.downloadManageList.setOnApplyWindowInsetsListener { v, insets ->
            v.applySafeReadingInsets(insets, includeBottom = true)
            insets
        }
        adapter = ManageAdapter(::onRowAction, ::openAlbum)
        binding.downloadManageList.layoutManager = LinearLayoutManager(requireContext())
        binding.downloadManageList.adapter = adapter

        collectImmediately(model.rows, ::updateRows)
        collectImmediately(model.loading, ::updateLoading)
    }

    private fun updateLoading(loading: Boolean) {
        val binding = requireBinding()
        binding.downloadManageLoading.isVisible = loading && adapter.currentList.isEmpty()
    }

    private fun updateRows(rows: List<DownloadManageViewModel.Row>) {
        val binding = requireBinding()
        adapter.submitList(rows)
        binding.downloadManageEmpty.isVisible = rows.isEmpty()
        binding.downloadManageLoading.isVisible = false
        val bytes =
            rows.sumOf { row ->
                when (val state = row.state) {
                    is AlbumDownloadState.Downloaded -> state.bytes
                    is AlbumDownloadState.Downloading -> state.bytesDownloaded
                    else -> 0L
                }
            }
        binding.downloadManageSummary.text =
            getString(
                R.string.fmt_download_manage_summary,
                rows.size,
                Formatter.formatFileSize(requireContext(), bytes),
            )
    }

    private fun onRowAction(row: DownloadManageViewModel.Row) {
        when (row.state) {
            is AlbumDownloadState.Downloading -> cancel(row.album, deleted = false)
            is AlbumDownloadState.Downloaded -> confirmDelete(row.album)
            else -> Unit
        }
    }

    /**
     * The album page lives in the inner nav graph hosted by the main screen, which this settings
     * stack sits on top of. Hand the request to the shared [DetailViewModel] and pop back so the
     * inner page handles it, instead of trying to reach across the two nav graphs.
     */
    private fun openAlbum(album: Album) {
        detailModel.showAlbum(album)
        findNavController().popBackStack(R.id.main_fragment, false)
    }

    private fun confirmDelete(album: Album) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.msg_delete_offline_confirm)
            .setPositiveButton(R.string.lbl_delete_offline) { _, _ ->
                cancel(album, deleted = true)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun cancel(album: Album, deleted: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val done = runCatching { webDavDownload.cancel(album) }.getOrDefault(false)
            requireContext()
                .showToast(
                    when {
                        !done -> R.string.msg_delete_offline_failed
                        deleted -> R.string.lng_download_removed
                        else -> R.string.lng_download_cancelled
                    }
                )
        }
    }

    private class ManageAdapter(
        private val onAction: (DownloadManageViewModel.Row) -> Unit,
        private val onOpen: (Album) -> Unit,
    ) : ListAdapter<DownloadManageViewModel.Row, ManageAdapter.Holder>(DIFF) {

        class Holder(val binding: ItemDownloadManageBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(
                ItemDownloadManageBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                )
            )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val context = holder.binding.root.context
            val album = row.album
            holder.binding.downloadManageCover.bind(album)
            holder.binding.downloadManageName.text = album.name.resolve(context)
            holder.binding.downloadManageState.text =
                album.artists.resolveNames(context) + " · " + stateText(context, row.state)
            val action = holder.binding.downloadManageAction
            when (row.state) {
                is AlbumDownloadState.Downloading -> {
                    action.setIconResource(R.drawable.ic_close_24)
                    action.contentDescription = context.getString(R.string.lbl_cancel)
                }
                else -> {
                    action.setIconResource(R.drawable.ic_delete_24)
                    action.contentDescription = context.getString(R.string.lbl_delete_offline)
                }
            }
            action.setOnClickListener { onAction(row) }
            holder.binding.root.setOnClickListener { onOpen(album) }
        }

        private fun stateText(context: android.content.Context, state: AlbumDownloadState): String =
            when (state) {
                is AlbumDownloadState.Downloaded ->
                    context.getString(
                        R.string.fmt_downloaded_album,
                        Formatter.formatFileSize(context, state.bytes),
                    )
                is AlbumDownloadState.Downloading ->
                    when {
                        state.failed -> context.getString(R.string.lbl_download_interrupted)
                        state.paused -> context.getString(R.string.lbl_download_waiting_wifi)
                        state.totalKnown && state.totalBytes > 0 ->
                            context.getString(
                                R.string.fmt_download_album_progress,
                                ((state.bytesDownloaded * 100) / state.totalBytes)
                                    .toInt()
                                    .coerceIn(0, 100),
                                Formatter.formatFileSize(context, state.bytesDownloaded),
                                Formatter.formatFileSize(context, state.totalBytes),
                                Formatter.formatFileSize(context, state.bytesPerSecond),
                            )
                        else ->
                            context.getString(
                                R.string.fmt_download_album_partial,
                                state.completed,
                                state.total,
                                Formatter.formatFileSize(context, state.bytesDownloaded),
                                Formatter.formatFileSize(context, state.bytesPerSecond),
                            )
                    }
                else -> ""
            }

        companion object {
            private val DIFF =
                object : DiffUtil.ItemCallback<DownloadManageViewModel.Row>() {
                    override fun areItemsTheSame(
                        oldItem: DownloadManageViewModel.Row,
                        newItem: DownloadManageViewModel.Row,
                    ) = oldItem.album.uid == newItem.album.uid

                    override fun areContentsTheSame(
                        oldItem: DownloadManageViewModel.Row,
                        newItem: DownloadManageViewModel.Row,
                    ) = oldItem == newItem
                }
        }
    }
}

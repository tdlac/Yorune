/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ExtraMediaBottomSheet.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.extra

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogExtraMediaSheetBinding
import org.oxycblt.auxio.databinding.ItemExtraMediaBinding
import org.oxycblt.auxio.databinding.ItemExtraMediaHeaderBinding
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.getPlural
import timber.log.Timber as L

@AndroidEntryPoint
class ExtraMediaBottomSheet : ViewBindingBottomSheetDialogFragment<DialogExtraMediaSheetBinding>() {

    private var albumName: String = ""
    private var albumUid: String? = null
    private var allItems: List<ExtraMediaItem> = emptyList()
    private var currentFilter: ExtraMediaItem.Category? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
                albumName = arguments?.getString(ARG_ALBUM_NAME) ?: ""
                albumUid = arguments?.getString(ARG_ALBUM_UID)
                currentFilter =
                    arguments?.getString(ARG_CATEGORY)?.let { name ->
                        ExtraMediaItem.Category.entries.firstOrNull { it.name == name }
                    }
                // 优先使用静态传递的数据，彻底避免 Bundle 反序列化或 Binder 溢出崩溃
                allItems = if (currentItems.isNotEmpty()) currentItems else emptyList()
            }
            .onFailure { e ->
                L.e("ExtraMediaBottomSheet.onCreate failed to initialize", e)
                allItems = emptyList()
            }
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogExtraMediaSheetBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogExtraMediaSheetBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val b = binding
        runCatching {
                b.extraSheetTitle.text =
                    if (albumName.isNotBlank()) albumName
                    else getString(R.string.lbl_extra_media_title)

                b.extraSheetClose.setOnClickListener { dismiss() }

                // 先按入口带来的分类选中筛选 Chip，再挂监听，避免回填时重复刷新列表
                val chipId =
                    when (currentFilter) {
                        ExtraMediaItem.Category.DOCS -> R.id.chip_docs
                        ExtraMediaItem.Category.IMAGES -> R.id.chip_images
                        ExtraMediaItem.Category.VIDEOS -> R.id.chip_videos
                        null -> R.id.chip_all
                    }
                b.extraChipGroup.check(chipId)
                b.extraChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
                    currentFilter =
                        when {
                            checkedIds.contains(R.id.chip_docs) -> ExtraMediaItem.Category.DOCS
                            checkedIds.contains(R.id.chip_images) -> ExtraMediaItem.Category.IMAGES
                            checkedIds.contains(R.id.chip_videos) -> ExtraMediaItem.Category.VIDEOS
                            else -> null
                        }
                    updateList()
                }

                b.extraRecycler.layoutManager = LinearLayoutManager(requireContext())
                updateList()
            }
            .onFailure { e -> L.e("ExtraMediaBottomSheet.onViewCreated failed", e) }
    }

    private fun updateList() {
        val b = binding ?: return
        runCatching {
                val filter = currentFilter
                val filtered =
                    if (filter == null) allItems else allItems.filter { it.category == filter }
                b.extraSheetCount.text =
                    requireContext().getPlural(R.plurals.fmt_extra_count, filtered.size)

                if (filtered.isEmpty()) {
                    b.extraRecycler.visibility = View.GONE
                    b.extraEmpty.visibility = View.VISIBLE
                } else {
                    b.extraRecycler.visibility = View.VISIBLE
                    b.extraEmpty.visibility = View.GONE
                    b.extraRecycler.adapter =
                        ExtraMediaAdapter(rowsFor(filtered)) { item -> onItemClicked(item) }
                }
            }
            .onFailure { e -> L.e("ExtraMediaBottomSheet.updateList failed", e) }
    }

    /** 特典散在多个子文件夹里时按文件夹插一行小标题；都在同一处就不加 */
    private fun rowsFor(items: List<ExtraMediaItem>): List<Row> {
        val groups = extraMediaFolderGroups(items)
        return if (groups.size <= 1) {
            items.map { Row.File(it) }
        } else {
            groups.flatMap { (dir, group) ->
                val name = dir.ifBlank { getString(R.string.lbl_extra_media_root) }
                listOf(Row.Header(name, group.size)) + group.map { Row.File(it) }
            }
        }
    }

    private fun onItemClicked(item: ExtraMediaItem) {
        runCatching {
                if (!isAdded || isStateSaved) return
                val parentFm = parentFragmentManager
                when (item.type) {
                    ExtraMediaItem.MediaType.TXT -> {
                        TextReaderDialogFragment.newInstance(item)
                            .show(parentFm, TextReaderDialogFragment.TAG)
                    }
                    ExtraMediaItem.MediaType.IMAGE -> {
                        val imageItems =
                            allItems.filter { it.type == ExtraMediaItem.MediaType.IMAGE }
                        val initialPos = imageItems.indexOf(item).coerceAtLeast(0)
                        ImageViewerDialogFragment.newInstance(
                                ArrayList(imageItems),
                                initialPos,
                                albumUid,
                            )
                            .show(parentFm, ImageViewerDialogFragment.TAG)
                    }
                    ExtraMediaItem.MediaType.PDF -> {
                        PdfViewerDialogFragment.newInstance(item)
                            .show(parentFm, PdfViewerDialogFragment.TAG)
                    }
                    ExtraMediaItem.MediaType.VIDEO -> {
                        val videoItems =
                            extraMediaFolderGroups(
                                    allItems.filter { it.type == ExtraMediaItem.MediaType.VIDEO }
                                )
                                .flatMap { it.second }
                        val initialPos = videoItems.indexOf(item).coerceAtLeast(0)
                        VideoPlayerDialogFragment.newInstance(ArrayList(videoItems), initialPos)
                            .show(parentFm, VideoPlayerDialogFragment.TAG)
                    }
                }
            }
            .onFailure { e -> L.e("ExtraMediaBottomSheet.onItemClicked failed", e) }
    }

    override fun onDestroyBinding(binding: DialogExtraMediaSheetBinding) {
        binding.extraRecycler.adapter = null
        super.onDestroyBinding(binding)
    }

    private sealed class Row {
        data class Header(val name: String, val count: Int) : Row()

        data class File(val item: ExtraMediaItem) : Row()
    }

    private class ExtraMediaAdapter(
        private val rows: List<Row>,
        private val onItemClick: (ExtraMediaItem) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        class ViewHolder(val binding: ItemExtraMediaBinding) : RecyclerView.ViewHolder(binding.root)

        class HeaderViewHolder(val binding: ItemExtraMediaHeaderBinding) :
            RecyclerView.ViewHolder(binding.root)

        override fun getItemViewType(position: Int) =
            when (rows[position]) {
                is Row.Header -> TYPE_HEADER
                is Row.File -> TYPE_FILE
            }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderViewHolder(ItemExtraMediaHeaderBinding.inflate(inflater, parent, false))
            } else {
                ViewHolder(ItemExtraMediaBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            runCatching {
                    val context = holder.itemView.context
                    when (val row = rows[position]) {
                        is Row.Header -> {
                            val binding = (holder as HeaderViewHolder).binding
                            binding.extraHeaderName.text = row.name
                            binding.extraHeaderCount.text =
                                context.getPlural(R.plurals.fmt_extra_count, row.count)
                        }
                        is Row.File -> {
                            val item = row.item
                            val binding = (holder as ViewHolder).binding
                            binding.extraName.text = item.name

                            val typeStr = context.getString(item.type.labelRes)
                            val sizeStr = item.formattedSize()
                            binding.extraSubhead.text =
                                if (sizeStr.isNotEmpty()) "$typeStr · $sizeStr" else typeStr
                            bindExtraTypeIcon(binding.extraIconCard, binding.extraIcon, item.type)

                            binding.root.setOnClickListener { onItemClick(item) }
                        }
                    }
                }
                .onFailure { e ->
                    L.e("ExtraMediaAdapter.onBindViewHolder failed at pos $position", e)
                }
        }

        override fun getItemCount() = rows.size

        private companion object {
            const val TYPE_HEADER = 0
            const val TYPE_FILE = 1
        }
    }

    companion object {
        const val TAG = "ExtraMediaBottomSheet"
        private const val ARG_ALBUM_NAME = "arg_album_name"
        private const val ARG_CATEGORY = "arg_category"
        private const val ARG_ALBUM_UID = "arg_album_uid"

        // 临时静态单例存储，避免通过 Bundle 传递复杂 Parcelable 集合触发系统反序列化或 Binder 溢出崩溃
        @Volatile var currentItems: List<ExtraMediaItem> = emptyList()

        fun newInstance(
            albumName: String,
            items: List<ExtraMediaItem>,
            category: ExtraMediaItem.Category? = null,
            albumUid: String? = null,
        ): ExtraMediaBottomSheet {
            currentItems = items
            return ExtraMediaBottomSheet().apply {
                arguments =
                    Bundle().apply {
                        putString(ARG_ALBUM_NAME, albumName)
                        putString(ARG_CATEGORY, category?.name)
                        putString(ARG_ALBUM_UID, albumUid)
                    }
            }
        }
    }
}

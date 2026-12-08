/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * GroupedAlbumAdapter.kt is part of Auxio.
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

package org.oxycblt.auxio.list.recycler

import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemAlbumGridBinding
import org.oxycblt.auxio.databinding.ItemAlbumGroupHeaderBinding
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumListEntry
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.FlexibleListAdapter
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.uncategorizedLabelRes
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.inflater
import org.oxycblt.musikr.Album

/**
 * RecyclerView adapter for the main Albums tab supporting both flat and collapsible grouped views,
 * including multi-attribution CV entries where the same [Album] appears under multiple groups.
 */
internal class GroupedAlbumAdapter(
    private val listener: SelectableListListener<Album>,
    private val onToggleGroup: (String) -> Unit,
    private var spanCount: Int = 1,
    private val sortMode: () -> Sort.Mode? = { Sort.Mode.ByName },
    private val ratingProvider: (Album) -> Float = { 0f },
    private val viewConfigProvider: () -> AlbumViewConfig? = { null },
    private val snapshotProvider: () -> AlbumCardSnapshot? = { null },
) : FlexibleListAdapter<AlbumListEntry, RecyclerView.ViewHolder>(DIFF_CALLBACK) {
    private var selectedAlbums: Set<Album> = emptySet()
    private var playingAlbum: Album? = null
    private var isPlaying: Boolean = false

    fun setSpanCount(newSpanCount: Int) {
        if (spanCount != newSpanCount) {
            spanCount = newSpanCount
            notifyItemRangeChanged(0, itemCount)
        }
    }

    fun onViewConfigChanged() {
        notifyItemRangeChanged(0, itemCount)
    }

    fun occupiesOneColumn(position: Int): Boolean =
        position in currentList.indices && currentList[position] is AlbumListEntry.AlbumItem

    fun setSelected(items: Set<Album>) {
        val oldSelected = selectedAlbums
        val newSelected = items.toSet()
        if (newSelected == oldSelected) {
            return
        }
        selectedAlbums = newSelected
        for (i in currentList.indices) {
            val album = (currentList[i] as? AlbumListEntry.AlbumItem)?.album ?: continue
            if ((album in oldSelected) xor (album in newSelected)) {
                notifyItemChanged(i, PAYLOAD_INDICATOR_CHANGED)
            }
        }
    }

    fun setPlaying(album: Album?, isPlaying: Boolean) {
        val oldAlbum = playingAlbum
        val oldPlaying = this.isPlaying
        if (oldAlbum == album && oldPlaying == isPlaying) {
            return
        }
        playingAlbum = album
        this.isPlaying = isPlaying
        for (i in currentList.indices) {
            val itemAlbum = (currentList[i] as? AlbumListEntry.AlbumItem)?.album ?: continue
            if (itemAlbum == oldAlbum || itemAlbum == album) {
                notifyItemChanged(i, PAYLOAD_INDICATOR_CHANGED)
            }
        }
    }

    override fun getItemViewType(position: Int): Int =
        when (getItem(position)) {
            is AlbumListEntry.GroupHeader -> VIEW_TYPE_GROUP_HEADER
            is AlbumListEntry.AlbumItem -> if (spanCount == 1) VIEW_TYPE_LIST else VIEW_TYPE_GRID
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            VIEW_TYPE_GROUP_HEADER -> AlbumGroupHeaderViewHolder.from(parent)
            VIEW_TYPE_GRID -> AlbumGridViewHolder.from(parent)
            else -> AlbumViewHolder.from(parent)
        }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: List<Any>,
    ) {
        if (holder is SelectionIndicatorAdapter.ViewHolder) {
            val album = (getItem(position) as? AlbumListEntry.AlbumItem)?.album
            if (album != null) {
                holder.updatePlayingIndicator(album == playingAlbum, isPlaying)
                holder.updateSelectionIndicator(album in selectedAlbums)
            }
        }
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = getItem(position)) {
            is AlbumListEntry.GroupHeader ->
                (holder as AlbumGroupHeaderViewHolder).bind(entry, onToggleGroup)
            is AlbumListEntry.AlbumItem -> {
                val album = entry.album
                when (holder) {
                    is AlbumGridViewHolder ->
                        holder.bind(
                            album,
                            listener,
                            spanCount,
                            ratingProvider(album),
                            sortMode(),
                            viewConfigProvider(),
                            snapshotProvider(),
                        )
                    is AlbumViewHolder ->
                        holder.bind(
                            album,
                            listener,
                            sortMode(),
                            viewConfigProvider(),
                            snapshotProvider(),
                        )
                }
            }
        }
    }

    private class AlbumGroupHeaderViewHolder
    private constructor(private val binding: ItemAlbumGroupHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(header: AlbumListEntry.GroupHeader, onToggleGroup: (String) -> Unit) {
            val context = binding.context
            binding.groupTitle.text =
                if (header.isUncategorized) {
                    context.getString(header.groupBy.uncategorizedLabelRes)
                } else {
                    header.title
                }
            binding.groupCount.text = context.getPlural(R.plurals.fmt_album_count, header.count)
            binding.groupChevron.rotation = if (header.collapsed) -90f else 0f
            binding.root.contentDescription =
                context.getString(
                    if (header.collapsed) R.string.desc_expand_group else R.string.desc_collapse_group,
                    binding.groupTitle.text,
                )
            binding.root.setOnClickListener { onToggleGroup(header.groupKey) }
        }

        companion object {
            fun from(parent: ViewGroup) =
                AlbumGroupHeaderViewHolder(
                    ItemAlbumGroupHeaderBinding.inflate(parent.context.inflater, parent, false)
                )
        }
    }

    private class AlbumGridViewHolder
    private constructor(private val binding: ItemAlbumGridBinding) :
        SelectionIndicatorAdapter.ViewHolder(binding.root) {

        fun bind(
            album: Album,
            listener: SelectableListListener<Album>,
            spanCount: Int,
            rating: Float,
            sortMode: Sort.Mode?,
            viewConfig: AlbumViewConfig?,
            snapshot: AlbumCardSnapshot?,
        ) {
            listener.bind(album, this, binding.root)
            binding.root.setOnLongClickListener {
                listener.onSelect(album)
                true
            }
            AlbumGridCard.bind(
                binding,
                album,
                spanCount,
                rating,
                sortMode,
                viewConfig,
                snapshot,
            )
        }

        override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
            binding.root.isSelected = isActive
            binding.albumCover.setPlaying(isPlaying)
        }

        override fun updateSelectionIndicator(isSelected: Boolean) {
            binding.root.isActivated = isSelected
        }

        companion object {
            fun from(parent: ViewGroup) =
                AlbumGridViewHolder(
                    ItemAlbumGridBinding.inflate(parent.context.inflater, parent, false)
                )
        }
    }

    private companion object {
        const val VIEW_TYPE_GROUP_HEADER = 0
        const val VIEW_TYPE_LIST = 1
        const val VIEW_TYPE_GRID = 2
        val PAYLOAD_INDICATOR_CHANGED = Any()

        val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<AlbumListEntry>() {
                override fun areItemsTheSame(
                    oldItem: AlbumListEntry,
                    newItem: AlbumListEntry,
                ): Boolean =
                    when {
                        oldItem is AlbumListEntry.GroupHeader &&
                            newItem is AlbumListEntry.GroupHeader ->
                            oldItem.groupBy == newItem.groupBy &&
                                oldItem.groupKey == newItem.groupKey
                        oldItem is AlbumListEntry.AlbumItem &&
                            newItem is AlbumListEntry.AlbumItem ->
                            oldItem.groupKey == newItem.groupKey &&
                                oldItem.album.uid == newItem.album.uid
                        else -> false
                    }

                override fun areContentsTheSame(
                    oldItem: AlbumListEntry,
                    newItem: AlbumListEntry,
                ): Boolean =
                    when {
                        oldItem is AlbumListEntry.GroupHeader &&
                            newItem is AlbumListEntry.GroupHeader -> oldItem == newItem
                        oldItem is AlbumListEntry.AlbumItem &&
                            newItem is AlbumListEntry.AlbumItem ->
                            oldItem.groupKey == newItem.groupKey &&
                                oldItem.groupLabel == newItem.groupLabel &&
                                AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(
                                    oldItem.album,
                                    newItem.album,
                                )
                        else -> false
                    }
            }
    }
}

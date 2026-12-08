/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumAdapter.kt is part of Auxio.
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
import org.oxycblt.auxio.databinding.ItemAlbumGridBinding
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.util.inflater
import org.oxycblt.musikr.Album

internal class AlbumAdapter(
    private val listener: SelectableListListener<Album>,
    private var spanCount: Int = 1,
    private val sortMode: () -> Sort.Mode? = { Sort.Mode.ByName },
    private val ratingProvider: (Album) -> Float = { 0f },
    private val viewConfigProvider: () -> AlbumViewConfig? = { null },
    private val snapshotProvider: () -> AlbumCardSnapshot? = { null },
) :
    SelectionIndicatorAdapter<Album, SelectionIndicatorAdapter.ViewHolder>(
        AlbumViewHolder.DIFF_CALLBACK
    ) {

    fun setSpanCount(newSpanCount: Int) {
        if (spanCount != newSpanCount) {
            spanCount = newSpanCount
            notifyItemRangeChanged(0, itemCount)
        }
    }

    fun onViewConfigChanged() {
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemViewType(position: Int): Int =
        if (spanCount == 1) VIEW_TYPE_LIST else VIEW_TYPE_GRID

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): SelectionIndicatorAdapter.ViewHolder =
        if (viewType == VIEW_TYPE_GRID) {
            AlbumGridViewHolder.from(parent)
        } else {
            AlbumViewHolder.from(parent)
        }

    override fun onBindViewHolder(holder: SelectionIndicatorAdapter.ViewHolder, position: Int) {
        val album = getItem(position)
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
                holder.bind(album, listener, sortMode(), viewConfigProvider(), snapshotProvider())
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
        const val VIEW_TYPE_LIST = 1
        const val VIEW_TYPE_GRID = 2
    }
}

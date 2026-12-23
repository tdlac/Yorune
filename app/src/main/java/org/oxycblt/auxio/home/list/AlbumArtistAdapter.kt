/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * AlbumArtistAdapter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.list

import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemArtistGridBinding
import org.oxycblt.auxio.databinding.ItemParentBinding
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.recycler.ParentCard
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.inflater
import org.oxycblt.musikr.Artist

class AlbumArtistAdapter(
    private var spanCount: Int = 2,
    /** Read at bind time: a sort change redraws the rows, and the subtitle must follow. */
    private val sortMode: () -> Sort.Mode = { Sort.Mode.ByName },
    private val viewConfigProvider: () -> ParentViewConfig? = { null },
    private val snapshotProvider: () -> ParentMetaSnapshot? = { null },
    private val onClick: (Artist) -> Unit,
) : ListAdapter<Artist, RecyclerView.ViewHolder>(DIFF_CALLBACK) {

    fun setSpanCount(newSpanCount: Int) {
        if (spanCount != newSpanCount) {
            spanCount = newSpanCount
            notifyItemRangeChanged(0, itemCount)
        }
    }

    fun onViewConfigChanged() {
        notifyItemRangeChanged(0, itemCount)
    }

    fun onMetaSnapshotChanged() {
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemViewType(position: Int): Int {
        return if (spanCount == 1) VIEW_TYPE_LIST else VIEW_TYPE_GRID
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_GRID) {
            GridViewHolder.from(parent, onClick)
        } else {
            ListViewHolder.from(parent, onClick)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val artist = getItem(position)
        val viewConfig = viewConfigProvider()
        val snapshot = snapshotProvider()
        if (holder is GridViewHolder) {
            holder.bind(artist, spanCount, sortMode(), viewConfig, snapshot)
        } else if (holder is ListViewHolder) {
            holder.bind(artist, sortMode(), viewConfig, snapshot)
        }
    }

    class GridViewHolder
    private constructor(
        private val binding: ItemArtistGridBinding,
        private val onClick: (Artist) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.attachPressScale(0.97f)
            binding.artistImage.setOnArtworkBoundsChanged { bounds, viewW, viewH ->
                val bottomInset = -(viewH - bounds.bottom).coerceAtLeast(0f)
                binding.artistBadgePrimary.translationX = bounds.left
                binding.artistBadgePrimary.translationY = bottomInset
                binding.artistBadgeSecondary.translationX = -(viewW - bounds.right).coerceAtLeast(0f)
                binding.artistBadgeSecondary.translationY = bottomInset
            }
        }

        private val defaultPaddingStart = binding.root.paddingStart
        private val defaultPaddingTop = binding.root.paddingTop
        private val defaultPaddingEnd = binding.root.paddingEnd
        private val defaultPaddingBottom = binding.root.paddingBottom
        private val defaultNameTextSize = binding.artistName.textSize
        private val defaultInfoTextSize = binding.artistDuration.textSize

        fun bind(
            artist: Artist,
            spanCount: Int,
            sortMode: Sort.Mode?,
            viewConfig: ParentViewConfig?,
            snapshot: ParentMetaSnapshot?,
        ) {
            val context = binding.root.context
            binding.artistName.text = artist.name.resolve(context)
            binding.artistImage.bind(artist, group = true)
            binding.root.setOnClickListener { onClick(artist) }

            if (viewConfig != null && snapshot != null) {
                ParentCard.bindGrid(
                    binding.root,
                    binding.artistName,
                    binding.artistDuration,
                    binding.artistBadgePrimary,
                    binding.artistBadgeSecondary,
                    artist,
                    MusicType.ALBUM_ARTISTS,
                    viewConfig,
                    snapshot,
                    sortMode,
                    spanCount,
                )
                return
            }

            binding.root.setPadding(
                defaultPaddingStart,
                defaultPaddingTop,
                defaultPaddingEnd,
                defaultPaddingBottom,
            )
            binding.artistName.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultNameTextSize,
            )
            binding.artistDuration.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultInfoTextSize,
            )
            binding.artistDuration.maxLines = 2
            binding.artistBadgePrimary.isVisible = false
            binding.artistBadgeSecondary.isVisible = false
            val albumCount = artist.explicitAlbums.size
            val songCount = artist.songs.size
            val durationMs = artist.durationMs ?: 0L
            val infoStr =
                when {
                    albumCount > 0 && songCount > 0 -> {
                        context.getString(
                            R.string.fmt_two,
                            context.getPlural(R.plurals.fmt_album_count, albumCount),
                            context.getPlural(R.plurals.fmt_song_count, songCount),
                        )
                    }
                    albumCount > 0 -> context.getPlural(R.plurals.fmt_album_count, albumCount)
                    songCount > 0 && durationMs > 0L -> {
                        context.getString(
                            R.string.fmt_two,
                            context.getPlural(R.plurals.fmt_song_count, songCount),
                            formatArtistDuration(durationMs),
                        )
                    }
                    songCount > 0 -> context.getPlural(R.plurals.fmt_song_count, songCount)
                    durationMs > 0L -> formatArtistDuration(durationMs)
                    else -> ""
                }
            binding.artistDuration.text = SortBasis.artistLine(context, artist, sortMode, infoStr)
            binding.artistDuration.isVisible = binding.artistDuration.text.isNotBlank()
        }

        companion object {
            fun from(parent: ViewGroup, onClick: (Artist) -> Unit) =
                GridViewHolder(
                    ItemArtistGridBinding.inflate(parent.context.inflater, parent, false),
                    onClick,
                )
        }
    }

    class ListViewHolder
    private constructor(
        private val binding: ItemParentBinding,
        private val onClick: (Artist) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val defaultPadding = binding.root.paddingTop
        private val defaultNameTextSize = binding.parentName.textSize
        private val defaultInfoTextSize = binding.parentInfo.textSize

        fun bind(
            artist: Artist,
            sortMode: Sort.Mode?,
            viewConfig: ParentViewConfig?,
            snapshot: ParentMetaSnapshot?,
        ) {
            val context = binding.root.context
            binding.parentImage.bind(artist, group = true)
            binding.parentName.text = artist.name.resolve(context)
            binding.parentMenu.isVisible = false
            binding.root.setOnClickListener { onClick(artist) }

            if (viewConfig != null && snapshot != null) {
                ParentCard.bindList(
                    binding,
                    artist,
                    MusicType.ALBUM_ARTISTS,
                    viewConfig,
                    snapshot,
                    sortMode,
                    defaultNameTextSize,
                    defaultInfoTextSize,
                )
                return
            }

            binding.root.setPadding(
                binding.root.paddingLeft,
                defaultPadding,
                binding.root.paddingRight,
                defaultPadding,
            )
            binding.parentName.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultNameTextSize,
            )
            binding.parentInfo.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultInfoTextSize,
            )
            binding.parentInfo.maxLines = 2
            binding.parentInfo.ellipsize = null
            val albumCount = artist.explicitAlbums.size
            binding.parentInfo.text =
                SortBasis.artistLine(
                    context,
                    artist,
                    sortMode,
                    context.getPlural(R.plurals.fmt_album_count, albumCount),
                )
            binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
        }

        companion object {
            fun from(parent: ViewGroup, onClick: (Artist) -> Unit) =
                ListViewHolder(
                    ItemParentBinding.inflate(parent.context.inflater, parent, false),
                    onClick,
                )
        }
    }

    companion object {
        private const val VIEW_TYPE_LIST = 0
        private const val VIEW_TYPE_GRID = 1

        private val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<Artist>() {
                override fun areItemsTheSame(oldItem: Artist, newItem: Artist) =
                    oldItem.uid == newItem.uid

                override fun areContentsTheSame(oldItem: Artist, newItem: Artist) =
                    oldItem == newItem
            }
    }
}

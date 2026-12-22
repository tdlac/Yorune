/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleGridAdapter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.modules

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.databinding.ItemAlbumGridBinding
import org.oxycblt.auxio.list.recycler.AlbumGridCard
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.musikr.Album

/**
 * Grid variant of the module album list, using the same card as the album grid so the two pages
 * stay visually identical. The rating comes from the module's snapshot, not a bind-time peek.
 */
class HomeModuleGridAdapter(
    private var ratings: Map<String, Float>,
    private val spanCount: Int,
    private val interactive: Boolean,
    private val onClick: (Album) -> Unit,
) : ListAdapter<Album, HomeModuleGridAdapter.ViewHolder>(DIFF) {

    fun updateRatings(newRatings: Map<String, Float>) {
        if (ratings != newRatings) {
            ratings = newRatings
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            ItemAlbumGridBinding.inflate(LayoutInflater.from(parent.context), parent, false),
            spanCount,
            interactive,
            onClick,
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position), ratings)

    class ViewHolder(
        private val binding: ItemAlbumGridBinding,
        private val spanCount: Int,
        private val interactive: Boolean,
        private val onClick: (Album) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(album: Album, ratings: Map<String, Float>) {
            AlbumGridCard.bind(binding, album, spanCount, ratings[ReviewKeys.album(album)] ?: 0f)
            binding.root.isEnabled = interactive
            binding.root.setOnClickListener(
                if (interactive) {
                    { onClick(album) }
                } else null
            )
        }
    }

    companion object {
        private val DIFF =
            object : DiffUtil.ItemCallback<Album>() {
                override fun areItemsTheSame(oldItem: Album, newItem: Album) =
                    oldItem.uid == newItem.uid

                override fun areContentsTheSame(oldItem: Album, newItem: Album) = oldItem == newItem
            }
    }
}

/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * DiscoverAlbumCardAdapter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.discover

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.databinding.ItemDiscoverAlbumCardBinding
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.review.ratingBadgeText
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album

class DiscoverAlbumCardAdapter(
    private val reviewStore: ReviewStore,
    /**
     * What the second text line shows. A page already titled by its circle should show the CVs
     * instead of repeating that circle on every card.
     */
    private val secondaryLine: SecondaryLine = SecondaryLine.CIRCLE,
    /** Optional rating snapshot. When present it wins over the bind-time store peek. */
    private var ratings: Map<String, Float> = emptyMap(),
    /** Preview and other read-only surfaces pass false. */
    private val interactive: Boolean = true,
    private val onClick: (Album) -> Unit,
) : ListAdapter<Album, DiscoverAlbumCardAdapter.ViewHolder>(DIFF_CALLBACK) {

    fun updateRatings(newRatings: Map<String, Float>) {
        if (ratings != newRatings) {
            ratings = newRatings
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            }
        }
    }

    enum class SecondaryLine {
        CIRCLE,
        CV,
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = ItemDiscoverAlbumCardBinding.inflate(inflater, parent, false)
        return ViewHolder(binding, reviewStore, secondaryLine, interactive, onClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), ratings)
    }

    class ViewHolder(
        private val binding: ItemDiscoverAlbumCardBinding,
        private val reviewStore: ReviewStore,
        private val secondaryLine: SecondaryLine,
        private val interactive: Boolean,
        private val onClick: (Album) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            if (interactive) {
                binding.root.attachPressScale(0.97f)
            }
            binding.cardCover.setOnArtworkBoundsChanged { bounds, _, viewH ->
                binding.cardRatingBadge.translationX = bounds.left
                binding.cardRatingBadge.translationY = -(viewH - bounds.bottom).coerceAtLeast(0f)
            }
        }

        fun bind(album: Album, ratings: Map<String, Float>) {
            val context = binding.root.context
            binding.cardCover.bind(album)
            binding.cardTitle.text = DoujinAggregator.displayName(album, context)
            val secondary =
                when (secondaryLine) {
                    SecondaryLine.CIRCLE -> resolveCircleOrArtist(album, context)
                    SecondaryLine.CV -> resolveCvNames(album, context)
                }
            binding.cardArtist.text = secondary
            binding.cardArtist.isVisible = secondary.isNotBlank()
            val key = ReviewKeys.album(album)
            val rating = ratings[key] ?: reviewStore.peek(key)?.effectiveRating ?: 0f
            binding.cardRatingBadge.isVisible = rating > 0f
            binding.cardRatingBadge.text = ratingBadgeText(rating)
            binding.root.isEnabled = interactive
            binding.root.setOnClickListener(if (interactive) { { onClick(album) } } else null)
        }

        /**
         * The circle as the library resolved it; the song's own tag spelling is only the fallback.
         */
        private fun resolveCircleName(album: Album, context: Context): String =
            // DLsite 记录里的官方社团优先：新抓取的专辑还没有标签派生的 albumArtist 实体时，
            // 靠它才能显示社团，而不是回落成 RJ 号。
            DoujinAggregator.circleOf(album)
                .orEmpty()
                .ifBlank { (album as? WebDavAlbum)?.albumArtist?.name?.resolve(context).orEmpty() }
                .ifBlank {
                    album.songs.filterIsInstance<WebDavSong>().firstOrNull()?.albumArtist.orEmpty()
                }

        private fun resolveCircleOrArtist(album: Album, context: Context): String {
            val circleName = resolveCircleName(album, context)
            if (circleName.isNotBlank()) {
                return circleName
            }
            return album.artists.resolveNames(context)
        }

        /** Every credited artist that is not the album's own circle. */
        private fun resolveCvNames(album: Album, context: Context): String {
            // DLsite 记录的 voice_by 优先；标签派生值兜底，避免尚无 sidecar 的专辑变空白。
            DoujinAggregator.cvsOf(album)
                .joinToString(" / ")
                .takeIf { it.isNotBlank() }
                ?.let {
                    return it
                }
            val circleName = resolveCircleName(album, context)
            return album.songs
                .flatMap { it.artists }
                .distinctBy { it.name }
                .map { it.name.resolve(context) }
                .filter { it.isNotBlank() && it != circleName }
                .joinToString(" / ")
        }
    }

    companion object {
        private val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<Album>() {
                override fun areItemsTheSame(oldItem: Album, newItem: Album) =
                    oldItem.uid == newItem.uid

                override fun areContentsTheSame(oldItem: Album, newItem: Album) = oldItem == newItem
            }
    }
}

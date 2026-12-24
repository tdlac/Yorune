/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AlbumGridCard.kt is part of Auxio.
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

import androidx.core.view.isVisible
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemAlbumGridBinding
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.AlbumViewDensity
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.review.ratingBadgeText
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.util.effectiveCardDensitySpan
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album

/** Shared visual binding for album grids in the library and Discover modules. */
internal object AlbumGridCard {
    fun bind(
        binding: ItemAlbumGridBinding,
        album: Album,
        spanCount: Int,
        rating: Float,
        sortMode: Sort.Mode? = null,
        viewConfig: AlbumViewConfig? = null,
        snapshot: AlbumCardSnapshot? = null,
    ) {
        binding.root.attachPressScale(0.97f)
        binding.albumCover.setOnArtworkBoundsChanged { bounds, viewW, viewH ->
            val endInset = -(viewW - bounds.right).coerceAtLeast(0f)
            val bottomInset = -(viewH - bounds.bottom).coerceAtLeast(0f)
            binding.albumYearBadge.translationX = endInset
            binding.albumYearBadge.translationY = bounds.top
            binding.albumTrackCountBadge.translationX = endInset
            binding.albumTrackCountBadge.translationY = bottomInset
            binding.albumRatingBadge.translationX = bounds.left
            binding.albumRatingBadge.translationY = bottomInset
        }
        binding.albumCover.bind(album)
        val context = binding.root.context
        val densitySpan = context.effectiveCardDensitySpan(spanCount)
        binding.albumTitle.text = DoujinAggregator.displayName(album, context)

        if (viewConfig != null && snapshot != null) {
            bindConfigured(binding, album, densitySpan, viewConfig, snapshot, sortMode)
            return
        }

        val year = album.dates?.min?.year ?: album.songs.firstNotNullOfOrNull { it.date?.year }
        val dateBasis =
            when (sortMode) {
                Sort.Mode.ByDate -> SortBasis.releaseDateOf(context, album)
                Sort.Mode.ByDateAdded -> SortBasis.formatDay(album.addedMs)
                else -> null
            }
        val badgeText = dateBasis?.let(SortBasis::displayDate) ?: year?.toString()
        if (badgeText != null && densitySpan < 5) {
            binding.albumYearBadge.text = badgeText
            binding.albumYearBadge.isVisible = true
        } else {
            binding.albumYearBadge.isVisible = false
        }
        val badgeShowsDate = dateBasis != null && densitySpan < 5

        binding.albumTrackCountBadge.text =
            context.getString(R.string.fmt_track_count_short, album.songs.size)
        binding.albumTrackCountBadge.isVisible = densitySpan < 5
        if (rating > 0f && densitySpan < 5) {
            binding.albumRatingBadge.text = ratingBadgeText(rating)
            binding.albumRatingBadge.isVisible = true
        } else {
            binding.albumRatingBadge.isVisible = false
        }

        val circleName =
            DoujinAggregator.circleOf(album)
                ?: (album as? WebDavAlbum)?.albumArtist?.name?.resolve(context)
                ?: album.artists.resolveNames(context)
        val shown = mutableListOf<SortBasis.Shown>()
        if (densitySpan < 5) shown.add(SortBasis.Shown.SongCount)
        if (badgeShowsDate) shown.add(SortBasis.Shown.Date)
        if (densitySpan < 4) shown.add(SortBasis.Shown.ArtistNames)
        val basis = SortBasis.albumLine(context, album, sortMode, circleName, *shown.toTypedArray())
        binding.albumArtist.text = basis
        binding.albumArtist.isVisible = basis.isNotBlank()

        val cvNames =
            DoujinAggregator.cvsOf(album).joinToString(" / ").ifBlank {
                album.songs
                    .flatMap { it.artists }
                    .distinctBy { it.name }
                    .map { it.name.resolve(context) }
                    .filter { it.isNotBlank() && it != circleName }
                    .joinToString(" / ")
            }
        binding.albumSubArtist.text = cvNames

        when (densitySpan) {
            2 -> {
                binding.albumTitle.textSize = 13f
                binding.albumTitle.maxLines = 2
                binding.albumArtist.textSize = 11f
                binding.albumSubArtist.textSize = 11f
                binding.albumSubArtist.isVisible = cvNames.isNotBlank()
            }
            3 -> {
                binding.albumTitle.textSize = 12f
                binding.albumTitle.maxLines = 2
                binding.albumArtist.textSize = 10.5f
                binding.albumSubArtist.textSize = 10f
                binding.albumSubArtist.isVisible = cvNames.isNotBlank()
            }
            4 -> {
                binding.albumTitle.textSize = 11f
                binding.albumTitle.maxLines = 1
                binding.albumArtist.textSize = 10f
                binding.albumSubArtist.isVisible = false
            }
            else -> {
                binding.albumTitle.textSize = 10f
                binding.albumTitle.maxLines = 1
                binding.albumArtist.textSize = 9f
                binding.albumSubArtist.isVisible = false
            }
        }
    }

    private fun bindConfigured(
        binding: ItemAlbumGridBinding,
        album: Album,
        spanCount: Int,
        config: AlbumViewConfig,
        snapshot: AlbumCardSnapshot,
        sortMode: Sort.Mode?,
    ) {
        val display =
            AlbumCardFormatter.format(
                binding.root.context,
                album,
                config,
                snapshot,
                sortMode ?: Sort.Mode.ByName,
            )
        val compact = config.density == AlbumViewDensity.COMPACT
        val density = binding.root.resources.displayMetrics.density
        val padding = (if (compact) 4 else 6) * density
        binding.root.setPadding(
            padding.toInt(),
            padding.toInt(),
            padding.toInt(),
            ((if (compact) 4 else 8) * density).toInt(),
        )

        binding.albumArtist.text = display.subtitle
        binding.albumArtist.isVisible = display.subtitle != null
        binding.albumArtist.maxLines =
            if (!compact && config.subtitleFields.size == 2) 2 else 1
        binding.albumArtist.ellipsize = android.text.TextUtils.TruncateAt.END
        binding.albumSubArtist.isVisible = false

        if (compact) {
            binding.albumTitle.textSize = 12f
            binding.albumTitle.maxLines = 1
            binding.albumArtist.textSize = 10.5f
        } else {
            when (spanCount) {
                2 -> {
                    binding.albumTitle.textSize = 13f
                    binding.albumTitle.maxLines = 2
                    binding.albumArtist.textSize = 11f
                }
                3 -> {
                    binding.albumTitle.textSize = 12f
                    binding.albumTitle.maxLines = 2
                    binding.albumArtist.textSize = 10.5f
                }
                4 -> {
                    binding.albumTitle.textSize = 11f
                    binding.albumTitle.maxLines = 1
                    binding.albumArtist.textSize = 10f
                }
                else -> {
                    binding.albumTitle.textSize = 10f
                    binding.albumTitle.maxLines = 1
                    binding.albumArtist.textSize = 9f
                }
            }
        }

        val badges = if (spanCount >= 5) emptyList() else display.badges
        listOf(binding.albumYearBadge, binding.albumTrackCountBadge).forEachIndexed { index, view ->
            view.text = badges.getOrNull(index)
            view.isVisible = badges.getOrNull(index) != null
        }
        binding.albumRatingBadge.isVisible = false
    }
}

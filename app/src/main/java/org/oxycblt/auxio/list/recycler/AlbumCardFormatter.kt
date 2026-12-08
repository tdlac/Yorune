/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumCardFormatter.kt is part of Auxio.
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

import android.content.Context
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.AlbumCardField
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumListenState
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.classifyListenState
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.review.ratingBadgeText
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album

internal data class AlbumCardDisplay(val subtitle: String?, val badges: List<String>)

internal object AlbumCardFormatter {
    fun format(
        context: Context,
        album: Album,
        config: AlbumViewConfig,
        snapshot: AlbumCardSnapshot,
        sortMode: Sort.Mode = Sort.Mode.ByName,
    ): AlbumCardDisplay {
        val albumUid = album.uid.toString()
        val cache = mutableMapOf<AlbumCardField, String?>()

        fun resolve(field: AlbumCardField): String? =
            cache.getOrPut(field) {
                when (field) {
                    AlbumCardField.CIRCLE ->
                        DoujinAggregator.circleOf(album)?.trim()?.takeIf { it.isNotEmpty() }
                            ?: album.artists.resolveNames(context).trim().takeIf { it.isNotEmpty() }
                    AlbumCardField.CV -> {
                        val official =
                            DoujinAggregator.cvsOf(album)
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .distinct()
                        val fallback =
                            album.songs
                                .flatMap { it.artists }
                                .distinctBy { it.name }
                                .map { it.name.resolve(context).trim() }
                                .filter { it.isNotEmpty() }
                                .distinct()
                        official.ifEmpty { fallback }.joinToString(" / ").takeIf { it.isNotEmpty() }
                    }
                    AlbumCardField.RJ_CODE ->
                        DoujinAggregator.metaOf(album)?.productId?.trim()?.takeIf {
                            it.isNotEmpty()
                        }
                            ?: (album.songs.firstOrNull() as? WebDavSong)?.rjCode?.takeIf {
                                it.isNotEmpty()
                            }
                            ?: RjCodeExtractor.extract(album.songs.firstOrNull()?.uri?.toString())
                            ?: RjCodeExtractor.extract(album.songs.firstOrNull()?.path?.toString())
                            ?: RjCodeExtractor.extractFromText(album.name.resolve(context))
                    AlbumCardField.DURATION -> album.durationMs.formatDurationMs(false)
                    AlbumCardField.ALBUM_COUNT ->
                        context.getPlural(R.plurals.fmt_album_count, 1)
                    AlbumCardField.SONG_COUNT ->
                        context.getPlural(R.plurals.fmt_song_count, album.songs.size)
                    AlbumCardField.RELEASE_DATE ->
                        SortBasis.displayDate(SortBasis.releaseDateOf(context, album))
                    AlbumCardField.PURCHASE_DATE ->
                        SortBasis.displayDate(
                            SortBasis.normalizeIsoDate(DoujinAggregator.metaOf(album)?.purchaseDate)
                        )
                    AlbumCardField.DATE_ADDED ->
                        album.addedMs
                            .takeIf { it > 0 }
                            ?.let { SortBasis.displayDate(SortBasis.formatDay(it)) }
                    AlbumCardField.SPEND ->
                        DoujinAggregator.metaOf(album)?.spendJpy?.let {
                            String.format(java.util.Locale.US, "¥%d", it)
                        }
                    AlbumCardField.SORT_BASIS ->
                        LibraryCardFormatters.sortBasisField(
                            MusicType.ALBUMS,
                            sortMode,
                        )?.let(::resolve)
                    AlbumCardField.RATING ->
                        snapshot.ratingMap[albumUid]?.takeIf { it > 0f }?.let(::ratingBadgeText)
                    AlbumCardField.PROGRESS -> {
                        val progress = snapshot.progressMap[albumUid]
                        when (classifyListenState(album, progress)) {
                            AlbumListenState.UNPLAYED -> null
                            AlbumListenState.COMPLETED ->
                                context.getString(R.string.fmt_album_card_completed)
                            AlbumListenState.IN_PROGRESS -> {
                                val heard = progress?.heard.orEmpty()
                                val heardCount = album.songs.count { it.uid.toString() in heard }
                                heardCount
                                    .takeIf { it > 0 }
                                    ?.let {
                                        context.getString(
                                            R.string.fmt_album_card_progress,
                                            it,
                                            album.songs.size,
                                        )
                                    }
                            }
                        }
                    }
                    AlbumCardField.BOOKMARKS ->
                        snapshot.bookmarkCountMap[albumUid]
                            ?.takeIf { it > 0 }
                            ?.let { context.getString(R.string.fmt_album_card_bookmarks, it) }
                    else -> null
                }
            }

        val display =
            LibraryCardFormatters.display(config.subtitleFields, config.badgeFields, ::resolve)
        return AlbumCardDisplay(display.subtitle, display.badges)
    }
}

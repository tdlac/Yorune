/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryCardFormatters.kt is part of Auxio.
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
import java.util.Locale
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.AlbumCardField
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SongMetaSnapshot
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.AudioFormatHelper
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

internal data class LibraryCardDisplay(val subtitle: String?, val badges: List<String>)

internal object LibraryCardFormatters {
    fun parent(
        context: Context,
        parent: MusicParent,
        type: MusicType,
        config: ParentViewConfig,
        snapshot: ParentMetaSnapshot,
        sortMode: Sort.Mode,
    ): LibraryCardDisplay {
        val stats = snapshot.statsMap[parent.uid.toString()]
        val values = mutableMapOf<AlbumCardField, String?>()
        fun resolve(field: AlbumCardField): String? =
            values.getOrPut(field) {
                when (field) {
                    AlbumCardField.ALBUM_COUNT ->
                        stats?.albumCount?.takeIf { it > 0 }?.let {
                            context.getPluralSafe(R.plurals.fmt_album_count, it)
                        }
                    AlbumCardField.SONG_COUNT ->
                        stats?.songCount?.takeIf { it > 0 }?.let {
                            context.getPluralSafe(R.plurals.fmt_song_count, it)
                        }
                    AlbumCardField.DURATION ->
                        stats?.totalDurationMs?.takeIf { it > 0 }?.formatDurationMs(false)
                    AlbumCardField.SPEND ->
                        stats?.totalSpendJpy?.let { String.format(Locale.US, "¥%d", it) }
                    AlbumCardField.RELEASE_DATE ->
                        stats?.latestReleaseDate?.let(SortBasis::displayDate)
                    AlbumCardField.PURCHASE_DATE ->
                        stats?.purchaseDate?.let(SortBasis::displayDate)
                    AlbumCardField.CIRCLE -> stats?.circle
                    AlbumCardField.DATE_ADDED ->
                        stats?.latestAddedMs?.takeIf { it > 0 }?.let {
                            SortBasis.displayDate(SortBasis.formatDay(it))
                        }
                    AlbumCardField.SORT_BASIS -> sortBasisField(type, sortMode)?.let(::resolve)
                    else -> null
                }
            }
        return display(config.subtitleFields, config.badgeFields, ::resolve)
    }

    fun song(
        context: Context,
        song: Song,
        config: SongViewConfig,
        snapshot: SongMetaSnapshot,
        sortMode: Sort.Mode,
    ): LibraryCardDisplay {
        val uid = song.uid.toString()
        val bookmarks = snapshot.songBookmarksMap[uid].orEmpty()
        val values = mutableMapOf<AlbumCardField, String?>()
        fun resolve(field: AlbumCardField): String? =
            values.getOrPut(field) {
                when (field) {
                    AlbumCardField.ALBUM -> song.album.name.resolve(context)
                    AlbumCardField.CIRCLE ->
                        DoujinAggregator.circleOf(song.album)?.takeIf { it.isNotBlank() }
                            ?: song.album.artists.resolveNames(context).takeIf { it.isNotBlank() }
                    AlbumCardField.ARTISTS ->
                        DoujinAggregator.cvsOf(song.album)
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                            .joinToString(" / ")
                            .takeIf { it.isNotEmpty() }
                            ?: song.artists.resolveNames(context).takeIf { it.isNotBlank() }
                    AlbumCardField.DURATION -> song.durationMs.formatDurationMs(false)
                    AlbumCardField.ALBUM_COUNT ->
                        context.getPluralSafe(R.plurals.fmt_album_count, 1)
                    AlbumCardField.SONG_COUNT ->
                        song.album.songs.size.takeIf { it > 0 }?.let {
                            context.getPluralSafe(R.plurals.fmt_song_count, it)
                        }
                    AlbumCardField.RELEASE_DATE ->
                        SortBasis.displayDate(SortBasis.releaseDateOf(context, song.album))
                    AlbumCardField.PURCHASE_DATE ->
                        SortBasis.displayDate(
                            SortBasis.normalizeIsoDate(DoujinAggregator.metaOf(song.album)?.purchaseDate)
                        )
                    AlbumCardField.DATE_ADDED ->
                        song.addedMs.takeIf { it > 0 }?.let {
                            SortBasis.displayDate(SortBasis.formatDay(it))
                        }
                    AlbumCardField.SPEND ->
                        DoujinAggregator.metaOf(song.album)?.spendJpy?.let {
                            String.format(Locale.US, "¥%d", it)
                        }
                    AlbumCardField.AUDIO_SPEC -> AudioFormatHelper.formatAudioSpec(song)
                    AlbumCardField.RJ_CODE ->
                        DoujinAggregator.metaOf(song.album)?.productId?.takeIf { it.isNotBlank() }
                            ?: (song as? WebDavSong)?.rjCode?.takeIf { it.isNotBlank() }
                            ?: RjCodeExtractor.extract(song.uri.toString())
                            ?: RjCodeExtractor.extract(song.path.toString())
                    AlbumCardField.BOOKMARK_SUMMARY -> bookmarkSummary(context, bookmarks)
                    AlbumCardField.SORT_BASIS ->
                        sortBasisField(MusicType.SONGS, sortMode)?.let(::resolve)
                    else -> null
                }
            }
        return display(config.subtitleFields, emptyList(), ::resolve)
    }

    fun sortBasisField(type: MusicType, mode: Sort.Mode): AlbumCardField? =
        when (mode) {
            Sort.Mode.ByName -> null
            Sort.Mode.ByAlbum ->
                if (type == MusicType.SONGS) AlbumCardField.ALBUM else null
            Sort.Mode.ByArtist ->
                when (type) {
                    MusicType.SONGS -> AlbumCardField.ARTISTS
                    MusicType.ALBUMS -> AlbumCardField.CV
                    else -> null
                }
            Sort.Mode.ByDate -> AlbumCardField.RELEASE_DATE
            Sort.Mode.ByPurchaseDate -> AlbumCardField.PURCHASE_DATE
            Sort.Mode.ByDateAdded -> AlbumCardField.DATE_ADDED
            Sort.Mode.BySpend -> AlbumCardField.SPEND
            Sort.Mode.ByAlbumCount -> AlbumCardField.ALBUM_COUNT
            Sort.Mode.ByCount -> AlbumCardField.SONG_COUNT
            Sort.Mode.ByDuration -> AlbumCardField.DURATION
            Sort.Mode.ByCircle -> AlbumCardField.CIRCLE
            else -> null
        }

    internal fun display(
        subtitleFields: List<AlbumCardField>,
        badgeFields: List<AlbumCardField>,
        resolve: (AlbumCardField) -> String?,
    ): LibraryCardDisplay {
        val usedValues = mutableSetOf<String>()
        val usedFields = mutableSetOf<AlbumCardField>()
        fun unique(field: AlbumCardField): String? {
            val value = resolve(field)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (field in usedFields || value in usedValues) return null
            usedFields += field
            usedValues += value
            return value
        }
        val subtitles = subtitleFields.take(2).mapNotNull(::unique)
        val badges = badgeFields.take(2).mapNotNull(::unique)
        return LibraryCardDisplay(subtitles.joinToString(" · ").takeIf { it.isNotEmpty() }, badges)
    }

    private fun bookmarkSummary(
        context: Context,
        bookmarks: List<org.oxycblt.auxio.playback.BookmarkStore.Bookmark>,
    ): String? {
        if (bookmarks.isEmpty()) return null
        val count = context.getString(R.string.fmt_compact_meta_bookmarks_count, bookmarks.size)
        val latest =
            bookmarks
                .filter { it.note.isNotBlank() }
                .maxByOrNull { it.createdAt }
                ?.note
                ?.trim()
                .orEmpty()
        return if (latest.isEmpty()) count else "$count · $latest"
    }

    private fun Context.getPluralSafe(id: Int, count: Int): String =
        resources.getQuantityString(id, count, count)
}

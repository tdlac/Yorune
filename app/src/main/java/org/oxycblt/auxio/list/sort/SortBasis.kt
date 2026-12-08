/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SortBasis.kt is part of Auxio.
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
 
package org.oxycblt.auxio.list.sort

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.oxycblt.auxio.R
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * What a row is ordered by, spelled out under its name.
 *
 * A list whose order the user picks should say so on every row: the subtitle echoes that one value.
 * It is appended to the line the row already shows with the project's ` · ` separator and never
 * replaces it -- the circle and CV lines are what this fork's browsing flow reads, and they stay
 * the first thing on the line.
 *
 * A value the row already has a slot for stays out of the subtitle: [Shown] says which ones the
 * caller renders itself, so a card's corner badges keep the name line readable and a date never
 * shows twice.
 */
object SortBasis {

    /**
     * Values the row already shows somewhere else. Badges and extra lines format their own way
     * (`15首` against a `15 首歌曲` subtitle), so string comparison would not see them; the caller that
     * owns those slots says so instead.
     */
    enum class Shown {
        SongCount,
        /** The row has its own line of credited artists, so sorting by artist echoes nothing. */
        ArtistNames,
        /** The row has its own date slot -- an album card's corner badge. */
        Date,
    }

    /** The line under a [Song]'s name, with the value [mode] sorts by appended. */
    fun songLine(
        context: Context,
        song: Song,
        mode: Sort.Mode?,
        line: String?,
        vararg shown: Shown,
    ): String = append(line, songValue(context, song, mode, shown.toList()))

    /** The line under an [Album]'s name, with the value [mode] sorts by appended. */
    fun albumLine(
        context: Context,
        album: Album,
        mode: Sort.Mode?,
        line: String?,
        vararg shown: Shown,
    ): String = append(line, albumValue(context, album, mode, shown.toList()))

    /**
     * The line under an [Artist]'s name -- the circle column included, which sorts the same way.
     */
    fun artistLine(
        context: Context,
        artist: Artist,
        mode: Sort.Mode?,
        line: String?,
        vararg shown: Shown,
    ): String = append(line, artistValue(context, artist, mode, shown.toList()))

    /** The line under a [Genre]'s name, with the value [mode] sorts by appended. */
    fun genreLine(
        context: Context,
        genre: Genre,
        mode: Sort.Mode?,
        line: String?,
        vararg shown: Shown,
    ): String = append(line, genreValue(context, genre, mode, shown.toList()))

    /** The line under a [Playlist]'s name, with the value [mode] sorts by appended. */
    fun playlistLine(
        context: Context,
        playlist: Playlist,
        mode: Sort.Mode?,
        line: String?,
        vararg shown: Shown,
    ): String = append(line, playlistValue(context, playlist, mode, shown.toList()))

    private fun songValue(
        context: Context,
        song: Song,
        mode: Sort.Mode?,
        shown: List<Shown>,
    ): String? =
        when (mode) {
            // The name is the row's own title, and a song list never sorts by count; neither
            // echo says anything the row does not already show.
            Sort.Mode.ByName,
            Sort.Mode.ByCount,
            Sort.Mode.ByAlbumCount,
            // 消费金额/部数只对社团与 CV 有意义，歌曲行不显示
            Sort.Mode.BySpend,
            Sort.Mode.ByWorkCount,
            null -> null
            // Songs sort by the first artist only, which is what the line already reads.
            Sort.Mode.ByArtist -> null
            Sort.Mode.ByCircle -> DoujinAggregator.circleOf(song.album)
            Sort.Mode.ByPurchaseDate ->
                displayDate(normalizeIsoDate(DoujinAggregator.metaOf(song.album)?.purchaseDate))
            Sort.Mode.ByAlbum -> song.album.name.resolve(context)
            Sort.Mode.ByDate -> displayDate(releaseDateOf(context, song.album))
            Sort.Mode.ByDateAdded -> displayDate(formatDay(song.addedMs))
            Sort.Mode.ByDuration ->
                song.durationMs.takeIf { it > 0L }?.let { it.formatDurationMs(false) }
            Sort.Mode.ByDisc -> song.disc.resolve(context)
            Sort.Mode.ByTrack ->
                song.track
                    ?.takeIf { it > 0 }
                    ?.let { context.getString(R.string.desc_track_number, it) }
            Sort.Mode.ByNatural ->
                NaturalSongComparator.extractNaturalTrackIndex(song)
                    .takeIf { it in 1..9998 }
                    ?.let { context.getString(R.string.desc_track_number, it) }
        }

    private fun albumValue(
        context: Context,
        album: Album,
        mode: Sort.Mode?,
        shown: List<Shown>,
    ): String? =
        when (mode) {
            Sort.Mode.ByName,
            null -> null
            Sort.Mode.ByArtist ->
                if (Shown.ArtistNames in shown) {
                    null
                } else {
                    album.artists.resolveNames(context)
                }
            Sort.Mode.ByDate ->
                if (Shown.Date in shown) {
                    null
                } else {
                    displayDate(releaseDateOf(context, album))
                }
            Sort.Mode.ByDateAdded ->
                if (Shown.Date in shown) {
                    null
                } else {
                    displayDate(formatDay(album.addedMs))
                }
            Sort.Mode.ByDuration ->
                album.durationMs.takeIf { it > 0L }?.let { formatArtistDuration(it) }
            Sort.Mode.ByCount ->
                if (Shown.SongCount in shown) {
                    null
                } else {
                    context.getPlural(R.plurals.fmt_song_count, album.songs.size)
                }
            Sort.Mode.BySpend -> {
                val spend = DoujinAggregator.metaOf(album)?.spendJpy
                if (spend != null && spend > 0) {
                    "¥" + String.format(Locale.getDefault(), "%,d", spend)
                } else {
                    null
                }
            }
            Sort.Mode.ByCircle -> DoujinAggregator.circleOf(album)
            Sort.Mode.ByPurchaseDate ->
                displayDate(normalizeIsoDate(DoujinAggregator.metaOf(album)?.purchaseDate))
            else -> null
        }

    private fun artistValue(
        context: Context,
        artist: Artist,
        mode: Sort.Mode?,
        shown: List<Shown>,
    ): String? = groupValue(context, artist, mode, shown) { artist.durationMs }

    private fun genreValue(
        context: Context,
        genre: Genre,
        mode: Sort.Mode?,
        shown: List<Shown>,
    ): String? = groupValue(context, genre, mode, shown) { genre.durationMs }

    private fun playlistValue(
        context: Context,
        playlist: Playlist,
        mode: Sort.Mode?,
        shown: List<Shown>,
    ): String? = groupValue(context, playlist, mode, shown) { playlist.durationMs }

    /**
     * 三种段落共用一份回显：它们用的是同一套 [Sort.Mode.GROUP_MODES]，行上的取值没道理分三处写。
     * 时长只有艺术家可能是空的，所以由调用方延迟给出——别的依据用不到它，而段落上的时长是 现算的求和。日期和入库日期取的就是排序时聚合出的同一个值，排的和看到的不会各说各话。
     */
    private fun groupValue(
        context: Context,
        parent: MusicParent,
        mode: Sort.Mode?,
        shown: List<Shown>,
        durationMs: () -> Long?,
    ): String? =
        when (mode) {
            Sort.Mode.ByDuration ->
                durationMs()?.takeIf { it > 0L }?.let { formatArtistDuration(it) }
            Sort.Mode.ByCount ->
                if (Shown.SongCount in shown) {
                    null
                } else {
                    context.getPlural(R.plurals.fmt_song_count, parent.songs.size)
                }
            Sort.Mode.ByAlbumCount ->
                when (parent) {
                    is Artist ->
                        context.getPlural(
                            R.plurals.fmt_album_count,
                            parent.explicitAlbums.size + parent.implicitAlbums.size,
                        )
                    is Genre -> {
                        val albumCount = parent.songs.map { it.album.uid }.toSet().size
                        context.getPlural(R.plurals.fmt_album_count, albumCount)
                    }
                    is Playlist -> {
                        val albumCount = parent.songs.map { it.album.uid }.toSet().size
                        context.getPlural(R.plurals.fmt_album_count, albumCount)
                    }
                    else -> null
                }
            Sort.Mode.BySpend ->
                if (parent is Artist) {
                    val spend =
                        parent.distinctAlbums().sumOf { DoujinAggregator.metaOf(it)?.spendJpy ?: 0 }
                    if (spend > 0) {
                        "¥" + String.format(Locale.getDefault(), "%,d", spend)
                    } else {
                        null
                    }
                } else {
                    null
                }
            Sort.Mode.ByWorkCount ->
                if (parent is Artist) {
                    context.getPlural(R.plurals.fmt_album_count, parent.distinctAlbums().size)
                } else {
                    null
                }
            Sort.Mode.ByDate -> displayDate(parent.earliestReleaseDate()?.toString())
            Sort.Mode.ByCircle ->
                parent.songs
                    .map { it.album }
                    .distinctBy { it.uid }
                    .firstNotNullOfOrNull { DoujinAggregator.circleOf(it) }
            Sort.Mode.ByPurchaseDate ->
                parent.songs
                    .map { it.album }
                    .distinctBy { it.uid }
                    .mapNotNull { normalizeIsoDate(DoujinAggregator.metaOf(it)?.purchaseDate) }
                    .minOrNull()
                    ?.let { displayDate(it) }
            Sort.Mode.ByDateAdded ->
                if (parent.songs.isEmpty()) {
                    // 空段落的聚合入库日按 0 计，那是 1970 年，不能写到行上去。
                    null
                } else {
                    displayDate(formatDay(parent.earliestAddedMs()))
                }
            else -> null
        }

    private fun append(line: String?, value: String?): String {
        if (value.isNullOrBlank()) return line.orEmpty()
        // The same value already on the line -- sorting by duration over a line that reads
        // "15首 · 2h 13min" must not repeat it.
        if (line?.contains(value) == true) return line
        return if (line.isNullOrBlank()) value else "$line · $value"
    }

    /**
     * The release date to show for an album: the DLsite record first, since it carries the day, and
     * the tags' date only as a fallback -- the parser reads a bare year out of the directory name,
     * and a year is what "2024" on a card has always meant.
     */
    fun releaseDateOf(context: Context, album: Album?): String? {
        val fromRecord = normalizeIsoDate(DoujinAggregator.metaOf(album)?.releaseDate)
        if (fromRecord != null) return fromRecord
        return album?.dates?.resolve(context)?.takeIf { it.isNotBlank() }
    }

    /**
     * Any date the material library or the store hands us, reduced to the most precise form it
     * actually carries: `yyyy-MM-dd`, `yyyy-MM`, or `yyyy`. Null when nothing readable is there.
     * Written for input that was never validated -- a hand-typed 购买日 or a PC record from before the
     * field existed -- so nothing here may throw.
     */
    fun normalizeIsoDate(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        DAY.find(text)?.destructured?.let { (year, month, day) ->
            return dayValue(year, month, day)
        }
        MONTH.find(text)?.destructured?.let { (year, month) ->
            return monthValue(year, month)
        }
        COMPACT_DAY.find(text)?.destructured?.let { (year, month, day) ->
            return dayValue(year, month, day)
        }
        COMPACT_MONTH.find(text)?.destructured?.let { (year, month) ->
            return monthValue(year, month)
        }
        return YEAR.find(text)?.groupValues?.get(1)
    }

    private fun dayValue(year: String, month: String, day: String): String? {
        val monthNumber = month.toIntOrNull() ?: return null
        val dayNumber = day.toIntOrNull() ?: return null
        if (monthNumber !in 1..12 || dayNumber !in 1..31) return null
        return String.format(Locale.US, "%s-%02d-%02d", year, monthNumber, dayNumber)
    }

    private fun monthValue(year: String, month: String): String? {
        val monthNumber = month.toIntOrNull() ?: return null
        if (monthNumber !in 1..12) return null
        return String.format(Locale.US, "%s-%02d", year, monthNumber)
    }

    /** A first-in-library timestamp in the same form the store dates normalize to. */
    fun formatDay(epochMs: Long): String? =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMs))

    /**
     * A normalized date as the rows and badges show it: `2024/03/05`, the way the store writes it,
     * with no label in front of it. Nothing here says which date it is because the row only ever
     * echoes the one its list is ordered by. A string that is not a bare ISO date -- a tag range
     * like 2019 - 2024 -- is left exactly as it came.
     */
    fun displayDate(iso: String?): String? =
        iso?.takeIf { it.length in 4..10 && it.all { c -> c.isDigit() || c == '-' } }
            ?.replace('-', '/') ?: iso

    /**
     * A date exactly as the store record or a hand-typed field wrote it, put into [displayDate]'s
     * form. Whatever cannot be read as a date is returned untouched, so a note keeps its own words.
     */
    fun displayStoreDate(raw: String?): String = displayDate(normalizeIsoDate(raw)) ?: raw.orEmpty()

    private val DAY = Regex("""^(\d{4})\D*(\d{1,2})\D+(\d{1,2})""")
    private val MONTH = Regex("""^(\d{4})\D+(\d{1,2})""")
    private val COMPACT_DAY = Regex("""^(\d{4})(\d{2})(\d{2})""")
    private val COMPACT_MONTH = Regex("""^(\d{4})(\d{2})""")
    private val YEAR = Regex("""^(\d{4})$""")
}

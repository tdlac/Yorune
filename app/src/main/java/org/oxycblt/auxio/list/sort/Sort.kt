/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * Sort.kt is part of Auxio.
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

import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Date

/**
 * A sorting method.
 *
 * This can be used not only to sort items, but also represent a sorting mode within the UI.
 *
 * @param mode A [Mode] dictating how to sort the list.
 * @param direction The [Direction] to sort in.
 * @author Alexander Capehart (OxygenCobalt)
 */
data class Sort(val mode: Mode, val direction: Direction) {
    /**
     * Sort a list of [Song]s.
     *
     * @param songs The list of [Song]s.
     * @return A new list of [Song]s sorted by this [Sort]'s configuration.
     */
    fun songs(songs: Collection<Song>): List<Song> {
        val mutable = songs.toMutableList()
        mode.sortSongs(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Album]s.
     *
     * @param albums The list of [Album]s.
     * @return A new list of [Album]s sorted by this [Sort]'s configuration.
     */
    fun albums(albums: Collection<Album>): List<Album> {
        val mutable = albums.toMutableList()
        mode.sortAlbums(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Artist]s.
     *
     * @param artists The list of [Artist]s.
     * @return A new list of [Artist]s sorted by this [Sort]'s configuration.
     */
    fun artists(artists: Collection<Artist>): List<Artist> {
        val mutable = artists.toMutableList()
        mode.sortArtists(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Genre]s.
     *
     * @param genres The list of [Genre]s.
     * @return A new list of [Genre]s sorted by this [Sort]'s configuration.
     */
    fun genres(genres: Collection<Genre>): List<Genre> {
        val mutable = genres.toMutableList()
        mode.sortGenres(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Playlist]s.
     *
     * @param playlists The list of [Playlist]s.
     * @return A new list of [Playlist]s sorted by this [Sort]'s configuration
     */
    fun playlists(playlists: Collection<Playlist>): List<Playlist> {
        val mutable = playlists.toMutableList()
        mode.sortPlaylists(mutable, direction)
        return mutable
    }

    /**
     * The integer representation of this instance.
     *
     * @see fromIntCode
     */
    val intCode: Int
        // Sort's integer representation is formatted as AMMMM, where A is a bitflag
        // representing if the sort is in ascending or descending order, and M is the
        // integer representation of the sort mode.
        get() =
            mode.intCode.shl(1) or
                when (direction) {
                    Direction.ASCENDING -> 1
                    Direction.DESCENDING -> 0
                }

    sealed interface Mode {
        val intCode: Int
        val stringRes: Int

        fun sortSongs(songs: MutableList<Song>, direction: Direction) {
            throw NotImplementedError("Sorting songs is not supported for this mode")
        }

        fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
            throw NotImplementedError("Sorting albums is not supported for this mode")
        }

        fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
            throw NotImplementedError("Sorting artists is not supported for this mode")
        }

        fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
            throw NotImplementedError("Sorting genres is not supported for this mode")
        }

        fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
            throw NotImplementedError("Sorting playlists is not supported for this mode")
        }

        data object ByName : Mode {
            override val intCode = IntegerTable.SORT_BY_NAME
            override val stringRes = R.string.lbl_name

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.name }
                    Direction.DESCENDING -> songs.sortByDescending { it.name }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.name }
                    Direction.DESCENDING -> albums.sortByDescending { it.name }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { it.name }
                    Direction.DESCENDING -> artists.sortByDescending { it.name }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { it.name }
                    Direction.DESCENDING -> genres.sortByDescending { it.name }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { it.name }
                    Direction.DESCENDING -> playlists.sortByDescending { it.name }
                }
            }
        }

        data object ByAlbum : Mode {
            override val intCode = IntegerTable.SORT_BY_ALBUM
            override val stringRes = R.string.lbl_album

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                songs.sortBy { it.track }
                songs.sortBy { it.disc }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.album.name }
                    Direction.DESCENDING -> songs.sortByDescending { it.album.name }
                }
            }
        }

        data object ByArtist : Mode {
            override val intCode = IntegerTable.SORT_BY_ARTIST
            override val stringRes = R.string.lbl_artist

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                songs.sortBy { it.track }
                songs.sortBy { it.disc }
                songs.sortBy { it.album.name }
                songs.sortByDescending { it.album.dates }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.artists.firstOrNull()?.name }
                    Direction.DESCENDING ->
                        songs.sortByDescending { it.artists.firstOrNull()?.name }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                albums.sortByDescending { it.dates }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.artists.firstOrNull()?.name }
                    Direction.DESCENDING ->
                        albums.sortByDescending { it.artists.firstOrNull()?.name }
                }
            }
        }

        data object ByDate : Mode {
            override val intCode = IntegerTable.SORT_BY_YEAR
            override val stringRes = R.string.lbl_release_date

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                songs.sortBy { it.track }
                songs.sortBy { it.disc }
                songs.sortByDescending { it.album.name }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.album.dates }
                    Direction.DESCENDING -> songs.sortByDescending { it.album.dates }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.dates }
                    Direction.DESCENDING -> albums.sortByDescending { it.dates }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val dates = artists.associateWith { it.earliestReleaseDate() }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { dates[it] }
                    Direction.DESCENDING -> artists.sortByDescending { dates[it] }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                val dates = genres.associateWith { it.earliestReleaseDate() }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { dates[it] }
                    Direction.DESCENDING -> genres.sortByDescending { dates[it] }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                val dates = playlists.associateWith { it.earliestReleaseDate() }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { dates[it] }
                    Direction.DESCENDING -> playlists.sortByDescending { dates[it] }
                }
            }
        }

        data object ByDuration : Mode {
            override val intCode = IntegerTable.SORT_BY_DURATION
            override val stringRes = R.string.lbl_duration

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.durationMs }
                    Direction.DESCENDING -> songs.sortByDescending { it.durationMs }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.durationMs }
                    Direction.DESCENDING -> albums.sortByDescending { it.durationMs }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { it.durationMs }
                    Direction.DESCENDING -> artists.sortByDescending { it.durationMs }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { it.durationMs }
                    Direction.DESCENDING -> genres.sortByDescending { it.durationMs }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { it.durationMs }
                    Direction.DESCENDING -> playlists.sortByDescending { it.durationMs }
                }
            }
        }

        data object ByCount : Mode {
            override val intCode = IntegerTable.SORT_BY_COUNT
            override val stringRes = R.string.lbl_song_count

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                val counts = songs.associateWith { it.album.songs.size }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { counts[it] }
                    Direction.DESCENDING -> songs.sortByDescending { counts[it] }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.songs.size }
                    Direction.DESCENDING -> albums.sortByDescending { it.songs.size }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { it.songs.size }
                    Direction.DESCENDING -> artists.sortByDescending { it.songs.size }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { it.songs.size }
                    Direction.DESCENDING -> genres.sortByDescending { it.songs.size }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { it.songs.size }
                    Direction.DESCENDING -> playlists.sortByDescending { it.songs.size }
                }
            }
        }

        data object ByAlbumCount : Mode {
            override val intCode = IntegerTable.SORT_BY_ALBUM_COUNT
            override val stringRes = R.string.lbl_album_count

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                // 曲目层面「专辑数量」无意义（每曲属于一张专辑），退回按专辑名，避免抛错。
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.album.name }
                    Direction.DESCENDING -> songs.sortByDescending { it.album.name }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING ->
                        artists.sortBy { it.explicitAlbums.size + it.implicitAlbums.size }
                    Direction.DESCENDING ->
                        artists.sortByDescending { it.explicitAlbums.size + it.implicitAlbums.size }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                val albumCounts =
                    genres.associateWith { genre -> genre.songs.map { it.album.uid }.toSet().size }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { albumCounts[it] }
                    Direction.DESCENDING -> genres.sortByDescending { albumCounts[it] }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                val albumCounts =
                    playlists.associateWith { playlist ->
                        playlist.songs.map { it.album.uid }.toSet().size
                    }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { albumCounts[it] }
                    Direction.DESCENDING -> playlists.sortByDescending { albumCounts[it] }
                }
            }
        }

        /**
         * 按消费金额排社团/CV：金额取 [DoujinAggregator.metaOf] 的 `spendJpy`，实付优先、否则按 原价估算。作品按 uid
         * 去重，同一部作品的多个曲目只算一次。
         */
        data object BySpend : Mode {
            override val intCode = IntegerTable.SORT_BY_SPEND
            override val stringRes = R.string.lbl_circle_spend

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                val spends =
                    songs.associateWith { DoujinAggregator.metaOf(it.album)?.spendJpy ?: 0 }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { spends[it] }
                    Direction.DESCENDING -> songs.sortByDescending { spends[it] }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                val spends = albums.associateWith { DoujinAggregator.metaOf(it)?.spendJpy ?: 0 }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { spends[it] }
                    Direction.DESCENDING -> albums.sortByDescending { spends[it] }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val spends =
                    artists.associateWith { artist ->
                        artist.distinctAlbums().sumOf { DoujinAggregator.metaOf(it)?.spendJpy ?: 0 }
                    }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { spends[it] }
                    Direction.DESCENDING -> artists.sortByDescending { spends[it] }
                }
            }
        }

        /**
         * 按作品部数排社团/CV。口径是「这个艺术家参与过的不同专辑数」，不用 `explicitAlbums`：CV 是曲目艺术家，本地库里它的 explicitAlbums
         * 常为空，只有 implicitAlbums，按那个排会让所有 CV 都显示 0 部。
         */
        data object ByWorkCount : Mode {
            override val intCode = IntegerTable.SORT_BY_WORK_COUNT
            override val stringRes = R.string.lbl_work_count

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                // 曲目层面「作品部数」退回按所属专辑名排（每曲属于一部作品）。
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.album.name }
                    Direction.DESCENDING -> songs.sortByDescending { it.album.name }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val counts = artists.associateWith { it.distinctAlbums().size }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { counts[it] }
                    Direction.DESCENDING -> artists.sortByDescending { counts[it] }
                }
            }
        }

        /**
         * 按购买日期排：取 [DoujinAggregator.metaOf] 的 `purchaseDate`（手填购入日）， 没有记录/没填的排最后。发售日期是
         * [ByDate]，两者分开——发售是官方定的， 购买是用户自己记的。
         */
        data object ByPurchaseDate : Mode {
            override val intCode = IntegerTable.SORT_BY_PURCHASE_DATE
            override val stringRes = R.string.lbl_purchase_date

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                sortByPurchase(songs, direction) { it.album }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                sortByPurchase(albums, direction) { it }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val dates =
                    artists.associateWith { artist ->
                        artist
                            .distinctAlbums()
                            .mapNotNull { purchaseKey(DoujinAggregator.metaOf(it)?.purchaseDate) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { dates[it] }
                    Direction.DESCENDING -> artists.sortByDescending { dates[it] }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                val dates =
                    genres.associateWith { genre ->
                        genre.songs
                            .map { it.album }
                            .distinctBy { it.uid }
                            .mapNotNull { purchaseKey(DoujinAggregator.metaOf(it)?.purchaseDate) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { dates[it] }
                    Direction.DESCENDING -> genres.sortByDescending { dates[it] }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                val dates =
                    playlists.associateWith { playlist ->
                        playlist.songs
                            .map { it.album }
                            .distinctBy { it.uid }
                            .mapNotNull { purchaseKey(DoujinAggregator.metaOf(it)?.purchaseDate) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { dates[it] }
                    Direction.DESCENDING -> playlists.sortByDescending { dates[it] }
                }
            }

            private inline fun <T : Any> sortByPurchase(
                items: MutableList<T>,
                direction: Direction,
                albumOf: (T) -> Album,
            ) {
                val keys =
                    items.associateWith {
                        purchaseKey(DoujinAggregator.metaOf(albumOf(it))?.purchaseDate)
                    }
                when (direction) {
                    Direction.ASCENDING -> items.sortBy { keys[it] }
                    Direction.DESCENDING -> items.sortByDescending { keys[it] }
                }
            }

            /** 购买日归一到可比较的字符串；缺失返回 null（排最后）。 */
            private fun purchaseKey(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }
        }

        /**
         * 按社团排：取 [DoujinAggregator.circleOf] 的官方社团名。对专辑有效；对段落/曲目 取其名下专辑的社团。与 [ByArtist]（艺术家/CV
         * 名）分开。
         */
        data object ByCircle : Mode {
            override val intCode = IntegerTable.SORT_BY_CIRCLE
            override val stringRes = R.string.lbl_circle

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                songs.sortBy { it.track }
                songs.sortBy { it.disc }
                val circles = songs.associateWith { DoujinAggregator.circleOf(it.album) }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { circles[it] }
                    Direction.DESCENDING -> songs.sortByDescending { circles[it] }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                val circles = albums.associateWith { DoujinAggregator.circleOf(it) }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { circles[it] }
                    Direction.DESCENDING -> albums.sortByDescending { circles[it] }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val circles =
                    artists.associateWith { artist ->
                        artist
                            .distinctAlbums()
                            .mapNotNull { DoujinAggregator.circleOf(it) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { circles[it] }
                    Direction.DESCENDING -> artists.sortByDescending { circles[it] }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                val circles =
                    genres.associateWith { genre ->
                        genre.songs
                            .map { it.album }
                            .distinctBy { it.uid }
                            .mapNotNull { DoujinAggregator.circleOf(it) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { circles[it] }
                    Direction.DESCENDING -> genres.sortByDescending { circles[it] }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                val circles =
                    playlists.associateWith { playlist ->
                        playlist.songs
                            .map { it.album }
                            .distinctBy { it.uid }
                            .mapNotNull { DoujinAggregator.circleOf(it) }
                            .minOrNull()
                    }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { circles[it] }
                    Direction.DESCENDING -> playlists.sortByDescending { circles[it] }
                }
            }
        }

        data object ByDisc : Mode {
            override val intCode = IntegerTable.SORT_BY_DISC
            override val stringRes = R.string.lbl_disc

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                if (direction == Direction.DESCENDING) {
                    songs.sortWith(NaturalSongComparator.COMPARATOR.reversed())
                } else {
                    songs.sortWith(NaturalSongComparator.COMPARATOR)
                }
                songs.sortBy { it.disc }
            }
        }

        data object ByTrack : Mode {
            override val intCode = IntegerTable.SORT_BY_TRACK
            override val stringRes = R.string.lbl_track

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                val comp =
                    Comparator<Song> { s1, s2 ->
                        val t1 = s1.track
                        val t2 = s2.track
                        if (t1 != null && t2 != null && t1 != t2) {
                            t1.compareTo(t2)
                        } else {
                            NaturalSongComparator.COMPARATOR.compare(s1, s2)
                        }
                    }
                if (direction == Direction.DESCENDING) {
                    songs.sortWith(comp.reversed())
                } else {
                    songs.sortWith(comp)
                }
                songs.sortBy { it.disc }
            }
        }

        data object ByNatural : Mode {
            override val intCode = IntegerTable.SORT_BY_NATURAL
            override val stringRes = R.string.lbl_natural_track

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                if (direction == Direction.DESCENDING) {
                    songs.sortWith(NaturalSongComparator.COMPARATOR.reversed())
                } else {
                    songs.sortWith(NaturalSongComparator.COMPARATOR)
                }
                songs.sortBy { it.disc }
            }
        }

        data object ByDateAdded : Mode {
            override val intCode = IntegerTable.SORT_BY_DATE_ADDED
            override val stringRes = R.string.lbl_date_added

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> songs.sortBy { it.addedMs }
                    Direction.DESCENDING -> songs.sortByDescending { it.addedMs }
                }
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortBy { it.name }
                when (direction) {
                    Direction.ASCENDING -> albums.sortBy { it.addedMs }
                    Direction.DESCENDING -> albums.sortByDescending { it.addedMs }
                }
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortBy { it.name }
                val added = artists.associateWith { it.earliestAddedMs() }
                when (direction) {
                    Direction.ASCENDING -> artists.sortBy { added[it] }
                    Direction.DESCENDING -> artists.sortByDescending { added[it] }
                }
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortBy { it.name }
                val added = genres.associateWith { it.earliestAddedMs() }
                when (direction) {
                    Direction.ASCENDING -> genres.sortBy { added[it] }
                    Direction.DESCENDING -> genres.sortByDescending { added[it] }
                }
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortBy { it.name }
                val added = playlists.associateWith { it.earliestAddedMs() }
                when (direction) {
                    Direction.ASCENDING -> playlists.sortBy { added[it] }
                    Direction.DESCENDING -> playlists.sortByDescending { added[it] }
                }
            }
        }

        companion object {
            /**
             * 所有曲目列表共用的一套依据。专辑页的曲目例外：那里排的是同一张专辑内部的顺序， 用的是 [ByNatural]/[ByTrack]/[ByDisc]
             * 三种，换成这套词表反而排不出顺序。
             *
             * 用 `get()` 而不是 `val`：词表在伴生对象里构造，而 [Mode] 的各个 data object 是同名的静态字段，伴生对象初始化时它们还没全部就位。
             */
            val SONG_MODES: List<Mode>
                get() = listOf(ByName, ByArtist, ByAlbum, ByDate, ByDuration, ByDateAdded)

            /** 所有专辑网格共用的一套依据。 */
            val ALBUM_MODES: List<Mode>
                get() = listOf(ByName, ByArtist, ByDate, ByDuration, ByCount, ByDateAdded)

            /** 艺术家/流派/播放列表网格共用的一套依据。比 [ALBUM_MODES] 少「艺术家」一项： 专辑有专辑艺术家标签可排，段落自己就是艺术家，没有这个字段。 */
            val GROUP_MODES: List<Mode>
                get() = listOf(ByName, ByDate, ByDuration, ByCount, ByAlbumCount, ByDateAdded)

            /**
             * 社团页与 CV 页共用：在 [GROUP_MODES] 之上多「消费金额」和「作品部数」。
             *
             * 刻意不并进 [GROUP_MODES]——流派和播放列表也用它，而那两个模式只实现了 `sortArtists`，放进去会在流派页选中时直接抛错。
             */
            val CIRCLE_MODES: List<Mode>
                get() =
                    listOf(
                        ByName,
                        BySpend,
                        ByWorkCount,
                        ByDate,
                        ByDuration,
                        ByCount,
                        ByAlbumCount,
                        ByDateAdded,
                    )

            /**
             * 所有列表（专辑 / 社团 / 艺术家 / 流派 / 歌单 / 曲目）统一的一套排序依据。 用户要求「排序依据这种希望所有页面统一」，不再分
             * ALBUM/CIRCLE/GROUP/SONG 四套词表。专辑详情页的曲目是唯一例外——那里排的是同一张专辑内部的音轨顺序， 必须用
             * [ByNatural]/[ByTrack]/[ByDisc]。
             */
            val UNIFIED_MODES: List<Mode>
                get() =
                    listOf(
                        ByName,
                        BySpend,
                        ByAlbumCount,
                        ByDate,
                        ByPurchaseDate,
                        ByDateAdded,
                        ByDuration,
                        ByCount,
                        ByCircle,
                        ByArtist,
                    )

            fun fromIntCode(intCode: Int): Mode? =
                when (intCode) {
                    ByName.intCode -> ByName
                    ByArtist.intCode -> ByArtist
                    ByAlbum.intCode -> ByAlbum
                    ByDate.intCode -> ByDate
                    ByDuration.intCode -> ByDuration
                    ByCount.intCode -> ByCount
                    ByAlbumCount.intCode -> ByAlbumCount
                    BySpend.intCode -> BySpend
                    ByWorkCount.intCode -> ByWorkCount
                    ByDisc.intCode -> ByDisc
                    ByTrack.intCode -> ByTrack
                    ByNatural.intCode -> ByNatural
                    ByDateAdded.intCode -> ByDateAdded
                    ByPurchaseDate.intCode -> ByPurchaseDate
                    ByCircle.intCode -> ByCircle
                    else -> null
                }
        }
    }

    /** The direction to sort items in. */
    enum class Direction {
        ASCENDING,
        DESCENDING,
    }

    companion object {
        /**
         * Convert a [Sort] integer representation into an instance.
         *
         * @param intCode An integer representation of a [Sort]
         * @return The corresponding [Sort], or null if the [Sort] is invalid.
         * @see intCode
         */
        fun fromIntCode(intCode: Int): Sort? {
            // Sort's integer representation is formatted as AMMMM, where A is a bitflag
            // representing on if the mode is ascending or descending, and M is the integer
            // representation of the sort mode.
            val direction = if ((intCode and 1) == 1) Direction.ASCENDING else Direction.DESCENDING
            val mode = Mode.fromIntCode(intCode.shr(1)) ?: return null
            return Sort(mode, direction)
        }
    }
}

/**
 * 段落自己没有发行日，取名下专辑最早的那一天。专辑按 [org.oxycblt.musikr.tag.Date.Range] 排序时
 * 比的也是区间的起点，所以两级的「日期」是同一个口径。[SortBasis] 回显的也是这一个值， 排序依据和行上看到的日期不会各说各话。
 */
internal fun MusicParent.earliestReleaseDate(): Date? {
    var best: Date? = null
    val seen = HashSet<Music.UID>(songs.size)
    for (song in songs) {
        val album = song.album
        if (!seen.add(album.uid)) continue
        val date = album.dates?.min ?: continue
        if (best == null || date < best) best = date
    }
    return best
}

/** 段落也没有入库日，沿用 [Album.addedMs] 的定义：名下曲目最早入库的那一条。 */
internal fun MusicParent.earliestAddedMs(): Long {
    var best = Long.MAX_VALUE
    for (song in songs) {
        if (song.addedMs < best) best = song.addedMs
    }
    return if (best == Long.MAX_VALUE) 0L else best
}

/**
 * 这个艺术家参与过的不同专辑。
 *
 * 社团/CV 的「部数」和「消费金额」都基于它：`explicitAlbums` 在 CV（曲目艺术家）上常为空， 只有 `implicitAlbums`，按那个算会把 CV 的部数排成一片
 * 0。按 uid 去重是因为一部作品会有 很多曲目，直接数歌曲会把「部数」变成「曲数」。
 */
internal fun Artist.distinctAlbums(): List<Album> = songs.map { it.album }.distinctBy { it.uid }

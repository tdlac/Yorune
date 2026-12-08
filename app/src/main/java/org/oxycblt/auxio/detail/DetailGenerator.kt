/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * DetailGenerator.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import androidx.annotation.StringRes
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.sort.NaturalSongComparator
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.ReleaseType
import timber.log.Timber as L

interface DetailGenerator {
    fun any(uid: Music.UID): Detail<out MusicParent>?

    fun album(uid: Music.UID): Detail<Album>?

    fun artist(uid: Music.UID, genreUid: Music.UID? = null): Detail<Artist>?

    fun genre(uid: Music.UID): Detail<Genre>?

    fun playlist(uid: Music.UID): Detail<Playlist>?

    fun attach()

    fun release()

    interface Factory {
        fun create(invalidator: Invalidator): DetailGenerator
    }

    interface Invalidator {
        /**
         * @param replaceSection Which section was re-sorted, when the page has more than one
         *   sortable section. Null means "the page's only sortable section".
         */
        fun invalidate(type: MusicType, replace: Int?, replaceSection: SectionKind? = null)
    }
}

class DetailGeneratorFactoryImpl
@Inject
constructor(private val listSettings: ListSettings, private val musicRepository: MusicRepository) :
    DetailGenerator.Factory {
    override fun create(invalidator: DetailGenerator.Invalidator): DetailGenerator =
        DetailGeneratorImpl(invalidator, listSettings, musicRepository)
}

private class DetailGeneratorImpl(
    private val invalidator: DetailGenerator.Invalidator,
    private val listSettings: ListSettings,
    private val musicRepository: MusicRepository,
) : DetailGenerator, MusicRepository.UpdateListener, ListSettings.Listener {
    override fun attach() {
        listSettings.registerListener(this)
        musicRepository.addUpdateListener(this)
    }

    override fun onAlbumSongSortChanged() {
        super.onAlbumSongSortChanged()
        invalidator.invalidate(MusicType.ALBUMS, -1)
    }

    override fun onArtistSongSortChanged() {
        super.onArtistSongSortChanged()
        invalidator.invalidate(MusicType.ARTISTS, -1)
    }

    override fun onGenreSongSortChanged() {
        super.onGenreSongSortChanged()
        invalidator.invalidate(MusicType.GENRES, -1, SectionKind.Songs)
    }

    override fun onGenreAlbumSortChanged() {
        super.onGenreAlbumSortChanged()
        invalidator.invalidate(MusicType.GENRES, -1, SectionKind.Albums)
    }

    override fun onGenreArtistSortChanged() {
        super.onGenreArtistSortChanged()
        invalidator.invalidate(MusicType.GENRES, -1, SectionKind.Artists)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary) {
            invalidator.invalidate(MusicType.ALBUMS, null)
            invalidator.invalidate(MusicType.ARTISTS, null)
            invalidator.invalidate(MusicType.GENRES, null)
        }
        if (changes.userLibrary) {
            invalidator.invalidate(MusicType.PLAYLISTS, null)
        }
    }

    override fun release() {
        listSettings.unregisterListener(this)
        musicRepository.removeUpdateListener(this)
    }

    override fun any(uid: Music.UID): Detail<out MusicParent>? {
        val music = musicRepository.find(uid) ?: return null
        return when (music) {
            is Album -> album(uid)
            is Artist -> artist(uid)
            is Genre -> genre(uid)
            is Playlist -> playlist(uid)
            else -> null
        }
    }

    override fun album(uid: Music.UID): Detail<Album>? {
        val album = musicRepository.library?.findAlbum(uid) ?: return null
        val albumSongs = album.songs

        fun getDiscNo(song: Song): Int {
            val override =
                org.oxycblt.auxio.webdav.WebDavDiscOverrideManager.getDiscOverride(
                    album.uid,
                    song.uid,
                )
            if (override != null) {
                return override
            }
            return (song as? org.oxycblt.auxio.webdav.WebDavSong)?.discNo ?: song.disc?.number ?: 1
        }

        // 严禁硬编码单双碟判断，使用 songs.groupBy { it.discNo }.toSortedMap() 动态分组
        val groupedByDiscNo = albumSongs.groupBy { getDiscNo(it) }.toSortedMap()

        // 只要存在多于1张碟，或者唯一碟号大于1（如跳号特典碟 Disc 5），即启用分碟展示
        val hasMultipleDiscs =
            groupedByDiscNo.size > 1 || (groupedByDiscNo.keys.firstOrNull() ?: 1) > 1

        fun sortSongsForDisc(songs: Collection<Song>): List<Song> {
            val isDescending = listSettings.albumSongSort.direction == Sort.Direction.DESCENDING
            return when (listSettings.albumSongSort.mode) {
                Sort.Mode.ByName -> {
                    val s =
                        songs.sortedWith(
                            compareBy {
                                (it.name as? org.oxycblt.musikr.tag.Name.Known)?.raw
                                    ?: it.name.toString()
                            }
                        )
                    if (isDescending) s.reversed() else s
                }
                Sort.Mode.ByDuration -> {
                    val s = songs.sortedBy { it.durationMs }
                    if (isDescending) s.reversed() else s
                }
                Sort.Mode.ByDateAdded -> {
                    val s = songs.sortedBy { it.addedMs }
                    if (isDescending) s.reversed() else s
                }
                Sort.Mode.ByTrack -> {
                    // 统一走自然比较器：它内部已优先读手动音轨覆盖，避免 s1.track 直比绕过覆盖值。
                    val s = songs.sortedWith(NaturalSongComparator.COMPARATOR)
                    if (isDescending) s.reversed() else s
                }
                else -> {
                    // 默认以及 ByNatural、ByDisc 模式一律强制采用自然音轨排序
                    val s = songs.sortedWith(NaturalSongComparator.COMPARATOR)
                    if (isDescending) s.reversed() else s
                }
            }
        }

        val section =
            if (hasMultipleDiscs) {
                val discs = mutableMapOf<Disc?, List<Song>>()
                groupedByDiscNo.forEach { (discNo, songs) ->
                    val sortedSongs = sortSongsForDisc(songs)
                    val matchingDisc =
                        sortedSongs.firstNotNullOfOrNull {
                            it.disc?.takeIf { d -> d.number == discNo }
                        }
                    val sampleDisc = matchingDisc ?: Disc(discNo, null)
                    discs[sampleDisc] = sortedSongs
                }
                DetailSection.Discs(discs)
            } else {
                val sortedSongs = sortSongsForDisc(albumSongs)
                DetailSection.Songs(sortedSongs)
            }
        return Detail(album, listOf(section))
    }

    override fun artist(uid: Music.UID, genreUid: Music.UID?): Detail<Artist>? {
        val artist = musicRepository.library?.findArtist(uid) ?: return null

        // 动态聚合检查：若 explicitAlbums 为空或仅包含全局写死的 "WebDAV" 占位专辑，
        // 则动态通过曲库中所有包含该艺术家曲目的真实专辑进行聚合，防止显示全局虚假 WebDAV 专辑
        val validExplicitAlbums =
            artist.explicitAlbums.filter {
                (it.name as? org.oxycblt.musikr.tag.Name.Known)
                    ?.raw
                    ?.equals("WebDAV", ignoreCase = true) != true
            }
        val effectiveAlbums =
            if (validExplicitAlbums.isNotEmpty()) {
                validExplicitAlbums
            } else {
                val allLibraryAlbums = musicRepository.library?.albums ?: emptyList()
                allLibraryAlbums.filter { album ->
                    (album.name as? org.oxycblt.musikr.tag.Name.Known)
                        ?.raw
                        ?.equals("WebDAV", ignoreCase = true) != true &&
                        (album.artists.any { it.uid == artist.uid || it.name == artist.name } ||
                            album.songs.any { s ->
                                s.artists.any { it.uid == artist.uid || it.name == artist.name }
                            })
                }
            }

        var filteredAlbums = effectiveAlbums
        var filteredSongs = artist.songs
        if (genreUid != null) {
            val genreArtistSongs =
                artist.songs.filter { s -> s.genres.any { g -> g.uid == genreUid } }
            val genreArtistAlbumUids = genreArtistSongs.map { it.album.uid }.toSet()
            filteredAlbums = effectiveAlbums.filter { it.uid in genreArtistAlbumUids }
            filteredSongs = genreArtistSongs
        }

        val grouping =
            filteredAlbums.groupByTo(sortedMapOf()) {
                // Remap the complicated ReleaseType data structure into detail sections
                when (it.releaseType.refinement) {
                    ReleaseType.Refinement.LIVE -> DetailSection.Albums.Category.LIVE
                    ReleaseType.Refinement.REMIX -> DetailSection.Albums.Category.REMIXES
                    null ->
                        when (it.releaseType) {
                            is ReleaseType.Album -> DetailSection.Albums.Category.ALBUMS
                            is ReleaseType.EP -> DetailSection.Albums.Category.EPS
                            is ReleaseType.Single -> DetailSection.Albums.Category.SINGLES
                            is ReleaseType.Compilation -> DetailSection.Albums.Category.COMPILATIONS
                            is ReleaseType.Soundtrack -> DetailSection.Albums.Category.SOUNDTRACKS
                            is ReleaseType.Mix -> DetailSection.Albums.Category.DJ_MIXES
                            is ReleaseType.Mixtape -> DetailSection.Albums.Category.MIXTAPES
                            is ReleaseType.Demo -> DetailSection.Albums.Category.DEMOS
                        }
                }
            }

        val validImplicitAlbums =
            artist.implicitAlbums.filter {
                (it.name as? org.oxycblt.musikr.tag.Name.Known)
                    ?.raw
                    ?.equals("WebDAV", ignoreCase = true) != true
            }
        if (validImplicitAlbums.isNotEmpty()) {
            val filteredImplicit =
                if (genreUid != null) {
                    val genreArtistAlbumUids = filteredSongs.map { it.album.uid }.toSet()
                    validImplicitAlbums.filter { it.uid in genreArtistAlbumUids }
                } else {
                    validImplicitAlbums
                }
            if (filteredImplicit.isNotEmpty()) {
                L.d("Implicit albums present, adding to list")
                grouping[DetailSection.Albums.Category.APPEARANCES] =
                    filteredImplicit.toMutableList()
            }
        }

        val sections =
            grouping.mapTo(mutableListOf<DetailSection>()) { (category, albums) ->
                DetailSection.Albums(category, ARTIST_ALBUM_SORT.albums(albums))
            }
        if (filteredSongs.isNotEmpty()) {
            val songs = DetailSection.Songs(listSettings.artistSongSort.songs(filteredSongs))
            sections.add(songs)
        }
        return Detail(artist, sections)
    }

    override fun genre(uid: Music.UID): Detail<Genre>? {
        val genre = musicRepository.library?.findGenre(uid) ?: return null
        // 三个标签各按各的依据排：专辑/艺术家此前用的是写死的常量，改设置完全没反应，
        // 只有曲目那栏跟着 genreSongSort 走。
        val artists = DetailSection.Artists(listSettings.genreArtistSort.artists(genre.artists))
        val albums =
            genre.songs
                .map { it.album }
                .distinctBy { it.uid }
                .let { listSettings.genreAlbumSort.albums(it) }
        val songs = DetailSection.Songs(listSettings.genreSongSort.songs(genre.songs))
        val sections = mutableListOf<DetailSection>(artists)
        if (albums.isNotEmpty()) {
            sections.add(DetailSection.Albums(DetailSection.Albums.Category.ALBUMS, albums))
        }
        sections.add(songs)
        return Detail(genre, sections)
    }

    override fun playlist(uid: Music.UID): Detail<Playlist>? {
        val playlist = musicRepository.library?.findPlaylist(uid) ?: return null
        if (playlist.songs.isNotEmpty()) {
            val songs = DetailSection.Songs(playlist.songs)
            return Detail(playlist, listOf(songs))
        }
        return Detail(playlist, listOf())
    }

    private companion object {
        val ARTIST_ALBUM_SORT = Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING)
    }
}

data class Detail<P : MusicParent>(val parent: P, val sections: List<DetailSection>)

sealed interface DetailSection {
    val order: Int
    val stringRes: Int

    abstract class PlainSection<T : Music> : DetailSection {
        abstract val items: List<T>
    }

    data class Artists(override val items: List<Artist>) : PlainSection<Artist>() {
        override val order = 0
        override val stringRes = R.string.lbl_artists
    }

    data class Albums(val category: Category, override val items: List<Album>) :
        PlainSection<Album>() {
        override val order = 1 + category.ordinal
        override val stringRes = category.stringRes

        enum class Category(@StringRes val stringRes: Int) {
            ALBUMS(R.string.lbl_albums),
            EPS(R.string.lbl_eps),
            SINGLES(R.string.lbl_singles),
            COMPILATIONS(R.string.lbl_compilations),
            SOUNDTRACKS(R.string.lbl_soundtracks),
            DJ_MIXES(R.string.lbl_mixes),
            MIXTAPES(R.string.lbl_mixtapes),
            DEMOS(R.string.lbl_demos),
            APPEARANCES(R.string.lbl_appears_on),
            LIVE(R.string.lbl_live_group),
            REMIXES(R.string.lbl_remix_group),
        }
    }

    data class Songs(override val items: List<Song>) : PlainSection<Song>() {
        override val order = 12
        override val stringRes = R.string.lbl_songs
    }

    data class Discs(val discs: Map<Disc?, List<Song>>) : DetailSection {
        override val order = 13
        override val stringRes = R.string.lbl_songs
    }
}

/** 标签条按这个归类挑区段：一首曲目区的碟片只是同一种内容的分组，不算独立标签。 */
enum class SectionKind {
    Albums,
    Artists,
    Songs,
}

val DetailSection.kind: SectionKind
    get() =
        when (this) {
            is DetailSection.Albums -> SectionKind.Albums
            is DetailSection.Artists -> SectionKind.Artists
            is DetailSection.Discs -> SectionKind.Songs
            // 剩下的 PlainSection 只有 Songs：抽象父类让 when 自己收不敛。
            else -> SectionKind.Songs
        }

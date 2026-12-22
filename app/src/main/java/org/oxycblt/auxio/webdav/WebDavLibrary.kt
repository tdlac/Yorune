/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibrary.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Path

class WebDavLibrary(
    override val songs: Collection<Song>,
    override val albums: Collection<Album>,
    override val artists: Collection<Artist>,
    override val genres: Collection<Genre> = emptyList(),
    override val playlists: Collection<Playlist> = emptyList(),
    override val albumArtists: Collection<Artist> = emptyList(),
    val sanitizedExtraRemovedCount: Int = 0,
) : Library {
    private val songUidMap = songs.associateBy { it.uid }
    private val albumUidMap = albums.associateBy { it.uid }
    private val artistUidMap = artists.associateBy { it.uid }
    private val genreUidMap = genres.associateBy { it.uid }
    private val albumArtistUidMap = albumArtists.associateBy { it.uid }
    private val songPathMap = songs.associateBy { it.path }

    override fun empty() = songs.isEmpty()

    override fun findSong(uid: Music.UID) = songUidMap[uid]

    override fun findSongByPath(path: Path) = songPathMap[path]

    override fun findAlbum(uid: Music.UID) = albumUidMap[uid]

    override fun findArtist(uid: Music.UID) = artistUidMap[uid]

    override fun findGenre(uid: Music.UID) = genreUidMap[uid]

    override fun findAlbumArtist(uid: Music.UID) = albumArtistUidMap[uid]

    override fun findPlaylist(uid: Music.UID) = null

    override fun findPlaylistByName(name: String) = null
}

object EmptyMutableLibrary : MutableLibrary {
    override val songs: Collection<Song> = emptyList()
    override val albums: Collection<Album> = emptyList()
    override val artists: Collection<Artist> = emptyList()
    override val genres: Collection<Genre> = emptyList()
    override val playlists: Collection<Playlist> = emptyList()

    override fun empty(): Boolean = true

    override fun findSong(uid: Music.UID): Song? = null

    override fun findSongByPath(path: Path): Song? = null

    override fun findAlbum(uid: Music.UID): Album? = null

    override fun findArtist(uid: Music.UID): Artist? = null

    override fun findGenre(uid: Music.UID): Genre? = null

    override fun findPlaylist(uid: Music.UID): Playlist? = null

    override fun findPlaylistByName(name: String): Playlist? = null

    override suspend fun createPlaylist(name: String, songs: List<Song>) = this

    override suspend fun renamePlaylist(playlist: Playlist, name: String) = this

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) = this

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) = this

    override suspend fun deletePlaylist(playlist: Playlist) = this
}

class MergedMutableLibrary(private val local: MutableLibrary, private val remote: WebDavLibrary) :
    MutableLibrary {
    private val localEmpty = local.empty()

    override val songs: Collection<Song> = if (localEmpty) remote.songs else local.songs + remote.songs
    override val albums: Collection<Album> = if (localEmpty) remote.albums else local.albums + remote.albums
    override val artists: Collection<Artist> = if (localEmpty) remote.artists else local.artists + remote.artists
    override val genres: Collection<Genre> = if (localEmpty) remote.genres else local.genres + remote.genres
    override val playlists: Collection<Playlist> =
        if (local.playlists.isEmpty()) emptyList()
        else local.playlists.map { MergedPlaylist(it, local, remote) }
    override val albumArtists: Collection<Artist> =
        if (localEmpty) remote.albumArtists else local.albumArtists + remote.albumArtists

    private val songUidMap by lazy(LazyThreadSafetyMode.PUBLICATION) { songs.associateBy { it.uid } }
    private val albumUidMap by lazy(LazyThreadSafetyMode.PUBLICATION) { albums.associateBy { it.uid } }
    private val artistUidMap by lazy(LazyThreadSafetyMode.PUBLICATION) { artists.associateBy { it.uid } }
    private val genreUidMap by lazy(LazyThreadSafetyMode.PUBLICATION) { genres.associateBy { it.uid } }
    private val albumArtistUidMap by lazy(LazyThreadSafetyMode.PUBLICATION) { albumArtists.associateBy { it.uid } }
    private val songPathMap by lazy(LazyThreadSafetyMode.PUBLICATION) { songs.associateBy { it.path } }

    override fun empty(): Boolean = songs.isEmpty()

    override fun findSong(uid: Music.UID): Song? =
        if (localEmpty) remote.findSong(uid) else (songUidMap[uid] ?: local.findSong(uid))

    override fun findSongByPath(path: Path): Song? =
        if (localEmpty) remote.findSongByPath(path) else (songPathMap[path] ?: local.findSongByPath(path))

    override fun findAlbum(uid: Music.UID): Album? =
        if (localEmpty) remote.findAlbum(uid) else (albumUidMap[uid] ?: local.findAlbum(uid))

    override fun findArtist(uid: Music.UID): Artist? =
        if (localEmpty) remote.findArtist(uid) else (artistUidMap[uid] ?: local.findArtist(uid))

    override fun findGenre(uid: Music.UID): Genre? =
        if (localEmpty) remote.findGenre(uid) else (genreUidMap[uid] ?: local.findGenre(uid))

    override fun findAlbumArtist(uid: Music.UID): Artist? =
        if (localEmpty) remote.findAlbumArtist(uid) else (albumArtistUidMap[uid] ?: local.findAlbumArtist(uid))

    override fun findPlaylist(uid: Music.UID): Playlist? =
        local.findPlaylist(uid)?.let { MergedPlaylist(it, local, remote) }

    override fun findPlaylistByName(name: String): Playlist? =
        local.findPlaylistByName(name)?.let { MergedPlaylist(it, local, remote) }

    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary {
        val newLocal = local.createPlaylist(name, songs)
        return MergedMutableLibrary(newLocal, remote)
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary {
        val newLocal = local.renamePlaylist(playlist, name)
        return MergedMutableLibrary(newLocal, remote)
    }

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val newLocal = local.addToPlaylist(playlist, songs)
        return MergedMutableLibrary(newLocal, remote)
    }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val newLocal = local.rewritePlaylist(playlist, songs)
        return MergedMutableLibrary(newLocal, remote)
    }

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary {
        val newLocal = local.deletePlaylist(playlist)
        return MergedMutableLibrary(newLocal, remote)
    }
}

/**
 * A local [Playlist] whose stored slots are resolved against [remote] in addition to [local].
 *
 * Slots persist as UIDs and the local library drops the ones it cannot resolve, which silently
 * hides WebDAV songs from the playlist — and deletes their rows the next time the playlist is
 * rewritten. [songUids] carries every slot in stored order, so resolution can look past the local
 * library.
 */
private class MergedPlaylist(
    private val delegate: Playlist,
    local: Library,
    remote: WebDavLibrary,
) : Playlist {
    override val uid = delegate.uid
    override val name = delegate.name
    override val songUids = delegate.songUids
    override val songs: List<Song> =
        songUids.mapNotNull { local.findSong(it) ?: remote.findSong(it) }
    override val durationMs = songs.sumOf { it.durationMs }
    override val covers = CoverCollection.from(songs.mapNotNull { it.cover })

    private val hashCode = 31 * (31 * uid.hashCode() + name.hashCode()) + songs.hashCode()

    override fun equals(other: Any?) =
        other is MergedPlaylist && uid == other.uid && name == other.name && songs == other.songs

    override fun hashCode() = hashCode

    override fun toString() = delegate.toString()
}

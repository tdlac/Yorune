/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * MergedPlaylistTest.kt is part of Auxio.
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

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.tag.Name

/**
 * 歌单槽位的跨库回补。本地图单存的是 UID 列表，本机扫不到的那一格（WebDAV 曲目）会被 [Playlist.songs]
 * 直接丢掉，于是曲目在界面上凭空消失、下次整表重写时连数据库行都被抹掉。合并层改成拿 [Playlist.songUids] 逐格先查本机、再查远端。
 */
class MergedPlaylistTest {
    private fun song(key: String) =
        mockk<Song> {
            every { uid } returns createMusicUid('s', key)
            every { durationMs } returns 1000L
            every { cover } returns null
            every { path } returns mockk()
        }

    /** 本地图库扫出来的那份歌单：只认得本机那一格，远端与已删除的都落在 [songUids] 的空洞里。 */
    private class StoredPlaylist(
        override val uid: Music.UID,
        override val name: Name.Known,
        override val songUids: List<Music.UID>,
        override val songs: List<Song>,
    ) : Playlist {
        override val durationMs = songs.sumOf { it.durationMs }
        override val covers = CoverCollection.from(songs.mapNotNull { it.cover })
    }

    private class LocalLibrary(private val tracks: List<Song>, private val lists: List<Playlist>) :
        MutableLibrary {
        override val songs = tracks
        override val albums: Collection<Album> = emptyList()
        override val artists: Collection<Artist> = emptyList()
        override val genres: Collection<Genre> = emptyList()
        override val playlists: Collection<Playlist> = lists

        override fun empty() = false

        override fun findSong(uid: Music.UID) = tracks.find { it.uid == uid }

        override fun findSongByPath(path: Path) = null

        override fun findAlbum(uid: Music.UID): Album? = null

        override fun findArtist(uid: Music.UID): Artist? = null

        override fun findGenre(uid: Music.UID): Genre? = null

        override fun findPlaylist(uid: Music.UID) = lists.find { it.uid == uid }

        override fun findPlaylistByName(name: String) = lists.find { it.name.raw == name }

        override suspend fun createPlaylist(name: String, songs: List<Song>) = this

        override suspend fun renamePlaylist(playlist: Playlist, name: String) = this

        override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) = this

        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) = this

        override suspend fun deletePlaylist(playlist: Playlist) = this
    }

    private val localTrack = song("local-track")
    private val remoteTrack = song("webdav-track")
    private val extraTrack = song("webdav-extra")
    private val goneUid = createMusicUid('s', "gone-track")
    private val playlistUid = createMusicUid('p', "mix")
    private val playlistName = mockk<Name.Known> { every { raw } returns "我的" }
    private val slotUids = listOf(localTrack.uid, remoteTrack.uid, goneUid)

    private fun stored(slots: List<Music.UID> = slotUids) =
        StoredPlaylist(playlistUid, playlistName, slots, listOf(localTrack))

    private fun mergedPlaylist(list: Playlist) =
        MergedMutableLibrary(
                LocalLibrary(listOf(localTrack), listOf(list)),
                WebDavLibrary(
                    songs = listOf(remoteTrack, extraTrack),
                    albums = emptyList(),
                    artists = emptyList(),
                ),
            )
            .playlists
            .toList()

    @Test
    fun `远端槽位按存储顺序补回来，哪边都没有的那格仍然跳过`() {
        val playlist = mergedPlaylist(stored()).single()

        assertEquals(listOf(localTrack, remoteTrack), playlist.songs)
        assertEquals(playlistUid, playlist.uid)
        assertEquals(playlistName, playlist.name)
        assertEquals(slotUids, playlist.songUids)
        assertEquals(2000L, playlist.durationMs)
    }

    @Test
    fun `findPlaylist 与 findPlaylistByName 走同一条回补路径`() {
        val merged =
            MergedMutableLibrary(
                LocalLibrary(listOf(localTrack), listOf(stored())),
                WebDavLibrary(
                    songs = listOf(remoteTrack, extraTrack),
                    albums = emptyList(),
                    artists = emptyList(),
                ),
            )

        assertEquals(listOf(localTrack, remoteTrack), merged.findPlaylist(playlistUid)?.songs)
        assertEquals(listOf(localTrack, remoteTrack), merged.findPlaylistByName("我的")?.songs)
    }

    @Test
    fun `槽位相同的两份歌单判等，免得每次扫库都被当成改动`() {
        assertEquals(mergedPlaylist(stored()), mergedPlaylist(stored()))
    }

    @Test
    fun `加歌后歌单判不等，否则界面不会刷新`() {
        assertNotEquals(mergedPlaylist(stored()), mergedPlaylist(stored(slotUids + extraTrack.uid)))
    }

    @Test
    fun `不接回补就只剩本机那一格，锁住这条线防的是自身`() {
        val delegate = stored()

        assertEquals(listOf(localTrack), delegate.songs)
        assertEquals(listOf(localTrack, remoteTrack), mergedPlaylist(delegate).single().songs)
    }
}

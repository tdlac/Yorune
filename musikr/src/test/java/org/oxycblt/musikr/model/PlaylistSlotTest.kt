/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaylistSlotTest.kt is part of Auxio.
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
 
package org.oxycblt.musikr.model

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.playlist.PlaylistFile
import org.oxycblt.musikr.playlist.PlaylistHandle
import org.oxycblt.musikr.playlist.SongPointer
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.playlist.interpret.PlaylistInterpreter
import org.oxycblt.musikr.playlist.interpret.PostPlaylist
import org.oxycblt.musikr.playlist.interpret.PrePlaylist
import org.oxycblt.musikr.playlist.interpret.PrePlaylistInfo
import org.oxycblt.musikr.tag.Name

/**
 * 歌单的槽位表（songUids）得和每次落库写入的内容一一对上：新建/改名/追加/整表重写四条路都要把它更新成数据库里 现在的样子，否则合并层拿它去远端库回补时，要么当场加进去的 WebDAV
 * 曲目算不出来，要么改个名字就把表弄丢。
 */
class PlaylistSlotTest {
    private val playlistName = mockk<Name.Known>()

    /** 模拟 Room 里的那张关联表：只存 UID，本地图库认不认得它无所谓。 */
    private class FakeHandle(override val uid: Music.UID) : PlaylistHandle {
        val persisted = mutableListOf<Music.UID>()

        override suspend fun rename(name: String) {}

        override suspend fun add(songs: List<Song>) {
            persisted.addAll(songs.map { it.uid })
        }

        override suspend fun rewrite(songs: List<Song>) {
            persisted.clear()
            persisted.addAll(songs.map { it.uid })
        }

        override suspend fun delete() {
            persisted.clear()
        }
    }

    private class FakeStored(private val handle: FakeHandle) : StoredPlaylists() {
        override suspend fun new(name: String, songs: List<Song>): PlaylistHandle {
            handle.persisted.clear()
            handle.persisted.addAll(songs.map { it.uid })
            return handle
        }

        override suspend fun read(): List<PlaylistFile> = emptyList()
    }

    private inner class FakeInterpreter : PlaylistInterpreter {
        override fun interpret(file: PlaylistFile) = throw AssertionError("读盘这条路径没用到")

        override fun interpret(name: String, handle: PlaylistHandle) =
            PostPlaylist(playlistName, name, handle)
    }

    private class Slots(
        override val prePlaylist: PrePlaylistInfo,
        override val songUids: List<Music.UID>,
        override val songs: List<Song>,
    ) : PlaylistCore

    private val localUid = Music.UID.auxio(Music.UID.Item.SONG)
    private val remoteUid = Music.UID.auxio(Music.UID.Item.SONG)
    private val extraUid = Music.UID.auxio(Music.UID.Item.SONG)
    private val slotUids = listOf(localUid, remoteUid)

    private fun song(which: Music.UID) =
        mockk<Song> {
            every { uid } returns which
            every { durationMs } returns 1000L
            every { cover } returns null
        }

    private val localSong = song(localUid)
    private val remoteSong = song(remoteUid)
    private val extraSong = song(extraUid)

    private val handle =
        FakeHandle(Music.UID.auxio(Music.UID.Item.PLAYLIST)).also { it.persisted.addAll(slotUids) }

    /** 本地图库扫出来的那份歌单：远端那一格解不出来，所以 songs 里只剩本机这一条。 */
    private val storedPlaylist =
        PlaylistImpl(
            Slots(
                PrePlaylist(playlistName, "mix", handle, slotUids.map { SongPointer.UID(it) }),
                slotUids,
                listOf(localSong),
            )
        )

    private fun library(vararg lists: PlaylistImpl) =
        LibraryImpl(
            emptySet(),
            emptySet(),
            emptySet(),
            emptySet(),
            setOf(*lists),
            FakeStored(handle),
            FakeInterpreter(),
        )

    @Test
    fun `追加时旧槽位保留、新槽位按顺序补在末尾`() = runBlocking {
        val updated =
            (library(storedPlaylist).addToPlaylist(storedPlaylist, listOf(remoteSong, extraSong))
                    as LibraryImpl)
                .playlists
                .single()

        assertEquals(slotUids + listOf(remoteUid, extraUid), updated.songUids)
        assertEquals(updated.songUids, handle.persisted)
    }

    @Test
    fun `整表重写把槽位表换成新内容，删掉的那格不再残留`() = runBlocking {
        val updated =
            (library(storedPlaylist).rewritePlaylist(storedPlaylist, listOf(localSong, extraSong))
                    as LibraryImpl)
                .playlists
                .single()

        assertEquals(listOf(localUid, extraUid), updated.songUids)
        assertEquals(updated.songUids, handle.persisted)
    }

    @Test
    fun `改名只动名字，槽位表原样留着`() = runBlocking {
        val updated =
            (library(storedPlaylist).renamePlaylist(storedPlaylist, "renamed") as LibraryImpl)
                .playlists
                .single()

        assertEquals(slotUids, updated.songUids)
        assertEquals(slotUids, handle.persisted)
    }

    @Test
    fun `新建歌单时当场传入的歌全进槽位表`() = runBlocking {
        val created =
            (library().createPlaylist("fresh", listOf(remoteSong, extraSong)) as LibraryImpl)
                .playlists
                .single()

        assertEquals(listOf(remoteUid, extraUid), created.songUids)
        assertEquals(created.songUids, handle.persisted)
    }
}

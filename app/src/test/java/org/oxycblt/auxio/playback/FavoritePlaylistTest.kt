/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FavoritePlaylistTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class FavoritePlaylistTest {
    private val context =
        mockk<Context> {
            every { getString(R.string.lbl_favorite_playlist) } returns "收藏"
        }

    @Test
    fun `favorite projection recognizes localized raw and legacy names`() {
        listOf("收藏", "Favorites", "我喜爱的音乐", "我喜欢的音乐").forEach { name ->
            val song = mockk<Song> { every { uid } returns createMusicUid("song:$name") }
            val playlist = playlist(name, listOf(song))
            val library = library(listOf(playlist("other", emptyList()), playlist))

            assertEquals(playlist, library.findFavoritesPlaylist(context))
            assertEquals(setOf(song.uid), library.favoriteSongUids(context))
        }
    }

    @Test
    fun `missing favorite playlist produces an empty projection`() {
        val library = library(listOf(playlist("歌单", emptyList())))

        assertNull(library.findFavoritesPlaylist(context))
        assertEquals(emptySet<Music.UID>(), library.favoriteSongUids(context))
    }

    private fun playlist(name: String, songs: List<Song>) =
        mockk<Playlist> {
            every { this@mockk.name } returns mockk<Name.Known> { every { raw } returns name }
            every { this@mockk.songs } returns songs
        }

    private fun library(playlists: List<Playlist>) =
        mockk<Library> { every { this@mockk.playlists } returns playlists }
}

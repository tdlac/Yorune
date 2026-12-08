/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumViewHolderDiffTest.kt is part of Auxio.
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

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Name

class AlbumViewHolderDiffTest {
    private val albumUid = createMusicUid('a', "work")
    private val songUid = createMusicUid('s', "track")
    private val albumName: Name.Known = mockk { every { raw } returns "Work" }
    private val songName: Name.Known = mockk { every { raw } returns "Track" }
    private val uri: Uri = mockk()
    private val cover: Cover = mockk { every { id } returns "cover" }

    @Test
    fun `unchanged WebDAV albums with the same UID have the same contents`() {
        val song = song(artist("CV"), "RJ01234567")
        val metadata = meta("RJ01234567", "CV A")
        val oldAlbum = album(song, cover, metadata)
        val newAlbum = album(song, cover, metadata)

        assertTrue(AlbumViewHolder.DIFF_CALLBACK.areItemsTheSame(oldAlbum, newAlbum))
        assertTrue(AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldAlbum, newAlbum))
    }

    @Test
    fun `same UID album rebinds when its cover changes`() {
        val song = song(artist("CV"), "RJ01234567")
        val oldAlbum = album(song, cover, meta("RJ01234567", "CV A"))
        val newCover: Cover = mockk { every { id } returns "new-cover" }
        val newAlbum = album(song, newCover, meta("RJ01234567", "CV A"))

        assertFalse(AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldAlbum, newAlbum))
    }

    @Test
    fun `same UID album rebinds when DLsite metadata changes`() {
        val song = song(artist("CV"), "RJ01234567")
        val oldAlbum = album(song, cover, meta("RJ01234567", "CV A"))
        val newAlbum = album(song, cover, meta("RJ01234567", "CV B"))

        assertFalse(AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldAlbum, newAlbum))
    }

    @Test
    fun `same UID album rebinds when local song CV changes`() {
        val oldAlbum = album(song(artist("CV A"), null), cover, null)
        val newAlbum = album(song(artist("CV B"), null), cover, null)

        assertFalse(AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldAlbum, newAlbum))
    }

    @Test
    fun `same UID album rebinds when local RJ changes`() {
        val oldAlbum = album(song(emptyList(), "RJ01234567"), cover, null)
        val newAlbum = album(song(emptyList(), "RJ07654321"), cover, null)

        assertFalse(AlbumViewHolder.DIFF_CALLBACK.areContentsTheSame(oldAlbum, newAlbum))
    }

    private fun album(song: WebDavSong, cover: Cover, meta: DoujinMeta?): WebDavAlbum =
        WebDavAlbum(
            uid = albumUid,
            name = albumName,
            songs = listOf(song),
            artists = emptyList(),
            covers = CoverCollection.from(listOf(cover)),
            doujinMeta = meta,
        )

    private fun song(artists: List<Artist>, rjCode: String?): WebDavSong =
        WebDavSong(
            uid = songUid,
            name = songName,
            track = 1,
            uri = uri,
            path = mockk(),
            format = mockk(),
            size = 0,
            durationMs = 1000,
            album = mockk(),
            artists = artists,
            rjCode = rjCode,
        )

    private fun artist(vararg names: String): List<Artist> =
        names.map { name ->
            mockk<Artist>().also {
                every { it.name } returns mockk<Name.Known> { every { raw } returns name }
            }
        }

    private fun meta(productId: String, cv: String): DoujinMeta =
        mockk<DoujinMeta>().also {
            every { it.productId } returns productId
            every { it.cv } returns listOf(cv)
        }
}

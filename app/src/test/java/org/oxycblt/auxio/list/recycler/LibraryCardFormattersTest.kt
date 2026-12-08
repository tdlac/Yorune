/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryCardFormattersTest.kt is part of Auxio.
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
import android.content.res.Resources
import android.text.format.DateUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.AlbumCardField
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentStats
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SongMetaSnapshot
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class LibraryCardFormattersTest {
    private val resources = mockk<Resources>(relaxed = true)
    private val context =
        mockk<Context>(relaxed = true) {
            every { getString(R.string.fmt_compact_meta_bookmarks_count, any()) } answers
                {
                    val count = secondArg<Array<out Any>>().first() as Int
                    "${count}书签"
                }
            every { resources } returns this@LibraryCardFormattersTest.resources
        }

    @Before
    fun setUp() {
        mockkStatic(DateUtils::class)
        every { DateUtils.formatElapsedTime(any()) } returns "01:30"
        mockkObject(DoujinAggregator)
        every { DoujinAggregator.metaOf(any()) } returns null
        every { DoujinAggregator.circleOf(any()) } returns null
        every { DoujinAggregator.cvsOf(any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        unmockkObject(DoujinAggregator)
        unmockkStatic(DateUtils::class)
    }

    @Test
    fun `bookmark summary uses the newest non-empty remark`() {
        val song = mockk<Song> { every { uid } returns createMusicUid("song:one") }
        val bookmarks =
            listOf(
                bookmark("old", "old note", 1L),
                bookmark("new", "new note", 3L),
                bookmark("blank", "   ", 4L),
            )
        val config = SongViewConfig(subtitleFields = listOf(AlbumCardField.BOOKMARK_SUMMARY))
        val snapshot =
            SongMetaSnapshot(songBookmarksMap = mapOf(song.uid.toString() to bookmarks))

        val display =
            LibraryCardFormatters.song(context, song, config, snapshot, Sort.Mode.ByName)

        assertEquals("3书签 · new note", display.subtitle)
        assertEquals(emptyList<String>(), display.badges)
    }

    @Test
    fun `bookmark summary shows only the count when every remark is blank`() {
        val song = mockk<Song> { every { uid } returns createMusicUid("song:one") }
        val bookmarks = listOf(bookmark("blank", "", 1L))
        val config = SongViewConfig(subtitleFields = listOf(AlbumCardField.BOOKMARK_SUMMARY))
        val snapshot =
            SongMetaSnapshot(songBookmarksMap = mapOf(song.uid.toString() to bookmarks))

        val display =
            LibraryCardFormatters.song(context, song, config, snapshot, Sort.Mode.ByName)

        assertEquals("1书签", display.subtitle)
    }

    @Test
    fun `missing bookmarks and empty subtitle selection render no subtitle`() {
        val song = mockk<Song> { every { uid } returns createMusicUid("song:one") }

        val noBookmarks =
            LibraryCardFormatters.song(
                context,
                song,
                SongViewConfig(subtitleFields = listOf(AlbumCardField.BOOKMARK_SUMMARY)),
                SongMetaSnapshot(),
                Sort.Mode.ByName,
            )
        val hidden =
            LibraryCardFormatters.song(
                context,
                song,
                SongViewConfig(subtitleFields = emptyList()),
                SongMetaSnapshot(),
                Sort.Mode.ByName,
            )

        assertNull(noBookmarks.subtitle)
        assertNull(hidden.subtitle)
    }

    @Test
    fun `parent follow sort reads purchase date and circle from the snapshot`() {
        val parent = mockk<MusicParent> { every { uid } returns createMusicUid("parent:one") }
        val snapshot =
            ParentMetaSnapshot(
                statsMap =
                    mapOf(
                        parent.uid.toString() to
                            ParentStats(
                                albumCount = 2,
                                songCount = 3,
                                totalDurationMs = 0L,
                                totalSpendJpy = null,
                                latestReleaseDate = "2025-01-02",
                                latestAddedMs = null,
                                purchaseDate = "2024-03-05",
                                circle = "Circle A",
                            )
                    )
            )
        val config = ParentViewConfig(subtitleFields = listOf(AlbumCardField.SORT_BASIS))

        fun subtitle(mode: Sort.Mode) =
            LibraryCardFormatters.parent(
                    context,
                    parent,
                    MusicType.ALBUM_ARTISTS,
                    config,
                    snapshot,
                    mode,
                )
                .subtitle

        assertEquals("2025/01/02", subtitle(Sort.Mode.ByDate))
        assertEquals("2024/03/05", subtitle(Sort.Mode.ByPurchaseDate))
        assertEquals("Circle A", subtitle(Sort.Mode.ByCircle))
        assertNull(subtitle(Sort.Mode.ByName))
    }

    @Test
    fun `song follow sort resolves every unified basis without blank placeholders`() {
        val song = mockk<Song>(relaxed = true)
        val album = mockk<Album>(relaxed = true)
        val artist = mockk<Artist>(relaxed = true)
        every { song.uid } returns createMusicUid("song:one")
        every { song.album } returns album
        every { song.artists } returns listOf(artist)
        every { song.durationMs } returns 90_000L
        every { song.addedMs } returns 1_700_000_000_000L
        every { album.songs } returns listOf(song)
        every { album.dates } returns null
        every { artist.name } returns known("CV A")
        val meta = mockk<DoujinMeta>(relaxed = true)
        every { meta.releaseDate } returns "2024-03-05"
        every { meta.purchaseDate } returns "2024/4/6"
        every { meta.spendJpy } returns 1200
        every { DoujinAggregator.metaOf(album) } returns meta
        every { DoujinAggregator.circleOf(album) } returns "Circle A"
        every {
            resources.getQuantityString(R.plurals.fmt_album_count, 1, 1)
        } returns "1 album"
        every {
            resources.getQuantityString(R.plurals.fmt_song_count, 1, 1)
        } returns "1 song"
        val config = SongViewConfig(subtitleFields = listOf(AlbumCardField.SORT_BASIS))
        val expected =
            mapOf(
                Sort.Mode.ByName to null,
                Sort.Mode.ByArtist to "CV A",
                Sort.Mode.ByDate to "2024/03/05",
                Sort.Mode.ByPurchaseDate to "2024/04/06",
                Sort.Mode.ByDateAdded to
                    SortBasis.displayDate(SortBasis.formatDay(1_700_000_000_000L)),
                Sort.Mode.ByDuration to 90_000L.formatDurationMs(false),
                Sort.Mode.ByCount to "1 song",
                Sort.Mode.ByAlbumCount to "1 album",
                Sort.Mode.BySpend to "¥1200",
                Sort.Mode.ByCircle to "Circle A",
            )

        expected.forEach { (mode, value) ->
            assertEquals(
                value,
                LibraryCardFormatters.song(
                        context,
                        song,
                        config,
                        SongMetaSnapshot(),
                        mode,
                    )
                    .subtitle,
            )
        }
    }

    private fun bookmark(id: String, note: String, createdAt: Long) =
        BookmarkStore.Bookmark(
            id = id,
            songUid = "song",
            positionMs = 0L,
            note = note,
            createdAt = createdAt,
        )

    private fun known(name: String): Name.Known =
        mockk<Name.Known>(relaxed = true).also { every { it.raw } returns name }
}

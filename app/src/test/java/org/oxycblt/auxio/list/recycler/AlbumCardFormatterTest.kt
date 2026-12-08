/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumCardFormatterTest.kt is part of Auxio.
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
import android.text.format.DateUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.AlbumCardField
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class AlbumCardFormatterTest {
    private val context = mockk<Context>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(DateUtils::class)
        every { DateUtils.formatElapsedTime(any()) } returns "01:30"
        mockkObject(DoujinAggregator)
        every { DoujinAggregator.circleOf(any()) } returns null
        every { DoujinAggregator.cvsOf(any()) } returns emptyList()
        every { DoujinAggregator.metaOf(any()) } returns null
    }

    @After
    fun tearDown() {
        unmockkObject(DoujinAggregator)
        unmockkStatic(DateUtils::class)
    }

    @Test
    fun `missing DLsite metadata falls back to local artists and RJ in album name`() {
        val first = song("s1", artist("CV A"), artist("CV B"))
        val second = song("s2", artist("CV A"))
        val album =
            album(
                name = "Local work RJ01234567",
                artists = listOf(artist("Local circle")),
                songs = listOf(first, second),
            )

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = listOf(AlbumCardField.CIRCLE),
                    badgeFields = listOf(AlbumCardField.CV, AlbumCardField.RJ_CODE),
                ),
                AlbumCardSnapshot(),
            )

        assertEquals("Local circle", display.subtitle)
        assertEquals(listOf("CV A / CV B", "RJ01234567"), display.badges)
    }

    @Test
    fun `missing DLsite metadata falls back to RJ in local song path`() {
        val first = song("s1")
        every { first.path.toString() } returns "/music/RJ01234567/track01.flac"
        val album = album(name = "Local work", artists = emptyList(), songs = listOf(first))

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = emptyList(),
                    badgeFields = listOf(AlbumCardField.RJ_CODE),
                ),
                AlbumCardSnapshot(),
            )

        assertEquals(listOf("RJ01234567"), display.badges)
    }

    @Test
    fun `missing fields are hidden instead of occupying badge slots`() {
        val album = album(name = "No metadata", artists = emptyList(), songs = emptyList())

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = listOf(AlbumCardField.CIRCLE),
                    badgeFields =
                        listOf(
                            AlbumCardField.CIRCLE,
                            AlbumCardField.RJ_CODE,
                            AlbumCardField.RATING,
                            AlbumCardField.PROGRESS,
                            AlbumCardField.BOOKMARKS,
                        ),
                ),
                AlbumCardSnapshot(),
            )

        assertNull(display.subtitle)
        assertEquals(emptyList<String>(), display.badges)
    }

    @Test
    fun `snapshot values render in configured order with a two badge cap`() {
        val first = song("s1")
        val second = song("s2")
        val album = album(name = "Snapshot", artists = emptyList(), songs = listOf(first, second))
        val key = album.uid.toString()
        every { context.getString(R.string.fmt_album_card_completed) } returns "已听完"

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = emptyList(),
                    badgeFields =
                        listOf(
                            AlbumCardField.RATING,
                            AlbumCardField.PROGRESS,
                            AlbumCardField.BOOKMARKS,
                        ),
                ),
                AlbumCardSnapshot(
                    progressMap =
                        mapOf(
                            key to
                                WorkProgressStore.Progress(
                                    second.uid.toString(),
                                    1L,
                                    setOf(first.uid.toString(), second.uid.toString()),
                                )
                        ),
                    bookmarkCountMap = mapOf(key to 3),
                    ratingMap = mapOf(key to 4.5f),
                ),
            )

        assertNull(display.subtitle)
        assertEquals(listOf("★4.5", "已听完"), display.badges)
    }

    @Test
    fun `progress count ignores heard tracks removed from the album`() {
        val removed = song("removed")
        val heard = song("heard")
        val unplayed = song("unplayed")
        val album =
            album(name = "Changed album", artists = emptyList(), songs = listOf(heard, unplayed))
        val key = album.uid.toString()
        every { context.getString(R.string.fmt_album_card_progress, 1, 2) } returns "1/2"

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = emptyList(),
                    badgeFields = listOf(AlbumCardField.PROGRESS),
                ),
                AlbumCardSnapshot(
                    progressMap =
                        mapOf(
                            key to
                                WorkProgressStore.Progress(
                                    heard.uid.toString(),
                                    1L,
                                    setOf(removed.uid.toString(), heard.uid.toString()),
                                )
                        )
                ),
            )

        assertEquals(listOf("1/2"), display.badges)
    }

    @Test
    fun `progress is hidden when all remaining tracks are unplayed`() {
        val removed = song("removed")
        val unplayed = song("unplayed")
        val album = album(name = "Changed album", artists = emptyList(), songs = listOf(unplayed))
        val key = album.uid.toString()

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields = emptyList(),
                    badgeFields = listOf(AlbumCardField.PROGRESS),
                ),
                AlbumCardSnapshot(
                    progressMap =
                        mapOf(
                            key to
                                WorkProgressStore.Progress(
                                    removed.uid.toString(),
                                    1L,
                                    setOf(removed.uid.toString()),
                                )
                        )
                ),
            )

        assertEquals(emptyList<String>(), display.badges)
        verify(exactly = 0) { context.getString(R.string.fmt_album_card_progress, any(), any()) }
    }

    @Test
    fun `configured subtitles append values in order and follow the current sort`() {
        val album =
            album(
                name = "Sorted work",
                artists = listOf(artist("Local circle")),
                songs = listOf(song("s1")),
            )
        every { album.durationMs } returns 90 * 60 * 1000L

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(
                    subtitleFields =
                        listOf(
                            AlbumCardField.CIRCLE,
                            AlbumCardField.SORT_BASIS,
                        )
                ),
                AlbumCardSnapshot(),
                Sort.Mode.ByDuration,
            )

        assertEquals(
            "Local circle · ${(90 * 60 * 1000L).formatDurationMs(false)}",
            display.subtitle,
        )
    }

    @Test
    fun `album count field renders a single work`() {
        val album = album(name = "One work", artists = emptyList(), songs = emptyList())
        every {
            context.resources.getQuantityString(R.plurals.fmt_album_count, 1, 1)
        } returns "1 album"

        val display =
            AlbumCardFormatter.format(
                context,
                album,
                AlbumViewConfig(subtitleFields = listOf(AlbumCardField.ALBUM_COUNT)),
                AlbumCardSnapshot(),
            )

        assertEquals("1 album", display.subtitle)
    }

    private fun album(name: String, artists: List<Artist>, songs: List<Song>): Album =
        mockk<Album>(relaxed = true).also {
            every { it.uid } returns createMusicUid('a', name)
            every { it.name } returns known(name)
            every { it.artists } returns artists
            every { it.songs } returns songs
        }

    private fun song(id: String, vararg artists: Artist): Song =
        mockk<Song>(relaxed = true).also {
            every { it.uid } returns createMusicUid('s', id)
            every { it.artists } returns artists.toList()
            every { it.uri } returns mockk()
        }

    private fun artist(name: String): Artist =
        mockk<Artist>(relaxed = true).also { every { it.name } returns known(name) }

    private fun known(name: String): Name.Known =
        mockk<Name.Known>(relaxed = true).also { every { it.raw } returns name }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeViewModelSnapshotTest.kt is part of Auxio.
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

package org.oxycblt.auxio.home

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oxycblt.auxio.list.ParentStats
import org.oxycblt.auxio.list.SongFilter
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Name

class HomeViewModelSnapshotTest {
    @Test
    fun `song filters preserve order and combine no extra conditions`() {
        val first = song("first")
        val second = song("second")
        val third = song("third")
        val songs = listOf(first, second, third)
        val favorites = setOf(first.uid, third.uid)
        val bookmarks = setOf(second.uid.toString(), third.uid.toString())

        assertEquals(songs, filterSongs(songs, SongFilter.ALL, favorites, bookmarks))
        assertEquals(
            listOf(first, third),
            filterSongs(songs, SongFilter.FAVORITE, favorites, bookmarks),
        )
        assertEquals(
            listOf(second, third),
            filterSongs(songs, SongFilter.BOOKMARKED, favorites, bookmarks),
        )
    }

    @Test
    fun `parent stats deduplicate songs and albums and aggregate latest metadata`() {
        val firstAlbum =
            album(
                "first",
                spend = 1000,
                releaseFromRecord = "2024/3/5",
                purchaseDate = "2024/3/5",
                circle = "Circle B",
                added = 1000L,
            )
        val secondAlbum =
            album(
                "second",
                spend = 500,
                releaseFromRecord = null,
                purchaseDate = "2023-12-01",
                circle = "Circle A",
                tagDate = Date.from(2025, 1, 2),
                added = 5000L,
            )
        val firstSong = song("first-song", firstAlbum, 1000L)
        val secondSong = song("second-song", firstAlbum, 2000L)
        val thirdSong = song("third-song", secondAlbum, 3000L)
        val artist =
            parent(
                "artist",
                listOf(firstSong, firstSong, secondSong, thirdSong),
            )
        val genre = genre("genre", listOf(thirdSong))
        val library =
            mockk<Library> {
                every { albumArtists } returns emptyList()
                every { artists } returns listOf(artist)
                every { genres } returns listOf(genre)
            }

        val snapshot = buildParentMetaSnapshot(library)

        assertEquals(
            ParentStats(
                albumCount = 2,
                songCount = 3,
                totalDurationMs = 6000L,
                totalSpendJpy = 1500,
                latestReleaseDate = "2025-01-02",
                latestAddedMs = 5000L,
                purchaseDate = "2023-12-01",
                circle = "Circle A",
            ),
            snapshot.statsMap[artist.uid.toString()],
        )
        assertEquals(
            ParentStats(
                albumCount = 1,
                songCount = 1,
                totalDurationMs = 3000L,
                totalSpendJpy = 500,
                latestReleaseDate = "2025-01-02",
                latestAddedMs = 5000L,
                purchaseDate = "2023-12-01",
                circle = "Circle A",
            ),
            snapshot.statsMap[genre.uid.toString()],
        )
    }

    @Test
    fun `parent stats leave unknown money and dates null`() {
        val album = album("unknown", spend = null, releaseFromRecord = null, added = 0L)
        val artist = parent("artist", listOf(song("song", album, 0L)))
        val library =
            mockk<Library> {
                every { albumArtists } returns listOf(artist)
                every { artists } returns emptyList()
                every { genres } returns emptyList()
            }

        val stats = buildParentMetaSnapshot(library).statsMap.getValue(artist.uid.toString())

        assertEquals(1, stats.albumCount)
        assertEquals(1, stats.songCount)
        assertEquals(0L, stats.totalDurationMs)
        assertNull(stats.totalSpendJpy)
        assertNull(stats.latestReleaseDate)
        assertNull(stats.latestAddedMs)
        assertNull(stats.purchaseDate)
        assertNull(stats.circle)
    }

    private fun song(key: String, parentAlbum: Album? = null, durationMs: Long = 0L) =
        mockk<Song> {
            every { uid } returns createMusicUid("song:$key")
            every { album } returns (parentAlbum ?: album("album:$key"))
            every { this@mockk.durationMs } returns durationMs
        }

    private fun genre(key: String, songs: List<Song>) =
        mockk<Genre> {
            every { uid } returns createMusicUid("genre:$key")
            every { this@mockk.songs } returns songs
        }

    private fun parent(key: String, songs: List<Song>) =
        mockk<Artist> {
            every { uid } returns createMusicUid("artist:$key")
            every { this@mockk.songs } returns songs
        }

    private fun album(
        key: String,
        spend: Int? = null,
        releaseFromRecord: String? = null,
        purchaseDate: String = "",
        circle: String = "",
        tagDate: Date? = null,
        added: Long = 0L,
    ) =
        mockk<WebDavAlbum> {
            every { uid } returns createMusicUid("album:$key")
            every { doujinMeta } returns
                if (releaseFromRecord != null || purchaseDate.isNotBlank() || circle.isNotBlank()) {
                    meta(
                        productId = "RJ$key",
                        releaseDate = releaseFromRecord.orEmpty(),
                        purchaseDate = purchaseDate,
                        circle = circle,
                        spend = spend,
                    )
                } else {
                    null
                }
            every { dates } returns tagDate?.let { Date.Range(it, it) }
            every { addedMs } returns added
        }

    private fun meta(
        productId: String,
        releaseDate: String,
        purchaseDate: String,
        circle: String,
        spend: Int?,
    ) =
        DoujinMeta(
            productId = productId,
            title = "",
            sellerCircle = circle,
            origCircle = circle,
            origCircleNormkey = "",
            origCircleId = "",
            cv = emptyList(),
            releaseDate = releaseDate,
            purchaseDate = purchaseDate,
            officialPriceJpy = spend,
            paidJpy = null,
            sections = emptyList(),
            castNames = emptyList(),
            seriesName = "",
            workType = "",
            onSale = false,
            circleWorkCount = 0,
        )
}

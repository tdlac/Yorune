/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LibraryViewConfigTest.kt is part of Auxio.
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

package org.oxycblt.auxio.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.list.recycler.LibraryCardFormatters
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicType

class LibraryViewConfigTest {
    @Test
    fun `parent configs round trip ordered fields and normalize duplicates`() {
        val config =
            ParentViewConfig(
                density = AlbumViewDensity.COMPACT,
                subtitleFields =
                    listOf(
                        AlbumCardField.ALBUM_COUNT,
                        AlbumCardField.ALBUM_COUNT,
                        AlbumCardField.DURATION,
                        AlbumCardField.SPEND,
                    ),
                badgeFields =
                    listOf(
                        AlbumCardField.SORT_BASIS,
                        AlbumCardField.SONG_COUNT,
                        AlbumCardField.SONG_COUNT,
                    ),
            )

        assertEquals(
            config.copy(
                subtitleFields = listOf(AlbumCardField.ALBUM_COUNT, AlbumCardField.DURATION),
                badgeFields = listOf(AlbumCardField.SORT_BASIS, AlbumCardField.SONG_COUNT),
            ),
            ParentViewConfigCodec.decode(ParentViewConfigCodec.encode(config)),
        )
    }

    @Test
    fun `song configs round trip filters and ordered subtitles`() {
        SongFilter.entries.forEach { filter ->
            val config =
                SongViewConfig(
                    density = AlbumViewDensity.COMPACT,
                    filter = filter,
                    subtitleFields =
                        listOf(AlbumCardField.BOOKMARK_SUMMARY, AlbumCardField.ALBUM),
                )

            assertEquals(config, SongViewConfigCodec.decode(SongViewConfigCodec.encode(config)))
        }
    }

    @Test
    fun `malformed unknown and oversized configs fall back to defaults`() {
        val invalidParent =
            listOf(
                null,
                "",
                "bad",
                "1|999|45344|45345",
                "1|45312|45344,45345,45346|",
                "1|45312|45344|45345,45346,45347",
                "1|45312|45344,45345|".repeat(20),
            )
        invalidParent.forEach { raw ->
            assertEquals(ParentViewConfig.DEFAULT, ParentViewConfigCodec.decode(raw))
        }

        val invalidSong =
            listOf(
                null,
                "",
                "bad",
                "1|999|45312|45344",
                "1|45312|999|45344",
                "1|45312|45312|45344,45345,45346",
                "1|45312|45312|45344,45345|".repeat(20),
            )
        invalidSong.forEach { raw ->
            assertEquals(SongViewConfig.DEFAULT, SongViewConfigCodec.decode(raw))
        }
    }

    @Test
    fun `field pools keep songs without grids or cover badges`() {
        val songFields = libraryFieldsFor(MusicType.SONGS)

        assertEquals(
            listOf(
                AlbumCardField.ALBUM,
                AlbumCardField.CIRCLE,
                AlbumCardField.ARTISTS,
                AlbumCardField.DURATION,
                AlbumCardField.AUDIO_SPEC,
                AlbumCardField.RJ_CODE,
                AlbumCardField.BOOKMARK_SUMMARY,
                AlbumCardField.SORT_BASIS,
            ),
            songFields,
        )
        assertTrue(libraryFieldsFor(MusicType.DISCOVER).isEmpty())
        assertTrue(libraryFieldsFor(MusicType.PLAYLISTS).isEmpty())
    }

    @Test
    fun `configs discard fields that are meaningless for their tab`() {
        val album =
            AlbumViewConfig(
                subtitleFields = listOf(AlbumCardField.ALBUM, AlbumCardField.CIRCLE),
                badgeFields = listOf(AlbumCardField.RATING, AlbumCardField.ARTISTS),
            )
        assertEquals(
            album.copy(
                subtitleFields = listOf(AlbumCardField.CIRCLE),
                badgeFields = listOf(AlbumCardField.RATING),
            ),
            album.normalizedFor(MusicType.ALBUMS),
        )

        val genre =
            ParentViewConfig(
                subtitleFields = listOf(AlbumCardField.SPEND, AlbumCardField.SONG_COUNT),
                badgeFields = listOf(AlbumCardField.CV, AlbumCardField.ALBUM_COUNT),
            )
        assertEquals(
            genre.copy(
                subtitleFields = listOf(AlbumCardField.SONG_COUNT),
                badgeFields = listOf(AlbumCardField.ALBUM_COUNT),
            ),
            genre.normalizedFor(MusicType.GENRES),
        )
    }

    @Test
    fun `album field pool covers every sort basis exposed by the unified menu`() {
        val albumFields = libraryFieldsFor(MusicType.ALBUMS)

        Sort.Mode.UNIFIED_MODES.forEach { mode ->
            if (mode != Sort.Mode.ByName) {
                assertTrue(
                    "Missing field for $mode",
                    LibraryCardFormatters.sortBasisField(MusicType.ALBUMS, mode) in
                        albumFields,
                )
            }
        }
    }

    @Test
    fun `follow sort maps unified modes to their display fields`() {
        val common =
            mapOf(
                Sort.Mode.ByName to null,
                Sort.Mode.BySpend to AlbumCardField.SPEND,
                Sort.Mode.ByAlbumCount to AlbumCardField.ALBUM_COUNT,
                Sort.Mode.ByDate to AlbumCardField.RELEASE_DATE,
                Sort.Mode.ByPurchaseDate to AlbumCardField.PURCHASE_DATE,
                Sort.Mode.ByDateAdded to AlbumCardField.DATE_ADDED,
                Sort.Mode.ByDuration to AlbumCardField.DURATION,
                Sort.Mode.ByCount to AlbumCardField.SONG_COUNT,
                Sort.Mode.ByCircle to AlbumCardField.CIRCLE,
            )
        val albumExpected = common + (Sort.Mode.ByArtist to AlbumCardField.CV)
        val songExpected = common + (Sort.Mode.ByArtist to AlbumCardField.ARTISTS)
        val parentExpected = common + (Sort.Mode.ByArtist to null)

        Sort.Mode.UNIFIED_MODES.forEach { mode ->
            assertEquals(
                albumExpected[mode],
                LibraryCardFormatters.sortBasisField(MusicType.ALBUMS, mode),
            )
            assertEquals(
                songExpected[mode],
                LibraryCardFormatters.sortBasisField(MusicType.SONGS, mode),
            )
            assertEquals(
                parentExpected[mode],
                LibraryCardFormatters.sortBasisField(MusicType.ALBUM_ARTISTS, mode),
            )
            assertEquals(
                parentExpected[mode],
                LibraryCardFormatters.sortBasisField(MusicType.ARTISTS, mode),
            )
            assertEquals(
                parentExpected[mode],
                LibraryCardFormatters.sortBasisField(MusicType.GENRES, mode),
            )
        }
    }
}

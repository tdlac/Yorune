/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumViewConfigTest.kt is part of Auxio.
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

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.home.projectAlbumRatings
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.review.UserReview
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song

class AlbumViewConfigTest {
    @Test
    fun `config codec round trips every choice including no badges`() {
        val configs =
            listOf(
                AlbumViewConfig.DEFAULT,
                AlbumViewConfig(
                    density = AlbumViewDensity.COMPACT,
                    listenFilter = AlbumListenFilter.COMPLETED,
                    subtitleFields = emptyList(),
                    badgeFields = emptyList(),
                ),
                AlbumViewConfig(
                    subtitleFields = listOf(AlbumCardField.RJ_CODE),
                    badgeFields =
                        listOf(AlbumCardField.BOOKMARKS, AlbumCardField.CIRCLE, AlbumCardField.CV),
                ),
            )

        configs.forEach { config ->
            assertEquals(
                AlbumViewConfig.normalized(config),
                AlbumViewConfigCodec.decode(AlbumViewConfigCodec.encode(config)),
            )
        }
    }

    @Test
    fun `badge fields are ordered deduplicated and capped at two`() {
        val normalized =
            AlbumViewConfig.normalized(
                AlbumViewConfig(
                    badgeFields =
                        listOf(
                            AlbumCardField.BOOKMARKS,
                            AlbumCardField.CIRCLE,
                            AlbumCardField.BOOKMARKS,
                            AlbumCardField.DURATION,
                        )
                )
            )

        assertEquals(
            listOf(AlbumCardField.BOOKMARKS, AlbumCardField.CIRCLE),
            normalized.badgeFields,
        )
    }

    @Test
    fun `subtitle fields preserve order and are deduplicated and capped at two`() {
        val normalized =
            AlbumViewConfig.normalized(
                AlbumViewConfig(
                    subtitleFields =
                        listOf(
                            AlbumCardField.CV,
                            AlbumCardField.RJ_CODE,
                            AlbumCardField.CV,
                            AlbumCardField.DURATION,
                        )
                )
            )

        assertEquals(
            listOf(AlbumCardField.CV, AlbumCardField.RJ_CODE),
            normalized.subtitleFields,
        )
    }

    @Test
    fun `every field codec round trips in either slot`() {
        AlbumCardField.entries.forEach { field ->
            val config =
                AlbumViewConfig(
                    subtitleFields = listOf(field),
                    badgeFields = listOf(field),
                )

            assertEquals(config, AlbumViewConfigCodec.decode(AlbumViewConfigCodec.encode(config)))
        }
    }

    @Test
    fun `version one migrates every single subtitle choice without losing badges`() {
        AlbumSubtitleField.entries.forEach { field ->
            val badges = listOf(AlbumCardField.RATING, AlbumCardField.PROGRESS)
            val raw =
                "1|${AlbumViewDensity.COMFORTABLE.code}|${AlbumListenFilter.COMPLETED.code}|" +
                    "${field.code}|${badges.joinToString(",") { it.code.toString() }}"
            val expectedSubtitles =
                when (field) {
                    AlbumSubtitleField.NONE -> emptyList()
                    AlbumSubtitleField.CIRCLE -> listOf(AlbumCardField.CIRCLE)
                    AlbumSubtitleField.CV -> listOf(AlbumCardField.CV)
                    AlbumSubtitleField.RJ_CODE -> listOf(AlbumCardField.RJ_CODE)
                    AlbumSubtitleField.DURATION -> listOf(AlbumCardField.DURATION)
                    AlbumSubtitleField.PROGRESS -> listOf(AlbumCardField.PROGRESS)
                }

            assertEquals(
                AlbumViewConfig(
                    density = AlbumViewDensity.COMFORTABLE,
                    listenFilter = AlbumListenFilter.COMPLETED,
                    subtitleFields = expectedSubtitles,
                    badgeFields = badges,
                ),
                AlbumViewConfigCodec.decode(raw),
            )
        }
    }

    @Test
    fun `config codec round trips every groupBy choice and migrates version two`() {
        AlbumGroupBy.entries.forEach { groupBy ->
            val config =
                AlbumViewConfig(
                    density = AlbumViewDensity.COMPACT,
                    listenFilter = AlbumListenFilter.IN_PROGRESS,
                    subtitleFields = listOf(AlbumCardField.CV),
                    badgeFields = listOf(AlbumCardField.RATING),
                    groupBy = groupBy,
                )
            assertEquals(config, AlbumViewConfigCodec.decode(AlbumViewConfigCodec.encode(config)))
        }

        val v2Raw =
            "2|${AlbumViewDensity.COMPACT.code}|${AlbumListenFilter.UNPLAYED.code}|" +
                "${AlbumCardField.CIRCLE.code}|${AlbumCardField.RATING.code}"
        assertEquals(
            AlbumViewConfig(
                density = AlbumViewDensity.COMPACT,
                listenFilter = AlbumListenFilter.UNPLAYED,
                subtitleFields = listOf(AlbumCardField.CIRCLE),
                badgeFields = listOf(AlbumCardField.RATING),
                groupBy = AlbumGroupBy.NONE,
            ),
            AlbumViewConfigCodec.decode(v2Raw),
        )

        val invalidGroupRaw =
            "3|${AlbumViewDensity.COMFORTABLE.code}|${AlbumListenFilter.ALL.code}|" +
                "${AlbumCardField.CIRCLE.code}|${AlbumCardField.RATING.code}|99999"
        assertEquals(AlbumViewConfig.DEFAULT, AlbumViewConfigCodec.decode(invalidGroupRaw))
    }

    @Test
    fun `config codec falls back for missing malformed unknown and oversized values`() {
        val invalid =
            listOf(
                "",
                " ",
                "bad",
                "1|999|45344|45345|45348",
                "1|45344|45344|45345|45348,45349,45350",
                "1|45344|45344|45345|".repeat(20),
            )

        invalid.forEach { raw ->
            assertEquals(AlbumViewConfig.DEFAULT, AlbumViewConfigCodec.decode(raw))
        }
        assertEquals(AlbumViewConfig.DEFAULT, AlbumViewConfigCodec.decode(null))
    }

    @Test
    fun `listen state treats missing and zero progress as unplayed`() {
        val album = album("s1", "s2")

        assertEquals(AlbumListenState.UNPLAYED, classifyListenState(album, null))
        assertEquals(
            AlbumListenState.UNPLAYED,
            classifyListenState(album, WorkProgressStore.Progress("s1", 0L, emptySet())),
        )
        assertEquals(
            AlbumListenState.UNPLAYED,
            classifyListenState(album, WorkProgressStore.Progress("s1", -1L, emptySet())),
        )
    }

    @Test
    fun `listen state requires every track before marking completed`() {
        val album = album("s1", "s2")

        assertEquals(
            AlbumListenState.IN_PROGRESS,
            classifyListenState(album, WorkProgressStore.Progress("s1", 1L, setOf(key("s1")))),
        )
        assertEquals(
            AlbumListenState.COMPLETED,
            classifyListenState(
                album,
                WorkProgressStore.Progress(
                    "s2",
                    2L,
                    setOf(key("s1"), key("s2"), key("s3")),
                ),
            ),
        )
        assertEquals(
            AlbumListenState.IN_PROGRESS,
            classifyListenState(
                album(),
                WorkProgressStore.Progress("s1", 1L, setOf(key("s1"))),
            ),
        )
    }

    @Test
    fun `listen filters use the same classification boundaries`() {
        val album = album("s1", "s2")
        val completed = WorkProgressStore.Progress("s2", 2L, setOf(key("s1"), key("s2")))
        val inProgress = WorkProgressStore.Progress("s1", 1L, setOf("s1"))

        assertTrue(AlbumViewConfig.DEFAULT.matches(album, null))
        assertTrue(
            AlbumViewConfig(listenFilter = AlbumListenFilter.UNPLAYED).matches(album, null)
        )
        assertFalse(
            AlbumViewConfig(listenFilter = AlbumListenFilter.UNPLAYED).matches(album, inProgress)
        )
        assertTrue(
            AlbumViewConfig(listenFilter = AlbumListenFilter.IN_PROGRESS)
                .matches(album, inProgress)
        )
        assertTrue(
            AlbumViewConfig(listenFilter = AlbumListenFilter.COMPLETED)
                .matches(album, completed)
        )
    }

    @Test
    fun `rating projection waits for loading and excludes unrated and song reviews`() {
        val reviews =
            mapOf(
                "a:album_uid" to UserReview("a:album_uid", "Album", 4.5f, "", 1L),
                "a:unrated" to UserReview("a:unrated", "Note only", 0f, "Note", 1L),
                "s:song_uid" to UserReview("s:song_uid", "Song", 5f, "", 1L),
            )

        assertTrue(projectAlbumRatings(reviews, loaded = false).isEmpty())
        assertEquals(
            mapOf("album_uid" to 4.5f),
            projectAlbumRatings(reviews, loaded = true),
        )
    }

    private fun album(vararg songUids: String): Album {
        val songs =
            songUids.map { songUid ->
                mockk<Song> { every { uid } returns songUid(songUid) }
            }
        val album = mockk<Album>()
        every { album.songs } returns songs
        return album
    }

    private fun key(value: String): String = songUid(value).toString()

    private fun songUid(value: String) = createMusicUid(value.first(), value.drop(1))
}

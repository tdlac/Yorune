/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * BookmarkIndexTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BookmarkIndexTest {
    @Test
    fun `song index follows incremental album replacements and removals`() {
        val first = bookmark("b1", "s1", 1L)
        val moved = bookmark("b2", "s1", 2L)
        val other = bookmark("b3", "s2", 3L)
        var index =
            BookmarkIndex.fromAlbums(
                albumBookmarks = mapOf("a1" to listOf(first), "a2" to listOf(other))
            )

        assertEquals(mapOf("s1" to listOf(first), "s2" to listOf(other)), index.songBookmarks)
        assertEquals(mapOf("a1" to 1, "a2" to 1), index.albumCounts)

        val untouched = index.songBookmarks.getValue("s2")
        index = index.replace("a1", listOf(moved))

        assertEquals(mapOf("s1" to listOf(moved), "s2" to listOf(other)), index.songBookmarks)
        assertSame(untouched, index.songBookmarks.getValue("s2"))

        index = index.replace("a2", emptyList())

        assertEquals(mapOf("a1" to listOf(moved)), index.albumBookmarks)
        assertEquals(mapOf("s1" to listOf(moved)), index.songBookmarks)
        assertEquals(mapOf("s1" to 1), index.songCounts)
        assertEquals(mapOf("a1" to 1), index.albumCounts)
    }

    private fun bookmark(id: String, songUid: String, createdAt: Long) =
        BookmarkStore.Bookmark(
            id = id,
            songUid = songUid,
            positionMs = 0L,
            note = "",
            createdAt = createdAt,
        )
}

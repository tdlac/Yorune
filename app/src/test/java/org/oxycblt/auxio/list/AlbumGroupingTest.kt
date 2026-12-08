/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AlbumGroupingTest.kt is part of Auxio.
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
import org.oxycblt.auxio.webdav.createMusicUid
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.musikr.Album

class AlbumGroupingTest {
    @Test
    fun `none grouping keeps flat album entries without headers`() {
        val a1 = album("a1")
        val a2 = album("a2")

        val result = AlbumGrouping.build(listOf(a1, a2), AlbumGroupBy.NONE)

        assertEquals(AlbumGroupBy.NONE, result.groupBy)
        assertEquals(0, result.groupCount)
        assertTrue(result.allGroupKeys.isEmpty())
        assertFalse(result.allCollapsed)
        assertEquals(
            listOf(
                AlbumListEntry.AlbumItem("", "", a1),
                AlbumListEntry.AlbumItem("", "", a2),
            ),
            result.entries,
        )
    }

    @Test
    fun `series grouping merges normalized names preserves intra-group order and puts uncategorized last`() {
        val a1 = album("a1")
        val a2 = album("a2")
        val a3 = album("a3")
        val a4 = album("a4")
        val seriesMap =
            mapOf(
                a1 to "Beta Series",
                a2 to null,
                a3 to "【Alpha】Series",
                a4 to "beta   series",
            )

        val result =
            AlbumGrouping.build(
                albums = listOf(a1, a2, a3, a4),
                groupBy = AlbumGroupBy.SERIES,
                extractors = AlbumGroupExtractors(seriesOf = { seriesMap[it] }),
            )

        assertEquals(3, result.groupCount)
        val headers = result.entries.filterIsInstance<AlbumListEntry.GroupHeader>()
        // 系列分组按「作品数降序 → 最新发售日降序 → 标题升序」，未分类在最后
        assertEquals(listOf("Beta Series", "【Alpha】Series", ""), headers.map { it.title })
        assertEquals(listOf(false, false, true), headers.map { it.isUncategorized })
        assertEquals(listOf(2, 1, 1), headers.map { it.count })
        assertEquals(listOf("B", "A", "?"), headers.map { it.fastScrollLabel })

        // Intra-group order for Beta Series preserves input order [a1, a4].
        val betaKey = normalizeCircleKey("Beta Series")
        val betaAlbums =
            result.entries
                .filterIsInstance<AlbumListEntry.AlbumItem>()
                .filter { it.groupKey == betaKey }
                .map { it.album }
        assertEquals(listOf(a1, a4), betaAlbums)
    }

    @Test
    fun `circle grouping places unknown circle bucket at the end`() {
        val a1 = album("a1")
        val a2 = album("a2")
        val a3 = album("a3")
        val circleMap =
            mapOf(
                a1 to ("circleb" to "Circle B"),
                a2 to null,
                a3 to ("circlea" to "Circle A"),
            )

        val result =
            AlbumGrouping.build(
                albums = listOf(a1, a2, a3),
                groupBy = AlbumGroupBy.CIRCLE,
                extractors = AlbumGroupExtractors(circleOf = { circleMap[it] }),
            )

        val headers = result.entries.filterIsInstance<AlbumListEntry.GroupHeader>()
        assertEquals(listOf("Circle A", "Circle B", ""), headers.map { it.title })
        assertTrue(headers.last().isUncategorized)
        assertEquals(AlbumGrouping.KEY_UNCATEGORIZED, headers.last().groupKey)
    }

    @Test
    fun `cv grouping expands multi-cv works into every participating cv group with distinct keys`() {
        val solo = album("a1")
        val collab = album("a2")
        val uncredited = album("a3")
        val cvMap =
            mapOf(
                solo to listOf("三橋渡"),
                collab to listOf("三橋渡", "葵", " 三橋渡 "),
                uncredited to emptyList(),
            )

        val result =
            AlbumGrouping.build(
                albums = listOf(solo, collab, uncredited),
                groupBy = AlbumGroupBy.CV,
                extractors = AlbumGroupExtractors(cvsOf = { cvMap[it].orEmpty() }),
            )

        assertEquals(3, result.groupCount)
        val headers = result.entries.filterIsInstance<AlbumListEntry.GroupHeader>()
        assertEquals(listOf("三橋渡", "葵", ""), headers.map { it.title })
        assertEquals(listOf(2, 1, 1), headers.map { it.count })

        val collabItems =
            result.entries
                .filterIsInstance<AlbumListEntry.AlbumItem>()
                .filter { it.album == collab }
        assertEquals(2, collabItems.size)
        assertEquals(
            setOf(normalizeCircleKey("三橋渡"), normalizeCircleKey("葵")),
            collabItems.map { it.groupKey }.toSet(),
        )
    }

    @Test
    fun `release year grouping sorts years descending with unknown year last`() {
        val a2022 = album("a1")
        val aUnknown = album("a2")
        val a2025 = album("a3")
        val a2024 = album("a4")
        val years = mapOf(a2022 to 2022, aUnknown to null, a2025 to 2025, a2024 to 2024)

        val result =
            AlbumGrouping.build(
                albums = listOf(a2022, aUnknown, a2025, a2024),
                groupBy = AlbumGroupBy.RELEASE_YEAR,
                extractors = AlbumGroupExtractors(releaseYearOf = { years[it] }),
            )

        val headers = result.entries.filterIsInstance<AlbumListEntry.GroupHeader>()
        assertEquals(listOf("2025", "2024", "2022", ""), headers.map { it.title })
        assertEquals(listOf("2025", "2024", "2022", "?"), headers.map { it.fastScrollLabel })
        assertTrue(headers.last().isUncategorized)
    }

    @Test
    fun `collapsing individual or all groups hides child items while keeping headers and counts`() {
        val a1 = album("a1")
        val a2 = album("a2")
        val a3 = album("a3")
        val years = mapOf(a1 to 2025, a2 to 2025, a3 to 2024)
        val extractors = AlbumGroupExtractors(releaseYearOf = { years[it] })

        val partial =
            AlbumGrouping.build(
                albums = listOf(a1, a2, a3),
                groupBy = AlbumGroupBy.RELEASE_YEAR,
                collapsedKeys = setOf("2025"),
                extractors = extractors,
            )
        assertFalse(partial.allCollapsed)
        assertEquals(3, partial.entries.size) // 2025 header + 2024 header + a3
        val h2025 = partial.entries[0] as AlbumListEntry.GroupHeader
        assertTrue(h2025.collapsed)
        assertEquals(2, h2025.count)

        val allCollapsed =
            AlbumGrouping.build(
                albums = listOf(a1, a2, a3),
                groupBy = AlbumGroupBy.RELEASE_YEAR,
                collapsedKeys = partial.allGroupKeys,
                extractors = extractors,
            )
        assertTrue(allCollapsed.allCollapsed)
        assertEquals(2, allCollapsed.entries.size)
        assertTrue(allCollapsed.entries.all { it is AlbumListEntry.GroupHeader && it.collapsed })
    }

    private fun album(id: String): Album =
        mockk {
            every { uid } returns createMusicUid(id.first(), id.drop(1))
        }
}

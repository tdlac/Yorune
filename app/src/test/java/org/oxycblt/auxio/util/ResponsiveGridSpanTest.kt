/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ResponsiveGridSpanTest.kt is part of Auxio.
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

package org.oxycblt.auxio.util

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.auxio.list.gridSpanStorageKey

class ResponsiveGridSpanTest {
    @Test
    fun `computeDefaultGridSpan keeps phone defaults on phone widths`() {
        PHONE_WIDTHS.forEach { width ->
            assertEquals(1, computeDefaultGridSpan(1, width))
            assertEquals(2, computeDefaultGridSpan(2, width))
            assertEquals(3, computeDefaultGridSpan(3, width))
            assertEquals(6, computeDefaultGridSpan(6, width))
        }
    }

    @Test
    fun `computeDefaultGridSpan escalates to four columns on medium widths`() {
        MEDIUM_WIDTHS.forEach { width ->
            assertEquals(1, computeDefaultGridSpan(1, width))
            assertEquals(4, computeDefaultGridSpan(2, width))
            assertEquals(4, computeDefaultGridSpan(3, width))
            assertEquals(4, computeDefaultGridSpan(4, width))
            assertEquals(5, computeDefaultGridSpan(5, width))
            assertEquals(6, computeDefaultGridSpan(6, width))
        }
    }

    @Test
    fun `computeDefaultGridSpan escalates to five columns on large tablets`() {
        LARGE_WIDTHS.forEach { width ->
            assertEquals(1, computeDefaultGridSpan(1, width))
            assertEquals(5, computeDefaultGridSpan(2, width))
            assertEquals(5, computeDefaultGridSpan(3, width))
            assertEquals(5, computeDefaultGridSpan(4, width))
            assertEquals(5, computeDefaultGridSpan(5, width))
            assertEquals(6, computeDefaultGridSpan(6, width))
        }
    }

    @Test
    fun `computeDefaultGridSpan handles boundaries without exceeding six columns`() {
        ALL_WIDTHS.forEach { width ->
            assertEquals(1, computeDefaultGridSpan(0, width))
            assertEquals(1, computeDefaultGridSpan(-5, width))
            assertEquals(6, computeDefaultGridSpan(7, width))
            assertEquals(6, computeDefaultGridSpan(99, width))
        }
    }

    @Test
    fun `computeAutoGridSpan keeps base span on phone widths`() {
        PHONE_WIDTHS.forEach { width ->
            assertEquals(1, computeAutoGridSpan(1, width))
            assertEquals(2, computeAutoGridSpan(2, width))
            assertEquals(3, computeAutoGridSpan(3, width))
            assertEquals(6, computeAutoGridSpan(6, width))
        }
    }

    @Test
    fun `computeAutoGridSpan adds one column on medium widths`() {
        MEDIUM_WIDTHS.forEach { width ->
            assertEquals(1, computeAutoGridSpan(1, width))
            assertEquals(3, computeAutoGridSpan(2, width))
            assertEquals(4, computeAutoGridSpan(3, width))
            assertEquals(5, computeAutoGridSpan(4, width))
            assertEquals(6, computeAutoGridSpan(5, width))
            assertEquals(6, computeAutoGridSpan(6, width))
        }
    }

    @Test
    fun `computeAutoGridSpan adds two columns on large tablets but never reaches seven`() {
        LARGE_WIDTHS.forEach { width ->
            assertEquals(1, computeAutoGridSpan(1, width))
            assertEquals(4, computeAutoGridSpan(2, width))
            assertEquals(5, computeAutoGridSpan(3, width))
            assertEquals(6, computeAutoGridSpan(4, width))
            assertEquals(6, computeAutoGridSpan(5, width))
            assertEquals(6, computeAutoGridSpan(6, width))
        }
    }

    @Test
    fun `computeAutoGridSpan boundaries and width sweep never run away`() {
        ALL_WIDTHS.forEach { width ->
            assertEquals(1, computeAutoGridSpan(0, width))
            assertEquals(1, computeAutoGridSpan(-5, width))
        }
        for (width in 320..1280 step 8) {
            for (base in 1..6) {
                val span = computeAutoGridSpan(base, width)
                assertEquals(true, span in base..6)
            }
        }
    }

    @Test
    fun `gridSpanStorageKey preserves portrait key and namespaces landscape key`() {
        LIBRARY_GRID_SPAN_KEYS.forEach { baseKey ->
            // Portrait keeps the legacy key so existing installations keep their saved spans.
            assertEquals(baseKey, gridSpanStorageKey(baseKey, false))
            assertEquals("${baseKey}_land", gridSpanStorageKey(baseKey, true))
        }
    }

    @Test
    fun `gridSpanStorageKey keeps all four library keys distinct in both orientations`() {
        val portraitKeys = LIBRARY_GRID_SPAN_KEYS.map { gridSpanStorageKey(it, false) }
        val landscapeKeys = LIBRARY_GRID_SPAN_KEYS.map { gridSpanStorageKey(it, true) }
        assertEquals(portraitKeys.size, portraitKeys.toSet().size)
        assertEquals(landscapeKeys.size, landscapeKeys.toSet().size)
        assertEquals(emptySet<String>(), portraitKeys.toSet().intersect(landscapeKeys.toSet()))
    }

    private companion object {
        val LIBRARY_GRID_SPAN_KEYS =
            listOf(
                "auxio_albums_grid_span",
                "auxio_artists_grid_span",
                "auxio_album_artists_grid_span",
                "auxio_genres_grid_span",
            )
        val PHONE_WIDTHS = intArrayOf(360, 411, 599)
        val MEDIUM_WIDTHS = intArrayOf(600, 720, 839)
        val LARGE_WIDTHS = intArrayOf(840, 1024, 1280)
        val ALL_WIDTHS = PHONE_WIDTHS + MEDIUM_WIDTHS + LARGE_WIDTHS
    }
}

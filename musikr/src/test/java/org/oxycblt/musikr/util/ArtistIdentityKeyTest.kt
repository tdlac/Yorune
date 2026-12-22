/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ArtistIdentityKeyTest.kt is part of Auxio.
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

package org.oxycblt.musikr.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The cluster key must merge spelling variants of one person but not merge distinct people. */
class ArtistIdentityKeyTest {
    @Test
    fun fullWidthSpaceAndNoSpaceAreOneArtist() {
        // The two Case works tag the same actor as 高畠 雷斗 / 高畠雷斗. The library must show one.
        assertEquals(artistIdentityKey("高畠 雷斗"), artistIdentityKey("高畠雷斗"))
    }

    @Test
    fun halfWidthSpaceIsFoldedToo() {
        assertEquals(artistIdentityKey("八 神仙"), artistIdentityKey("八神仙"))
    }

    @Test
    fun fullWidthLatinIsFolded() {
        assertEquals(artistIdentityKey("ＡＢＣ"), artistIdentityKey("abc"))
    }

    @Test
    fun distinctArtistsStayApart() {
        assertNotEquals(artistIdentityKey("高畠 雷斗"), artistIdentityKey("高畠 弓江"))
        assertNotEquals(artistIdentityKey("八神仙"), artistIdentityKey("六条銀"))
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PersonIdentityKeyTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A person's name is written differently on different works — full-width space, half-width space,
 * traditional/simplified or Japanese shinjitai glyphs. Every surface that treats a name as an
 * identity must fold those variants to the same key, while keeping genuinely different people
 * apart.
 */
class PersonIdentityKeyTest {
    @Test
    fun fullWidthSpaceAndNoSpaceAreTheSamePerson() {
        // RJ01259281 writes 高畠 雷斗 (full-width space); RJ01605280 writes 高畠雷斗. Same actor,
        // same series — the identity key must not split them into two people.
        assertEquals(personIdentityKey("高畠 雷斗"), personIdentityKey("高畠雷斗"))
    }

    @Test
    fun halfWidthSpaceAndFullWidthSpaceAgree() {
        assertEquals(personIdentityKey("小宫 郁"), personIdentityKey("小宫　郁"))
    }

    @Test
    fun traditionalAndSimplifiedGlyphsAgree() {
        assertEquals(personIdentityKey("小宮 郁"), personIdentityKey("小宫郁"))
    }

    @Test
    fun japaneseShinjitaiAndSimplifiedAgree() {
        assertEquals(personIdentityKey("瀬戸内 凛太郎"), personIdentityKey("濑户内凛太郎"))
    }

    @Test
    fun differentPeopleStayApart() {
        assertNotEquals(personIdentityKey("高畠 雷斗"), personIdentityKey("高畠 弓江"))
        assertNotEquals(personIdentityKey("蒼井 誠也"), personIdentityKey("蒼井 悠希"))
    }

    @Test
    fun keyIsSubstringStableForSearch() {
        // Search compares the folded query against the folded name. Whitespace in the query must
        // not lose a match, and the folded name must stay a stable target.
        val name = personIdentityKey("高畠 雷斗")
        assertTrue("高畠雷斗".let { personIdentityKey(it).contains(name) })
        assertTrue(name.contains(personIdentityKey("雷斗")))
    }

    @Test
    fun keyIsIdempotent() {
        // Folding is stable so a key can be folded again by a caller without changing identity.
        val once = personIdentityKey("高畠 雷斗")
        assertEquals(once, personIdentityKey(once))
    }

    @Test
    fun splitCvNamesDeduplicatesSpaceAndVariantSpellings() {
        val result = splitCvNames(listOf("八神 仙／八神仙", "小宮 郁, 小宫郁"))
        assertEquals(2, result.size)
        assertEquals("八神 仙", result[0])
        assertEquals("小宮 郁", result[1])
    }
}

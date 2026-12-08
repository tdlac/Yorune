/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TextCompatUtilTest.kt is part of Auxio.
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
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCompatUtilTest {
    @Test
    fun jaroWinklerSimilarity_matchesExpectedValues() {
        assertEquals(1.0, jaroWinklerSimilarity("abc", "abc"), 1e-6)
        assertEquals(0.0, jaroWinklerSimilarity("", "abc"), 1e-6)
        assertEquals(0.0, jaroWinklerSimilarity("abc", "xyz"), 1e-6)
        assertEquals(0.961111, jaroWinklerSimilarity("MARTHA", "MARHTA"), 1e-5)
        assertEquals(0.84, jaroWinklerSimilarity("DWAYNE", "DUANE"), 1e-3)
        assertTrue(jaroWinklerSimilarity("音声作品", "音声") > 0.8)
    }

    @Test
    fun unescapeHtml4_decodesNamedDecimalHexAndPreservesUnknown() {
        assertEquals("A & B <tag> \"hi\" 'ok'", unescapeHtml4("A &amp; B &lt;tag&gt; &quot;hi&quot; &apos;ok&apos;"))
        assertEquals("© 2026\u00A0¥1,320 — ♥", unescapeHtml4("&copy; 2026&nbsp;&yen;1,320 &mdash; &hearts;"))
        assertEquals("あA", unescapeHtml4("&#12354;&#x41;"))
        assertEquals("😀", unescapeHtml4("&#x1F600;"))
        assertEquals("&unknown; &amp &;", unescapeHtml4("&unknown; &amp &;"))
    }
}

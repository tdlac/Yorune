/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TabValidationTest.kt is part of Auxio.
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

package org.oxycblt.auxio.home.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.music.MusicType

class TabValidationTest {
    @Test
    fun `one to seven distinct tabs are accepted`() {
        for (count in 1..7) {
            val tabs: Array<Tab> =
                (0 until count).map { Tab.Visible(MusicType.entries[it]) }.toTypedArray()
            val decoded = Tab.fromIntCode(Tab.toIntCode(tabs))
            assertEquals("count=$count", tabs.toList(), decoded?.toList())
        }
    }

    @Test
    fun `an empty sequence cannot produce a visible tab`() {
        // A zero code decodes to hidden zero-padded slots; HomeSettings is the layer that treats
        // an all-hidden sequence as corrupt and falls back to the default.
        val decoded = Tab.fromIntCode(Tab.toIntCode(emptyArray()))
        assertTrue(decoded == null || decoded.none { it is Tab.Visible })
    }

    @Test
    fun `a fully hidden sequence still parses and is caught by the settings layer`() {
        val hidden = arrayOf<Tab>(Tab.Invisible(MusicType.DISCOVER), Tab.Invisible(MusicType.SONGS))
        val decoded = Tab.fromIntCode(Tab.toIntCode(hidden))
        assertEquals(hidden.toList(), decoded?.toList())
        assertEquals(0, decoded!!.count { it is Tab.Visible })
    }

    @Test
    fun `default sequence still contains seven tabs`() {
        val decoded = Tab.fromIntCode(Tab.SEQUENCE_DEFAULT)
        assertEquals(7, decoded?.size)
    }
}

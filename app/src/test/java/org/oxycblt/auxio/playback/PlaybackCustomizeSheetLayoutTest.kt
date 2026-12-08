/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackCustomizeSheetLayoutTest.kt is part of Auxio.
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

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element

class PlaybackCustomizeSheetLayoutTest {
    @Test
    fun `cover accent card exposes the whole row as the switch click target`() {
        val document =
            DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/res/layout/sheet_playback_customize.xml"))
        val cards = document.getElementsByTagName("org.oxycblt.auxio.ui.RoundModeMaterialCardView")
        val card =
            (0 until cards.length)
                .map { cards.item(it) as Element }
                .firstOrNull {
                    it.getAttribute("android:id") == "@+id/playback_cover_accent_entry"
                }

        assertNotNull(card)
        card!!
        assertEquals("true", card.getAttribute("android:clickable"))
        assertEquals("true", card.getAttribute("android:focusable"))
        assertEquals("?attr/selectableItemBackground", card.getAttribute("android:foreground"))
        val switches = card.getElementsByTagName("com.google.android.material.materialswitch.MaterialSwitch")
        assertEquals(1, switches.length)
        assertEquals(
            "@+id/playback_cover_accent_switch",
            (switches.item(0) as Element).getAttribute("android:id"),
        )
    }
}

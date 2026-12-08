/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CoverAccentExtractorTest.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import com.google.android.material.color.utilities.Hct
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverAccentExtractorTest {
    @Test
    fun `empty transparent and grayscale covers have no seed`() {
        assertNull(CoverAccentExtractor.extractSeed(IntArray(0)))
        assertNull(CoverAccentExtractor.extractSeed(IntArray(100) { 0x00000000 }))
        assertNull(
            CoverAccentExtractor.extractSeed(
                IntArray(100) { Hct.from(0.0, 0.0, 60.0).toInt() }
            )
        )
        assertNull(
            CoverAccentExtractor.extractSeed(
                IntArray(100) { Hct.from(120.0, 8.0, 60.0).toInt() }
            )
        )
    }

    @Test
    fun `sparse colorful pixels below three percent have no seed`() {
        val pixels =
            IntArray(100) { Hct.from(0.0, 0.0, 60.0).toInt() }.apply {
                this[0] = Hct.from(10.0, 50.0, 60.0).toInt()
                this[1] = Hct.from(220.0, 50.0, 60.0).toInt()
            }
        assertNull(CoverAccentExtractor.extractSeed(pixels))
    }

    @Test
    fun `extreme tones are ignored`() {
        val pixels =
            IntArray(100) {
                if (it % 2 == 0) Hct.from(10.0, 50.0, 5.0).toInt()
                else Hct.from(220.0, 50.0, 98.0).toInt()
            }
        assertNull(CoverAccentExtractor.extractSeed(pixels))
    }

    @Test
    fun `alpha below 200 is ignored and exactly three percent is accepted`() {
        val color = Hct.from(10.0, 50.0, 60.0).toInt() and 0x00FFFFFF
        val transparent = IntArray(100) { (199 shl 24) or color }
        assertNull(CoverAccentExtractor.extractSeed(transparent))
        val threshold = IntArray(100) { Hct.from(0.0, 0.0, 60.0).toInt() }
        repeat(3) { threshold[it] = (200 shl 24) or color }
        assertNotNull(CoverAccentExtractor.extractSeed(threshold))
    }

    @Test
    fun `dominant hue wins and derived colors meet playback contrast`() {
        val red = Hct.from(10.0, 50.0, 60.0).toInt()
        val blue = Hct.from(220.0, 50.0, 60.0).toInt()
        val pixels = IntArray(100) { if (it < 80) red else blue }

        val seed = CoverAccentExtractor.extractSeed(pixels)
        assertNotNull(seed)
        val hct = Hct.fromInt(seed!!)
        val hueDelta = Math.abs(hct.hue - 10.0)
        assertTrue("hue=$hueDelta", minOf(hueDelta, 360.0 - hueDelta) < 12.0)
        assertTrue("chroma=${hct.chroma}", hct.chroma in 24.0..64.0)

        val colors =
            AccentPalette.playbackColors(
                seed,
                dark = true,
                background = AccentPalette.PLAYBACK_SURFACE,
                minContrast = 4.5,
            )
        assertTrue(
            AccentPalette.contrastRatio(colors.accent, AccentPalette.PLAYBACK_SURFACE) >= 4.5
        )
        assertTrue(
            AccentPalette.contrastRatio(colors.accentDim, AccentPalette.PLAYBACK_SURFACE) >= 3.0
        )
        assertTrue(AccentPalette.contrastRatio(colors.onAccent, colors.accent) >= 4.5)
    }
}

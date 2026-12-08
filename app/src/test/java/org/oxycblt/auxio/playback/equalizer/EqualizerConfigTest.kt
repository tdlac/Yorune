/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EqualizerConfigTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.equalizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerConfigTest {
    @Test
    fun `missing encoding decodes to defaults`() {
        val config = EqualizerConfig.decode(null)

        assertEquals(EqualizerConfig(), config)
        assertEquals(EqualizerConfig(), EqualizerConfig.decode(""))
        assertEquals(EqualizerConfig(), EqualizerConfig.decode("   "))
    }

    @Test
    fun `round trip preserves enabled preset and levels`() {
        val config =
            EqualizerConfig(
                enabled = true,
                presetIndex = 2,
                levels = mapOf(60 to -300, 230 to 0, 910 to 300, 3600 to -1200),
            )

        val decoded = EqualizerConfig.decode(config.encode())

        assertEquals(config, decoded)
    }

    @Test
    fun `levels are encoded in frequency order`() {
        val config = EqualizerConfig(levels = mapOf(3600 to -1200, 60 to -300, 910 to 300))

        val encoded = config.encode()

        assertTrue(encoded.contains("b=60:-300;910:300;3600:-1200"))
    }

    @Test
    fun `null preset round trips`() {
        val config = EqualizerConfig(enabled = true, presetIndex = null, levels = mapOf(60 to 100))

        assertEquals(config, EqualizerConfig.decode(config.encode()))
    }

    @Test
    fun `malformed entries are skipped`() {
        val encoded =
            """
            garbage
            p=not-a-number
            b=60:abc;230:100;:5;-10:4;910
            """
                .trimIndent()

        val config = EqualizerConfig.decode(encoded)

        assertNull(config.presetIndex)
        assertEquals(mapOf(230 to 100), config.levels)
    }

    @Test
    fun `unknown keys and values are ignored`() {
        val encoded =
            """
            future=whatever
            e=0
            q=7
            """
                .trimIndent()

        assertEquals(EqualizerConfig(), EqualizerConfig.decode(encoded))
    }

    @Test
    fun `negative preset index is rejected`() {
        val config = EqualizerConfig.decode("p=-1")

        assertNull(config.presetIndex)
    }

    @Test
    fun `enabled accepts the literal true`() {
        val config = EqualizerConfig.decode("e=true")

        assertTrue(config.enabled)
    }

    @Test
    fun `levelsFor maps by center frequency`() {
        val config = EqualizerConfig(levels = mapOf(60 to -300, 910 to 300))

        assertEquals(listOf(-300, 0, 300), config.levelsFor(listOf(60, 230, 910)))
    }

    @Test
    fun `levels from another output are not applied`() {
        val config = EqualizerConfig(levels = mapOf(60 to -300, 12000 to 500))

        assertEquals(listOf(0, 0, 0), config.levelsFor(listOf(100, 1000, 10000)))
    }
}

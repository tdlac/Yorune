/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AccentPaletteTest.kt is part of Auxio.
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
import kotlin.math.abs
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentPaletteTest {
    private val seeds =
        intArrayOf(
            0xFF904A42.toInt(), // red
            0xFF28569C.toInt(), // blue
            0xFF2E7D5B.toInt(), // green
            0xFF7A3FA0.toInt(), // purple
            0xFF000000.toInt(), // worst case: black seed
            0xFFFFFFFF.toInt(), // worst case: white seed
        )

    @Test
    fun contrastRatio_isSymmetric() {
        seeds.forEach { seed ->
            val bg = AccentPalette.PLAYBACK_SURFACE
            assertEquals(
                AccentPalette.contrastRatio(seed, bg),
                AccentPalette.contrastRatio(bg, seed),
                1e-9,
            )
        }
    }

    @Test
    fun contrastRatio_identicalColorsIsOne() {
        assertEquals(1.0, AccentPalette.contrastRatio(0xFF123456.toInt(), 0xFF123456.toInt()), 1e-9)
    }

    @Test
    fun playbackAccent_meetsTextContrastOnDarkSurface() {
        seeds.forEach { seed ->
            val accent = AccentPalette.playbackColors(seed).accent
            assertTrue(
                "seed=${Integer.toHexString(seed)} accent=${Integer.toHexString(accent)}",
                AccentPalette.contrastRatio(accent, AccentPalette.PLAYBACK_SURFACE) >= 4.5,
            )
        }
    }

    @Test
    fun playbackAccentDim_meetsComponentContrastOnDarkSurface() {
        seeds.forEach { seed ->
            val dim = AccentPalette.playbackColors(seed).accentDim
            assertTrue(
                "seed=${Integer.toHexString(seed)} dim=${Integer.toHexString(dim)}",
                AccentPalette.contrastRatio(dim, AccentPalette.PLAYBACK_SURFACE) >= 3.0,
            )
        }
    }

    @Test
    fun playbackAccent_preservesSeedHue() {
        seeds.forEach { seed ->
            if (Hct.fromInt(seed).chroma < 5.0) return@forEach // hue undefined for neutrals
            val accent = AccentPalette.playbackColors(seed).accent
            val seedHue = Hct.fromInt(seed).hue
            val accentHue = Hct.fromInt(accent).hue
            val delta = minOf((seedHue - accentHue).mod(360.0), (accentHue - seedHue).mod(360.0))
            assertTrue("hue drift $delta for ${Integer.toHexString(seed)}", delta < 12.0)
        }
    }

    @Test
    fun playbackColors_isDeterministic() {
        seeds.forEach { seed ->
            assertEquals(AccentPalette.playbackColors(seed), AccentPalette.playbackColors(seed))
        }
    }

    @Test
    fun defaultIvory_stillPassesGuard() {
        // The previous hardcoded ivory accent must remain a valid dark-accent value.
        val ivory = 0xFFE3D7C4.toInt()
        assertTrue(AccentPalette.contrastRatio(ivory, AccentPalette.PLAYBACK_SURFACE) >= 4.5)
    }

    @Test
    fun parseHexSeed_acceptsCommonForms() {
        assertEquals(0xFF4A90D9.toInt(), AccentPalette.parseHexSeed("#4A90D9"))
        assertEquals(0xFF4A90D9.toInt(), AccentPalette.parseHexSeed("4A90D9"))
        assertEquals(0xFF4A90D9.toInt(), AccentPalette.parseHexSeed(" #4a90d9 "))
        assertEquals(0x804A90D9.toInt(), AccentPalette.parseHexSeed("#804A90D9"))
    }

    @Test
    fun parseHexSeed_rejectsInvalid() {
        assertEquals(null, AccentPalette.parseHexSeed(null))
        assertEquals(null, AccentPalette.parseHexSeed(""))
        assertEquals(null, AccentPalette.parseHexSeed("#FFF"))
        assertEquals(null, AccentPalette.parseHexSeed("#GGGGGG"))
        assertEquals(null, AccentPalette.parseHexSeed("#4A90D9FF00"))
    }

    @Test
    fun formatHexSeed_roundTrips() {
        val seed = 0xFF4A90D9.toInt()
        assertEquals("#4A90D9", AccentPalette.formatHexSeed(seed))
        assertEquals(seed, AccentPalette.parseHexSeed(AccentPalette.formatHexSeed(seed)))
    }

    @Test
    fun schemePreview_keepsSeedHueForPrimary() {
        // 只用有彩度的种子：消色种子的色相本身没有定义。
        seeds.copyOfRange(0, 4).forEach { seed ->
            val hue = Hct.fromInt(seed).hue
            val primary = AccentPalette.schemePreview(seed, dark = false).primary
            val delta = abs(Hct.fromInt(primary).hue - hue)
            assertTrue(
                "seed=${Integer.toHexString(seed)} primary=${Integer.toHexString(primary)}",
                min(delta, 360.0 - delta) <= 30.0,
            )
        }
    }

    @Test
    fun schemePreview_separatesLightAndDarkSurfaces() {
        seeds.forEach { seed ->
            val light = AccentPalette.schemePreview(seed, dark = false)
            val dark = AccentPalette.schemePreview(seed, dark = true)
            assertTrue(
                "seed=${Integer.toHexString(seed)}",
                Hct.fromInt(light.surface).tone - Hct.fromInt(dark.surface).tone >= 30.0,
            )
        }
    }

    @Test
    fun schemePreview_rolesAreOpaque() {
        seeds.forEach { seed ->
            listOf(false, true).forEach { dark ->
                val preview = AccentPalette.schemePreview(seed, dark)
                listOf(preview.primary, preview.primaryContainer, preview.surface).forEach { color
                    ->
                    assertEquals(0xFF, (color shr 24) and 0xFF)
                }
            }
        }
    }

    @Test
    fun neutralPlaybackColors_meetContrastOnDarkSurface() {
        val surface = AccentPalette.PLAYBACK_SURFACE
        val onSurface =
            AccentPalette.contrastRatio(AccentPalette.PlaybackNeutral.ON_SURFACE, surface)
        val variant =
            AccentPalette.contrastRatio(AccentPalette.PlaybackNeutral.ON_SURFACE_VARIANT, surface)
        val outline = AccentPalette.contrastRatio(AccentPalette.PlaybackNeutral.OUTLINE, surface)
        // Main and secondary text must be readable; the outline is a low-contrast decorative
        // hairline (existing design), so it only needs to sit above the surface, not hit 3:1.
        assertTrue("onSurface=$onSurface", onSurface >= 4.5)
        assertTrue("variant=$variant", variant >= 4.5)
        assertTrue(
            "outline=$outline should remain above surface",
            outline > 1.0 && outline < variant,
        )
    }

    @Test
    fun deriveScheme_allPresetsPassWcagContrastInLightDarkAndBlack() {
        val modes = listOf(false to false, true to false, true to true)
        AccentPalette.PRESETS.forEach { (index, preset) ->
            modes.forEach { (dark, black) ->
                val layers = if (dark) preset.dark else preset.light
                val palette = AccentPalette.deriveScheme(layers, dark = dark, black = black)
                val tag = "preset=$index dark=$dark black=$black"

                assertTrue(
                    "$tag onSurface",
                    AccentPalette.contrastRatio(palette.onSurface, palette.surface) >= 4.5,
                )
                assertTrue(
                    "$tag onSurfaceVariant",
                    AccentPalette.contrastRatio(palette.onSurfaceVariant, palette.surfaceContainer) >= 4.5,
                )
                assertTrue(
                    "$tag primary",
                    AccentPalette.contrastRatio(palette.primary, palette.surface) >= 4.5,
                )
                assertTrue(
                    "$tag onPrimary",
                    AccentPalette.contrastRatio(palette.onPrimary, palette.primary) >= 4.5,
                )
                assertTrue(
                    "$tag onPrimaryContainer",
                    AccentPalette.contrastRatio(palette.onPrimaryContainer, palette.primaryContainer) >= 4.5,
                )
                assertTrue(
                    "$tag secondary",
                    AccentPalette.contrastRatio(palette.secondary, palette.surface) >= 4.5,
                )
                assertTrue(
                    "$tag onSecondaryContainer",
                    AccentPalette.contrastRatio(
                        palette.onSecondaryContainer,
                        palette.secondaryContainer,
                    ) >= 4.5,
                )
                assertTrue(
                    "$tag playbackOnSurface",
                    AccentPalette.contrastRatio(palette.playbackOnSurface, palette.playbackSurface) >= 4.5,
                )
                assertTrue(
                    "$tag playbackAccent",
                    AccentPalette.contrastRatio(palette.playbackAccent, palette.playbackSurface) >= 4.5,
                )
                assertTrue(
                    "$tag playbackAccentDim",
                    AccentPalette.contrastRatio(palette.playbackAccentDim, palette.playbackSurface) >= 3.0,
                )
                if (dark && black) {
                    assertEquals("$tag black surface", 0xFF000000.toInt(), palette.surface)
                }
            }
        }
    }

    @Test
    fun deriveScheme_extremeSeedsPassWcagContrast() {
        val extremes =
            listOf(
                AccentPalette.AccentLayerSeeds(0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt()),
                AccentPalette.AccentLayerSeeds(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()),
                AccentPalette.AccentLayerSeeds(0xFFFFFF00.toInt(), 0xFF00FFFF.toInt(), 0xFFFF00FF.toInt(), 0xFF0000FF.toInt()),
            )
        extremes.forEach { layers ->
            listOf(false, true).forEach { dark ->
                val p = AccentPalette.deriveScheme(layers, dark = dark)
                assertTrue(AccentPalette.contrastRatio(p.onSurface, p.surface) >= 4.5)
                assertTrue(AccentPalette.contrastRatio(p.primary, p.surface) >= 4.5)
                assertTrue(AccentPalette.contrastRatio(p.secondary, p.surface) >= 4.5)
                assertTrue(AccentPalette.contrastRatio(p.playbackAccent, p.playbackSurface) >= 4.5)
            }
        }
    }

    @Test
    fun deriveScheme_layersAreIndependentlySensitive() {
        val base =
            AccentPalette.AccentLayerSeeds(
                canvas = 0xFFF7F2E8.toInt(),
                container = 0xFFEDE4D4.toInt(),
                primary = 0xFF24609E.toInt(),
                secondary = 0xFFA35B3A.toInt(),
            )
        val pBase = AccentPalette.deriveScheme(base, dark = false)

        val diffCanvas = base.copy(canvas = 0xFFE8F4F8.toInt())
        assertNotEquals(pBase.surface, AccentPalette.deriveScheme(diffCanvas, dark = false).surface)

        val diffContainer = base.copy(container = 0xFFE2D8F2.toInt())
        val pContainer = AccentPalette.deriveScheme(diffContainer, dark = false)
        assertNotEquals(pBase.surfaceContainer, pContainer.surfaceContainer)
        assertNotEquals(pBase.playbackSurface, pContainer.playbackSurface)

        val diffPrimary = base.copy(primary = 0xFFB03A32.toInt())
        val pPrimary = AccentPalette.deriveScheme(diffPrimary, dark = false)
        assertNotEquals(pBase.primary, pPrimary.primary)
        assertNotEquals(pBase.playbackAccent, pPrimary.playbackAccent)

        val diffSecondary = base.copy(secondary = 0xFF2E6F3A.toInt())
        val pSecondary = AccentPalette.deriveScheme(diffSecondary, dark = false)
        assertNotEquals(pBase.secondary, pSecondary.secondary)
        assertNotEquals(pBase.secondaryContainer, pSecondary.secondaryContainer)
    }

    @Test
    fun accentDisplayOrder_coversAllAccentsExactlyOnce() {
        assertEquals(16, Accent.DYNAMIC)
        assertEquals(17, Accent.CUSTOM)
        assertEquals(Accent.MAX, Accent.DISPLAY_ORDER.size)
        assertEquals((0 until Accent.MAX).toSet(), Accent.DISPLAY_ORDER.toSet())
    }

    @Test
    fun accentStyle_defaultsToRestrainedTonal() {
        assertEquals(AccentPalette.AccentStyle.TONAL, AccentPalette.AccentStyle.fromCode(-1))
    }

    @Test
    fun presets_canvasAndContainerRemainRestrained() {
        AccentPalette.PRESETS.forEach { (index, preset) ->
            listOf(preset.light, preset.dark).forEach { layers ->
                val canvasChroma = Hct.fromInt(layers.canvas).chroma
                val containerChroma = Hct.fromInt(layers.container).chroma
                assertTrue("preset=$index canvasChroma=$canvasChroma", canvasChroma <= 12.0)
                assertTrue("preset=$index containerChroma=$containerChroma", containerChroma <= 14.0)
            }
        }
    }
}

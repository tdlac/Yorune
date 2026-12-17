/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AccentPalette.kt is part of Auxio.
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

import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeTonalSpot
import com.google.android.material.color.utilities.TonalPalette
import com.google.android.material.color.utilities.Variant
import kotlin.math.max
import kotlin.math.min

/**
 * Derives the full Material 3 palette and the playback-specific palette from 4-layer seeds
 * (canvas, container, primary, secondary) or a single primary seed.
 *
 * All logic is pure JVM (Material color utilities + JDK math) and carries no Android framework
 * dependency, so it is fully unit-testable. Contrast guards follow WCAG 2.1 (1.4.3 / 1.4.11):
 * text/icons need >= 4.5:1, components/outline need >= 3:1. When a derived color fails the guard,
 * its tone is shifted until it passes instead of rejecting the user's color.
 *
 * @author tdlac
 */
object AccentPalette {
    /** Auto-derivation style when generating 4-layer seeds from a single primary seed. */
    enum class AccentStyle(val code: Int) {
        TONAL(0),
        VIBRANT(1),
        EXPRESSIVE(2);

        companion object {
            fun fromCode(code: Int): AccentStyle = entries.firstOrNull { it.code == code } ?: TONAL
        }
    }

    /** Four independent seed layers for a single mode (light or dark). */
    data class AccentLayerSeeds(
        val canvas: Int,
        val container: Int,
        val primary: Int,
        val secondary: Int,
    )

    /** A preset theme pairing explicit light and dark 4-layer seeds. */
    data class AccentPreset(val light: AccentLayerSeeds, val dark: AccentLayerSeeds)

    /** Complete derived M3 + playback color roles produced by [deriveScheme]. */
    data class DerivedPalette(
        val dynamicScheme: DynamicScheme,
        val surface: Int,
        val background: Int,
        val onSurface: Int,
        val onBackground: Int,
        val surfaceVariant: Int,
        val onSurfaceVariant: Int,
        val surfaceDim: Int,
        val surfaceBright: Int,
        val surfaceContainerLowest: Int,
        val surfaceContainerLow: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val surfaceContainerHighest: Int,
        val outline: Int,
        val outlineVariant: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val inversePrimary: Int,
        val secondary: Int,
        val onSecondary: Int,
        val secondaryContainer: Int,
        val onSecondaryContainer: Int,
        val tertiary: Int,
        val onTertiary: Int,
        val tertiaryContainer: Int,
        val onTertiaryContainer: Int,
        val playbackSurface: Int,
        val playbackSurfaceLowest: Int,
        val playbackSurfaceContainer: Int,
        val playbackSurfaceHigh: Int,
        val playbackSurfaceHighest: Int,
        val playbackOnSurface: Int,
        val playbackOnSurfaceVariant: Int,
        val playbackOutline: Int,
        val playbackRipple: Int,
        val playbackAccent: Int,
        val playbackAccentDim: Int,
        val playbackOnAccent: Int,
    )
    /**
     * Seed colors for the 16 static accents, in the same index order as [Accent]. Values mirror the
     * *_primary resources in colors_ui.xml. Kept here as ARGB ints so derivation stays pure JVM and
     * testable without a Context.
     */
    val STATIC_SEEDS =
        intArrayOf(
            0xFF904A42.toInt(), // red
            0xFF8E4956.toInt(), // pink
            0xFF7B4E7F.toInt(), // purple
            0xFF68548E.toInt(), // deep purple
            0xFF515B92.toInt(), // indigo
            0xFF37618E.toInt(), // blue
            0xFF136682.toInt(), // deep blue
            0xFF006877.toInt(), // cyan
            0xFF006B5F.toInt(), // teal
            0xFF3C6838.toInt(), // green
            0xFF4A672D.toInt(), // deep green
            0xFF5B631E.toInt(), // lime
            0xFF7D570D.toInt(), // yellow
            0xFF88511D.toInt(), // orange
            0xFF604238.toInt(), // brown
            0xFF505151.toInt(), // grey
        )

    /** HCT tone of the default ivory playback accent (#E3D7C4), used as the dark-accent target. */
    const val DARK_ACCENT_TONE = 86.0

    /** HCT tone target for playback accents rendered on the light playback surface. */
    const val LIGHT_ACCENT_TONE = 40.0

    /** Playback surface background (#262C2F), the fixed dark base from direction B. */
    const val PLAYBACK_SURFACE = 0xFF262C2F.toInt()

    /** Light playback surface background (#FCFBF9) used when the app is in light theme. */
    const val PLAYBACK_SURFACE_LIGHT = 0xFFFCFBF9.toInt()

    /** Lowest playback surface (#1B2124), used by the fullscreen lyrics paper. */
    const val PLAYBACK_SURFACE_LOWEST = 0xFF1B2124.toInt()

    /** Neutral playback text/outline colors. They never follow the accent hue. */
    object PlaybackNeutral {
        const val ON_SURFACE = 0xFFF2EFE9.toInt()
        const val ON_SURFACE_VARIANT = 0xFF9AA3A5.toInt()
        const val OUTLINE = 0xFF465154.toInt()
    }

    /** The set of M3 roles consumed by the playback subtree. */
    data class PlaybackColors(val accent: Int, val accentDim: Int, val onAccent: Int)

    /**
     * Derive the playback accent from the seed while preserving its hue and a readable chroma,
     * targeting [DARK_ACCENT_TONE] so it stays legible on the dark playback surface. The result is
     * guarded to meet [minContrast] against [background] by lifting tone as needed.
     */
    fun playbackColors(
        seed: Int,
        dark: Boolean = true,
        background: Int = if (dark) PLAYBACK_SURFACE else PLAYBACK_SURFACE_LOWEST,
        minContrast: Double = 4.5,
    ): PlaybackColors {
        val source = Hct.fromInt(seed)
        val accent = liftToContrast(source.hue, source.chroma, background, minContrast)
        // The dim variant is used for unselected/secondary emphasis; it only needs 3:1.
        val accentDim =
            liftToContrast(source.hue, source.chroma, background, 3.0, DARK_ACCENT_TONE - 16.0)
        // On-accent is chosen as the tone with maximum contrast against the accent itself.
        val accentTone = Hct.fromInt(accent).tone
        val onAccent =
            Hct.fromInt(accent).let {
                it.tone = if (accentTone > 50.0) 10.0 else 95.0
                it.toInt()
            }
        return PlaybackColors(accent, accentDim, onAccent)
    }

    /**
     * Derive playback accent colors matched to either the dark (#262C2F) or light (#FCFBF9)
     * playback surface (or an explicit [background]), guaranteeing >= [minContrast] WCAG text
     * contrast.
     */
    fun playbackColorsForSurface(
        seed: Int,
        dark: Boolean,
        minContrast: Double = 4.5,
        background: Int = if (dark) PLAYBACK_SURFACE else PLAYBACK_SURFACE_LIGHT,
    ): PlaybackColors {
        if (dark) return playbackColors(seed, dark = true, background = background, minContrast = minContrast)
        val source = Hct.fromInt(seed)
        val accent =
            lowerToContrast(
                source.hue,
                source.chroma.coerceAtLeast(24.0),
                background,
                minContrast,
                LIGHT_ACCENT_TONE,
            )
        val accentDim =
            lowerToContrast(
                source.hue,
                source.chroma.coerceAtLeast(20.0),
                background,
                3.0,
                LIGHT_ACCENT_TONE + 14.0,
            )
        val accentTone = Hct.fromInt(accent).tone
        val onAccent =
            if (accentTone > 55.0) 0xFF141414.toInt() else 0xFFFFFFFF.toInt()
        return PlaybackColors(accent, accentDim, onAccent)
    }

    /**
     * Synthesize representative 4-layer seeds from a single [primarySeed] and [style].
     * Display tones are tuned so quadrant swatches look crisp and distinct.
     */
    fun deriveLayersFromPrimary(
        primarySeed: Int,
        style: AccentStyle,
        dark: Boolean,
    ): AccentLayerSeeds {
        val hct = Hct.fromInt(primarySeed)
        val h = hct.hue
        val baseChroma = hct.chroma.coerceAtLeast(18.0)

        val canvasHue: Double
        val canvasChroma: Double
        val containerHue: Double
        val containerChroma: Double
        val secHue: Double
        val secChroma: Double

        when (style) {
            AccentStyle.TONAL -> {
                canvasHue = h
                canvasChroma = 4.0
                containerHue = h
                containerChroma = 7.0
                secHue = (h + 18.0).mod(360.0)
                secChroma = 18.0
            }
            AccentStyle.VIBRANT -> {
                canvasHue = h
                canvasChroma = 15.0
                containerHue = (h + 8.0).mod(360.0)
                containerChroma = 22.0
                secHue = (h + 48.0).mod(360.0)
                secChroma = 46.0
            }
            AccentStyle.EXPRESSIVE -> {
                canvasHue = (h - 16.0).mod(360.0)
                canvasChroma = 16.0
                containerHue = (h + 12.0).mod(360.0)
                containerChroma = 24.0
                secHue = (h + 145.0).mod(360.0)
                secChroma = 52.0
            }
        }

        val canvas = Hct.from(canvasHue, canvasChroma, if (dark) 11.0 else 96.0).toInt()
        val container = Hct.from(containerHue, containerChroma, if (dark) 18.0 else 90.0).toInt()
        val primaryChroma =
            if (style == AccentStyle.TONAL) {
                baseChroma.coerceIn(18.0, 42.0)
            } else {
                baseChroma.coerceIn(24.0, 76.0)
            }
        val primary =
            Hct.from(h, primaryChroma, if (dark) 78.0 else 42.0).toInt()
        val secondary = Hct.from(secHue, secChroma, if (dark) 76.0 else 44.0).toInt()
        return AccentLayerSeeds(canvas, container, primary, secondary)
    }

    /**
     * Derive a complete Material 3 + playback palette from 4 independent layer seeds, with WCAG 2.1
     * contrast guards on all foreground/background pairs.
     */
    fun deriveScheme(
        layers: AccentLayerSeeds,
        dark: Boolean,
        black: Boolean = false,
    ): DerivedPalette {
        val canvasHct = Hct.fromInt(layers.canvas)
        val containerHct = Hct.fromInt(layers.container)
        val primaryHct = Hct.fromInt(layers.primary)
        val secHct = Hct.fromInt(layers.secondary)

        // --- Layer 1: Canvas ---
        val canvasChroma =
            if (dark) canvasHct.chroma.coerceIn(0.0, 22.0)
            else canvasHct.chroma.coerceIn(0.0, 20.0)
        val surface =
            when {
                dark && black -> 0xFF000000.toInt()
                dark -> Hct.from(canvasHct.hue, canvasChroma, 10.0).toInt()
                else -> Hct.from(canvasHct.hue, canvasChroma, 96.5).toInt()
            }
        val background = surface

        // --- Layer 2: Container & Playback Surface ---
        val containerChroma =
            when {
                dark && black -> containerHct.chroma.coerceIn(0.0, 20.0)
                dark -> containerHct.chroma.coerceIn(0.0, 26.0)
                else -> containerHct.chroma.coerceIn(0.0, 24.0)
            }
        val surfaceContainerLowest: Int
        val surfaceContainerLow: Int
        val surfaceContainer: Int
        val surfaceContainerHigh: Int
        val surfaceContainerHighest: Int
        val surfaceDim: Int
        val surfaceBright: Int
        val surfaceVariant: Int
        val playbackSurface: Int
        val playbackSurfaceLowest: Int
        val playbackSurfaceContainer: Int
        val playbackSurfaceHigh: Int
        val playbackSurfaceHighest: Int

        if (!dark) {
            surfaceContainerLowest = Hct.from(containerHct.hue, containerChroma * 0.4, 99.0).toInt()
            surfaceContainerLow = Hct.from(containerHct.hue, containerChroma * 0.85, 93.5).toInt()
            surfaceContainer = Hct.from(containerHct.hue, containerChroma, 90.5).toInt()
            surfaceContainerHigh = Hct.from(containerHct.hue, containerChroma, 87.5).toInt()
            surfaceContainerHighest = Hct.from(containerHct.hue, containerChroma, 84.5).toInt()
            surfaceDim = Hct.from(containerHct.hue, containerChroma, 87.0).toInt()
            surfaceBright = Hct.from(containerHct.hue, containerChroma * 0.5, 98.0).toInt()
            surfaceVariant = Hct.from(containerHct.hue, containerChroma * 0.9, 88.5).toInt()

            playbackSurface = Hct.from(containerHct.hue, containerChroma * 0.90, 94.0).toInt()
            playbackSurfaceLowest = Hct.from(containerHct.hue, containerChroma * 0.95, 90.0).toInt()
            playbackSurfaceContainer = Hct.from(containerHct.hue, containerChroma, 91.0).toInt()
            playbackSurfaceHigh = Hct.from(containerHct.hue, containerChroma, 87.0).toInt()
            playbackSurfaceHighest = Hct.from(containerHct.hue, containerChroma, 83.5).toInt()
        } else if (!black) {
            surfaceContainerLowest = Hct.from(containerHct.hue, containerChroma * 0.7, 7.0).toInt()
            surfaceContainerLow = Hct.from(containerHct.hue, containerChroma * 0.9, 13.5).toInt()
            surfaceContainer = Hct.from(containerHct.hue, containerChroma, 16.5).toInt()
            surfaceContainerHigh = Hct.from(containerHct.hue, containerChroma, 20.5).toInt()
            surfaceContainerHighest = Hct.from(containerHct.hue, containerChroma, 24.5).toInt()
            surfaceDim = Hct.from(containerHct.hue, containerChroma * 0.8, 10.0).toInt()
            surfaceBright = Hct.from(containerHct.hue, containerChroma, 26.0).toInt()
            surfaceVariant = Hct.from(containerHct.hue, containerChroma * 0.9, 23.0).toInt()

            playbackSurface = Hct.from(containerHct.hue, containerChroma * 0.95, 15.0).toInt()
            playbackSurfaceLowest = Hct.from(containerHct.hue, containerChroma * 0.85, 10.5).toInt()
            playbackSurfaceContainer = Hct.from(containerHct.hue, containerChroma, 18.0).toInt()
            playbackSurfaceHigh = Hct.from(containerHct.hue, containerChroma, 22.0).toInt()
            playbackSurfaceHighest = Hct.from(containerHct.hue, containerChroma, 26.0).toInt()
        } else {
            surfaceContainerLowest = 0xFF000000.toInt()
            surfaceContainerLow = Hct.from(containerHct.hue, containerChroma * 0.8, 6.5).toInt()
            surfaceContainer = Hct.from(containerHct.hue, containerChroma * 0.9, 9.5).toInt()
            surfaceContainerHigh = Hct.from(containerHct.hue, containerChroma, 13.5).toInt()
            surfaceContainerHighest = Hct.from(containerHct.hue, containerChroma, 17.5).toInt()
            surfaceDim = 0xFF000000.toInt()
            surfaceBright = Hct.from(containerHct.hue, containerChroma, 18.0).toInt()
            surfaceVariant = Hct.from(containerHct.hue, containerChroma * 0.9, 16.0).toInt()

            playbackSurface = Hct.from(containerHct.hue, containerChroma * 0.9, 7.5).toInt()
            playbackSurfaceLowest = Hct.from(containerHct.hue, containerChroma * 0.7, 3.0).toInt()
            playbackSurfaceContainer = Hct.from(containerHct.hue, containerChroma, 11.0).toInt()
            playbackSurfaceHigh = Hct.from(containerHct.hue, containerChroma, 15.0).toInt()
            playbackSurfaceHighest = Hct.from(containerHct.hue, containerChroma, 19.0).toInt()
        }

        // Foreground neutrals guarded against both canvas and container
        val onSurface =
            guardAgainstBoth(
                hue = canvasHct.hue,
                chroma = canvasHct.chroma.coerceAtMost(8.0),
                startTone = if (dark) 92.0 else 12.0,
                bgA = surface,
                bgB = surfaceContainer,
                minContrast = 7.0,
                preferLight = dark,
            )
        val onBackground = onSurface
        val onSurfaceVariant =
            guardAgainstBoth(
                hue = canvasHct.hue,
                chroma = canvasHct.chroma.coerceAtMost(12.0),
                startTone = if (dark) 76.0 else 32.0,
                bgA = surface,
                bgB = surfaceContainer,
                minContrast = 4.5,
                preferLight = dark,
            )

        val outlineChroma = containerHct.chroma.coerceAtMost(18.0)
        val outline = Hct.from(containerHct.hue, outlineChroma, if (dark) 58.0 else 50.0).toInt()
        val outlineVariant =
            Hct.from(
                    containerHct.hue,
                    outlineChroma,
                    when {
                        dark && black -> 22.0
                        dark -> 28.0
                        else -> 80.0
                    },
                )
                .toInt()

        val playbackOnSurface =
            guardAgainst(
                hue = containerHct.hue,
                chroma = containerHct.chroma.coerceAtMost(8.0),
                startTone = if (dark) 93.0 else 12.0,
                background = playbackSurface,
                minContrast = 7.0,
                preferLight = dark,
            )
        val playbackOnSurfaceVariant =
            guardAgainst(
                hue = containerHct.hue,
                chroma = containerHct.chroma.coerceAtMost(12.0),
                startTone = if (dark) 74.0 else 34.0,
                background = playbackSurface,
                minContrast = 4.5,
                preferLight = dark,
            )
        val playbackOutline =
            Hct.from(
                    containerHct.hue,
                    outlineChroma,
                    when {
                        dark && black -> 26.0
                        dark -> 34.0
                        else -> 82.0
                    },
                )
                .toInt()
        val playbackRippleAlpha = if (dark) 0x29 else 0x1A
        val playbackRipple = (playbackRippleAlpha shl 24) or (playbackOnSurface and 0x00FFFFFF)

        // --- Layer 3: Primary Accent ---
        val pChroma = primaryHct.chroma.coerceAtMost(84.0)
        val primary =
            guardAgainstBoth(
                hue = primaryHct.hue,
                chroma = pChroma,
                startTone = if (dark) 80.0 else 40.0,
                bgA = surface,
                bgB = surfaceContainer,
                minContrast = 4.5,
                preferLight = dark,
            )
        val primaryTone = Hct.fromInt(primary).tone
        val onPrimary =
            guardAgainst(
                hue = primaryHct.hue,
                chroma = pChroma.coerceAtMost(24.0),
                startTone = if (primaryTone > 55.0) 14.0 else 98.0,
                background = primary,
                minContrast = 4.5,
                preferLight = primaryTone <= 55.0,
            )
        val primaryContainer =
            Hct.from(primaryHct.hue, pChroma.coerceAtMost(44.0), if (dark) 30.0 else 88.0).toInt()
        val onPrimaryContainer =
            guardAgainst(
                hue = primaryHct.hue,
                chroma = pChroma.coerceAtMost(32.0),
                startTone = if (dark) 92.0 else 16.0,
                background = primaryContainer,
                minContrast = 4.5,
                preferLight = dark,
            )
        val inversePrimary =
            Hct.from(primaryHct.hue, pChroma.coerceAtMost(64.0), if (dark) 40.0 else 80.0).toInt()

        val playbackColors =
            playbackColorsForSurface(layers.primary, dark = dark, background = playbackSurface)

        // --- Layer 4: Secondary & Harmonized Tertiary ---
        val sChroma = secHct.chroma.coerceAtMost(72.0)
        val secondary =
            guardAgainstBoth(
                hue = secHct.hue,
                chroma = sChroma,
                startTone = if (dark) 78.0 else 42.0,
                bgA = surface,
                bgB = surfaceContainer,
                minContrast = 4.5,
                preferLight = dark,
            )
        val secondaryTone = Hct.fromInt(secondary).tone
        val onSecondary =
            guardAgainst(
                hue = secHct.hue,
                chroma = sChroma.coerceAtMost(24.0),
                startTone = if (secondaryTone > 55.0) 14.0 else 98.0,
                background = secondary,
                minContrast = 4.5,
                preferLight = secondaryTone <= 55.0,
            )
        val secondaryContainer =
            Hct.from(secHct.hue, sChroma.coerceAtMost(42.0), if (dark) 28.0 else 87.0).toInt()
        val onSecondaryContainer =
            guardAgainst(
                hue = secHct.hue,
                chroma = sChroma.coerceAtMost(32.0),
                startTone = if (dark) 92.0 else 16.0,
                background = secondaryContainer,
                minContrast = 4.5,
                preferLight = dark,
            )

        val tHue = (secHct.hue + 24.0).mod(360.0)
        val tChroma = secHct.chroma.coerceIn(16.0, 56.0)
        val tertiary =
            guardAgainstBoth(
                hue = tHue,
                chroma = tChroma,
                startTone = if (dark) 79.0 else 43.0,
                bgA = surface,
                bgB = surfaceContainer,
                minContrast = 4.5,
                preferLight = dark,
            )
        val tertiaryTone = Hct.fromInt(tertiary).tone
        val onTertiary =
            guardAgainst(
                hue = tHue,
                chroma = tChroma.coerceAtMost(24.0),
                startTone = if (tertiaryTone > 55.0) 14.0 else 98.0,
                background = tertiary,
                minContrast = 4.5,
                preferLight = tertiaryTone <= 55.0,
            )
        val tertiaryContainer =
            Hct.from(tHue, tChroma.coerceAtMost(40.0), if (dark) 29.0 else 88.0).toInt()
        val onTertiaryContainer =
            guardAgainst(
                hue = tHue,
                chroma = tChroma.coerceAtMost(32.0),
                startTone = if (dark) 92.0 else 16.0,
                background = tertiaryContainer,
                minContrast = 4.5,
                preferLight = dark,
            )

        val dynamicScheme =
            DynamicScheme(
                Hct.fromInt(layers.primary),
                Variant.TONAL_SPOT,
                dark,
                0.0,
                TonalPalette.fromHueAndChroma(primaryHct.hue, pChroma),
                TonalPalette.fromHueAndChroma(secHct.hue, sChroma),
                TonalPalette.fromHueAndChroma(tHue, tChroma),
                TonalPalette.fromHueAndChroma(canvasHct.hue, canvasChroma),
                TonalPalette.fromHueAndChroma(containerHct.hue, containerChroma),
            )

        return DerivedPalette(
            dynamicScheme = dynamicScheme,
            surface = surface,
            background = background,
            onSurface = onSurface,
            onBackground = onBackground,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = onSurfaceVariant,
            surfaceDim = surfaceDim,
            surfaceBright = surfaceBright,
            surfaceContainerLowest = surfaceContainerLowest,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
            outline = outline,
            outlineVariant = outlineVariant,
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            inversePrimary = inversePrimary,
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            tertiary = tertiary,
            onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onTertiaryContainer,
            playbackSurface = playbackSurface,
            playbackSurfaceLowest = playbackSurfaceLowest,
            playbackSurfaceContainer = playbackSurfaceContainer,
            playbackSurfaceHigh = playbackSurfaceHigh,
            playbackSurfaceHighest = playbackSurfaceHighest,
            playbackOnSurface = playbackOnSurface,
            playbackOnSurfaceVariant = playbackOnSurfaceVariant,
            playbackOutline = playbackOutline,
            playbackRipple = playbackRipple,
            playbackAccent = playbackColors.accent,
            playbackAccentDim = playbackColors.accentDim,
            playbackOnAccent = playbackColors.onAccent,
        )
    }

    private fun guardAgainst(
        hue: Double,
        chroma: Double,
        startTone: Double,
        background: Int,
        minContrast: Double,
        preferLight: Boolean,
    ): Int {
        return if (preferLight) {
            liftToContrast(hue, chroma, background, minContrast, startTone)
        } else {
            lowerToContrast(hue, chroma, background, minContrast, startTone)
        }
    }

    private fun guardAgainstBoth(
        hue: Double,
        chroma: Double,
        startTone: Double,
        bgA: Int,
        bgB: Int,
        minContrast: Double,
        preferLight: Boolean,
    ): Int {
        val hct = Hct.from(hue, chroma, startTone)
        var tone = startTone
        if (preferLight) {
            while (
                (contrastRatio(hct.toInt(), bgA) < minContrast ||
                    contrastRatio(hct.toInt(), bgB) < minContrast) && tone < 99.0
            ) {
                tone += 1.0
                hct.tone = tone
            }
        } else {
            while (
                (contrastRatio(hct.toInt(), bgA) < minContrast ||
                    contrastRatio(hct.toInt(), bgB) < minContrast) && tone > 5.0
            ) {
                tone -= 1.0
                hct.tone = tone
            }
        }
        return hct.toInt()
    }

    private fun lowerToContrast(
        hue: Double,
        chroma: Double,
        background: Int,
        minContrast: Double,
        startTone: Double,
    ): Int {
        val hct = Hct.from(hue, chroma, startTone)
        var tone = startTone
        while (contrastRatio(hct.toInt(), background) < minContrast && tone > 10.0) {
            tone -= 1.0
            hct.tone = tone
        }
        return hct.toInt()
    }

    /** Lift a hue/chroma pair to [DARK_ACCENT_TONE], then raise tone until [minContrast] is met. */
    private fun liftToContrast(
        hue: Double,
        chroma: Double,
        background: Int,
        minContrast: Double,
        startTone: Double = DARK_ACCENT_TONE,
    ): Int {
        val hct = Hct.from(hue, chroma, startTone)
        var tone = startTone
        while (contrastRatio(hct.toInt(), background) < minContrast && tone < 100.0) {
            tone += 1.0
            hct.tone = tone
        }
        return hct.toInt()
    }

    /** The handful of M3 roles worth showing when previewing a seed before it is applied. */
    data class SchemePreview(val primary: Int, val primaryContainer: Int, val surface: Int)

    /**
     * Predict what a seed becomes, using the same Tonal Spot algorithm the system applies to
     * content-based color sources. The live theme still comes from [AccentThemer]; this only lets
     * the picker show the result before the user commits.
     *
     * @param seed The seed color to derive from.
     * @param dark Whether to derive the dark variant.
     * @param contrastLevel M3 contrast level, 0.0 for the standard one used by the system.
     */
    fun schemePreview(seed: Int, dark: Boolean, contrastLevel: Double = 0.0): SchemePreview {
        val scheme = SchemeTonalSpot(Hct.fromInt(seed), dark, contrastLevel)
        return SchemePreview(scheme.primary, scheme.primaryContainer, scheme.surface)
    }

    /**
     * Parse a user-entered seed color. Accepts #RRGGBB, RRGGBB, #AARRGGBB and AARRGGBB. Returns
     * null when the input is not a valid hex color. Pure JVM for unit testing.
     */
    fun parseHexSeed(input: String?): Int? {
        if (input == null) return null
        val raw = input.trim().removePrefix("#")
        return when (raw.length) {
            6 -> {
                // 6-digit RGB has an implicit full alpha channel.
                val rgb = raw.toIntOrNull(16) ?: return null
                0xFF000000.toInt() or rgb
            }
            8 ->
                // Use Long parsing: AARRGGBB with alpha >= 0x80 exceeds Int.MAX_VALUE and
                // toIntOrNull(16) would reject it as out of range.
                raw.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    /** Format an ARGB color as #RRGGBB for display in the input field. */
    fun formatHexSeed(argb: Int): String = "#%06X".format(0xFFFFFF and argb)

    /** WCAG 2.1 contrast ratio between two ARGB colors, in the range 1.0..21.0. */
    fun contrastRatio(foreground: Int, background: Int): Double {
        val a = relativeLuminance(foreground)
        val b = relativeLuminance(background)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = channelLuminance((argb shr 16) and 0xFF)
        val g = channelLuminance((argb shr 8) and 0xFF)
        val b = channelLuminance(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun channelLuminance(value: Int): Double {
        val c = value / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).let { Math.pow(it, 2.4) }
    }

    /** Quick-pick swatches tailored for Layer 1 (Canvas) in Light mode. */
    val CANVAS_QUICK_SWATCHES_LIGHT =
        intArrayOf(
            0xFFF8F6F1.toInt(), // 宣纸暖白
            0xFFF9F6F5.toInt(), // 微绯素白
            0xFFF9F6F7.toInt(), // 淡樱雾白
            0xFFF7F6F9.toInt(), // 浅堇素白
            0xFFF5F7F9.toInt(), // 雾凇冷白
            0xFFF5F8F8.toInt(), // 瓷青素白
            0xFFF6F8F6.toInt(), // 苔露素白
            0xFFF8F7F3.toInt(), // 麦芽浅白
            0xFFF6F5F2.toInt(), // 暖灰石
            0xFFF6F6F7.toInt(), // 石墨素白
        )

    /** Quick-pick swatches tailored for Layer 1 (Canvas) in Dark mode. */
    val CANVAS_QUICK_SWATCHES_DARK =
        intArrayOf(
            0xFF161412.toInt(), // 暖炭墨
            0xFF181414.toInt(), // 绛夜墨
            0xFF171416.toInt(), // 暮樱墨
            0xFF151418.toInt(), // 紫檀夜
            0xFF121519.toInt(), // 深海靛
            0xFF121718.toInt(), // 寒潭墨
            0xFF131714.toInt(), // 松烟墨
            0xFF171612.toInt(), // 焦茶黑
            0xFF131416.toInt(), // 黑胶炭
            0xFF141416.toInt(), // 石墨夜
        )

    /** Quick-pick swatches tailored for Layer 3 (Primary Accent). */
    val PRIMARY_QUICK_SWATCHES =
        intArrayOf(
            0xFF8A4842.toInt(), // 克制朱砂
            0xFF884D5D.toInt(), // 枯玫瑰
            0xFF6E5278.toInt(), // 烟紫
            0xFF5B527A.toInt(), // 暮堇
            0xFF48557A.toInt(), // 灰靛
            0xFF3B5D7C.toInt(), // 雾海蓝
            0xFF316073.toInt(), // 深海青
            0xFF2F636B.toInt(), // 瓷青
            0xFF32635A.toInt(), // 黛绿
            0xFF436246.toInt(), // 松烟绿
            0xFF4F633B.toInt(), // 苔原绿
            0xFF5E6436.toInt(), // 橄榄青
            0xFF735E31.toInt(), // 琥珀褐
            0xFF835638.toInt(), // 陶土棕
            0xFF634E44.toInt(), // 烘焙咖
            0xFF4B5056.toInt(), // 石墨灰
        )

    /** Quick-pick swatches tailored for Layer 4 (Editorial Secondary Accent). */
    val SECONDARY_QUICK_SWATCHES =
        intArrayOf(
            0xFF7E6856.toInt(), // 浅胡桃
            0xFF5E7185.toInt(), // 雾石蓝
            0xFF8E6C73.toInt(), // 干枯蔷薇
            0xFF7A7265.toInt(), // 亚麻灰棕
            0xFF607562.toInt(), // 鼠尾草灰绿
            0xFF6E6887.toInt(), // 灰堇紫
            0xFF53767B.toInt(), // 苍青
            0xFF8C6C58.toInt(), // 砂岩棕
            0xFF827355.toInt(), // 沙丘褐
            0xFF696E74.toInt(), // 铅石板
        )

    /**
     * Curated 4-layer presets keyed by [Accent.index]. Covers all 16 conservative static accents
     * (0..15) plus 4 signature editorial themes (18..21).
     */
    val PRESETS: Map<Int, AccentPreset> =
        mapOf(
            // 0: Red — 克制朱砂 + 灰陶点缀
            0 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF9F6F5.toInt(), 0xFFF0EAE8.toInt(), 0xFF8A4842.toInt(), 0xFF8E655E.toInt()),
                    dark = AccentLayerSeeds(0xFF181414.toInt(), 0xFF241E1D.toInt(), 0xFFDCA7A0.toInt(), 0xFFBC9A94.toInt()),
                ),
            // 1: Pink — 枯玫瑰 + 藕灰点缀
            1 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF9F6F7.toInt(), 0xFFF0EAEB.toInt(), 0xFF884D5D.toInt(), 0xFF8F6A73.toInt()),
                    dark = AccentLayerSeeds(0xFF181416.toInt(), 0xFF241E20.toInt(), 0xFFDCABB7.toInt(), 0xFFBC9AA3.toInt()),
                ),
            // 2: Purple — 烟紫 + 灰紫点缀
            2 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF8F6F9.toInt(), 0xFFEEEAF0.toInt(), 0xFF6E5278.toInt(), 0xFF7C6A85.toInt()),
                    dark = AccentLayerSeeds(0xFF161418.toInt(), 0xFF221E24.toInt(), 0xFFC9B2D4.toInt(), 0xFFAFA0B8.toInt()),
                ),
            // 3: Deep Purple — 暮堇 + 灰蓝紫点缀
            3 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF7F6F9.toInt(), 0xFFECEAF1.toInt(), 0xFF5B527A.toInt(), 0xFF6E6887.toInt()),
                    dark = AccentLayerSeeds(0xFF151418.toInt(), 0xFF201E25.toInt(), 0xFFBDB5D9.toInt(), 0xFFA5A0BA.toInt()),
                ),
            // 4: Indigo — 灰靛 + 雾蓝点缀
            4 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF6F7F9.toInt(), 0xFFEAECEF.toInt(), 0xFF48557A.toInt(), 0xFF616B87.toInt()),
                    dark = AccentLayerSeeds(0xFF131519.toInt(), 0xFF1E2027.toInt(), 0xFFAEBADB.toInt(), 0xFF9BA4BC.toInt()),
                ),
            // 5: Blue — 雾海蓝 + 浅石板蓝点缀
            5 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF5F7F9.toInt(), 0xFFE9EEF2.toInt(), 0xFF3B5D7C.toInt(), 0xFF597288.toInt()),
                    dark = AccentLayerSeeds(0xFF121519.toInt(), 0xFF1C2127.toInt(), 0xFFA3C1DC.toInt(), 0xFF92A9BD.toInt()),
                ),
            // 6: Deep Blue — 深海青 + 灰青点缀
            6 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF5F8F9.toInt(), 0xFFE8EFF2.toInt(), 0xFF316073.toInt(), 0xFF527482.toInt()),
                    dark = AccentLayerSeeds(0xFF121618.toInt(), 0xFF1B2226.toInt(), 0xFF9AC4D6.toInt(), 0xFF8BAAB8.toInt()),
                ),
            // 7: Cyan — 瓷青 + 苍青点缀
            7 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF5F8F8.toInt(), 0xFFE8EFEF.toInt(), 0xFF2F636B.toInt(), 0xFF53767B.toInt()),
                    dark = AccentLayerSeeds(0xFF121718.toInt(), 0xFF1B2324.toInt(), 0xFF98C7CE.toInt(), 0xFF8AACB1.toInt()),
                ),
            // 8: Teal — 黛绿 + 灰青绿点缀
            8 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF5F8F7.toInt(), 0xFFE8EFEC.toInt(), 0xFF32635A.toInt(), 0xFF54766F.toInt()),
                    dark = AccentLayerSeeds(0xFF121716.toInt(), 0xFF1B2321.toInt(), 0xFF9AC7BE.toInt(), 0xFF8CACA5.toInt()),
                ),
            // 9: Green — 松烟绿 + 鼠尾草灰绿点缀
            9 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF6F8F6.toInt(), 0xFFEAEFE9.toInt(), 0xFF436246.toInt(), 0xFF607562.toInt()),
                    dark = AccentLayerSeeds(0xFF131714.toInt(), 0xFF1D231E.toInt(), 0xFFA7C6A9.toInt(), 0xFF94AC96.toInt()),
                ),
            // 10: Deep Green — 苔原绿 + 灰苔点缀
            10 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF6F8F5.toInt(), 0xFFEBEFE8.toInt(), 0xFF4F633B.toInt(), 0xFF69765B.toInt()),
                    dark = AccentLayerSeeds(0xFF141713.toInt(), 0xFF1F231C.toInt(), 0xFFB1C69D.toInt(), 0xFF9CAE8D.toInt()),
                ),
            // 11: Lime — 橄榄青 + 灰草绿点缀
            11 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF7F8F4.toInt(), 0xFFEDEFE6.toInt(), 0xFF5E6436.toInt(), 0xFF747858.toInt()),
                    dark = AccentLayerSeeds(0xFF151713.toInt(), 0xFF20231B.toInt(), 0xFFBEC497.toInt(), 0xFFA8AC8C.toInt()),
                ),
            // 12: Yellow — 琥珀褐 + 沙丘灰褐点缀
            12 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF8F7F3.toInt(), 0xFFEFECE4.toInt(), 0xFF735E31.toInt(), 0xFF827355.toInt()),
                    dark = AccentLayerSeeds(0xFF171612.toInt(), 0xFF23211A.toInt(), 0xFFD2BE93.toInt(), 0xFFB3A68B.toInt()),
                ),
            // 13: Orange — 陶土棕 + 砂岩灰棕点缀
            13 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF9F6F3.toInt(), 0xFFF0EAE3.toInt(), 0xFF835638.toInt(), 0xFF8C6C58.toInt()),
                    dark = AccentLayerSeeds(0xFF181512.toInt(), 0xFF241F1B.toInt(), 0xFFD8B197.toInt(), 0xFFB9A090.toInt()),
                ),
            // 14: Brown — 烘焙咖 + 暖灰褐点缀
            14 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF8F6F4.toInt(), 0xFFEEEAE6.toInt(), 0xFF634E44.toInt(), 0xFF7A6A62.toInt()),
                    dark = AccentLayerSeeds(0xFF171514.toInt(), 0xFF221F1D.toInt(), 0xFFC7B3A9.toInt(), 0xFFAD9E97.toInt()),
                ),
            // 15: Grey — 石墨灰 + 铅灰点缀
            15 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF6F6F7.toInt(), 0xFFECECEE.toInt(), 0xFF4B5056.toInt(), 0xFF696E74.toInt()),
                    dark = AccentLayerSeeds(0xFF141416.toInt(), 0xFF1F2023.toInt(), 0xFFBFC4CA.toInt(), 0xFFA2A6AC.toInt()),
                ),
            // 18: Warm Paper (纸墨暖白) — 宣纸素白 + 浅麻容器 + 墨棕主色 + 浅胡桃点缀
            18 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF8F6F1.toInt(), 0xFFEFECE4.toInt(), 0xFF5B4B3E.toInt(), 0xFF7E6856.toInt()),
                    dark = AccentLayerSeeds(0xFF161412.toInt(), 0xFF211E1B.toInt(), 0xFFD6C7B5.toInt(), 0xFFB5A391.toInt()),
                ),
            // 19: Frost Slate (雾凇冷蓝) — 冷雪素底 + 冰灰容器 + 雾海蓝主色 + 雾石蓝点缀
            19 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF5F7F9.toInt(), 0xFFEAEFF4.toInt(), 0xFF3D5A73.toInt(), 0xFF5E7185.toInt()),
                    dark = AccentLayerSeeds(0xFF121519.toInt(), 0xFF1C2128.toInt(), 0xFFA7C1D9.toInt(), 0xFF94A9BD.toInt()),
                ),
            // 20: Twilight Sakura (暮樱绯) — 浅樱素底 + 藕荷容器 + 暮樱主色 + 干枯蔷薇点缀
            20 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF9F6F7.toInt(), 0xFFF0EAEB.toInt(), 0xFF7D4E5B.toInt(), 0xFF8E6C73.toInt()),
                    dark = AccentLayerSeeds(0xFF171416.toInt(), 0xFF231E21.toInt(), 0xFFD9B2BC.toInt(), 0xFFBA9DA5.toInt()),
                ),
            // 21: Midnight Vinyl (午夜黑胶) — 素灰白 + 暖金褐主色 + 亚麻灰棕点缀
            21 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFF6F5F2.toInt(), 0xFFECEAE4.toInt(), 0xFF6E5B3B.toInt(), 0xFF7A7265.toInt()),
                    dark = AccentLayerSeeds(0xFF131416.toInt(), 0xFF1E1F23.toInt(), 0xFFD4BE94.toInt(), 0xFFA8A296.toInt()),
                ),
            // 22: Flexoki Ink (Flexoki 青墨) — 暖纸(#FFFCF0) + 浅纸(#F2F0E5) + 青墨(#24837B) + 赭金(#AD8301)
            22 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFFFFCF0.toInt(), 0xFFF2F0E5.toInt(), 0xFF24837B.toInt(), 0xFFAD8301.toInt()),
                    dark = AccentLayerSeeds(0xFF100F0F.toInt(), 0xFF1C1B1A.toInt(), 0xFF3AA99F.toInt(), 0xFFD0A215.toInt()),
                ),
            // 23: Flexoki Clay (Flexoki 陶墨) — 暖纸(#FFFCF0) + 浅纸(#F2F0E5) + 赤陶(#BC5215) + 苔墨(#66800B)
            23 to
                AccentPreset(
                    light = AccentLayerSeeds(0xFFFFFCF0.toInt(), 0xFFF2F0E5.toInt(), 0xFFBC5215.toInt(), 0xFF66800B.toInt()),
                    dark = AccentLayerSeeds(0xFF100F0F.toInt(), 0xFF1C1B1A.toInt(), 0xFFDA702C.toInt(), 0xFF879A39.toInt()),
                ),
        )
}

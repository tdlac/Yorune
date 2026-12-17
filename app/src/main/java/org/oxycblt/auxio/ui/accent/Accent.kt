/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * Accent.kt is part of Auxio.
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

import android.os.Build
import org.oxycblt.auxio.R
import timber.log.Timber as L

private val accentNames =
    intArrayOf(
        R.string.clr_red,
        R.string.clr_pink,
        R.string.clr_purple,
        R.string.clr_deep_purple,
        R.string.clr_indigo,
        R.string.clr_blue,
        R.string.clr_deep_blue,
        R.string.clr_cyan,
        R.string.clr_teal,
        R.string.clr_green,
        R.string.clr_deep_green,
        R.string.clr_lime,
        R.string.clr_yellow,
        R.string.clr_orange,
        R.string.clr_brown,
        R.string.clr_grey,
        R.string.clr_dynamic,
        R.string.clr_custom,
        R.string.clr_warm_paper,
        R.string.clr_frost_slate,
        R.string.clr_twilight_sakura,
        R.string.clr_midnight_vinyl,
        R.string.clr_flexoki_ink,
        R.string.clr_flexoki_clay,
    )

private val accentThemes =
    intArrayOf(
        R.style.Theme_Auxio_Red,
        R.style.Theme_Auxio_Pink,
        R.style.Theme_Auxio_Purple,
        R.style.Theme_Auxio_DeepPurple,
        R.style.Theme_Auxio_Indigo,
        R.style.Theme_Auxio_Blue,
        R.style.Theme_Auxio_DeepBlue,
        R.style.Theme_Auxio_Cyan,
        R.style.Theme_Auxio_Teal,
        R.style.Theme_Auxio_Green,
        R.style.Theme_Auxio_DeepGreen,
        R.style.Theme_Auxio_Lime,
        R.style.Theme_Auxio_Yellow,
        R.style.Theme_Auxio_Orange,
        R.style.Theme_Auxio_Brown,
        R.style.Theme_Auxio_Grey,
        R.style.Theme_Auxio_App, // Dynamic colors are on the base theme
        R.style.Theme_Auxio_App, // Custom accent is applied at runtime via ColorResourcesOverride
        R.style.Theme_Auxio_Brown, // Warm Paper fallback
        R.style.Theme_Auxio_Blue, // Frost Slate fallback
        R.style.Theme_Auxio_Pink, // Twilight Sakura fallback
        R.style.Theme_Auxio_Yellow, // Midnight Vinyl fallback
        R.style.Theme_Auxio_Teal, // Flexoki Ink fallback
        R.style.Theme_Auxio_Orange, // Flexoki Clay fallback
    )

private val accentBlackThemes =
    intArrayOf(
        R.style.Theme_Auxio_Red_Black,
        R.style.Theme_Auxio_Pink_Black,
        R.style.Theme_Auxio_Purple_Black,
        R.style.Theme_Auxio_DeepPurple_Black,
        R.style.Theme_Auxio_Indigo_Black,
        R.style.Theme_Auxio_Blue_Black,
        R.style.Theme_Auxio_DeepBlue_Black,
        R.style.Theme_Auxio_Cyan_Black,
        R.style.Theme_Auxio_Teal_Black,
        R.style.Theme_Auxio_Green_Black,
        R.style.Theme_Auxio_DeepGreen_Black,
        R.style.Theme_Auxio_Lime_Black,
        R.style.Theme_Auxio_Yellow_Black,
        R.style.Theme_Auxio_Orange_Black,
        R.style.Theme_Auxio_Brown_Black,
        R.style.Theme_Auxio_Grey_Black,
        R.style.Theme_Auxio_Black, // Dynamic colors are on the base theme
        R.style.Theme_Auxio_Black, // Custom accent is applied at runtime via ColorResourcesOverride
        R.style.Theme_Auxio_Brown_Black, // Warm Paper black fallback
        R.style.Theme_Auxio_Blue_Black, // Frost Slate black fallback
        R.style.Theme_Auxio_Pink_Black, // Twilight Sakura black fallback
        R.style.Theme_Auxio_Yellow_Black, // Midnight Vinyl black fallback
        R.style.Theme_Auxio_Teal_Black, // Flexoki Ink black fallback
        R.style.Theme_Auxio_Orange_Black, // Flexoki Clay black fallback
    )

private val accentPrimaryColors =
    intArrayOf(
        R.color.red_primary,
        R.color.pink_primary,
        R.color.purple_primary,
        R.color.deep_purple_primary,
        R.color.indigo_primary,
        R.color.blue_primary,
        R.color.deep_blue_primary,
        R.color.cyan_primary,
        R.color.teal_primary,
        R.color.green_primary,
        R.color.deep_green_primary,
        R.color.lime_primary,
        R.color.yellow_primary,
        R.color.orange_primary,
        R.color.brown_primary,
        R.color.grey_primary,
        R.color.dynamic_primary,
        R.color.dynamic_primary, // Custom swatch preview is colored at bind time, not from resources
        R.color.brown_primary, // Warm Paper fallback
        R.color.blue_primary, // Frost Slate fallback
        R.color.pink_primary, // Twilight Sakura fallback
        R.color.yellow_primary, // Midnight Vinyl fallback
        R.color.teal_primary, // Flexoki Ink fallback
        R.color.orange_primary, // Flexoki Clay fallback
    )

/**
 * The data object for a colored theme to use in the UI. This can be nominally used to gleam some
 * attributes about a given color scheme, but this is not recommended. Attributes are the better
 * option in nearly all cases.
 *
 * @param index The unique number for this particular accent.
 * @author Alexander Capehart (OxygenCobalt)
 */
class Accent private constructor(val index: Int) {
    /** The name of this [Accent]. */
    val name: Int
        get() = accentNames[index]

    /** The theme resource for this accent. */
    val theme: Int
        get() = accentThemes[index]

    /**
     * The black theme resource for this accent. Identical to [theme], but with a black background.
     */
    val blackTheme: Int
        get() = accentBlackThemes[index]

    /** The accent's primary color. */
    val primary: Int
        get() = accentPrimaryColors[index]

    /** The 4-layer preset definition for this accent, or null for dynamic/custom. */
    val preset: AccentPalette.AccentPreset?
        get() = AccentPalette.PRESETS[index]

    val isDynamic: Boolean
        get() = index == DYNAMIC

    val isCustom: Boolean
        get() = index == CUSTOM

    /**
     * The ARGB seed of this accent for palette derivation. Static/curated presets map to their
     * light primary seed; dynamic/custom accents are resolved by [AccentThemer].
     */
    val primarySeed: Int
        get() =
            preset?.light?.primary
                ?: if (index in AccentPalette.STATIC_SEEDS.indices) {
                    AccentPalette.STATIC_SEEDS[index]
                } else {
                    AccentThemer.FALLBACK_SEED
                }

    override fun equals(other: Any?) = other is Accent && index == other.index

    override fun hashCode() = index.hashCode()

    companion object {
        /**
         * Create a new instance.
         *
         * @param index The unique number for this particular accent.
         * @return A new [Accent] with the specified [index]. If [index] is not within the range of
         *   valid accents, [index] will be [DEFAULT] instead.
         */
        fun from(index: Int): Accent {
            if (index !in 0 until MAX) {
                L.w("Accent is out of bounds [idx: $index]")
                return Accent(DEFAULT)
            }
            return Accent(index)
        }

        /** Index of the dynamic-color accent (kept at 16 for legacy preference stability). */
        const val DYNAMIC = 16

        /** Index of the user-defined custom accent (kept at 17 for legacy preference stability). */
        const val CUSTOM = 17

        /** Curated 4-layer editorial presets appended after CUSTOM. */
        const val WARM_PAPER = 18
        const val FROST_SLATE = 19
        const val TWILIGHT_SAKURA = 20
        const val MIDNIGHT_VINYL = 21
        const val FLEXOKI_INK = 22
        const val FLEXOKI_CLAY = 23

        /** The default accent. */
        val DEFAULT =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Use dynamic coloring on devices that support it.
                DYNAMIC
            } else {
                // Use blue everywhere else.
                5
            }

        /** The amount of valid accents. */
        val MAX = FLEXOKI_CLAY + 1

        /** Number of leading entries in [DISPLAY_ORDER] shown in the curated section. */
        const val CURATED_SECTION_COUNT = 8

        /** Display order in the picker: 6 curated editorial presets + Dynamic + Custom, then 16 classic restrained palettes. */
        val DISPLAY_ORDER =
            intArrayOf(
                WARM_PAPER,
                FROST_SLATE,
                TWILIGHT_SAKURA,
                MIDNIGHT_VINYL,
                FLEXOKI_INK,
                FLEXOKI_CLAY,
                DYNAMIC,
                CUSTOM,
                0,
                1,
                2,
                3,
                4,
                5,
                6,
                7,
                8,
                9,
                10,
                11,
                12,
                13,
                14,
                15,
            )
    }
}

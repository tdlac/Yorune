/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AccentThemer.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.app.Activity
import com.google.android.material.R as MR
import com.google.android.material.color.ColorResourcesOverride
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.color.MaterialColorUtilitiesHelper
import org.oxycblt.auxio.R
import org.oxycblt.auxio.ui.UISettings
import timber.log.Timber as L

/**
 * Applies either a 4-layer [AccentPalette.DerivedPalette] (for presets & custom 4-layer themes)
 * or a single-seed [DynamicColors] override to the Activity at runtime.
 *
 * Must be called after the base [android.app.Activity.setTheme] and before layout inflation.
 *
 * @author tdlac
 */
object AccentThemer {
    /** Sentinel value stored in SharedPreferences when no custom seed has been chosen yet. */
    const val UNSET_SEED = -1

    /** Fallback seed used when the custom accent has no stored seed yet (Auxio blue). */
    const val FALLBACK_SEED = 0xFF28569C.toInt()

    /**
     * Apply [seed] as a content-based dynamic color source to [activity]. No-op if the device does
     * not support dynamic colors; in that case the base static theme remains in effect.
     */
    fun apply(activity: Activity, seed: Int) {
        if (!DynamicColors.isDynamicColorAvailable()) return
        val options = DynamicColorsOptions.Builder().setContentBasedSource(seed).build()
        DynamicColors.applyToActivityIfAvailable(activity, options)
    }

    /**
     * Apply a derived 4-layer palette to [activity] via [ColorResourcesOverride] (API 30+),
     * overriding both Material 3 personalized color tokens and Yorune playback surface colors.
     *
     * @return true if applied successfully, false if unsupported or failed.
     */
    @SuppressLint("RestrictedApi")
    fun applyPalette(activity: Activity, palette: AccentPalette.DerivedPalette): Boolean {
        val override = ColorResourcesOverride.getInstance() ?: return false
        val m3Map =
            MaterialColorUtilitiesHelper.createColorResourcesIdsToColorValues(palette.dynamicScheme)
                .toMutableMap()

        // Override all M3 roles with our exact 4-layer derived colors
        m3Map[MR.color.material_personalized_color_surface] = palette.surface
        m3Map[MR.color.material_personalized_color_background] = palette.background
        m3Map[MR.color.material_personalized_color_on_surface] = palette.onSurface
        m3Map[MR.color.material_personalized_color_on_background] = palette.onBackground
        m3Map[MR.color.material_personalized_color_surface_variant] = palette.surfaceVariant
        m3Map[MR.color.material_personalized_color_on_surface_variant] = palette.onSurfaceVariant
        m3Map[MR.color.material_personalized_color_surface_dim] = palette.surfaceDim
        m3Map[MR.color.material_personalized_color_surface_bright] = palette.surfaceBright
        m3Map[MR.color.material_personalized_color_surface_container_lowest] =
            palette.surfaceContainerLowest
        m3Map[MR.color.material_personalized_color_surface_container_low] =
            palette.surfaceContainerLow
        m3Map[MR.color.material_personalized_color_surface_container] = palette.surfaceContainer
        m3Map[MR.color.material_personalized_color_surface_container_high] =
            palette.surfaceContainerHigh
        m3Map[MR.color.material_personalized_color_surface_container_highest] =
            palette.surfaceContainerHighest
        m3Map[MR.color.material_personalized_color_outline] = palette.outline
        m3Map[MR.color.material_personalized_color_outline_variant] = palette.outlineVariant

        m3Map[MR.color.material_personalized_color_primary] = palette.primary
        m3Map[MR.color.material_personalized_color_on_primary] = palette.onPrimary
        m3Map[MR.color.material_personalized_color_primary_container] = palette.primaryContainer
        m3Map[MR.color.material_personalized_color_on_primary_container] = palette.onPrimaryContainer
        m3Map[MR.color.material_personalized_color_primary_inverse] = palette.inversePrimary

        m3Map[MR.color.material_personalized_color_secondary] = palette.secondary
        m3Map[MR.color.material_personalized_color_on_secondary] = palette.onSecondary
        m3Map[MR.color.material_personalized_color_secondary_container] = palette.secondaryContainer
        m3Map[MR.color.material_personalized_color_on_secondary_container] =
            palette.onSecondaryContainer

        m3Map[MR.color.material_personalized_color_tertiary] = palette.tertiary
        m3Map[MR.color.material_personalized_color_on_tertiary] = palette.onTertiary
        m3Map[MR.color.material_personalized_color_tertiary_container] = palette.tertiaryContainer
        m3Map[MR.color.material_personalized_color_on_tertiary_container] =
            palette.onTertiaryContainer

        // Add Yorune playback surface roles (do NOT override R.color.playback_accent / on_accent
        // because PlaybackAccent.detectRoles() relies on LEGACY_ACCENT sentinel matching).
        val combinedMap = m3Map.toMutableMap()
        combinedMap[R.color.playback_surface] = palette.playbackSurface
        combinedMap[R.color.playback_surface_lowest] = palette.playbackSurfaceLowest
        combinedMap[R.color.playback_surface_container] = palette.playbackSurfaceContainer
        combinedMap[R.color.playback_surface_high] = palette.playbackSurfaceHigh
        combinedMap[R.color.playback_surface_highest] = palette.playbackSurfaceHighest
        combinedMap[R.color.playback_on_surface] = palette.playbackOnSurface
        combinedMap[R.color.playback_on_surface_variant] = palette.playbackOnSurfaceVariant
        combinedMap[R.color.playback_outline] = palette.playbackOutline
        combinedMap[R.color.playback_ripple] = palette.playbackRipple

        val appliedCombined =
            runCatching { override.applyIfPossible(activity, combinedMap) }
                .onFailure { L.w(it, "Combined ColorResourcesOverride failed, retrying M3-only") }
                .getOrDefault(false)
        if (appliedCombined) return true

        return runCatching { override.applyIfPossible(activity, m3Map) }
            .onFailure { L.w(it, "M3-only ColorResourcesOverride failed") }
            .getOrDefault(false)
    }

    /**
     * Normalize a stored seed value to an opaque ARGB color.
     * Supports both 24-bit RGB (`0x00RRGGBB`) and legacy opaque ARGB (`0xFFRRGGBB`), while
     * treating [UNSET_SEED] (`-1`) as unset.
     */
    fun normalizeStoredSeed(raw: Int): Int =
        if (raw == UNSET_SEED) FALLBACK_SEED else (raw or 0xFF000000.toInt())

    /** Resolve the effective opaque ARGB seed for the current mode, falling back to [FALLBACK_SEED]. */
    fun resolveSeed(lightSeed: Int, darkSeed: Int, isNight: Boolean): Int {
        val raw = if (isNight) darkSeed else lightSeed
        return normalizeStoredSeed(raw)
    }

    /** Resolve the effective 4-layer custom seeds for [isNight], auto-filling unset layers. */
    fun resolveCustomLayers(uiSettings: UISettings, isNight: Boolean): AccentPalette.AccentLayerSeeds {
        val primary = resolveSeed(uiSettings.customSeedLight, uiSettings.customSeedDark, isNight)
        val style = AccentPalette.AccentStyle.fromCode(uiSettings.customStyle)
        val auto = AccentPalette.deriveLayersFromPrimary(primary, style, dark = isNight)
        val rawCanvas = if (isNight) uiSettings.customCanvasDark else uiSettings.customCanvasLight
        val rawContainer =
            if (isNight) uiSettings.customContainerDark else uiSettings.customContainerLight
        val rawSecondary =
            if (isNight) uiSettings.customSecondaryDark else uiSettings.customSecondaryLight
        return AccentPalette.AccentLayerSeeds(
            canvas = if (rawCanvas == UNSET_SEED) auto.canvas else (rawCanvas or 0xFF000000.toInt()),
            container =
                if (rawContainer == UNSET_SEED) auto.container
                else (rawContainer or 0xFF000000.toInt()),
            primary = primary,
            secondary =
                if (rawSecondary == UNSET_SEED) auto.secondary
                else (rawSecondary or 0xFF000000.toInt()),
        )
    }

    /**
     * Resolve the active 4-layer seeds for [uiSettings], or null when [Accent.DYNAMIC] is active.
     */
    fun resolveLayers(uiSettings: UISettings, isNight: Boolean): AccentPalette.AccentLayerSeeds? {
        val accent = uiSettings.accent
        if (accent.isDynamic) return null
        if (accent.isCustom) return resolveCustomLayers(uiSettings, isNight)
        val preset = accent.preset ?: return null
        return if (isNight) preset.dark else preset.light
    }

    /**
     * Derive the playback accent from [uiSettings] for the current [isNight] mode.
     */
    fun playbackAccent(uiSettings: UISettings, isNight: Boolean): Int {
        val layers = resolveLayers(uiSettings, isNight)
        val seed = layers?.primary ?: FALLBACK_SEED
        val palette =
            if (layers != null) {
                AccentPalette.deriveScheme(
                    layers,
                    dark = isNight,
                    black = isNight && uiSettings.useBlackTheme,
                )
            } else {
                null
            }
        val bg =
            palette?.playbackSurface
                ?: if (isNight) AccentPalette.PLAYBACK_SURFACE
                else AccentPalette.PLAYBACK_SURFACE_LIGHT
        return AccentPalette.playbackColorsForSurface(seed, dark = isNight, background = bg).accent
    }

    /**
     * Derive the playback dark-surface accent from the effective seed. Kept for compatibility with
     * existing callers.
     */
    fun playbackAccent(accent: Accent, lightSeed: Int, darkSeed: Int, isNight: Boolean): Int {
        val seed =
            if (accent.index == Accent.CUSTOM) {
                resolveSeed(lightSeed, darkSeed, isNight)
            } else {
                accent.primarySeed
            }
        return AccentPalette.playbackColors(seed).accent
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackAccent.kt is part of Auxio.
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

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import java.util.WeakHashMap
import org.oxycblt.auxio.R

/** Recolors only the legacy-accent roles in a playback view tree. */
object PlaybackAccent {
    const val LEGACY_ACCENT = 0xFFE3D7C4.toInt()
    const val LEGACY_ACCENT_LIGHT = 0xFF4A4458.toInt()

    private const val ROLE_TEXT = 1 shl 0
    private const val ROLE_BTN_ICON = 1 shl 1
    private const val ROLE_BTN_BG = 1 shl 2
    private const val ROLE_IMG_TINT = 1 shl 3
    private const val ROLE_SLIDER_THUMB = 1 shl 4
    private const val ROLE_SLIDER_TRACK = 1 shl 5

    private val lastAccents = WeakHashMap<View, Int>()

    fun apply(
        root: View,
        accent: Int,
        onAccent: Int = AccentPalette.playbackColors(accent).onAccent,
    ) {
        walk(root, accent, onAccent)
    }

    /** Resolve the same contrast-guarded accent roles used by [applyForSurface]. */
    fun colorsForSurface(
        root: View,
        seedOrAccent: Int,
        dark: Boolean,
        surfaceBackground: Int? = null,
    ): AccentPalette.PlaybackColors {
        val bg =
            surfaceBackground
                ?: runCatching { ContextCompat.getColor(root.context, R.color.playback_surface) }
                    .getOrElse {
                        if (dark) AccentPalette.PLAYBACK_SURFACE
                        else AccentPalette.PLAYBACK_SURFACE_LIGHT
                    }
        return AccentPalette.playbackColorsForSurface(seedOrAccent, dark, background = bg)
    }

    fun applyForSurface(
        root: View,
        seedOrAccent: Int,
        dark: Boolean,
        surfaceBackground: Int? = null,
    ) {
        val colors = colorsForSurface(root, seedOrAccent, dark, surfaceBackground)
        walk(root, colors.accent, colors.onAccent)
    }

    private fun walk(view: View, accent: Int, onAccent: Int) {
        val taggedMask = view.getTag(R.id.tag_playback_accent_roles) as? Int
        val oldAccent = lastAccents[view] ?: LEGACY_ACCENT
        val mask =
            taggedMask
                ?: detectRoles(view).also { roles ->
                    if (roles != 0) {
                        view.setTag(R.id.tag_playback_accent_roles, roles)
                    }
                }

        if (mask != 0) {
            val accentList = ColorStateList.valueOf(accent)
            when (view) {
                is MaterialButton -> {
                    if (mask and ROLE_TEXT != 0) {
                        view.setTextColor(view.textColors.recolor(oldAccent, accent))
                    }
                    if (mask and ROLE_BTN_ICON != 0) {
                        view.iconTint = view.iconTint.recolor(oldAccent, accent) ?: accentList
                    }
                    if (mask and ROLE_BTN_BG != 0) {
                        view.backgroundTintList =
                            view.backgroundTintList?.recolor(oldAccent, accent) ?: accentList
                        view.iconTint = ColorStateList.valueOf(onAccent)
                    }
                }
                is TextView -> {
                    if (mask and ROLE_TEXT != 0) {
                        view.setTextColor(view.textColors.recolor(oldAccent, accent))
                    }
                }
                is ImageView -> {
                    if (mask and ROLE_IMG_TINT != 0) {
                        view.imageTintList =
                            view.imageTintList?.recolor(oldAccent, accent) ?: accentList
                    }
                }
                is Slider -> {
                    if (mask and ROLE_SLIDER_THUMB != 0) {
                        view.thumbTintList =
                            view.thumbTintList?.recolor(oldAccent, accent) ?: accentList
                    }
                    if (mask and ROLE_SLIDER_TRACK != 0) {
                        view.trackActiveTintList =
                            view.trackActiveTintList?.recolor(oldAccent, accent) ?: accentList
                    }
                }
                is LinearProgressIndicator -> {
                    if (mask and ROLE_SLIDER_TRACK != 0) view.setIndicatorColor(accent)
                }
            }
            lastAccents[view] = accent
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) walk(view.getChildAt(i), accent, onAccent)
        }
    }

    private fun detectRoles(view: View): Int {
        var mask = 0
        when (view) {
            is MaterialButton -> {
                if (view.textColors.containsLegacy()) mask = mask or ROLE_TEXT
                if (view.iconTint.containsLegacy()) mask = mask or ROLE_BTN_ICON
                if (view.backgroundTintList.containsLegacy()) mask = mask or ROLE_BTN_BG
            }
            is TextView -> if (view.textColors.containsLegacy()) mask = mask or ROLE_TEXT
            is ImageView -> if (view.imageTintList.containsLegacy()) mask = mask or ROLE_IMG_TINT
            is Slider -> {
                if (view.thumbTintList.containsLegacy()) mask = mask or ROLE_SLIDER_THUMB
                if (view.trackActiveTintList.containsLegacy()) mask = mask or ROLE_SLIDER_TRACK
            }
            is LinearProgressIndicator ->
                if (view.indicatorColor.any { it.isLegacyAccent() }) {
                    mask = mask or ROLE_SLIDER_TRACK
                }
        }
        return mask
    }

    private fun ColorStateList?.containsLegacy(): Boolean =
        this != null &&
            listOf(
                    intArrayOf(),
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf(android.R.attr.state_selected),
                    intArrayOf(android.R.attr.state_activated),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(-android.R.attr.state_enabled),
                )
                .any { getColorForState(it, defaultColor).isLegacyAccent() }

    private fun ColorStateList.recolor(oldAccent: Int, newAccent: Int): ColorStateList {
        if (!isStateful) return ColorStateList.valueOf(replace(defaultColor, oldAccent, newAccent))
        val enabled = intArrayOf(android.R.attr.state_enabled)
        val checked = intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled)
        val selected = intArrayOf(android.R.attr.state_selected, android.R.attr.state_enabled)
        val activated = intArrayOf(android.R.attr.state_activated, android.R.attr.state_enabled)
        val pressed = intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled)
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        val default = getDefaultColor()
        val states =
            arrayOf(
                disabled,
                checked,
                selected,
                activated,
                pressed,
                enabled,
                intArrayOf(),
            )
        val colors =
            states.map { state ->
                replace(getColorForState(state, default), oldAccent, newAccent)
            }
        return ColorStateList(states, colors.toIntArray())
    }

    private fun replace(color: Int, oldAccent: Int, newAccent: Int): Int =
        if (color.isLegacyAccent() || color.hasRgb(oldAccent)) {
            (color and Color.BLACK) or (newAccent and 0x00FFFFFF)
        } else {
            color
        }

    private fun Int.isLegacyAccent(): Boolean =
        hasRgb(LEGACY_ACCENT) || hasRgb(LEGACY_ACCENT_LIGHT)

    private fun Int.hasRgb(other: Int): Boolean = (this and 0x00FFFFFF) == (other and 0x00FFFFFF)
}

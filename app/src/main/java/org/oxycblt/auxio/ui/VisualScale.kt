/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * VisualScale.kt is part of Auxio.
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

package org.oxycblt.auxio.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import androidx.preference.PreferenceManager
import com.google.android.material.shape.AbsoluteCornerSize
import com.google.android.material.shape.CornerSize
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R

/**
 * App-wide text scale presets multiplied on top of the system [android.content.res.Configuration.fontScale].
 */
enum class FontScale(val intCode: Int, val multiplier: Float) {
    COMPACT(IntegerTable.FONT_SCALE_COMPACT, 0.90f),
    DEFAULT(IntegerTable.FONT_SCALE_DEFAULT, 1.00f),
    MEDIUM(IntegerTable.FONT_SCALE_MEDIUM, 1.08f),
    LARGE(IntegerTable.FONT_SCALE_LARGE, 1.15f);

    companion object {
        fun fromIntCode(code: Int): FontScale? = entries.firstOrNull { it.intCode == code }

        fun fromIntCodeOrDefault(code: Int): FontScale = fromIntCode(code) ?: DEFAULT
    }
}

/**
 * Compute the effective configuration font scale by multiplying the system font scale and the
 * app-level [FontScale] preset, clamped to `[0.80f, 1.50f]` so layouts remain usable under
 * accessibility text sizes.
 */
fun effectiveFontScale(systemFontScale: Float, appScale: FontScale): Float {
    val sanitizedSystem = if (systemFontScale.isFinite()) systemFontScale else 1.0f
    return (sanitizedSystem.coerceAtLeast(0.5f) * appScale.multiplier).coerceIn(0.80f, 1.50f)
}

/**
 * App-wide corner radius scale tokens replacing the legacy binary round-mode switch.
 */
enum class CornerScale(val intCode: Int, val multiplier: Float) {
    NONE(IntegerTable.CORNER_SCALE_NONE, 0.00f),
    SUBTLE(IntegerTable.CORNER_SCALE_SUBTLE, 0.55f),
    DEFAULT(IntegerTable.CORNER_SCALE_DEFAULT, 1.00f),
    ROUNDED(IntegerTable.CORNER_SCALE_ROUNDED, 1.35f);

    /**
     * Scale a base corner radius (in pixels) by this token's [multiplier], clamping to
     * `[0f, maxRadiusPx]`. [NONE] always returns `0f`.
     */
    fun scaleRadius(baseRadiusPx: Float, maxRadiusPx: Float = Float.MAX_VALUE): Float {
        if (this == NONE || !baseRadiusPx.isFinite() || baseRadiusPx <= 0f) {
            return 0f
        }
        val cap = if (maxRadiusPx.isFinite()) maxRadiusPx.coerceAtLeast(0f) else Float.MAX_VALUE
        if (cap <= 0f) {
            return 0f
        }
        return (baseRadiusPx * multiplier).coerceIn(0f, cap)
    }

    /**
     * Scale absolute corners of a [ShapeAppearanceModel] while leaving circular / relative corners
     * (such as `ShapeAppearance.Auxio.Circle` 50% circles) untouched.
     */
    fun scaleShapeAppearance(model: ShapeAppearanceModel): ShapeAppearanceModel {
        if (this == DEFAULT) {
            return model
        }
        return model
            .toBuilder()
            .setTopLeftCornerSize(scaleCornerSize(model.topLeftCornerSize))
            .setTopRightCornerSize(scaleCornerSize(model.topRightCornerSize))
            .setBottomRightCornerSize(scaleCornerSize(model.bottomRightCornerSize))
            .setBottomLeftCornerSize(scaleCornerSize(model.bottomLeftCornerSize))
            .build()
    }

    private fun scaleCornerSize(cornerSize: CornerSize): CornerSize {
        if (cornerSize is RelativeCornerSize) {
            return cornerSize
        }
        if (this == NONE) {
            return AbsoluteCornerSize(0f)
        }
        val base = cornerSize.getCornerSize(EMPTY_BOUNDS)
        return AbsoluteCornerSize(scaleRadius(base))
    }

    companion object {
        private val EMPTY_BOUNDS = RectF()

        fun fromIntCode(code: Int): CornerScale? = entries.firstOrNull { it.intCode == code }

        fun fromIntCodeOrDefault(code: Int): CornerScale = fromIntCode(code) ?: DEFAULT
    }
}

/**
 * Dependency-free preference readers safe to invoke during [android.app.Activity.attachBaseContext]
 * before Hilt injection has run.
 */
object VisualScalePrefs {
    fun readFontScale(context: Context): FontScale {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return readFontScale(prefs, context.getString(R.string.set_key_font_scale))
    }

    fun readFontScale(prefs: SharedPreferences, key: String): FontScale {
        val code = prefs.getInt(key, FontScale.DEFAULT.intCode)
        return FontScale.fromIntCodeOrDefault(code)
    }

    fun readCornerScale(
        prefs: SharedPreferences,
        cornerScaleKey: String,
        legacyRoundModeKey: String,
    ): CornerScale {
        if (prefs.contains(cornerScaleKey)) {
            return CornerScale.fromIntCodeOrDefault(
                prefs.getInt(cornerScaleKey, CornerScale.DEFAULT.intCode)
            )
        }
        val legacyRoundMode = prefs.getBoolean(legacyRoundModeKey, true)
        return if (legacyRoundMode) CornerScale.DEFAULT else CornerScale.NONE
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatusBarLyricsStyle.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class StatusBarLyricPosition(val code: Int, val label: String) {
    LEFT(0, "左侧（避开挖孔）"),
    CENTER(1, "顶部居中（网易云同款）"),
    RIGHT(2, "右侧");

    companion object {
        fun fromCode(code: Int): StatusBarLyricPosition =
            entries.firstOrNull { it.code == code } ?: LEFT
    }
}

data class StatusBarLyricsStyle(
    val position: StatusBarLyricPosition = StatusBarLyricPosition.LEFT,
    val offsetXdp: Int = 68,
    val offsetYdp: Int = 0,
    val widthDp: Int = 136,
    val fontSizeSp: Int = 12,
    val textColor: Int = Color.WHITE,
    val showBackground: Boolean = false,
    val alphaPercent: Int = 92,
) {
    companion object {
        val DEFAULT = StatusBarLyricsStyle()

        val PRESET_COLORS =
            listOf(
                Color.WHITE,
                Color.parseColor("#FF222222"),
                Color.parseColor("#FFFF6B6B"),
                Color.parseColor("#FFFFD166"),
                Color.parseColor("#FF7BDFF2"),
                Color.parseColor("#FFCDB4DB"),
            )
    }
}

@Singleton
class StatusBarLyricsSettings @Inject constructor(@ApplicationContext context: Context) {

    private val prefs: SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_ENABLED, value) }

    var style: StatusBarLyricsStyle
        get() {
            val pos = StatusBarLyricPosition.fromCode(prefs.getInt(KEY_POSITION, 0))
            val defaultX =
                when (pos) {
                    StatusBarLyricPosition.LEFT -> 68
                    StatusBarLyricPosition.CENTER -> 0
                    StatusBarLyricPosition.RIGHT -> 88
                }
            return StatusBarLyricsStyle(
                position = pos,
                offsetXdp = prefs.getInt(KEY_OFFSET_X, defaultX).coerceIn(-120, 240),
                offsetYdp = prefs.getInt(KEY_OFFSET_Y, 0).coerceIn(-12, 48),
                widthDp = prefs.getInt(KEY_WIDTH_DP, 136).coerceIn(60, 280),
                fontSizeSp = prefs.getInt(KEY_FONT_SIZE, 12).coerceIn(9, 18),
                textColor = prefs.getInt(KEY_TEXT_COLOR, Color.WHITE),
                showBackground = prefs.getBoolean(KEY_SHOW_BG, false),
                alphaPercent = prefs.getInt(KEY_ALPHA, 92).coerceIn(40, 100),
            )
        }
        set(value) {
            prefs.edit {
                putInt(KEY_POSITION, value.position.code)
                putInt(KEY_OFFSET_X, value.offsetXdp.coerceIn(-120, 240))
                putInt(KEY_OFFSET_Y, value.offsetYdp.coerceIn(-12, 48))
                putInt(KEY_WIDTH_DP, value.widthDp.coerceIn(60, 280))
                putInt(KEY_FONT_SIZE, value.fontSizeSp.coerceIn(9, 18))
                putInt(KEY_TEXT_COLOR, value.textColor)
                putBoolean(KEY_SHOW_BG, value.showBackground)
                putInt(KEY_ALPHA, value.alphaPercent.coerceIn(40, 100))
            }
        }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        const val KEY_ENABLED = "auxio_statusbar_overlay_lyrics"
        private const val KEY_POSITION = "auxio_statusbar_lyric_position"
        private const val KEY_OFFSET_X = "auxio_statusbar_lyric_offset_x"
        private const val KEY_OFFSET_Y = "auxio_statusbar_lyric_offset_y"
        private const val KEY_WIDTH_DP = "auxio_statusbar_lyric_width_dp"
        private const val KEY_FONT_SIZE = "auxio_statusbar_lyric_font_size"
        private const val KEY_TEXT_COLOR = "auxio_statusbar_lyric_text_color"
        private const val KEY_SHOW_BG = "auxio_statusbar_lyric_show_bg"
        private const val KEY_ALPHA = "auxio_statusbar_lyric_alpha"
    }
}

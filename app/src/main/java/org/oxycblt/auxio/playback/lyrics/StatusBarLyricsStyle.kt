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
import android.content.res.Configuration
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

/** 单一屏幕方向（竖屏或横屏）的状态栏歌词位置与宽度配置。 */
data class StatusBarOrientationLayout(
    val position: StatusBarLyricPosition,
    val offsetXdp: Int,
    val offsetYdp: Int,
    val widthDp: Int,
) {
    companion object {
        val DEFAULT_PORTRAIT =
            StatusBarOrientationLayout(
                position = StatusBarLyricPosition.LEFT,
                offsetXdp = 68,
                offsetYdp = 0,
                widthDp = 136,
            )

        val DEFAULT_LANDSCAPE =
            StatusBarOrientationLayout(
                position = StatusBarLyricPosition.CENTER,
                offsetXdp = 0,
                offsetYdp = 0,
                widthDp = 220,
            )
    }
}

data class StatusBarLyricsStyle(
    val position: StatusBarLyricPosition = StatusBarOrientationLayout.DEFAULT_PORTRAIT.position,
    val offsetXdp: Int = StatusBarOrientationLayout.DEFAULT_PORTRAIT.offsetXdp,
    val offsetYdp: Int = StatusBarOrientationLayout.DEFAULT_PORTRAIT.offsetYdp,
    val widthDp: Int = StatusBarOrientationLayout.DEFAULT_PORTRAIT.widthDp,
    val fontSizeSp: Int = 12,
    val textColor: Int = COLOR_AUTO,
    val showBackground: Boolean = false,
    val alphaPercent: Int = 92,
    val adaptiveSpeed: Boolean = true,
    val scrollSpeedPercent: Int = 100,
    val landscapeLayout: StatusBarOrientationLayout = StatusBarOrientationLayout.DEFAULT_LANDSCAPE,
) {
    val portraitLayout: StatusBarOrientationLayout
        get() = StatusBarOrientationLayout(position, offsetXdp, offsetYdp, widthDp)

    fun layoutFor(landscape: Boolean): StatusBarOrientationLayout =
        if (landscape) landscapeLayout else portraitLayout

    fun withLayoutFor(
        landscape: Boolean,
        layout: StatusBarOrientationLayout,
    ): StatusBarLyricsStyle =
        if (landscape) {
            copy(landscapeLayout = layout)
        } else {
            copy(
                position = layout.position,
                offsetXdp = layout.offsetXdp,
                offsetYdp = layout.offsetYdp,
                widthDp = layout.widthDp,
            )
        }

    fun resolveTextColor(isNightMode: Boolean): Int =
        if (textColor == COLOR_AUTO) {
            if (isNightMode) Color.WHITE else AUTO_LIGHT_TEXT_COLOR
        } else {
            textColor
        }

    companion object {
        /** 哨兵值 `0` 表示文字颜色自动跟随系统深浅色（深色系统白字，浅色系统深灰字）。 */
        const val COLOR_AUTO = 0
        val AUTO_LIGHT_TEXT_COLOR = Color.parseColor("#FF222222")

        val DEFAULT = StatusBarLyricsStyle()

        val PRESET_COLORS =
            listOf(
                COLOR_AUTO,
                Color.WHITE,
                AUTO_LIGHT_TEXT_COLOR,
                Color.parseColor("#FFFF6B6B"),
                Color.parseColor("#FFFFD166"),
                Color.parseColor("#FF7BDFF2"),
                Color.parseColor("#FFCDB4DB"),
            )

        fun isLandscape(context: Context): Boolean {
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0 && dm.widthPixels != dm.heightPixels) {
                return dm.widthPixels > dm.heightPixels
            }
            return context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }

        fun isNightMode(context: Context): Boolean =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        fun suggestedOffsetX(position: StatusBarLyricPosition, landscape: Boolean): Int =
            when (position) {
                StatusBarLyricPosition.LEFT -> if (landscape) 84 else 68
                StatusBarLyricPosition.CENTER -> 0
                StatusBarLyricPosition.RIGHT -> if (landscape) 96 else 88
            }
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
            val defaultX = StatusBarLyricsStyle.suggestedOffsetX(pos, landscape = false)

            val landPos =
                StatusBarLyricPosition.fromCode(
                    prefs.getInt(KEY_LAND_POSITION, StatusBarOrientationLayout.DEFAULT_LANDSCAPE.position.code)
                )
            val landDefaultX = StatusBarLyricsStyle.suggestedOffsetX(landPos, landscape = true)
            val landscapeLayout =
                StatusBarOrientationLayout(
                    position = landPos,
                    offsetXdp = prefs.getInt(KEY_LAND_OFFSET_X, landDefaultX).coerceIn(-120, 240),
                    offsetYdp = prefs.getInt(KEY_LAND_OFFSET_Y, 0).coerceIn(-12, 48),
                    widthDp =
                        prefs.getInt(
                                KEY_LAND_WIDTH_DP,
                                StatusBarOrientationLayout.DEFAULT_LANDSCAPE.widthDp,
                            )
                            .coerceIn(60, 320),
                )

            return StatusBarLyricsStyle(
                position = pos,
                offsetXdp = prefs.getInt(KEY_OFFSET_X, defaultX).coerceIn(-120, 240),
                offsetYdp = prefs.getInt(KEY_OFFSET_Y, 0).coerceIn(-12, 48),
                widthDp = prefs.getInt(KEY_WIDTH_DP, 136).coerceIn(60, 280),
                fontSizeSp = prefs.getInt(KEY_FONT_SIZE, 12).coerceIn(9, 18),
                textColor = prefs.getInt(KEY_TEXT_COLOR, StatusBarLyricsStyle.COLOR_AUTO),
                showBackground = prefs.getBoolean(KEY_SHOW_BG, false),
                alphaPercent = prefs.getInt(KEY_ALPHA, 92).coerceIn(40, 100),
                adaptiveSpeed = prefs.getBoolean(KEY_ADAPTIVE_SPEED, true),
                scrollSpeedPercent = prefs.getInt(KEY_SCROLL_SPEED, 100).coerceIn(50, 200),
                landscapeLayout = landscapeLayout,
            )
        }
        set(value) {
            prefs.edit {
                putInt(KEY_POSITION, value.position.code)
                putInt(KEY_OFFSET_X, value.offsetXdp.coerceIn(-120, 240))
                putInt(KEY_OFFSET_Y, value.offsetYdp.coerceIn(-12, 48))
                putInt(KEY_WIDTH_DP, value.widthDp.coerceIn(60, 280))
                putInt(KEY_LAND_POSITION, value.landscapeLayout.position.code)
                putInt(KEY_LAND_OFFSET_X, value.landscapeLayout.offsetXdp.coerceIn(-120, 240))
                putInt(KEY_LAND_OFFSET_Y, value.landscapeLayout.offsetYdp.coerceIn(-12, 48))
                putInt(KEY_LAND_WIDTH_DP, value.landscapeLayout.widthDp.coerceIn(60, 320))
                putInt(KEY_FONT_SIZE, value.fontSizeSp.coerceIn(9, 18))
                putInt(KEY_TEXT_COLOR, value.textColor)
                putBoolean(KEY_SHOW_BG, value.showBackground)
                putInt(KEY_ALPHA, value.alphaPercent.coerceIn(40, 100))
                putBoolean(KEY_ADAPTIVE_SPEED, value.adaptiveSpeed)
                putInt(KEY_SCROLL_SPEED, value.scrollSpeedPercent.coerceIn(50, 200))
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
        private const val KEY_LAND_POSITION = "auxio_statusbar_lyric_land_position"
        private const val KEY_LAND_OFFSET_X = "auxio_statusbar_lyric_land_offset_x"
        private const val KEY_LAND_OFFSET_Y = "auxio_statusbar_lyric_land_offset_y"
        private const val KEY_LAND_WIDTH_DP = "auxio_statusbar_lyric_land_width_dp"
        private const val KEY_FONT_SIZE = "auxio_statusbar_lyric_font_size"
        private const val KEY_TEXT_COLOR = "auxio_statusbar_lyric_text_color"
        private const val KEY_SHOW_BG = "auxio_statusbar_lyric_show_bg"
        private const val KEY_ALPHA = "auxio_statusbar_lyric_alpha"
        private const val KEY_ADAPTIVE_SPEED = "auxio_statusbar_lyric_adaptive_speed"
        private const val KEY_SCROLL_SPEED = "auxio_statusbar_lyric_scroll_speed"
    }
}

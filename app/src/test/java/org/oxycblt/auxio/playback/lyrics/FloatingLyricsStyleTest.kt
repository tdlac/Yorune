/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsStyleTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// `isLightText` reads `ColorUtils.calculateLuminance`, which delegates to the framework and
// therefore answers 0 for every color under `unitTests.returnDefaultValues`; the palette
// direction it drives is left to the device pass, and only the arithmetic is pinned here.
class FloatingLyricsStyleTest {
    @Test
    fun legacyFontStepsBecomeTenths() {
        // The four fixed steps shipped before the slider existed must land on their exact sp value.
        assertEquals(130, floatingLyricFontSizeDsFromLegacy(13))
        assertEquals(160, floatingLyricFontSizeDsFromLegacy(16))
        assertEquals(180, floatingLyricFontSizeDsFromLegacy(18))
        assertEquals(210, floatingLyricFontSizeDsFromLegacy(21))
    }

    @Test
    fun outOfRangeFontStepsClampIntoTheSlider() {
        assertEquals(100, floatingLyricFontSizeDsFromLegacy(0))
        assertEquals(100, floatingLyricFontSizeDsFromLegacy(4))
        assertEquals(340, floatingLyricFontSizeDsFromLegacy(999))
    }

    @Test
    fun tenthsSurviveTheSpRoundTrip() {
        // The dialog reads a Float sp off the slider but the preference key stays an Int, so the
        // two representations must agree down to a single tenth.
        val style = FloatingLyricsStyle.DEFAULT.copy(fontSizeSp = 23.3f)
        assertEquals(233, style.fontSizeDs)
        assertEquals(23.3f, style.fontSizeDs / 10f, 0.001f)
    }

    @Test
    fun textOpacityOnlyTouchesTheText() {
        // 这一条就是这次改版的起因：旧实现的「不透明度」走 view.alpha，把字和背景一起压淡。
        val style = FloatingLyricsStyle.DEFAULT.copy(textOpacityPercent = 60)
        assertEquals(153, alphaOf(style.textColor))
        assertTrue(alphaOf(style.secondaryTextColor) < alphaOf(style.textColor))
        assertEquals(
            alphaOf(FloatingLyricsStyle.DEFAULT.backgroundColor),
            alphaOf(style.backgroundColor),
        )
    }

    @Test
    fun backgroundOpacityOnlyTouchesTheBackground() {
        val style = FloatingLyricsStyle.DEFAULT.copy(backgroundOpacityPercent = 30)
        assertEquals(alphaOf(FloatingLyricsStyle.DEFAULT.textColor), alphaOf(style.textColor))
        assertEquals(76, alphaOf(style.backgroundColor))
    }

    @Test
    fun storedColorsKeepTheirRgbAndIgnoreTheirAlpha() {
        // 落盘字段可能带着任意 alpha（调色盘就给 RGB），透明度只能由滑杆决定。
        val style =
            FloatingLyricsStyle.DEFAULT.copy(
                textColorArgb = 0x00FFFFFF,
                backgroundColorArgb = 0x80F2F2F2.toInt(),
                textOpacityPercent = 100,
                backgroundOpacityPercent = 100,
            )
        assertEquals(0xFFFFFF, style.textColor and 0xFFFFFF)
        assertEquals(0xF2F2F2, style.backgroundColor and 0xFFFFFF)
        assertEquals(0xFF, alphaOf(style.textColor))
        assertEquals(0xFF, alphaOf(style.backgroundColor))
        assertEquals(0xFFFFFF, floatingLyricRgb(0x00FFFFFF))
    }

    @Test
    fun secondaryLineIsAlwaysSofterAndSmaller() {
        val style = FloatingLyricsStyle.DEFAULT.copy(fontSizeSp = 20f)
        assertEquals(16f, style.secondaryFontSizeSp, 0.001f)
        assertTrue(alphaOf(style.secondaryTextColor) < alphaOf(style.textColor))
    }

    @Test
    fun backgroundOffRemovesBothFillAndStroke() {
        val style = FloatingLyricsStyle.DEFAULT.copy(backgroundOpacityPercent = 0)
        assertEquals(FloatingLyricsStyle.NO_BACKGROUND, style.backgroundColor)
        assertEquals(FloatingLyricsStyle.NO_BACKGROUND, style.backgroundStrokeColor)
    }

    @Test
    fun backgroundAlphaScalesWithThePercent() {
        val style = FloatingLyricsStyle.DEFAULT.copy(backgroundOpacityPercent = 60)
        assertEquals(153, alphaOf(style.backgroundColor))
        assertEquals(0xFF, alphaOf(style.copy(backgroundOpacityPercent = 100).backgroundColor))
    }

    @Test
    fun outlineFollowsItsOwnSlider() {
        val style = FloatingLyricsStyle.DEFAULT
        // 默认档要对得上改造前硬编码的 D9 主行阴影（差一个舍入位），否则「升级」本身就改变了外观。
        assertEquals(0xD8, alphaOf(style.shadowColor))
        assertTrue(alphaOf(style.secondaryShadowColor) < alphaOf(style.shadowColor))
        assertTrue(style.secondaryShadowRadius < style.shadowRadius)

        assertEquals(0, alphaOf(style.copy(shadowStrengthPercent = 0).shadowColor))
        assertEquals(0xFF, alphaOf(style.copy(shadowStrengthPercent = 100).shadowColor))
        assertTrue(style.copy(shadowStrengthPercent = 100).shadowRadius > style.shadowRadius)
    }

    @Test
    fun legacyPaletteIndexBecomesAnRgbColor() {
        assertEquals(
            floatingLyricRgb(FloatingLyricsStyle.TEXT_COLORS[2]),
            floatingLyricTextColorFromLegacyIndex(2),
        )
        // 越界索引夹到两端，绝不因为色表演进而读到空位。
        assertEquals(
            floatingLyricRgb(FloatingLyricsStyle.TEXT_COLORS[0]),
            floatingLyricTextColorFromLegacyIndex(-4),
        )
        assertEquals(
            floatingLyricRgb(FloatingLyricsStyle.TEXT_COLORS.last()),
            floatingLyricTextColorFromLegacyIndex(99),
        )
    }

    private fun alphaOf(color: Int) = (color ushr 24) and 0xFF

    @Test
    fun positionInsideTheScreenIsLeftAlone() {
        val (x, y) = floatingLyricClampPosition(120, 400, 600, 120, 1080, 2400, 96)
        assertEquals(120, x)
        assertEquals(400, y)
    }

    @Test
    fun draggedOffAnEdgeKeepsTheMinimumVisibleSliver() {
        val minVisible = 96
        // Pushed far right: only [minVisible] may remain on screen.
        assertEquals(
            1080 - minVisible,
            floatingLyricClampPosition(9000, 400, 600, 120, 1080, 2400, minVisible).first,
        )
        // Pushed far left: the same sliver, hanging off the other side.
        assertEquals(
            -(600 - minVisible),
            floatingLyricClampPosition(-9000, 400, 600, 120, 1080, 2400, minVisible).first,
        )
        // Pushed below the screen: still [minVisible] tall of it stays reachable.
        assertEquals(
            2400 - minVisible,
            floatingLyricClampPosition(120, 9000, 600, 120, 1080, 2400, minVisible).second,
        )
    }

    @Test
    fun neverDraggedIntoTheStatusBar() {
        // A negative y would hide the pill behind the cutout with no way to grab it back.
        assertEquals(0, floatingLyricClampPosition(120, -9000, 600, 120, 1080, 2400, 96).second)
    }

    @Test
    fun tallerThanScreenStillLandsSomewhere() {
        // A fold or a huge font can leave the pill taller than the viewport; the clamp must not
        // invert its own bounds and throw.
        val (x, y) = floatingLyricClampPosition(5000, 5000, 900, 3000, 1080, 900, 96)
        assertTrue(x in -(900 - 96)..(1080 - 96))
        assertTrue(y <= 900 - 96)
    }
}

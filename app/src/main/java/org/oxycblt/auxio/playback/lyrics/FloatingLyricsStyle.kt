/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsStyle.kt is part of Auxio.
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

import androidx.core.graphics.ColorUtils
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 悬浮歌词的外观配置。
 *
 * 文字与背景是两套独立的颜色 + 独立的透明度：悬浮窗自身不再设 `alpha`，否则「不透明度」会把字一起 压淡，用户想调的其实只是背景胶囊。字号仍以 0.1sp 整数刻度落盘（见
 * [fontSizeDs]），因为同一个 SharedPreferences key 不能把 Int 换成 Float。
 *
 * @param fontSizeSp 主行字号 (in sp)，副行按 [secondaryFontSizeSp] 折算。
 * @param textColorArgb 主行文字颜色，alpha 通道被忽略（只存 RGB，透明度另走 [textOpacityPercent]）。
 * @param textOpacityPercent 文字不透明度 (0-100)。
 * @param shadowStrengthPercent 文字描边/光晕强度 (0-100)，背景越透明越依赖它。
 * @param backgroundColorArgb 背景胶囊颜色，alpha 通道同样被忽略。
 * @param backgroundOpacityPercent 背景胶囊不透明度 (0-100)，0 为完全去掉背景。
 * @param dualLine 是否在下方展示下一句，关闭后为单行。
 */
data class FloatingLyricsStyle(
    val fontSizeSp: Float,
    val textColorArgb: Int,
    val textOpacityPercent: Int,
    val shadowStrengthPercent: Int,
    val backgroundColorArgb: Int,
    val backgroundOpacityPercent: Int,
    val dualLine: Boolean,
) {
    /** 主行文字颜色（含透明度）。 */
    val textColor: Int
        get() = withOpacity(textColorArgb, textOpacityPercent)

    /** 副行文字颜色：与主行同色但弱化，保持层级关系。 */
    val secondaryTextColor: Int
        get() =
            withOpacity(textColorArgb, textOpacityPercent * SECONDARY_TEXT_OPACITY_PERCENT / 100)

    /** 副行字号。 */
    val secondaryFontSizeSp: Float
        get() = fontSizeSp * SECONDARY_FONT_SCALE

    /** 文字是否偏亮，决定描边与背景描边往哪个方向拉开对比。 */
    val isLightText: Boolean
        get() = ColorUtils.calculateLuminance(textColorArgb) >= 0.5f

    /** 背景是否偏亮，决定它的描边是加深还是提亮。 */
    val isLightBackground: Boolean
        get() = ColorUtils.calculateLuminance(backgroundColorArgb) >= 0.5f

    /** 背景胶囊的填充色，alpha 为 0 时表示完全不绘制背景。 */
    val backgroundColor: Int
        get() =
            if (backgroundOpacityPercent <= 0) {
                0
            } else {
                withOpacity(backgroundColorArgb, backgroundOpacityPercent)
            }

    /** 背景描边颜色：与填充反向，只压到很淡，用来勾出轮廓。 */
    val backgroundStrokeColor: Int
        get() =
            if (backgroundOpacityPercent <= 0) {
                0
            } else {
                ColorUtils.setAlphaComponent(
                    if (isLightBackground) DARK_INK else LIGHT_INK,
                    BACKGROUND_STROKE_ALPHA,
                )
            }

    /** 主行描边颜色：浅字配暗晕、深字配亮晕。 */
    val shadowColor: Int
        get() =
            ColorUtils.setAlphaComponent(if (isLightText) DARK_INK else LIGHT_INK, shadowAlpha())

    /** 副行描边颜色：同方向但更淡。 */
    val secondaryShadowColor: Int
        get() =
            ColorUtils.setAlphaComponent(
                if (isLightText) DARK_INK else LIGHT_INK,
                shadowAlpha(SECONDARY_SHADOW_SCALE),
            )

    /** 主行描边半径 (in px)。 */
    val shadowRadius: Float
        get() = PRIMARY_SHADOW_BASE_RADIUS * shadowWeight

    /** 副行描边半径 (in px)。 */
    val secondaryShadowRadius: Float
        get() = SECONDARY_SHADOW_BASE_RADIUS * shadowWeight

    /** 字号的落盘刻度 (in 0.1sp)。 */
    val fontSizeDs: Int
        get() = (fontSizeSp * 10f).roundToInt()

    /** 强度为零时描边整体消失；默认档与旧布局里硬编码的 D9/B3 基本等价。 */
    private fun shadowAlpha(scale: Float = 1f): Int =
        (shadowStrengthPercent.coerceIn(0, 100) * (255 * scale).toInt() / 100).coerceIn(0, 0xFF)

    /** 半径随强度略微伸缩，避免拉到最满时糊成一团。 */
    private val shadowWeight: Float
        get() = 0.5f + shadowStrengthPercent.coerceIn(0, 100) / 100f * 0.7f

    companion object {
        const val MIN_FONT_SIZE_SP = 10f
        const val MAX_FONT_SIZE_SP = 34f
        const val MIN_TEXT_OPACITY_PERCENT = 20
        const val MAX_TEXT_OPACITY_PERCENT = 100
        const val MIN_SHADOW_PERCENT = 0
        const val MAX_SHADOW_PERCENT = 100
        const val MIN_BACKGROUND_PERCENT = 0
        const val MAX_BACKGROUND_PERCENT = 100

        /** 预设文字颜色，仅作为色板快捷项；真正的取值是任意 RGB，落盘也存 ARGB。 */
        val TEXT_COLORS =
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFFFF4DE.toInt(),
                0xFF9CCBFF.toInt(),
                0xFFFFD27A.toInt(),
                0xFF161616.toInt(),
            )

        /** 预设背景颜色，最后一项的 alpha 为 0，代表「无背景」。 */
        val BACKGROUND_COLORS =
            intArrayOf(
                0xFF141414.toInt(),
                0xFFF2F2F2.toInt(),
                0xFF0B1F3A.toInt(),
                0xFF3A1224.toInt(),
                0,
            )

        /** 与改造前硬编码的外观大致等价，同时作为「恢复默认」的目标。 */
        val DEFAULT =
            FloatingLyricsStyle(
                fontSizeSp = 16f,
                // 颜色落盘时会剥掉 alpha，默认值也必须是剥过的 RGB，
                // 否则读回来的样式永远不等于 DEFAULT。
                textColorArgb = floatingLyricRgb(TEXT_COLORS[0]),
                textOpacityPercent = 100,
                shadowStrengthPercent = 85,
                backgroundColorArgb = floatingLyricRgb(DEFAULT_DARK_BACKGROUND),
                backgroundOpacityPercent = 60,
                dualLine = true,
            )

        /** 背景填充完全透明时用的哨兵值，与 [backgroundColor] 的返回一致。 */
        const val NO_BACKGROUND = 0

        private const val DEFAULT_DARK_BACKGROUND = 0xFF141414.toInt()
        private const val DARK_INK = 0xFF000000.toInt()
        private const val LIGHT_INK = 0xFFFFFFFF.toInt()
        private const val BACKGROUND_STROKE_ALPHA = 0x33
        private const val SECONDARY_TEXT_OPACITY_PERCENT = 70

        /** 副行描边相对主行的淡化比例，沿用旧布局里 B3/D9 的层级关系。 */
        private const val SECONDARY_SHADOW_SCALE = 0.825f
        private const val SECONDARY_FONT_SCALE = 0.8f
        private const val PRIMARY_SHADOW_BASE_RADIUS = 3f
        private const val SECONDARY_SHADOW_BASE_RADIUS = 2f
    }
}

/** 只保留 RGB，丢弃传入颜色的 alpha：落盘字段一律不带透明度，透明度另有滑杆。 */
internal fun floatingLyricRgb(argb: Int): Int = argb and 0x00FFFFFF

private fun withOpacity(rgb: Int, opacityPercent: Int): Int =
    ColorUtils.setAlphaComponent(rgb and 0x00FFFFFF, opacityPercent.coerceIn(0, 100) * 255 / 100)

/**
 * 把旧的整数档位 (13/16/18/21 sp) 折算成 0.1sp 落盘刻度，并夹到当前量程。
 *
 * @param legacySp 旧 key 里存的整数 sp。
 */
internal fun floatingLyricFontSizeDsFromLegacy(legacySp: Int): Int =
    (legacySp * 10).coerceIn(
        (FloatingLyricsStyle.MIN_FONT_SIZE_SP * 10).roundToInt(),
        (FloatingLyricsStyle.MAX_FONT_SIZE_SP * 10).roundToInt(),
    )

/**
 * 旧的 5 色索引迁成任意 RGB：读不到新 key 时用色表兜一次，用户不会看到颜色跳变。
 *
 * @param legacyIndex 旧 key `auxio_floating_lyrics_color` 里存的索引。
 */
internal fun floatingLyricTextColorFromLegacyIndex(legacyIndex: Int): Int =
    floatingLyricRgb(
        FloatingLyricsStyle.TEXT_COLORS[
                legacyIndex.coerceIn(0, FloatingLyricsStyle.TEXT_COLORS.lastIndex)]
    )

/**
 * 把悬浮窗位置夹回屏幕内，两个轴都至少留下 [minVisiblePx] 像素可见。
 *
 * 横轴允许压出左右边缘（配合 `FLAG_LAYOUT_NO_LIMITS` 做出「贴边」观感），但绝不能整块越界； 纵轴下限取 0，避免被拖进状态栏/刘海后面再也点不到。
 *
 * @param x 期望的左边界坐标 (in px)。
 * @param y 期望的上边界坐标 (in px)。
 * @param viewWidth 悬浮窗实测宽度 (in px)。
 * @param viewHeight 悬浮窗实测高度 (in px)。
 * @param screenWidth 屏幕宽度 (in px)。
 * @param screenHeight 屏幕高度 (in px)。
 * @param minVisiblePx 每个轴至少保留的可见像素 (in px)。
 * @return 夹取后的坐标
 */
internal fun floatingLyricClampPosition(
    x: Int,
    y: Int,
    viewWidth: Int,
    viewHeight: Int,
    screenWidth: Int,
    screenHeight: Int,
    minVisiblePx: Int,
): Pair<Int, Int> {
    // 可见部分为 minVisiblePx 时，左边界最远到 screenWidth - minVisiblePx。
    val maxX = screenWidth - minVisiblePx
    val minX = -(viewWidth - minVisiblePx)
    val clampedX = x.coerceIn(minX, max(minX, maxX))
    val maxY = screenHeight - minVisiblePx
    val minY = 0
    val clampedY = y.coerceIn(min(0, maxY), max(minY, maxY))
    return Pair(clampedX, clampedY)
}

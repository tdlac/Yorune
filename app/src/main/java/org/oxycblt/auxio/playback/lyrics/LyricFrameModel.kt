/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricFrameModel.kt is part of Auxio.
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

import android.graphics.RectF
import kotlin.math.min

/** 沉浸歌词图片框的四种展示样式（对话态在 P4 落地，P2 只用到 DEFAULT / OVERLAY / TOP_BOTTOM）。 */
enum class LyricFrameStyle(val key: String) {
    DEFAULT("default"),
    OVERLAY("overlay"),
    TOP_BOTTOM("top_bottom"),
    PHONE_CALL("phone_call"),
    ;

    companion object {
        fun from(key: String?): LyricFrameStyle = entries.find { it.key == key } ?: DEFAULT
    }
}

/**
 * 框选比例预设：SCREEN 用视口比例铺满，4:3 / 1:1 按固定宽高比裁剪，ORIGINAL 按图片真实宽高比。
 *
 * 注意 SCREEN 与 ORIGINAL 的 [aspect] 都是 0f，但语义不同：SCREEN 取视口比例，
 * ORIGINAL 在图片加载后由 bitmap 的真实尺寸动态取得；区分请用 `== ORIGINAL`。
 */
enum class LyricFrameRatio(val key: String, val aspect: Float) {
    SCREEN("screen", 0f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_1_1("1:1", 1f),
    ORIGINAL("original", 0f),
    ;

    companion object {
        fun from(key: String?): LyricFrameRatio = entries.find { it.key == key } ?: SCREEN
    }
}

/**
 * 取景：归一化焦点中心 (fx, fy) + 缩放 zoom（报告 1.4 修订：存焦点而非绝对矩形，转屏/换比例不偏移）。
 * [fx]/[fy] ∈ [0,1]，以 EXIF 旋转后原图为基准；[zoom] ≥ 1，1 表示「按目标比例刚好盖满框」。
 */
data class LyricFrameFocus(val fx: Float = 0.5f, val fy: Float = 0.5f, val zoom: Float = 1f) {
    /**
     * 由焦点 + 目标宽高比推导归一化裁剪矩形 [左, 上, 右, 下]（均 ∈ [0,1]）。
     * 使裁剪区始终盖满目标比例、且中心落在焦点上；zoom 越大裁剪区越小（画面越放大）。
     *
     * 对齐 [AspectCropTransformation] 的等比裁剪语义：矩形在归一化源坐标里的宽高比取
     * effective = aspect / imageAspect，映射回 srcW×srcH 后恰好等于框比例 aspect，
     * 因此取景绘制与裁剪输出都不拉伸。imageAspect 为 1f（默认）时兼容旧调用点。
     */
    fun normalizedRect(aspect: Float, imageAspect: Float = 1f): RectF {
        // effective：归一化坐标系下的目标比例。I=源图比例、A=框比例，A/I 映射回像素后宽高比=A。
        val effective = if (aspect > 0f && imageAspect > 0f) aspect / imageAspect else aspect
        if (effective <= 0f) return RectF(0f, 0f, 1f, 1f)
        // 以 effective 比例求「刚好盖满框」的最大子矩形，再按 zoom 收缩。
        val baseW = min(1f, effective)
        val baseH = min(1f, 1f / effective)
        val w = (baseW / zoom).coerceIn(0.01f, 1f)
        val h = (baseH / zoom).coerceIn(0.01f, 1f)
        var l = fx - w / 2f
        var t = fy - h / 2f
        // 夹在源图内，保证不露空白边。
        l = l.coerceIn(0f, 1f - w)
        t = t.coerceIn(0f, 1f - h)
        return RectF(l, t, l + w, t + h)
    }

    companion object {
        const val MAX_ZOOM = 4f
    }
}

/** 选图来源：封面用 [KEY_COVER] 作 imageKey，特典用其 uri 字符串，重扫失配时回退封面（报告 3.9）。 */
data class LyricFrameImageSource(
    val key: String,
    val label: String,
    val data: Any,
    val authHeader: String?,
) {
    companion object {
        const val KEY_COVER = "cover"
    }
}

/** 焦点夹取：保证拖动后裁剪区不越出原图（始终盖满框）。[imageAspect] 为源图真实比例。 */
fun clampFocus(focus: LyricFrameFocus, aspect: Float, imageAspect: Float = 1f): LyricFrameFocus {
    val zoom = focus.zoom.coerceIn(1f, LyricFrameFocus.MAX_ZOOM)
    val rect = focus.copy(zoom = zoom).normalizedRect(aspect, imageAspect)
    val w = rect.width()
    val h = rect.height()
    val fx = focus.fx.coerceIn(w / 2f, 1f - w / 2f)
    val fy = focus.fy.coerceIn(h / 2f, 1f - h / 2f)
    return LyricFrameFocus(fx, fy, zoom)
}

/** 供 CropImageView 在拖动时反推可移动范围：可见区半宽/半高（归一化）。[imageAspect] 为源图真实比例。 */
fun focusSpan(aspect: Float, zoom: Float, imageAspect: Float = 1f): Pair<Float, Float> {
    val effective = if (aspect > 0f && imageAspect > 0f) aspect / imageAspect else aspect
    if (effective <= 0f) return 0.5f / zoom to 0.5f / zoom
    val baseW = min(1f, effective)
    val baseH = min(1f, 1f / effective)
    return (baseW / zoom / 2f) to (baseH / zoom / 2f)
}

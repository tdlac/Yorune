/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ExtraMediaStyle.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail.extra

import android.widget.ImageView
import com.google.android.material.R as MR
import com.google.android.material.card.MaterialCardView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/** 特典类型图标：与专辑页特典区块和特典列表共用同一套字形 */
internal val ExtraMediaItem.MediaType.iconRes: Int
    get() =
        when (this) {
            ExtraMediaItem.MediaType.PDF -> R.drawable.ic_picture_as_pdf_24
            ExtraMediaItem.MediaType.TXT -> R.drawable.ic_text_snippet_24
            ExtraMediaItem.MediaType.IMAGE -> R.drawable.ic_image_24
            ExtraMediaItem.MediaType.VIDEO -> R.drawable.ic_movie_24
        }

/** 单条特典的类型文案，只在列表副信息里出现 */
internal val ExtraMediaItem.MediaType.labelRes: Int
    get() =
        when (this) {
            ExtraMediaItem.MediaType.PDF -> R.string.lbl_extra_pdf
            ExtraMediaItem.MediaType.TXT -> R.string.lbl_extra_txt
            ExtraMediaItem.MediaType.IMAGE -> R.string.lbl_extra_images
            ExtraMediaItem.MediaType.VIDEO -> R.string.lbl_extra_videos
        }

/** 分类文案：与特典弹窗顶部的三个筛选 Chip 用同一条字符串 */
internal val ExtraMediaItem.Category.labelRes: Int
    get() =
        when (this) {
            ExtraMediaItem.Category.DOCS -> R.string.lbl_extra_docs
            ExtraMediaItem.Category.IMAGES -> R.string.lbl_extra_images
            ExtraMediaItem.Category.VIDEOS -> R.string.lbl_extra_videos
        }

/** 一组特典里数量占优的类型，决定分类行的图标与配色 */
fun extraDominantType(items: List<ExtraMediaItem>): ExtraMediaItem.MediaType =
    items.groupingBy { it.type }.eachCount().maxByOrNull { it.value }?.key
        ?: ExtraMediaItem.MediaType.TXT

/** 类型底色走 Material 的 container 色对，跟随主题色、夜间模式与动态取色， 避免把四种颜色写死在代码里。 */
internal fun bindExtraTypeIcon(
    card: MaterialCardView,
    icon: ImageView,
    type: ExtraMediaItem.MediaType,
) {
    val context = card.context
    val (background, foreground) =
        when (type) {
            ExtraMediaItem.MediaType.PDF ->
                MR.attr.colorErrorContainer to MR.attr.colorOnErrorContainer
            ExtraMediaItem.MediaType.TXT ->
                MR.attr.colorPrimaryContainer to MR.attr.colorOnPrimaryContainer
            ExtraMediaItem.MediaType.IMAGE ->
                MR.attr.colorTertiaryContainer to MR.attr.colorOnTertiaryContainer
            ExtraMediaItem.MediaType.VIDEO ->
                MR.attr.colorSecondaryContainer to MR.attr.colorOnSecondaryContainer
        }
    card.setCardBackgroundColor(context.getAttrColorCompat(background))
    icon.setImageResource(type.iconRes)
    icon.imageTintList = context.getAttrColorCompat(foreground)
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ExtraMediaItem.kt is part of Auxio.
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

import android.net.Uri
import android.os.Parcelable
import java.util.Locale
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize

@Parcelize
data class ExtraMediaItem(
    val name: String,
    val uri: Uri,
    val type: MediaType,
    val sizeBytes: Long = 0L,
    val parentDirName: String = "",
    val authHeader: String? = null,
    /**
     * 本地特典的原始文件路径，云盘项为空。
     *
     * Uri.fromFile 存的是未编码的原始路径，文件名里的 # 和 ? 不会体现在 uri 结构里；可一旦这个 Uri 被 toString 后重新解析（走 Coil，或经过
     * Parcel 往返），# 之后会被当成 fragment 丢掉、? 之后 会被当成 query 丢掉、%xx 还会被解码一次，路径就对不上真实文件了。所以本地文件一律以这条为准。
     */
    val filePath: String? = null,
) : Parcelable {
    /** 非文件来源的显示数据（如专辑封面的 Cover 对象），仅经静态 currentItems 传递，不参与序列化 */
    @IgnoredOnParcel var coilData: Any? = null

    enum class MediaType {
        PDF,
        IMAGE,
        TXT,
        VIDEO,
    }

    /** 特典的展示分类，与弹窗顶部的三个筛选 Chip 一一对应 */
    enum class Category {
        DOCS,
        IMAGES,
        VIDEOS,
    }

    val category: Category
        get() =
            when (type) {
                MediaType.PDF,
                MediaType.TXT -> Category.DOCS
                MediaType.IMAGE -> Category.IMAGES
                MediaType.VIDEO -> Category.VIDEOS
            }

    fun formattedSize(): String {
        if (sizeBytes <= 0L) return ""
        val kb = sizeBytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
            else -> "$sizeBytes B"
        }
    }

    companion object {
        val PDF_EXTS = setOf("pdf")
        val TXT_EXTS = setOf("txt")
        val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
        val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "avi", "mov", "flv")

        fun inferType(fileName: String): MediaType? {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                PDF_EXTS.contains(ext) -> MediaType.PDF
                TXT_EXTS.contains(ext) -> MediaType.TXT
                IMAGE_EXTS.contains(ext) -> MediaType.IMAGE
                VIDEO_EXTS.contains(ext) -> MediaType.VIDEO
                else -> null
            }
        }
    }
}

/** 按固定顺序汇总各类特典，空类别不出现；顺序即弹窗筛选 Chip 的顺序 */
fun extraMediaCategories(items: List<ExtraMediaItem>): List<ExtraMediaItem.Category> =
    ExtraMediaItem.Category.entries.filter { category -> items.any { it.category == category } }

/** 按特典所在子文件夹分组，保持传入顺序。全部来自同一个文件夹时只返回一组， 调用方据此决定要不要插分组标题。 */
fun extraMediaFolderGroups(items: List<ExtraMediaItem>): List<Pair<String, List<ExtraMediaItem>>> {
    val order = LinkedHashSet<String>()
    for (item in items) order.add(item.parentDirName)
    return order.map { dir -> dir to items.filter { it.parentDirName == dir } }
}

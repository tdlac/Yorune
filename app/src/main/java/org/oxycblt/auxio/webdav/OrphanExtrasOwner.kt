/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * OrphanExtrasOwner.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver

/**
 * 无音频目录（特典/插图/台本…）的归属判定。
 *
 * 旧逻辑只要祖先「子树里有音频」就认作归属，结果 `分类/图片包/` 会挂到 `分类/` 下的每一张专辑上。 这里要求祖先必须是「单张专辑的根」：
 * - 目录自己有音频；或
 * - 目录名带 RJ 号；或
 * - 子树里的音频只落在一个不带 RJ 号的子分支里（`专辑/正篇` + `专辑/特典`）；或
 * - 落在多个分支，但这些分支都是格式/分碟目录（`mp3`、`wav`、`CD1`…）。
 *
 * 一旦遇到装着多张专辑的合集目录就停止上溯——再往上只会更大，绝不能当归属。
 */
internal object OrphanExtrasOwner {

    private val FORMAT_DIR_REGEX =
        Regex(
            "(mp3|wav|flac|m4a|aac|ogg|opus|alac|ape|dsd|hi-?res|ハイレゾ|\\d+\\s*k(hz)?|\\d+\\s*bit)",
            RegexOption.IGNORE_CASE,
        )

    /**
     * @param orphanDir 无音频目录（'/' 分隔，WebDAV 为完整 URL，其它为相对路径）
     * @param audioDirs 所有含音频的目录（与 [orphanDir] 同一表示）
     * @param stopAt 扫描根；到达即停止（相对路径扫描器传 ""）
     * @param decode 把单个路径段还原成可读名字（WebDAV 需要 URL 解码）
     */
    fun resolve(
        orphanDir: String,
        audioDirs: Set<String>,
        stopAt: String,
        maxHops: Int,
        decode: (String) -> String = { it },
    ): String? {
        var ancestor = orphanDir.substringBeforeLast('/', missingDelimiterValue = "")
        var hop = 1
        while (ancestor.isNotEmpty() && ancestor != stopAt && hop <= maxHops) {
            // 必须先算 branches 再决定归属：/同步盘 这类公共合集目录自身也可能散装了音频/压缩包，
            // 若先因 ancestor in audioDirs 返回，就会把整个合集误判成单张专辑根。
            val prefix = "$ancestor/"
            val branches =
                audioDirs
                    .asSequence()
                    .filter { it.startsWith(prefix) }
                    .map { decode(it.substring(prefix.length).substringBefore('/')) }
                    .toSet()

            if (branches.isNotEmpty()) {
                val selfName = decode(ancestor.substringAfterLast('/'))
                if (RjCodeExtractor.extractFromText(selfName) != null) return ancestor
                // 有分支自己就是一张专辑 → 当前目录是合集，特典不属于任何一张
                // 即使 ancestor 自身含音频也绝不能返回它（散装 zip/音频 + 大量 RJ 子目录）
                if (branches.any { RjCodeExtractor.extractFromText(it) != null }) return null
                if (branches.size == 1) return ancestor
                if (branches.all { isFormatOrDiscDir(it) }) return ancestor
                return null
            }

            // 没有任何音频子分支时，祖先自身含音频才可能是单张专辑根
            if (ancestor in audioDirs) return ancestor

            ancestor = ancestor.substringBeforeLast('/', missingDelimiterValue = "")
            hop++
        }
        return null
    }

    internal fun isFormatOrDiscDir(name: String): Boolean =
        AlbumExtraMediaResolver.isDiscSubDir(name) || FORMAT_DIR_REGEX.containsMatchIn(name)
}

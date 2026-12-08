/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * RjCodeExtractor.kt is part of Auxio.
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

import java.net.URLDecoder

/** RJ / BJ / VJ / RE 编号递归回溯提取器。 沿目录树从底向上探测父级目录名称与文件名， 规范化提取全大写的同人音声唯一作品编号。 */
object RjCodeExtractor {

    // 正则支持 DLsite (RJ/BJ/VJ) 及 Fanza/DMM (RE) 编号格式，通常为 6 到 8 位纯数字
    private val RJ_CODE_REGEX = Regex("""(?i)(?:RJ|BJ|VJ|RE)\d{6,8}""")

    /**
     * 接收文件 URL、绝对路径或相对路径，从底向上递归探测每一级目录及当前文件名。 一旦探测到编号，立即规范化为大写字符串返回（如 "RJ01132134"、"BJ227656"）。
     *
     * @param urlOrPath 文件 URL 或文件路径
     * @return 规范化的大写编号，未匹配则返回 null
     */
    fun extract(urlOrPath: String?): String? {
        if (urlOrPath.isNullOrBlank()) return null

        val decodedPath =
            runCatching {
                    val pathPart =
                        if (urlOrPath.contains("://")) {
                            urlOrPath.substringAfter("://").substringAfter('/', "")
                        } else {
                            urlOrPath
                        }
                    URLDecoder.decode(pathPart, "UTF-8")
                }
                .getOrDefault(urlOrPath)

        // 沿路径层级拆分为段落
        val segments = decodedPath.split('/', '\\').filter { it.isNotBlank() }

        // 从底向上（优先曲目自身文件名、其次最近父目录，一路往祖先目录回溯）
        for (segment in segments.reversed()) {
            val match = RJ_CODE_REGEX.find(segment)
            if (match != null) {
                return match.value.uppercase()
            }
        }

        return null
    }

    /** 直接从文本中匹配提取 RJ 编号（用于单段文本或文件夹名匹配）。 */
    fun extractFromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = RJ_CODE_REGEX.find(text)
        return match?.value?.uppercase()
    }
}

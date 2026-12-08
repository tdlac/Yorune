/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ArtistSplitter.kt is part of Auxio.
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

import java.util.concurrent.ConcurrentHashMap

/**
 * 声优多重切分与规范化器。 自动识别多声优分隔符（`;`、`、`、`&`、`,`、空格、`CV:` 等）进行切分， 剥离无用前缀，并调用 [ArtistNormalizer] 完成统一去重。
 */
object ArtistSplitter {

    // CJK 统一表意文字、平假名、片假名、谚文等字符范围
    private const val CJK_PATTERN = """[\u2E80-\u9FFF\u3040-\u309F\u30A0-\u30FF\uAC00-\uD7AF]"""

    /**
     * 切分是纯函数，但冷启动会把同一串声优名重复切几千遍（读盘逐行一次、聚合再一次），而全库只有几百个不同的串。
     *
     * 上限只是防止扫描路径把任意目录名当成键堆下去；命中不了就照原样算，不影响结果。
     */
    private const val MEMO_LIMIT = 20000

    private val memoized = ConcurrentHashMap<String, List<String>>()

    // 分隔符正则：在原有的 [;/&|、,] 基础上，增加对全半角连续空格的切分：
    // 涵盖标点符号、全角空格、连续多空格、以及 CJK 字符边界的空格切分，杜绝误切西方人名单空格
    private val SPLIT_DELIMITERS_REGEX =
        Regex(
            """(?i)(?:\s*[/;、|&／；\\,，+]+\s*|\s+(?:feat\.|vs\.)\s+|[　]+|\s{2,}|(?<=$CJK_PATTERN)\s+|\s+(?=$CJK_PATTERN))"""
        )

    // 声优/配音前缀匹配（如 CV:、cv：、CV.、Cast:、出演: 等）
    private val CV_PREFIX_REGEX = Regex("""(?i)^\s*(?:cv|cast|出演|声优|声優)[:：.\s]\s*""")

    // 括号内声优模式，如 (CV 小鸟游紫音)、[CV: xxx] 等
    private val CV_PAREN_REGEX =
        Regex("""(?i)[(\[（【]\s*(?:cv|cast|出演|声优|声優)[:：.\s]*([^()\[\]（）【】]+)[)\]）】]""")

    // 行内声优前缀分割正则（如 " CV:"、"(CV:"）
    private val INLINE_CV_PREFIX_REGEX = Regex("""(?i)[(\[（【]?\s*(?:cv|cast|出演|声优|声優)[:：.\s]+""")

    // 右括号清理正则
    private val CLOSE_PAREN_REGEX = Regex("""[)\]）】]""")

    // 包裹型首尾括号剥离正则
    private val ENCLOSING_PAREN_REGEX = Regex("""^[\[(（【](.*?)[\])）】]$""")

    /**
     * 自动识别多声优分隔符，剥离前缀并规范化去重。
     *
     * @param raw 原始艺术家/声优字符串
     * @return 规范化后的独立声优列表
     */
    fun splitAndNormalize(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()

        memoized[raw]?.let {
            return it
        }
        val result = splitAndNormalizeUncached(raw)
        if (memoized.size < MEMO_LIMIT) {
            memoized[raw] = result
        }
        return result
    }

    private fun splitAndNormalizeUncached(raw: String): List<String> {
        var text = raw.trim()

        // 1. 如果包含括号包裹的 (CV ...) 结构，提取或替换
        val parenMatch = CV_PAREN_REGEX.find(text)
        if (parenMatch != null) {
            if (parenMatch.range.first <= 1 && parenMatch.range.last >= text.length - 2) {
                text = parenMatch.groupValues[1].trim()
            } else {
                text = text.replace(CV_PAREN_REGEX) { "、" + it.groupValues[1] }
            }
        }

        // 2. 剥离开头的 CV: / CAST: 等前缀
        var prefixMatch = CV_PREFIX_REGEX.find(text)
        while (prefixMatch != null) {
            text = text.substring(prefixMatch.range.last + 1).trim()
            prefixMatch = CV_PREFIX_REGEX.find(text)
        }

        // 3. 识别并替换行内中途可能出现的 " CV:" 或 "(CV:" 作为分割条件
        text = text.replace(INLINE_CV_PREFIX_REGEX, "、").replace(CLOSE_PAREN_REGEX, "")

        // 4. 按分隔符切分（包含标点符号、连续空格及 CJK 边界空格）
        val tokens = text.split(SPLIT_DELIMITERS_REGEX)
        val result = mutableListOf<String>()

        for (token in tokens) {
            var item = token.trim()
            if (item.isEmpty()) continue

            // 再次清除可能存在的局部前缀
            val localPrefix = CV_PREFIX_REGEX.find(item)
            if (localPrefix != null) {
                item = item.substring(localPrefix.range.last + 1).trim()
            }

            // 剥离可能残留的中括号/小括号
            item = item.replace(ENCLOSING_PAREN_REGEX) { it.groupValues[1] }.trim()

            if (item.isEmpty()) continue

            val normalized = ArtistNormalizer.normalize(item)
            val finalName = if (!normalized.isNullOrBlank()) normalized else item
            if (finalName.isNotBlank() && !result.contains(finalName)) {
                result.add(finalName)
            }
        }

        return result
    }
}

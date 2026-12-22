/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LrcParser.kt is part of Auxio.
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

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val endTimeMs: Long? = null,
)

data class Lyric(val lines: List<LyricLine> = emptyList()) {
    val isEmpty: Boolean
        get() = lines.isEmpty()

    val isNotEmpty: Boolean
        get() = lines.isNotEmpty()

    fun findCurrentLineIndex(timeMs: Long): Int {
        if (lines.isEmpty()) return -1
        if (timeMs < lines[0].timeMs) return -1

        var low = 0
        var high = lines.size - 1
        var candidate = 0

        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= timeMs) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return candidate
    }

    fun findCurrentLine(timeMs: Long): LyricLine? {
        val index = findCurrentLineIndex(timeMs)
        return if (index >= 0) lines[index] else null
    }

    fun findNextLine(timeMs: Long): LyricLine? {
        val index = findCurrentLineIndex(timeMs)
        return if (index >= 0 && index + 1 < lines.size) lines[index + 1] else null
    }
}

object LrcParser {
    // 匹配 [mm:ss.xx] 或 [mm:ss.xxx] 或 [mm:ss]
    private val TIME_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]""")

    fun parse(lrcContent: String): Lyric {
        if (lrcContent.isBlank()) return Lyric(emptyList())

        val lines = mutableListOf<LyricLine>()
        var offsetMs = 0L

        for (rawLine in lrcContent.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            // 检查元数据标签，例如 [offset:1000]
            if (line.startsWith("[offset:", ignoreCase = true) && line.endsWith("]")) {
                val offsetStr = line.substring(8, line.length - 1).trim()
                offsetMs = offsetStr.toLongOrNull() ?: 0L
                continue
            }

            // 过滤其他元数据标签 [ti:], [ar:], [al:], [by:], [re:], [ve:] 等
            if (line.matches(Regex("""^\[[a-zA-Z]+:.*\]$"""))) {
                continue
            }

            // 寻找该行中所有的 [mm:ss.xx] 标签
            val matches = TIME_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue

            // 剩余文本为去掉所有时间戳标签后的内容
            val text = line.replace(TIME_REGEX, "").trim()

            // 为每个时间戳生成一行 LyricLine
            for (match in matches) {
                val min = match.groupValues[1].toLongOrNull() ?: 0L
                val sec = match.groupValues[2].toLongOrNull() ?: 0L
                val msStr = match.groupValues[3]
                val ms =
                    when (msStr.length) {
                        1 -> msStr.toLong() * 100
                        2 -> msStr.toLong() * 10
                        3 -> msStr.toLong()
                        else -> 0L
                    }
                val totalTimeMs = (min * 60 + sec) * 1000 + ms + offsetMs
                if (totalTimeMs >= 0) {
                    lines.add(LyricLine(timeMs = totalTimeMs, text = text))
                }
            }
        }

        // 按时间戳升序排序
        val sortedLines = lines.sortedBy { it.timeMs }
        return Lyric(sortedLines)
    }

    fun findCurrentLine(lines: List<LyricLine>, timeMs: Long): LyricLine? {
        return Lyric(lines).findCurrentLine(timeMs)
    }
}

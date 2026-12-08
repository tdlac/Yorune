/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleParser.kt is part of Auxio.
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

/**
 * WebVTT / SubRip 统一解析：按空行分块，块内找 "-->" 时间戳行， 起始时间戳兼容 hh:mm:ss.mmm / mm:ss.mmm（VTT 点毫秒、SRT 逗号毫秒）。
 * 时间戳行之前的行（WEBVTT 头、NOTE/STYLE 块、序号、cue 标识符）一律忽略。
 */
object SubtitleParser {
    private val TIMESTAMP = Regex("""(?:(\d{1,3}):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private val INLINE_TAG = Regex("""<[^>]*>""")
    private val BLOCK_SPLIT = Regex("""\n[ \t]*\n""")

    fun parse(content: String): Lyric {
        if (content.isBlank()) return Lyric(emptyList())
        val normalized =
            content
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace('\u2028', '\n')
                .replace('\u0085', '\n')

        val lines = mutableListOf<LyricLine>()
        for (block in normalized.split(BLOCK_SPLIT)) {
            val blockLines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val tsIndex = blockLines.indexOfFirst { it.contains("-->") }
            if (tsIndex < 0) continue
            val match = TIMESTAMP.find(blockLines[tsIndex]) ?: continue
            val timeMs = toMs(match)
            val text =
                blockLines.drop(tsIndex + 1).joinToString("") { INLINE_TAG.replace(it, "") }.trim()
            if (text.isNotEmpty() && timeMs >= 0) {
                lines.add(LyricLine(timeMs = timeMs, text = text))
            }
        }
        return Lyric(lines.sortedBy { it.timeMs })
    }

    private fun toMs(match: MatchResult): Long {
        val hours = match.groupValues[1].toLongOrNull() ?: 0L
        val minutes = match.groupValues[2].toLongOrNull() ?: 0L
        val seconds = match.groupValues[3].toLongOrNull() ?: 0L
        val msStr = match.groupValues[4]
        val ms = msStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + ms
    }
}

/** 纯文本台本：带 LRC/VTT/SRT 时间轴就按对应格式解析，否则整篇按静态行展示。 */
object PlainTextLyrics {
    private val LRC_TIME = Regex("""\[\d{1,2}:\d{2}""")

    fun parse(content: String): Lyric {
        if (content.isBlank()) return Lyric(emptyList())
        if (LRC_TIME.containsMatchIn(content)) return LrcParser.parse(content)
        if (content.contains("-->")) return SubtitleParser.parse(content)
        val lines =
            content
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { LyricLine(timeMs = 0L, text = it) }
        return Lyric(lines)
    }
}

internal fun parseLyricBody(content: String, ext: String): Lyric =
    when (ext.lowercase()) {
        "lrc" -> LrcParser.parse(content)
        "vtt",
        "srt" -> SubtitleParser.parse(content)
        "txt" -> PlainTextLyrics.parse(content)
        else -> Lyric(emptyList())
    }

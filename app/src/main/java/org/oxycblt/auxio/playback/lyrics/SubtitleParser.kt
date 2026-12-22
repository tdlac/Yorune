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
            val matches = TIMESTAMP.findAll(blockLines[tsIndex]).toList()
            if (matches.isEmpty()) continue
            val timeMs = toMs(matches[0])
            val rawEndMs = if (matches.size >= 2) toMs(matches[1]) else -1L
            val endTimeMs = rawEndMs.takeIf { it > timeMs }
            val text =
                blockLines.drop(tsIndex + 1).joinToString("") { INLINE_TAG.replace(it, "") }.trim()
            if (text.isNotEmpty() && timeMs >= 0) {
                lines.add(LyricLine(timeMs = timeMs, text = text, endTimeMs = endTimeMs))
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

/** 毫秒转标准 SRT 时间轴 `HH:MM:SS,mmm`。 */
internal fun formatSrtTimeMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val h = safe / 3_600_000L
    val remH = safe % 3_600_000L
    val m = remH / 60_000L
    val remM = remH % 60_000L
    val s = remM / 1_000L
    val milli = remM % 1_000L
    return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, h, m, s, milli)
}

/** 将已解析的 [Lyric] 序列化为标准 UTF-8 SRT 文本，供云端落盘与译文持久化复用。 */
internal fun lyricToSrtText(lyric: Lyric): String {
    val lines = lyric.lines
    if (lines.isEmpty()) return ""
    val sb = StringBuilder(lines.size * 48)
    for (i in lines.indices) {
        val cur = lines[i]
        val start = cur.timeMs.coerceAtLeast(0L)
        val explicitEnd = cur.endTimeMs
        val end =
            when {
                explicitEnd != null && explicitEnd > start -> explicitEnd.coerceAtLeast(start + 100L)
                i + 1 < lines.size -> {
                    val nextStart = lines[i + 1].timeMs
                    if (nextStart > start) (nextStart - 10L).coerceAtLeast(start + 200L)
                    else start + 3_000L
                }
                else -> start + 4_000L
            }
        sb.append(i + 1).append('\n')
        sb.append(formatSrtTimeMs(start)).append(" --> ").append(formatSrtTimeMs(end)).append('\n')
        sb.append(cur.text.trim()).append("\n\n")
    }
    return sb.toString()
}

/** 带精确起止毫秒时间戳的可编辑字幕条目（供可视化时间轴编辑器使用）。 */
data class EditableSubtitleCue(
    val id: Long,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/** 解析 SRT/VTT/LRC 为保留精确起止时间的 [EditableSubtitleCue] 列表。 */
object SubtitleCueCodec {
    private val TIMESTAMP = Regex("""(?:(\d{1,3}):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private val INLINE_TAG = Regex("""<[^>]*>""")
    private val BLOCK_SPLIT = Regex("""\n[ \t]*\n""")

    fun parseFromRaw(content: String, ext: String, durationMs: Long = 0L): List<EditableSubtitleCue> {
        if (content.isBlank()) return emptyList()
        val normExt = ext.lowercase()
        if (normExt == "srt" || normExt == "vtt" || content.contains("-->")) {
            val normalized =
                content
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .replace('\u2028', '\n')
                    .replace('\u0085', '\n')
            val out = mutableListOf<EditableSubtitleCue>()
            var nextId = 1L
            for (block in normalized.split(BLOCK_SPLIT)) {
                val blockLines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val tsIndex = blockLines.indexOfFirst { it.contains("-->") }
                if (tsIndex < 0) continue
                val tsLine = blockLines[tsIndex]
                val matches = TIMESTAMP.findAll(tsLine).toList()
                if (matches.isEmpty()) continue
                val startMs = toMs(matches[0])
                val endMs =
                    if (matches.size >= 2) {
                        toMs(matches[1]).coerceAtLeast(startMs + 100L)
                    } else {
                        startMs + 3_000L
                    }
                val text =
                    blockLines
                        .drop(tsIndex + 1)
                        .joinToString("\n") { INLINE_TAG.replace(it, "") }
                        .trim()
                if (text.isNotEmpty()) {
                    out.add(EditableSubtitleCue(nextId++, startMs, endMs, text))
                }
            }
            return out.sortedBy { it.startMs }
        }
        val lyric = parseLyricBody(content, normExt)
        return fromLyric(lyric, durationMs)
    }

    fun fromLyric(lyric: Lyric, durationMs: Long = 0L): List<EditableSubtitleCue> {
        val lines = lyric.lines
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<EditableSubtitleCue>(lines.size)
        for (i in lines.indices) {
            val start = lines[i].timeMs.coerceAtLeast(0L)
            val explicitEnd = lines[i].endTimeMs
            val end =
                when {
                    explicitEnd != null && explicitEnd > start -> explicitEnd
                    i + 1 < lines.size -> {
                        val next = lines[i + 1].timeMs
                        if (next > start + 80L) next - 30L else start + 2_500L
                    }
                    durationMs > start + 200L -> minOf(durationMs, start + 4_500L)
                    else -> start + 4_000L
                }
            out.add(
                EditableSubtitleCue(
                    id = (i + 1).toLong(),
                    startMs = start,
                    endMs = end.coerceAtLeast(start + 150L),
                    text = lines[i].text.trim(),
                )
            )
        }
        return out
    }

    fun toSrt(cues: List<EditableSubtitleCue>): String {
        val sorted = cues.filter { it.text.isNotBlank() }.sortedBy { it.startMs }
        if (sorted.isEmpty()) return ""
        val sb = StringBuilder(sorted.size * 56)
        for (i in sorted.indices) {
            val c = sorted[i]
            val start = c.startMs.coerceAtLeast(0L)
            val end = c.endMs.coerceAtLeast(start + 100L)
            sb.append(i + 1).append('\n')
            sb.append(formatSrtTimeMs(start)).append(" --> ").append(formatSrtTimeMs(end)).append('\n')
            sb.append(c.text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    /** 格式化为编辑器等宽时间 `MM:SS.mmm`（超过 60 分钟自动展开 `HH:MM:SS.mmm`）。 */
    fun formatEditorTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val h = safe / 3_600_000L
        val m = (safe % 3_600_000L) / 60_000L
        val s = (safe % 60_000L) / 1_000L
        val milli = safe % 1_000L
        return if (h > 0L) {
            "%02d:%02d:%02d.%03d".format(java.util.Locale.ROOT, h, m, s, milli)
        } else {
            "%02d:%02d.%03d".format(java.util.Locale.ROOT, m, s, milli)
        }
    }

    /** 解析用户手动输入的时间字符串（兼容 `MM:SS.mmm` / `HH:MM:SS,mmm` / `SS.m`）。 */
    fun parseEditorTime(raw: String): Long? {
        val s = raw.trim()
        val m = TIMESTAMP.find(s)
        if (m != null) return toMs(m)
        val sec = s.toDoubleOrNull()
        if (sec != null && sec >= 0.0) return (sec * 1000.0).toLong()
        return null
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

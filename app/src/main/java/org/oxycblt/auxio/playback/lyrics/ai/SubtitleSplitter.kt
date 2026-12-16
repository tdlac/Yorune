/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleSplitter.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.formatSrtTimeMs

/**
 * 纯本地 0 Token 字幕长句重切分器（移植自 `otome/media/subtitle_split.py`）。
 *
 * 规则：
 * 1. 强句末标点（`……` / `…` / `。！？!?` + 紧跟闭合引号）优先切分；
 * 2. 合并过短残片（`< minChars`），避免切出 2–3 字碎轴；
 * 3. 仍超长的片段按弱标点（`、，, 　 `）居中递归折半；
 * 4. 按汉字/假名/ASCII 发音节拍与标点停顿加权分配每段起止时间，保证时间轴严格单调递增。
 */
object SubtitleSplitter {

    data class TimedEntry(
        val startMs: Long,
        val endMs: Long,
        val text: String,
    )

    data class SplitResult(
        val originalCount: Int,
        val resultCount: Int,
        val srtText: String,
    ) {
        val changed: Boolean
            get() = resultCount > originalCount
    }

    private val STRONG_BREAK_RE = Regex("(?:……|…|[。！？!?])+[」』”）\\)\"']*")
    private val WEAK_BREAK_CHARS = setOf('、', '，', ',', '　', ' ')

    fun splitLyricToSrt(
        lyric: Lyric,
        maxChars: Int = 26,
        minChars: Int = 8,
        maxDurationMs: Long = 7_500L,
    ): SplitResult {
        val lines = lyric.lines
        if (lines.isEmpty()) {
            return SplitResult(0, 0, "")
        }

        // 从 LyricLine 推算每句的起止区间（相邻句间隔留 10ms 余量）
        val rawEntries = ArrayList<TimedEntry>(lines.size)
        for (i in lines.indices) {
            val cur = lines[i]
            val start = cur.timeMs.coerceAtLeast(0L)
            val end =
                if (i + 1 < lines.size) {
                    val nextStart = lines[i + 1].timeMs
                    if (nextStart > start) (nextStart - 10L).coerceAtLeast(start + 200L)
                    else start + 3_500L
                } else {
                    start + 4_500L
                }
            val text = cur.text.trim()
            if (text.isNotEmpty()) {
                rawEntries.add(TimedEntry(start, end, text))
            }
        }

        val splitEntries =
            splitTimedEntries(
                entries = rawEntries,
                maxChars = maxChars,
                minChars = minChars,
                maxDurationMs = maxDurationMs,
            )

        val sb = StringBuilder(splitEntries.size * 56)
        for (i in splitEntries.indices) {
            val e = splitEntries[i]
            sb.append(i + 1).append('\n')
            sb.append(formatSrtTimeMs(e.startMs))
                .append(" --> ")
                .append(formatSrtTimeMs(e.endMs))
                .append('\n')
            sb.append(e.text).append("\n\n")
        }
        return SplitResult(
            originalCount = rawEntries.size,
            resultCount = splitEntries.size,
            srtText = sb.toString(),
        )
    }

    fun splitTimedEntries(
        entries: List<TimedEntry>,
        maxChars: Int = 26,
        minChars: Int = 8,
        maxDurationMs: Long = 7_500L,
    ): List<TimedEntry> {
        val result = ArrayList<TimedEntry>(entries.size)
        for (entry in entries) {
            val text = entry.text.trim()
            if (text.isEmpty()) continue
            val durationMs = (entry.endMs - entry.startMs).coerceAtLeast(0L)
            if (text.length <= maxChars && durationMs <= maxDurationMs) {
                result.add(entry)
                continue
            }

            var pieces = splitLongSegmentText(text, maxChars = maxChars, minChars = minChars)
            if (pieces.size <= 1 || durationMs <= 600L) {
                result.add(entry)
                continue
            }

            // 确保每段均分时长 >= 120ms，避免切点越界
            val maxPieces = (durationMs / 120L).toInt().coerceAtLeast(1)
            while (pieces.size > maxPieces && pieces.size > 1) {
                var bestIdx = 0
                var bestLen = Int.MAX_VALUE
                for (i in 0 until pieces.size - 1) {
                    val pairLen = pieces[i].length + pieces[i + 1].length
                    if (pairLen < bestLen) {
                        bestLen = pairLen
                        bestIdx = i
                    }
                }
                val merged = ArrayList<String>(pieces.size - 1)
                for (i in pieces.indices) {
                    if (i == bestIdx) {
                        merged.add(pieces[i] + pieces[i + 1])
                    } else if (i != bestIdx + 1) {
                        merged.add(pieces[i])
                    }
                }
                pieces = merged
            }

            if (pieces.size <= 1) {
                result.add(entry)
                continue
            }

            val weights = pieces.map { segmentReadingWeight(it) }
            val totalWeight = weights.sum().takeIf { it > 0.0 } ?: pieces.size.toDouble()

            val cutPoints = ArrayList<Long>(pieces.size + 1)
            cutPoints.add(entry.startMs)
            var cumW = 0.0
            val effGapMs = minOf(350L, (durationMs / (pieces.size * 1.5)).toLong().coerceAtLeast(20L))
            val epsMs = minOf(10L, (effGapMs / 4L).coerceAtLeast(1L))
            for (idx in 0 until pieces.size - 1) {
                cumW += weights[idx]
                val pred = entry.startMs + (durationMs * (cumW / totalWeight)).toLong()
                val remaining = pieces.size - 1 - idx
                val minAllowed = cutPoints.last() + effGapMs
                val maxAllowed = entry.endMs - remaining * effGapMs
                val cut =
                    if (minAllowed >= maxAllowed) {
                        minOf(entry.endMs - remaining * epsMs, cutPoints.last() + epsMs)
                    } else {
                        pred.coerceIn(minAllowed, maxAllowed)
                    }
                cutPoints.add(cut)
            }
            cutPoints.add(entry.endMs)

            for (idx in pieces.indices) {
                result.add(TimedEntry(cutPoints[idx], cutPoints[idx + 1], pieces[idx]))
            }
        }
        return result
    }

    internal fun splitLongSegmentText(
        text: String,
        maxChars: Int = 26,
        minChars: Int = 8,
    ): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.length <= maxChars) return listOf(cleaned)

        val strongParts = splitByStrongPunctuation(cleaned)
        val merged = ArrayList<String>(strongParts.size)
        for (part in strongParts) {
            if (merged.isNotEmpty() && (part.length < minChars || merged.last().length < minChars)) {
                if (merged.last().length + part.length <= maxChars + 4) {
                    merged[merged.lastIndex] = merged.last() + part
                    continue
                }
            }
            merged.add(part)
        }

        val finalParts = ArrayList<String>(merged.size)
        for (part in merged) {
            if (part.length > maxChars) {
                finalParts.addAll(splitByWeakPunctuation(part, maxChars = maxChars, minChars = minChars))
            } else {
                finalParts.add(part)
            }
        }
        return finalParts.filter { it.isNotEmpty() }.ifEmpty { listOf(cleaned) }
    }

    private fun splitByStrongPunctuation(text: String): List<String> {
        val pieces = ArrayList<String>()
        var last = 0
        for (m in STRONG_BREAK_RE.findAll(text)) {
            val end = m.range.last + 1
            val part = text.substring(last, end).trim()
            if (part.isNotEmpty()) pieces.add(part)
            last = end
        }
        val tail = text.substring(last).trim()
        if (tail.isNotEmpty()) pieces.add(tail)
        return pieces.ifEmpty { listOf(text.trim()) }
    }

    private fun splitByWeakPunctuation(
        piece: String,
        maxChars: Int,
        minChars: Int,
    ): List<String> {
        if (piece.length <= maxChars) return listOf(piece)
        val mid = piece.length / 2
        var bestPos = -1
        var bestDist = piece.length
        for (idx in piece.indices) {
            if (piece[idx] !in WEAK_BREAK_CHARS) continue
            val leftLen = idx + 1
            val rightLen = piece.length - leftLen
            if (leftLen < minChars || rightLen < minChars) continue
            val dist = kotlin.math.abs(idx - mid)
            if (dist < bestDist) {
                bestDist = dist
                bestPos = idx + 1
            }
        }
        if (bestPos < 0) return listOf(piece)
        val left = piece.substring(0, bestPos).trim()
        val right = piece.substring(bestPos).trim()
        if (left.isEmpty() || right.isEmpty()) return listOf(piece)

        val out = ArrayList<String>()
        if (left.length > maxChars) {
            out.addAll(splitByWeakPunctuation(left, maxChars, minChars))
        } else {
            out.add(left)
        }
        if (right.length > maxChars) {
            out.addAll(splitByWeakPunctuation(right, maxChars, minChars))
        } else {
            out.add(right)
        }
        return out
    }

    private fun segmentReadingWeight(piece: String): Double {
        if (piece.isEmpty()) return 1.0
        var weight = 0.0
        var i = 0
        val n = piece.length
        while (i < n) {
            val ch = piece[i]
            if (ch == '…' || (ch == '.' && i + 1 < n && piece[i + 1] == '.')) {
                weight += 3.5
                while (i < n && (piece[i] == '…' || piece[i] == '.')) i++
                continue
            }
            when {
                ch in "。！？!?" -> weight += 2.8
                ch in "、，," -> weight += 1.0
                ch in '\u3040'..'\u30ff' -> weight += 1.0
                ch in '\u4e00'..'\u9fff' -> weight += 1.35
                ch.isLetterOrDigit() -> weight += 0.5
                !ch.isWhitespace() -> weight += 0.25
            }
            i++
        }
        return weight.coerceAtLeast(1.0)
    }

    /** 对 [Lyric] 应用整体时间轴偏移（毫秒），负值提前、正值延后，下限钳制在 0ms。 */
    fun applyOffset(lyric: Lyric, offsetMs: Long): Lyric {
        if (offsetMs == 0L || lyric.isEmpty) return lyric
        val shifted =
            lyric.lines.map { line ->
                LyricLine(
                    timeMs = (line.timeMs + offsetMs).coerceAtLeast(0L),
                    text = line.text,
                    translation = line.translation,
                )
            }
        return Lyric(shifted)
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricChunker.kt is part of Auxio.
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

object LyricChunker {
    private val BREAK_DELIMITERS =
        charArrayOf(' ', ',', '，', '、', '。', '.', '!', '！', '?', '？', ';', '；', '-', '—')

    /** 计算字符串的视觉长度（半角 ASCII 字符记为 1，非 ASCII/全角/汉字记为 2）。 */
    fun calculateVisualLength(text: String): Int {
        var length = 0
        for (i in 0 until text.length) {
            val code = text[i].code
            length += if (code in 0..127) 1 else 2
        }
        return length
    }

    /**
     * 根据当前播放进度比例 (0f..1f)，获取超长歌词的滚动切片 (Sliding Window / Chunking)。 若未超过 16 个中文字符（32
     * 个视觉长度），直接返回原字符串。
     */
    fun getChunkForProgress(text: String, progress: Float): String {
        val trimmed = text.trim()
        val visualLen = calculateVisualLength(trimmed)
        if (visualLen <= 32 || trimmed.isEmpty()) {
            return trimmed
        }

        val clampedProgress = progress.coerceIn(0f, 1f)
        val chunks = splitIntoChunks(trimmed, visualLen)
        if (chunks.isEmpty()) return trimmed
        if (chunks.size == 1) return chunks[0]

        val index =
            when (chunks.size) {
                2 -> if (clampedProgress < 0.5f) 0 else 1
                3 ->
                    when {
                        clampedProgress < 0.35f -> 0
                        clampedProgress < 0.70f -> 1
                        else -> 2
                    }
                else -> {
                    val step = 1.0f / chunks.size
                    (clampedProgress / step).toInt().coerceIn(0, chunks.size - 1)
                }
            }
        return chunks[index]
    }

    private fun splitIntoChunks(text: String, visualLen: Int): List<String> {
        return if (visualLen <= 60) {
            splitIntoTwo(text, visualLen)
        } else {
            splitIntoThree(text, visualLen)
        }
    }

    private fun splitIntoTwo(text: String, totalVisualLen: Int): List<String> {
        val splitIndex = findBestSplitIndex(text, totalVisualLen / 2)
        if (splitIndex <= 0 || splitIndex >= text.length) {
            return listOf(text)
        }
        val part1 = text.substring(0, splitIndex).trimEnd()
        val part2 = text.substring(splitIndex).trimStart()
        return listOf(part1, part2)
    }

    private fun splitIntoThree(text: String, totalVisualLen: Int): List<String> {
        val target1 = totalVisualLen / 3
        val target2 = totalVisualLen * 2 / 3

        val split1 = findBestSplitIndex(text, target1)
        if (split1 <= 0 || split1 >= text.length) {
            return splitIntoTwo(text, totalVisualLen)
        }

        val split2 = findBestSplitIndex(text, target2, minIndex = split1 + 1)
        if (split2 <= split1 || split2 >= text.length) {
            return splitIntoTwo(text, totalVisualLen)
        }

        val part1 = text.substring(0, split1).trimEnd()
        val part2 = text.substring(split1, split2).trim()
        val part3 = text.substring(split2).trimStart()
        return listOf(part1, part2, part3)
    }

    private fun findBestSplitIndex(text: String, targetVisual: Int, minIndex: Int = 1): Int {
        var currentVisual = 0
        var closestIndex = minIndex

        for (i in 0 until text.length) {
            val charLen = if (text[i].code in 0..127) 1 else 2
            currentVisual += charLen
            if (currentVisual >= targetVisual) {
                closestIndex = (i + 1).coerceIn(minIndex, text.length - 1)
                break
            }
        }

        // 在 closestIndex 附近寻找标点/空格作为天然断句点
        val searchStart = (closestIndex - 4).coerceAtLeast(minIndex)
        val searchEnd = (closestIndex + 4).coerceAtMost(text.length - 1)

        for (i in searchEnd downTo searchStart) {
            if (text[i] in BREAK_DELIMITERS) {
                return i + 1
            }
        }

        return closestIndex
    }
}

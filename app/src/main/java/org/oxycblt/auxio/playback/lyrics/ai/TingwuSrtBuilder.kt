/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * TingwuSrtBuilder.kt is part of Auxio.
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

import org.json.JSONArray
import org.json.JSONObject
import org.oxycblt.auxio.playback.lyrics.formatSrtTimeMs

/**
 * 听悟结果 JSON → 标准 SRT（1:1 移植自 otome/tingwu/srt.py）。
 *
 * 听悟网页端 `getTransResult` 的 `result` 字段形如：
 * `{"0": [{"pi": "...", "ui": "1", "sc": [{"bt": 62400, "et": 62811, "si": 1, "tc": "こんにちは"}]}]}`
 * 另兼容 `{"pg": [...]}` 变体。
 */
object TingwuSrtBuilder {

    data class Entry(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val si: Int?,
        val ui: String?,
    )

    private data class RawSeg(
        val startMs: Long,
        val endMs: Long,
        val seq: Int,
        val text: String,
        val si: Int?,
        val ui: String?,
    )

    private data class MutableGroup(
        var startMs: Long,
        var endMs: Long,
        var text: String,
        val si: Int?,
        val ui: String?,
        var hadDot: Boolean,
    )

    private val INVISIBLE_RE = Regex("[\u200b-\u200d\ufeff\u2060]")
    private val STRONG_END = setOf('。', '！', '？', '!', '?')
    private val WEAK_END = setOf('、', '，', ',')
    private val SOKUON_END = setOf('っ', 'ッ')
    private val NO_AUTO_PERIOD_TAIL =
        setOf('。', '！', '？', '!', '?', '、', '，', ',', 'っ', 'ッ', 'が', 'を', 'に', 'は', 'の', 'と', 'も')
    private val CONTINUATION_FRAG_RE =
        Regex(
            "^(?:んだ|んだよ|んだろ|んだった|んです|んで|だよ|だった|ない|ないだろう|なかった|" +
                "から|からさ|けど|けれど|のに|ので|って|て|た|たら|たり|ちゃ|ちゃって|" +
                "てください|てくれる|よ|ね|な|が|を|に|は|の|と|も|し|ば|だけ|ポ)[。！？!?]*$"
        )

    private fun stripInvisible(text: String?): String =
        if (text.isNullOrEmpty()) "" else INVISIBLE_RE.replace(text, "")

    /** 识别并剥离听悟日语弱切分片尾半角 '.'，保护小数点/英文缩写/省略号。 */
    private fun stripTingwuTrailingDot(text: String): Pair<String, Boolean> {
        val s = text.trim()
        if (s.endsWith(".") && !s.endsWith("..")) {
            if (s.length == 1) return "" to true
            val prev = s[s.length - 2]
            val isAsciiAlnum = prev.code < 128 && prev.isLetterOrDigit()
            if (!isAsciiAlnum) {
                return s.substring(0, s.length - 1) to true
            }
        }
        return s to false
    }

    private fun extractSpeaker(page: JSONObject, seg: JSONObject): String? {
        val pageUi = page.opt("ui")
        if (pageUi != null && pageUi != JSONObject.NULL && pageUi.toString().isNotEmpty()) {
            return pageUi.toString()
        }
        val segUi = seg.opt("ui")
        if (segUi != null && segUi != JSONObject.NULL && segUi.toString().isNotEmpty()) {
            return segUi.toString()
        }
        return null
    }

    private fun iterPages(resultData: Any?): List<JSONObject> {
        val root: JSONObject =
            when (resultData) {
                is JSONObject -> resultData
                is String -> runCatching { JSONObject(resultData) }.getOrNull() ?: return emptyList()
                else -> return emptyList()
            }
        val out = ArrayList<JSONObject>()
        val pg = root.optJSONArray("pg")
        if (pg != null) {
            for (i in 0 until pg.length()) {
                pg.optJSONObject(i)?.let { out.add(it) }
            }
            return out
        }
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "pg") continue
            val arr: JSONArray = root.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(it) }
            }
        }
        return out
    }

    /**
     * 结果 JSON → SRT 条目列表（毫秒）。
     *
     * 默认按说话人(ui)、停顿间隔与标点节拍智能组句，避免跨行劈词。
     */
    fun buildEntries(
        resultData: Any?,
        groupBySi: Boolean = true,
        maxGroupMs: Long = 6500L,
        maxChars: Int = 28,
        softChars: Int = 16,
        softMs: Long = 4500L,
        maxGapMs: Long = 480L,
        softGapMs: Long = 220L,
    ): List<Entry> {
        val flat = ArrayList<RawSeg>()
        var seq = 0
        for (page in iterPages(resultData)) {
            val segments = page.optJSONArray("sc") ?: continue
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONObject(i) ?: continue
                val start = seg.optLong("bt", 0L).coerceAtLeast(0L)
                val end = seg.optLong("et", start).coerceAtLeast(start)
                val rawText = stripInvisible(seg.optString("tc")).trim()
                if (rawText.isEmpty()) continue
                val ui = extractSpeaker(page, seg)
                val si = if (seg.has("si") && !seg.isNull("si")) seg.optInt("si") else null
                flat.add(RawSeg(start, end, seq++, rawText, si, ui))
            }
        }
        if (flat.isEmpty()) return emptyList()

        flat.sortWith(compareBy<RawSeg>({ it.startMs }, { it.endMs }, { it.seq }))

        if (!groupBySi) {
            return flat.map { Entry(it.startMs, it.endMs, it.text, it.si, it.ui) }
        }

        val grouped = ArrayList<MutableGroup>()
        for (seg in flat) {
            val (segBody, segHadDot) = stripTingwuTrailingDot(seg.text)
            if (segBody.isEmpty()) continue

            if (grouped.isEmpty()) {
                grouped.add(MutableGroup(seg.startMs, seg.endMs, segBody, seg.si, seg.ui, segHadDot))
                continue
            }

            val current = grouped.last()
            val gap = seg.startMs - current.endMs
            val curText = current.text
            val speakerChanged =
                current.ui != null && seg.ui != null && current.ui != seg.ui
            val isContFrag =
                gap <= 150L && segBody.length <= 5 && CONTINUATION_FRAG_RE.matches(segBody)
            val curEndsStrong = curText.isNotEmpty() && curText.last() in STRONG_END
            val isMidWord =
                gap <= 150L &&
                    (current.hadDot ||
                        (curText.isNotEmpty() && curText.last() in SOKUON_END) ||
                        isContFrag)

            // 1) 强制断开
            val forceBreak =
                speakerChanged ||
                    gap >= maxGapMs ||
                    (curText.length >= 10 && gap >= 380L) ||
                    (curEndsStrong && !isContFrag)

            // 2) 提前优雅断句
            var softBreak = false
            if (!forceBreak && !isMidWord) {
                val curDur = current.endMs - current.startMs
                if (curText.length >= softChars || curDur >= softMs) {
                    if ((curText.isNotEmpty() && curText.last() in WEAK_END) || gap >= softGapMs) {
                        softBreak = true
                    }
                }
            }

            // 3) 长度与时长预算
            val limitChars = maxChars + if (isMidWord) 8 else 0
            val limitMs = maxGroupMs + if (isMidWord) 2000L else 0L
            val newLen = curText.length + segBody.length
            val newSpan = maxOf(current.endMs, seg.endMs) - current.startMs
            val overBudget = newLen > limitChars || newSpan > limitMs

            if (!forceBreak && !softBreak && !overBudget) {
                val base =
                    if (curEndsStrong && isContFrag && curText.endsWith("。")) {
                        curText.substring(0, curText.length - 1)
                    } else {
                        curText
                    }
                current.text = base + segBody
                current.endMs = maxOf(current.endMs, seg.endMs)
                current.hadDot = segHadDot
            } else {
                grouped.add(MutableGroup(seg.startMs, seg.endMs, segBody, seg.si, seg.ui, segHadDot))
            }
        }

        val out = ArrayList<Entry>(grouped.size)
        val total = grouped.size
        for (idx in grouped.indices) {
            val entry = grouped[idx]
            var text = entry.text
            if (
                entry.hadDot &&
                    text.length >= 4 &&
                    text.last() !in NO_AUTO_PERIOD_TAIL
            ) {
                val isLast = idx == total - 1
                val nextGap = if (!isLast) grouped[idx + 1].startMs - entry.endMs else 0L
                if (isLast || nextGap >= 650L) {
                    text += "。"
                }
            }
            out.add(Entry(entry.startMs, entry.endMs, text, entry.si, entry.ui))
        }
        return out
    }

    /** 结果 JSON → 标准 UTF-8 SRT 文本。 */
    fun resultToSrt(resultData: Any?, wordLevel: Boolean = false): String {
        val entries = buildEntries(resultData, groupBySi = !wordLevel)
        if (entries.isEmpty()) return ""
        val sb = StringBuilder(entries.size * 56)
        for (i in entries.indices) {
            val e = entries[i]
            sb.append(i + 1).append('\n')
            sb.append(formatSrtTimeMs(e.startMs))
                .append(" --> ")
                .append(formatSrtTimeMs(e.endMs))
                .append('\n')
            sb.append(e.text).append("\n\n")
        }
        return sb.toString()
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NdJsonIo.kt is part of Auxio.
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

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import timber.log.Timber as L

/**
 * 逐行读 NDJSON，并报告每行在文件里的**起始字节偏移**。
 *
 * 歌词懒读全靠这个偏移：42.8MB 缓存里 64% 是歌词正文，启动期只要知道它们各自在哪一段字节上， 不必解码也不必分配。偏移必须按字节算——行文本里的日文在 UTF-8 与 UTF-16
 * 下长度不同， 字符下标换算不出文件位置。
 */
internal class NdJsonLineReader(private val input: InputStream) : Closeable {
    private val buffer = ByteArray(64 * 1024)
    private var bufferEnd = 0
    private var cursor = 0
    private var consumed = 0L
    private var atEof = false
    private var line = ByteArray(32 * 1024)

    fun readLine(): NdJsonLine? {
        val start = consumed
        var filled = 0
        while (true) {
            if (cursor == bufferEnd) {
                if (atEof) {
                    return if (filled > 0) NdJsonLine(line.copyOf(filled), start) else null
                }
                bufferEnd = input.read(buffer)
                cursor = 0
                if (bufferEnd <= 0) {
                    // 窗口必须收回 0：留着 -1 的话下一轮 `cursor == bufferEnd` 不成立，永远走不到
                    // 上面那条 EOF 出口，读盘就地转圈。
                    bufferEnd = 0
                    atEof = true
                }
            }
            var taken = 0
            var ended = false
            while (cursor + taken < bufferEnd) {
                if (buffer[cursor + taken] == NEWLINE) {
                    ended = true
                    break
                }
                taken++
            }
            filled = append(filled, buffer, cursor, taken)
            cursor += taken
            consumed += taken
            if (ended) {
                cursor++
                consumed++
                // 写入端只会用 '\n'，但外部工具改出来的 CRLF 也不能把整份缓存判死：收尾的 '\r' 丢弃，
                // 它已经在 consumed 里计过数，所以后续行的偏移仍然正确。
                if (filled > 0 && line[filled - 1] == CARRIAGE_RETURN) {
                    filled--
                }
                return NdJsonLine(line.copyOf(filled), start)
            }
        }
    }

    private fun append(filled: Int, source: ByteArray, from: Int, count: Int): Int {
        if (count == 0) {
            return filled
        }
        val needed = filled + count
        if (needed > line.size) {
            var capacity = line.size
            while (capacity < needed) {
                capacity *= 2
            }
            line = line.copyOf(capacity)
        }
        source.copyInto(line, filled, from, from + count)
        return needed
    }

    override fun close() {
        input.close()
    }

    private companion object {
        const val NEWLINE: Byte = 0x0A
        const val CARRIAGE_RETURN: Byte = 0x0D
    }
}

/**
 * 按 span 从缓存文件里取出歌词原文。
 *
 * 只开一个 [RandomAccessFile] 反复 seek：懒读一次只取一首歌，写盘 passthrough 却要连着取几千次， 每次重新打开会被内核当成几千次元数据操作。
 */
internal class LyricsSpanReader(
    file: File,
    private val spans: Map<String, LyricsSpan>,
    private val aliases: Map<String, String> = emptyMap(),
) : Closeable {
    private val access = RandomAccessFile(file, "r")
    private val carried = HashSet<String>()

    /**
     * 上一版文件里有、这次却没被搬走的歌词位置。
     *
     * 两种成因都会落到这里：歌曲真的从库里消失了（正常），或者这首歌的网址变过而 [aliases] 没记下它
     * （自愈没认出来的那种改名）——后者等于把它的歌词丢了，写盘这边没法区分，所以只在数量不等于消失数 时打一条警告，别静默。
     */
    val orphans: List<String>
        get() = spans.keys.filter { it !in carried }

    /**
     * 位置表里没有这个 url、连自愈别名也查不到：这首歌确实没有歌词，返回 null。
     *
     * 有位置却读不回来（文件被外部改过、或快照过期没被判定出来）：记 L.e 并抛出。写盘路径必须由它 失败，静默写空等于丢掉整库歌词，而症状要到用户点开歌词才看得见。
     */
    fun read(url: String): String? {
        // 先认本人，认不到再按别名回查一跳：改过网址的那首歌，正文还挂在旧网址名下
        val span = spans[url] ?: aliases[url]?.let { spans[it] } ?: return null
        // 带走的是哪一版的位置，孤儿统计就得把那一版销账，否则旧网址会被当成没搬走的孤儿报出去
        val locatedUrl = if (url in spans) url else aliases[url] ?: url
        try {
            val raw = ByteArray(span.byteCount)
            access.seek(span.offset)
            access.readFully(raw)
            val text = unescapeJsonStringBytes(raw, raw.size)
            carried.add(locatedUrl)
            return text
        } catch (e: Throwable) {
            L.e(e, "Unreadable cached lyric span for %s at ${span.offset}+${span.byteCount}", url)
            throw IllegalStateException("Unreadable cached lyric span for $url", e)
        }
    }

    override fun close() {
        runCatching { access.close() }.onFailure { L.w(it, "Failed to close cached lyrics reader") }
    }
}

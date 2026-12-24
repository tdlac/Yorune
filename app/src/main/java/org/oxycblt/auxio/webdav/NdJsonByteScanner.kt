/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NdJsonByteScanner.kt is part of Auxio.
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

import java.nio.charset.StandardCharsets

/** 一行里的字节产物：[bytes] 供歌词定位扫，[text] 供解析器读，[startOffset] 是它在文件里的位置。 */
internal class NdJsonLine(val bytes: ByteArray, val startOffset: Long) {
    val text: String by lazy { String(bytes, StandardCharsets.UTF_8) }
}

/** 歌词在缓存文件里的字节位置：懒读与写盘 passthrough 都靠它，启动期因此不必把歌词读进内存。 */
internal class LyricsSpan(val offset: Long, val byteCount: Int)

/** 他源歌曲行在缓存文件里的字节区间：保存时只记位置，35MB 歌词正文留在旧文件里按 span 搬运。 */
internal data class PreservedSongSpan(val offset: Long, val length: Int)

/**
 * 在**一行的原始字节**上按结构取出若干顶层字符串字段的值范围，零分配。
 *
 * 必须走结构：直接 indexOf 找 `"lyrics":"` 会被歌词正文里恰好出现的同名字符串骗到（切错一段就是 静默显示别人的歌词）。值本身按 JSON 转义规则跳过，所以正文里的
 * `\"` 不会被当成收尾引号。
 *
 * @param out 长度必须是 [keys] 的两倍。第 i 个键命中时把值的 (起始下标, 字节数) 写进 `out[2i]`、 `out[2i+1]`（都不含两侧引号），未命中的保持
 *   -1。值不是字符串（老数据里的 null / 数字）按未命中处理。 同名键重复出现时保留**最后一次**的位置。
 * @return 命中的**不同**键数，全部拿到时恰为 [keys] 的长度；结构不合预期时为 -1，调用方据此放弃这一行。
 */
internal fun topLevelStringFields(
    bytes: ByteArray,
    length: Int,
    keys: Array<String>,
    out: IntArray,
): Int {
    out.fill(-1)
    var found = 0
    var i = 0
    while (i < length && isJsonSpace(bytes[i])) {
        i++
    }
    if (i >= length || bytes[i] != OPEN_BRACE) {
        return -1
    }
    i++
    while (i < length) {
        i = skipJsonSpace(bytes, i, length)
        if (i >= length) {
            return -1
        }
        when (bytes[i]) {
            CLOSE_BRACE -> return found
            COMMA -> i++
            QUOTE -> {
                val keyStart = i + 1
                val keyEnd = skipQuoted(bytes, i, length) ?: return -1
                i = skipJsonSpace(bytes, keyEnd, length)
                if (i >= length || bytes[i] != COLON) {
                    return -1
                }
                i = skipJsonSpace(bytes, i + 1, length)
                // keyEnd 是收尾引号**之后**的下标，键名本体只到它前一个字节
                val keyIndex = matchKeyIndex(bytes, keyStart, keyEnd - 1, keys)
                if (keyIndex >= 0 && i < length && bytes[i] == QUOTE) {
                    val valueEnd = skipQuoted(bytes, i, length) ?: return -1
                    val from = i + 1
                    val to = valueEnd - 1
                    if (to > from) {
                        if (out[2 * keyIndex] < 0) {
                            found++
                        }
                        out[2 * keyIndex] = from
                        out[2 * keyIndex + 1] = to - from
                        // 重复键以最后一次出现为准，和解析器 LinkedHashMap 的覆盖顺序一致；所以即使
                        // 所有键都拿到了也不能提前收尾，必须一路走到收尾花括号。多扫的只是行尾那些
                        // 短字段，而正文本身早就在取「值的结束位置」时走完了。
                    }
                    i = valueEnd
                } else {
                    // 非字符串的取值（老数据里的 null / 数字）按「没有」处理，游标照旧跨过它
                    i = skipJsonValue(bytes, i, length) ?: return -1
                }
            }
            else -> return -1
        }
    }
    return -1
}

private fun matchKeyIndex(bytes: ByteArray, from: Int, to: Int, keys: Array<String>): Int {
    for (index in keys.indices) {
        val key = keys[index]
        if (to - from == key.length && matchesKey(bytes, from, key)) {
            return index
        }
    }
    return -1
}

private fun matchesKey(bytes: ByteArray, from: Int, key: String): Boolean {
    for (index in key.indices) {
        if (bytes[from + index] != key[index].code.toByte()) {
            return false
        }
    }
    return true
}

internal fun isJsonSpace(b: Byte): Boolean =
    b == 0x20.toByte() || b == 0x09.toByte() || b == 0x0A.toByte() || b == 0x0D.toByte()

private fun skipJsonSpace(bytes: ByteArray, from: Int, length: Int): Int {
    var i = from
    while (i < length && isJsonSpace(bytes[i])) {
        i++
    }
    return i
}

/** 参数 [from] 指向起始引号，返回收尾引号之后的下标。 */
private fun skipQuoted(bytes: ByteArray, from: Int, length: Int): Int? {
    var i = from + 1
    while (i < length) {
        when (bytes[i]) {
            QUOTE -> return i + 1
            // 反斜杠连同后一个字节一起跨过，\" 才不会提前收尾
            BACKSLASH -> i += 2
            else -> i++
        }
    }
    return null
}

private fun skipJsonValue(bytes: ByteArray, from: Int, length: Int): Int? {
    var i = from
    if (i >= length) {
        return null
    }
    when (bytes[i]) {
        OPEN_BRACE,
        OPEN_BRACKET -> {
            val closers = ArrayList<Byte>(4)
            while (i < length) {
                when (bytes[i]) {
                    QUOTE -> i = skipQuoted(bytes, i, length) ?: return null
                    OPEN_BRACE -> {
                        closers.add(CLOSE_BRACE)
                        i++
                    }
                    OPEN_BRACKET -> {
                        closers.add(CLOSE_BRACKET)
                        i++
                    }
                    CLOSE_BRACE,
                    CLOSE_BRACKET -> {
                        i++
                        if (
                            closers.isEmpty() || closers.removeAt(closers.size - 1) != bytes[i - 1]
                        ) {
                            return null
                        }
                        if (closers.isEmpty()) {
                            return i
                        }
                    }
                    else -> i++
                }
            }
            return null
        }
        QUOTE -> return skipQuoted(bytes, i, length)
        else -> {
            val start = i
            while (
                i < length &&
                    bytes[i] != COMMA &&
                    bytes[i] != CLOSE_BRACE &&
                    bytes[i] != CLOSE_BRACKET &&
                    !isJsonSpace(bytes[i])
            ) {
                i++
            }
            return if (i == start) null else i
        }
    }
}

/**
 * 把缓存文件里那段**仍然是 JSON 转义形态**的字节还原成字符串。
 *
 * 借用解析器已有的转义语义（`\n`、`\"`、`\u00XX`…），不另写一份反转义：先把字节按 ISO-8859-1 看成「一个字符一个字节」的视图喂给解析器，解出来的字符串再按
 * ISO-8859-1 编回字节、按 UTF-8 解码，就是原文。这样两条路径（启动解析与懒读）对转义的理解只有一份，span 里的 url 键也才能 和解析出来的 url 逐字符相等。
 *
 * 回环里那次 ISO-8859-1 编码只会截断 `\u0100` 以上的高位转义，而 [NdJson.quote] 只给控制字符发 `\u00XX`、其余字符按 UTF-8
 * 原样写出，所以本应用写出的缓存里根本不存在会被截断的转义。 [rejectOutOfContractEscapes] 把这条前提变成硬检查：不成立就说明这份缓存不是本应用写的，拒收而不是 洗成
 * `?` 继续用。
 */
internal fun unescapeJsonStringBytes(raw: ByteArray, length: Int): String {
    rejectOutOfContractEscapes(raw, length)
    val view = String(raw, 0, length, StandardCharsets.ISO_8859_1)
    val wrapped = "{\"v\":\"$view\"}"
    val unescaped = NdJson.parseObject(wrapped)["v"] as? String ?: return ""
    return String(unescaped.toByteArray(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
}

/**
 * 检出会撞坏 [unescapeJsonStringBytes] 那次 ISO-8859-1 回环的转义序列。
 *
 * [NdJson.quote] 只对码位低于 0x20 的控制字符发 `\u00XX`，这类字节回环后仍是合法的单字节 UTF-8；
 * 再高的转义（`\u00A9`、`\u4e00`、`\ud83c`）回环时会变成 `?` 或非法字节，正文就此静默损坏。
 *
 * 能写出这种字节的只有外部脚本（比如 PC 侧 `json.dumps` 默认的 ensure_ascii=True），不是本应用， 所以抛出让调用方拒收，别把一份格式约定之外的缓存当成可用数据。
 */
private fun rejectOutOfContractEscapes(raw: ByteArray, length: Int) {
    val backslash = '\\'.code.toByte()
    val lowerU = 'u'.code.toByte()
    var pos = 0
    while (pos + 1 < length) {
        if (raw[pos] != backslash) {
            pos++
            continue
        }
        if (raw[pos + 1] != lowerU) {
            // 转义序列整体跨过，`\\u0041` 是字面反斜杠加文本，不是 unicode 转义
            pos += 2
            continue
        }
        if (pos + 5 >= length) {
            return
        }
        val hex = String(raw, pos + 2, 4, StandardCharsets.ISO_8859_1)
        val code = hex.toIntOrNull(16) ?: return
        if (code > 0x1F) {
            throw IllegalStateException("Cached value has out-of-contract escape \\u$hex at $pos")
        }
        pos += 6
    }
}

internal val OPEN_BRACE: Byte = '{'.code.toByte()
private val CLOSE_BRACE: Byte = '}'.code.toByte()
private val OPEN_BRACKET: Byte = '['.code.toByte()
private val CLOSE_BRACKET: Byte = ']'.code.toByte()
internal val QUOTE: Byte = '"'.code.toByte()
private val BACKSLASH: Byte = '\\'.code.toByte()
internal val COMMA: Byte = ','.code.toByte()
internal val COLON: Byte = ':'.code.toByte()

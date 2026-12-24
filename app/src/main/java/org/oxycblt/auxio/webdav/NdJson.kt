/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NdJson.kt is part of Auxio.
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

/**
 * 逐行 JSON 的读写，只用 JDK。android.util.JsonReader / JsonWriter 在单元测试用的 android.jar 里是桩类， 写入不产生字节、读取永远
 * hasNext=false，这份缓存将无法被任何测试覆盖。
 */
internal object NdJson {

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (element in value) {
            when (element) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\u0008")
                else -> {
                    if (element < ' ') {
                        sb.append("\\u").append(element.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(element)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /**
     * 数值一律以字面量字符串返回，调用方按需 toLong/toInt，避免 Double 与 Long 的精度来回转换。
     *
     * @param skipKey 顶层同名键的值只推进游标、不物化成字符串也不放进结果 Map。冷启动用它跳过 `lyrics`：本机 42.8MB 缓存里 64%
     *   是歌词正文，跳过之后那部分只被扫过、不被解码也不被分配。 歌词在文件里的位置由 [topLevelStringFields] 另走一趟字节游标拿到，两趟都是纯游标、零分配。
     */
    fun parseObject(line: String, skipKey: String? = null): Map<String, Any?> {
        val parser = Parser(line, skipKey)
        val value = parser.readValue()
        if (value !is Map<*, *>) {
            throw IllegalStateException("Expected a JSON object at index 0")
        }
        parser.skipWhitespace()
        if (!parser.atEnd()) {
            throw IllegalStateException("Unexpected trailing content at ${parser.pos}")
        }
        @Suppress("UNCHECKED_CAST")
        return value as Map<String, Any?>
    }

    /** 任意 JSON 值（对象/数组/标量）。DLsite 的 API 与页面里的 JSON-LD 不保证顶层是对象。 */
    fun parse(text: String): Any? = parseWith(text, numbersAsValues = false)

    /**
     * 同一条游标，但数字按数字返回（Long / Double）。读回来准备再写出去的 JSON 必须用这个： [parse]
     * 那套「数字读成字符串」的约定是为了缓存省掉精度转换，落盘文件跟着变就会把 schema、 价格、名册版本从 2 写成 "2"，PC 的离线 job 认的是数字。
     */
    fun parseTyped(text: String): Any? = parseWith(text, numbersAsValues = true)

    private fun parseWith(text: String, numbersAsValues: Boolean): Any? {
        val parser = Parser(text, numbersAsValues = numbersAsValues)
        val value = parser.readValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) {
            throw IllegalStateException("Unexpected trailing content at ${parser.pos}")
        }
        return value
    }

    private class Parser(
        val text: String,
        private val skipKey: String? = null,
        private val numbersAsValues: Boolean = false,
    ) {
        var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        private fun peek(): Char = if (atEnd()) ' ' else text[pos]

        private fun next(): Char =
            if (atEnd()) throw IllegalStateException("Unexpected end of input") else text[pos++]

        private fun expect(expected: Char) {
            if (next() != expected) {
                throw IllegalStateException("Expected '$expected' at ${pos - 1}")
            }
        }

        fun skipWhitespace() {
            while (!atEnd() && text[pos].isWhitespace()) {
                pos++
            }
        }

        fun readValue(): Any? {
            skipWhitespace()
            val c = peek()
            return when {
                c == '{' -> readObject()
                c == '[' -> readArray()
                c == '"' -> readString()
                c == 't' || c == 'f' || c == 'n' -> readLiteral()
                c == '-' || c.isDigit() -> readNumber()
                else -> throw IllegalStateException("Unexpected '$c' at $pos")
            }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return out
            }
            var closed = false
            while (!closed) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                if (key == skipKey) {
                    skipValue()
                } else {
                    out[key] = readValue()
                }
                skipWhitespace()
                val separator = next()
                if (separator == '}') {
                    closed = true
                } else if (separator != ',') {
                    throw IllegalStateException("Expected ',' or '}' at ${pos - 1}")
                }
            }
            return out
        }

        /** 只推进游标：不物化字符串、不建容器，也不留下任何分配。 */
        fun skipValue() {
            skipWhitespace()
            when (peek()) {
                '{',
                '[' -> skipContainer()
                '"' -> skipString()
                else -> skipBare()
            }
        }

        private fun skipContainer() {
            val closers = ArrayList<Char>(4)
            while (!atEnd()) {
                when (val c = text[pos]) {
                    '"' -> skipString()
                    '{' -> {
                        closers.add('}')
                        pos++
                    }
                    '[' -> {
                        closers.add(']')
                        pos++
                    }
                    '}',
                    ']' -> {
                        pos++
                        if (closers.isEmpty() || closers.removeAt(closers.size - 1) != c) {
                            throw IllegalStateException("Unbalanced container at ${pos - 1}")
                        }
                        if (closers.isEmpty()) {
                            return
                        }
                    }
                    else -> pos++
                }
            }
            throw IllegalStateException("Unterminated container")
        }

        private fun skipString() {
            expect('"')
            while (!atEnd()) {
                when (text[pos]) {
                    '"' -> {
                        pos++
                        return
                    }
                    // 转义序列最短两个字符：反斜杠与它后面的那个一并跨过，\" 才不会提前收尾
                    '\\' -> pos += 2
                    else -> pos++
                }
            }
            throw IllegalStateException("Unterminated string at $pos")
        }

        private fun skipBare() {
            val start = pos
            while (!atEnd()) {
                val c = text[pos]
                if (c == ',' || c == '}' || c == ']' || c.isWhitespace()) {
                    break
                }
                pos++
            }
            if (pos == start) {
                throw IllegalStateException("Expected a value at $start")
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return out
            }
            var closed = false
            while (!closed) {
                out.add(readValue())
                skipWhitespace()
                val separator = next()
                if (separator == ']') {
                    closed = true
                } else if (separator != ',') {
                    throw IllegalStateException("Expected ',' or ']' at ${pos - 1}")
                }
            }
            return out
        }

        private fun readString(): String {
            expect('"')
            val start = pos
            val len = text.length
            // 快速路径：99% 的字段不含反斜杠转义，直接扫描收尾引号后零拷贝 substring 返回，不分配 StringBuilder。
            while (pos < len) {
                val c = text[pos]
                if (c == '"') {
                    val result = text.substring(start, pos)
                    pos++
                    return result
                }
                if (c == '\\') {
                    val sb = StringBuilder(pos - start + 32)
                    sb.append(text, start, pos)
                    pos++
                    appendEscaped(sb)
                    while (pos < len) {
                        val nextChar = text[pos++]
                        when (nextChar) {
                            '"' -> return sb.toString()
                            '\\' -> appendEscaped(sb)
                            else -> sb.append(nextChar)
                        }
                    }
                    throw IllegalStateException("Unterminated string at $pos")
                }
                pos++
            }
            throw IllegalStateException("Unterminated string at $pos")
        }

        private fun appendEscaped(sb: StringBuilder) {
            when (val esc = next()) {
                '"' -> sb.append('"')
                '\\' -> sb.append('\\')
                '/' -> sb.append('/')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> {
                    if (pos + 4 > text.length) {
                        throw IllegalStateException("Truncated unicode escape at $pos")
                    }
                    val hex = text.substring(pos, pos + 4)
                    pos += 4
                    val code =
                        hex.toIntOrNull(16)
                            ?: throw IllegalStateException("Invalid unicode escape '\\u$hex'")
                    sb.append(code.toChar())
                }
                else -> throw IllegalStateException("Invalid escape '\\$esc'")
            }
        }

        private fun readNumber(): Any? {
            val start = pos
            if (peek() == '-') {
                pos++
            }
            while (!atEnd()) {
                val c = text[pos]
                if (c.isDigit() || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') {
                    pos++
                } else {
                    break
                }
            }
            if (pos == start) {
                throw IllegalStateException("Expected a number at $start")
            }
            val literal = text.substring(start, pos)
            if (!numbersAsValues) {
                return literal
            }
            return literal.toLongOrNull() ?: literal.toDoubleOrNull() ?: literal
        }

        private fun readLiteral(): Any? =
            when {
                text.startsWith("true", pos) -> {
                    pos += 4
                    true
                }
                text.startsWith("false", pos) -> {
                    pos += 5
                    false
                }
                text.startsWith("null", pos) -> {
                    pos += 4
                    null
                }
                else -> throw IllegalStateException("Unexpected token at $pos")
            }
    }
}

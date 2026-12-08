/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LrcParserTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrcParserTest {
    @Test
    fun parse_standardAndMultiTimestamp() {
        val lrc =
            """
            [ti:Test Title]
            [ar:Test Artist]
            [al:Test Album]
            [00:15.50]Line 2
            [00:05.00]Line 1
            [00:30.00][00:45.500]Chorus line
            """
                .trimIndent()

        val lyric = LrcParser.parse(lrc)
        assertEquals(4, lyric.lines.size)

        // 验证自动升序排序
        assertEquals(5_000L, lyric.lines[0].timeMs)
        assertEquals("Line 1", lyric.lines[0].text)

        assertEquals(15_500L, lyric.lines[1].timeMs)
        assertEquals("Line 2", lyric.lines[1].text)

        assertEquals(30_000L, lyric.lines[2].timeMs)
        assertEquals("Chorus line", lyric.lines[2].text)

        assertEquals(45_500L, lyric.lines[3].timeMs)
        assertEquals("Chorus line", lyric.lines[3].text)
    }

    @Test
    fun parse_withOffset() {
        val lrc =
            """
            [offset:1000]
            [00:02.00]Delayed Line
            """
                .trimIndent()

        val lyric = LrcParser.parse(lrc)
        assertEquals(1, lyric.lines.size)
        assertEquals(3_000L, lyric.lines[0].timeMs)
        assertEquals("Delayed Line", lyric.lines[0].text)
    }

    @Test
    fun findCurrentLine_binarySearch() {
        val lrc =
            """
            [00:05.00]First line
            [00:10.00]Second line
            [00:20.00]Third line
            """
                .trimIndent()

        val lyric = LrcParser.parse(lrc)

        // 在第一行前返回 null
        assertNull(lyric.findCurrentLine(3_000L))

        // 刚好在第一行
        assertEquals("First line", lyric.findCurrentLine(5_000L)?.text)

        // 在第一行和第二行之间
        assertEquals("First line", lyric.findCurrentLine(7_500L)?.text)

        // 刚好在第二行
        assertEquals("Second line", lyric.findCurrentLine(10_000L)?.text)

        // 在第二行和第三行之间
        assertEquals("Second line", lyric.findCurrentLine(18_000L)?.text)

        // 超过最后一行
        assertEquals("Third line", lyric.findCurrentLine(25_000L)?.text)
    }

    @Test
    fun findNextLine_binarySearch() {
        val lrc =
            """
            [00:05.00]First line
            [00:10.00]Second line
            [00:20.00]Third line
            """
                .trimIndent()

        val lyric = LrcParser.parse(lrc)

        // 第一行前没有当前行，下一行为 null
        assertNull(lyric.findNextLine(3_000L))

        // 当前为第一行，下一行为第二行
        assertEquals("Second line", lyric.findNextLine(5_000L)?.text)
        assertEquals("Second line", lyric.findNextLine(8_000L)?.text)

        // 当前为第二行，下一行为第三行
        assertEquals("Third line", lyric.findNextLine(10_000L)?.text)
        assertEquals("Third line", lyric.findNextLine(15_000L)?.text)

        // 当前为第三行（最后一行），下一行为 null
        assertNull(lyric.findNextLine(20_000L))
        assertNull(lyric.findNextLine(25_000L))
    }

    @Test
    fun findCurrentLine_empty() {
        val lyric = LrcParser.parse("")
        assertNull(lyric.findCurrentLine(1000L))
    }
}

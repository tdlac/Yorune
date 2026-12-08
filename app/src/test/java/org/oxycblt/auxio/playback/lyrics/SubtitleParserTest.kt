/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SubtitleParserTest.kt is part of Auxio.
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
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleParserTest {

    @Test
    fun parsesWebVttWithNumberedCues() {
        val vtt =
            """
            WEBVTT

            1
            00:00:02.480 --> 00:00:06.566
            喂，你怎么还醒着？真是的…

            2
            00:00:07.192 --> 00:00:13.316
            快点去睡啦，爸爸明天要早起，没办法叫你起床哦
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(2, lyric.lines.size)
        assertEquals(2480L, lyric.lines[0].timeMs)
        assertEquals("喂，你怎么还醒着？真是的…", lyric.lines[0].text)
        assertEquals(7192L, lyric.lines[1].timeMs)
    }

    @Test
    fun parsesSrtWithCommaMilliseconds() {
        val srt =
            """
            1
            00:00:01,000 --> 00:00:03,500
            第一句

            2
            00:01:02,250 --> 00:01:05,000
            第二句
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(srt)
        assertEquals(2, lyric.lines.size)
        assertEquals(1000L, lyric.lines[0].timeMs)
        assertEquals(62250L, lyric.lines[1].timeMs)
        assertEquals("第二句", lyric.lines[1].text)
    }

    @Test
    fun supportsShortTimestampAndHours() {
        val vtt =
            """
            WEBVTT

            00:02.480 --> 00:06.566
            短格式

            01:02:03.456 --> 01:02:05.000
            长格式
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(2480L, lyric.lines[0].timeMs)
        assertEquals(((1 * 60 + 2) * 60 + 3) * 1000L + 456, lyric.lines[1].timeMs)
    }

    @Test
    fun stripsInlineTagsAndCueSettings() {
        val vtt =
            """
            WEBVTT

            00:00:01.000 --> 00:00:02.000 align:start position:0%
            <c>带标签</c>的<b>台词</b><00:00:01.500>卡拉OK
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(1, lyric.lines.size)
        assertEquals("带标签的台词卡拉OK", lyric.lines[0].text)
    }

    @Test
    fun flattensMultilineCueText() {
        val vtt =
            """
            WEBVTT

            00:00:01.000 --> 00:00:02.000
            第一行
            第二行
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals("第一行第二行", lyric.lines[0].text)
    }

    @Test
    fun skipsHeaderNoteAndStyleBlocks() {
        val vtt =
            """
            WEBVTT
            Kind: captions
            Language: zh

            NOTE 这是注释

            STYLE
            ::cue { color: white }

            00:00:01.000 --> 00:00:02.000
            正文
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(1, lyric.lines.size)
        assertEquals("正文", lyric.lines[0].text)
    }

    @Test
    fun sortsOutOfOrderCuesAndDropsEmptyText() {
        val vtt =
            """
            WEBVTT

            00:00:05.000 --> 00:00:06.000
            后

            00:00:01.000 --> 00:00:02.000
            先

            00:00:09.000 --> 00:00:10.000
            """
                .trimIndent()
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(listOf("先", "后"), lyric.lines.map { it.text })
    }

    @Test
    fun handlesCrlfAndUnicodeLineSeparators() {
        val vtt = "WEBVTT\r\n\r\n00:00:01.000 --> 00:00:02.000\r\n台词\u2028补注\r\n"
        val lyric = SubtitleParser.parse(vtt)
        assertEquals(1, lyric.lines.size)
        assertEquals("台词补注", lyric.lines[0].text)
    }

    @Test
    fun emptyContentGivesEmptyLyric() {
        assertTrue(SubtitleParser.parse("").isEmpty)
        assertTrue(SubtitleParser.parse("WEBVTT\n\n").isEmpty)
    }

    @Test
    fun plainTextWithLrcTimesGoesThroughLrcParser() {
        val lyric = PlainTextLyrics.parse("[00:01.00]你好\n[00:05.00]世界")
        assertEquals(2, lyric.lines.size)
        assertEquals(1000L, lyric.lines[0].timeMs)
    }

    @Test
    fun plainTextWithVttTimesGoesThroughSubtitleParser() {
        val lyric = PlainTextLyrics.parse("00:00:01.000 --> 00:00:02.000\n台词")
        assertEquals(1, lyric.lines.size)
        assertEquals(1000L, lyric.lines[0].timeMs)
    }

    @Test
    fun untimedScriptBecomesStaticLines() {
        val lyric = PlainTextLyrics.parse("场景一\n\n台词甲\n台词乙\n")
        assertEquals(3, lyric.lines.size)
        assertTrue(lyric.lines.all { it.timeMs == 0L })
        assertEquals(listOf("场景一", "台词甲", "台词乙"), lyric.lines.map { it.text })
    }

    @Test
    fun dispatchByExtension() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n台词"
        assertEquals(1, parseLyricBody(vtt, "vtt").lines.size)
        assertEquals(1, parseLyricBody(vtt, "VTT").lines.size)
        assertEquals(1, parseLyricBody("1\n00:00:01,000 --> 00:00:02,000\n台词", "srt").lines.size)
        assertEquals(1, parseLyricBody("[00:01.00]台词", "lrc").lines.size)
        assertTrue(parseLyricBody(vtt, "json").isEmpty)
    }
}

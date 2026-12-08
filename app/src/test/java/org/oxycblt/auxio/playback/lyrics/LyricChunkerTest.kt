/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricChunkerTest.kt is part of Auxio.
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

class LyricChunkerTest {

    @Test
    fun calculateVisualLength_correct() {
        assertEquals(0, LyricChunker.calculateVisualLength(""))
        assertEquals(5, LyricChunker.calculateVisualLength("Hello"))
        assertEquals(8, LyricChunker.calculateVisualLength("你好世界"))
        assertEquals(9, LyricChunker.calculateVisualLength("Hello世界"))
    }

    @Test
    fun getChunkForProgress_shortText_noSplit() {
        val text = "短歌词不会切分"
        assertEquals(text, LyricChunker.getChunkForProgress(text, 0.1f))
        assertEquals(text, LyricChunker.getChunkForProgress(text, 0.9f))

        val englishShort = "Short lyric line"
        assertEquals(englishShort, LyricChunker.getChunkForProgress(englishShort, 0.5f))
    }

    @Test
    fun getChunkForProgress_mediumLongText_splitsIntoTwo() {
        val longText = "原谅我这一生不羁放纵爱自由，也会怕有一天会跌倒"
        // 视觉长度超过 32，会分为两段
        val chunk1 = LyricChunker.getChunkForProgress(longText, 0.2f)
        val chunk2 = LyricChunker.getChunkForProgress(longText, 0.8f)

        // 前半段在逗号处切分
        assertEquals("原谅我这一生不羁放纵爱自由，", chunk1)
        assertEquals("也会怕有一天会跌倒", chunk2)

        assertTrue(LyricChunker.calculateVisualLength(chunk1) <= 32)
        assertTrue(LyricChunker.calculateVisualLength(chunk2) <= 32)
    }

    @Test
    fun getChunkForProgress_veryLongText_splitsIntoThree() {
        val veryLongText = "这是一句非常非常长的歌词用来测试三段切分逻辑，在中间和末尾都有足够多的文字来填满小胶囊展示"
        val chunk1 = LyricChunker.getChunkForProgress(veryLongText, 0.1f)
        val chunk2 = LyricChunker.getChunkForProgress(veryLongText, 0.5f)
        val chunk3 = LyricChunker.getChunkForProgress(veryLongText, 0.85f)

        assertTrue(chunk1.isNotEmpty())
        assertTrue(chunk2.isNotEmpty())
        assertTrue(chunk3.isNotEmpty())
        assertTrue(chunk1 != chunk2)
        assertTrue(chunk2 != chunk3)
    }
}

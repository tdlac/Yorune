/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavStartupDedupTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Test

/** 第 1 条提速全是「同一入参查表即得」，所以钉两件事：查表不能串味，分段解码要和整条解码逐字符一致。 */
class WebDavStartupDedupTest {

    @Test
    fun artistSplitter_interleavedInputsKeepTheirOwnResults() {
        val first = ArtistSplitter.splitAndNormalize("CV: 三楽章、主水Ash")
        val second = ArtistSplitter.splitAndNormalize("三橋渡 & 恋津田連也")
        // 第二次调用必须命中自己那条，不能被第一次的结果污染
        assertEquals(listOf("三楽章", "主水Ash"), first)
        assertEquals(listOf("三橋渡", "恋津田連也"), second)
        assertEquals(first, ArtistSplitter.splitAndNormalize("CV: 三楽章、主水Ash"))
        assertEquals(second, ArtistSplitter.splitAndNormalize("三橋渡 & 恋津田連也"))
    }

    @Test
    fun artistSplitter_stableAcrossALibrarySizedKeySpace() {
        // 全库声优串只有几百种，但扫描路径会喂进任意目录名：填满键空间后老结果不能变
        val sample = "CV: 三楽章、主水Ash"
        val expected = ArtistSplitter.splitAndNormalize(sample)
        for (index in 0 until 3000) {
            ArtistSplitter.splitAndNormalize(" filler $index ")
        }
        assertEquals(expected, ArtistSplitter.splitAndNormalize(sample))
        assertEquals(emptyList<String>(), ArtistSplitter.splitAndNormalize("   "))
        assertEquals(emptyList<String>(), ArtistSplitter.splitAndNormalize(null))
    }

    @Test
    fun genreSplitter_interleavedInputsKeepTheirOwnResults() {
        val a = GenreSplitter.split("耽美; 音声ドラマ、日常")
        val b = GenreSplitter.split("全年龄/男性向け")
        val c = GenreSplitter.split("全年龄／男性向け")
        assertEquals(listOf("耽美", "音声ドラマ", "日常"), a)
        // 半角斜杠是同义词连接符，不是分隔符；全角斜杠本来也不在分隔符里
        assertEquals(listOf("全年龄/男性向け"), b)
        assertEquals(listOf("全年龄／男性向け"), c)
        assertEquals(a, GenreSplitter.split("耽美; 音声ドラマ、日常"))
        assertEquals(b, GenreSplitter.split("全年龄/男性向け"))
        assertEquals(c, GenreSplitter.split("全年龄／男性向け"))
        assertEquals(emptyList<String>(), GenreSplitter.split(""))
    }

    @Test
    fun extractPathFromUrl_segmentedDecodeMatchesWholePathDecode() {
        val urls =
            listOf(
                // 普通的多级目录，段里全是百分号编码的中文
                "http://host:5244/dav/voice/%5BRJ01146981%5D%20%E6%80%A7%E6%AC%B2/01.flac",
                // 段内出现编码过的斜杠：分段点仍是最后一个字面 '/'，不能切错
                "http://host:5244/dav/voice/pack/a%2Fb.flac",
                // 加号：URLDecoder 按空格解，分段与整条都要变成同一个结果
                "http://host:5244/dav/voice/dir/a+b.flac",
                // 目录里带空格与中文
                "http://host:5244/dav/移动/同步盘/[Unknown][RJ1] 专辑 名/05 Casttalk.flac",
                // 主机名后面直接就是文件，没有目录
                "http://host:5244/01.flac",
                // 完全没有路径分隔符
                "plain.flac",
            )
        for (url in urls) {
            val pathOnly =
                if (url.contains("://")) url.substringAfter("://").substringAfter('/', "") else url
            val expected =
                runCatching { java.net.URLDecoder.decode(pathOnly, "UTF-8") }.getOrDefault(url)
            assertEquals(url, expected, WebDavFileInfo.extractPathFromUrl(url))
        }
    }

    @Test
    fun extractPathFromUrl_malformedEscapeStillFallsBackToUrl() {
        // 残缺的 %XX：整条解码会抛，分段解码也要抛在同一处，最终都退回原网址
        val badFile = "http://host:5244/dav/voice/dir/abc%.flac"
        assertEquals(badFile, WebDavFileInfo.extractPathFromUrl(badFile))
        val badDir = "http://host:5244/dav/voice/di%r/abc.flac"
        assertEquals(badDir, WebDavFileInfo.extractPathFromUrl(badDir))
    }

    @Test
    fun extractPathFromUrl_sameDirDifferentFileStillDecodesEachFileName() {
        val base = "http://host:5244/dav/%5BRJ1%5D%20%E4%B8%AD%E6%96%87"
        // pathOnly 是从主机名之后开始的，不带开头的 '/'
        assertEquals("dav/[RJ1] 中文/01.flac", WebDavFileInfo.extractPathFromUrl("$base/01.flac"))
        assertEquals(
            "dav/[RJ1] 中文/02 03.flac",
            WebDavFileInfo.extractPathFromUrl("$base/02+03.flac"),
        )
    }
}

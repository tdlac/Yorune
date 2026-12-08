/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricUrlTest.kt is part of Auxio.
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

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricUrlTest {

    @Test
    fun compoundSuffixCandidatesComeFirst() {
        val candidates = deriveLyricCandidates("https://dav.example.com/dir/Track1.wav")
        assertEquals(
            listOf(
                "Track1.wav.lrc",
                "Track1.wav.vtt",
                "Track1.wav.srt",
                "Track1.wav.txt",
                "Track1.lrc",
                "Track1.vtt",
                "Track1.srt",
                "Track1.txt",
            ),
            candidates.map { it.first.toHttpUrl().pathSegments.last() },
        )
        assertEquals(
            listOf("lrc", "vtt", "srt", "txt", "lrc", "vtt", "srt", "txt"),
            candidates.map { it.second },
        )
    }

    @Test
    fun replacesLastSegmentExtensionOnly() {
        val first = deriveLyricCandidates("https://dav.example.com/a.b.c/song.mp3").first().first
        assertEquals("https://dav.example.com/a.b.c/song.mp3.lrc", first)
    }

    @Test
    fun keepsPercentEncodedPathAndQuery() {
        val candidates =
            deriveLyricCandidates("https://dav.example.com/webdav/100%25%20mix.flac?sign=abc123")
        assertEquals(8, candidates.size)
        for ((url, _) in candidates) {
            val httpUrl = url.toHttpUrl()
            assertEquals("abc123", httpUrl.queryParameter("sign"))
            assertEquals(listOf("webdav"), httpUrl.pathSegments.dropLast(1))
        }
        assertEquals(
            "100%25%20mix.flac.vtt",
            candidates[1].first.toHttpUrl().encodedPathSegments.last(),
        )
        assertEquals("100%25%20mix.vtt", candidates[5].first.toHttpUrl().encodedPathSegments.last())
    }

    @Test
    fun keepsNonAsciiSegments() {
        val candidates =
            deriveLyricCandidates("https://dav.example.com/同人音声/[RJ123456] 作品/01.曲名.wav")
        val stemLrc = candidates.first { it.first.toHttpUrl().pathSegments.last() == "01.曲名.lrc" }
        assertEquals(
            listOf("同人音声", "[RJ123456] 作品", "01.曲名.lrc"),
            stemLrc.first.toHttpUrl().pathSegments,
        )
        val compoundVtt = candidates.first { it.second == "vtt" }
        assertEquals("01.曲名.wav.vtt", compoundVtt.first.toHttpUrl().pathSegments.last())
    }

    @Test
    fun appendsExtensionWhenAbsent() {
        val candidates = deriveLyricCandidates("https://dav.example.com/dir/song")
        assertEquals(4, candidates.size)
        assertEquals("https://dav.example.com/dir/song.lrc", candidates.first().first)
    }

    @Test
    fun fallsBackToStringCutForNonHttpUrl() {
        val candidates = deriveLyricCandidates("file:///sdcard/Music/song.mp3")
        assertEquals("file:///sdcard/Music/song.mp3.lrc", candidates.first().first)
        assertEquals("file:///sdcard/Music/song.lrc", candidates[4].first)
    }

    @Test
    fun localCandidateNamesMatchNetworkOrder() {
        assertEquals(
            listOf(
                "Track1.wav.lrc",
                "Track1.wav.vtt",
                "Track1.wav.srt",
                "Track1.wav.txt",
                "Track1.lrc",
                "Track1.vtt",
                "Track1.srt",
                "Track1.txt",
            ),
            lyricCandidateNames("Track1.wav").map { it.first },
        )
        assertEquals(4, lyricCandidateNames("song").size)
    }
}

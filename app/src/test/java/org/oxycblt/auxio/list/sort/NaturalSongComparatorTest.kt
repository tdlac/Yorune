/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NaturalSongComparatorTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.list.sort

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.auxio.webdav.WebDavDiscOverrideManager
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class NaturalSongComparatorTest {

    private fun mockSong(title: String, track: Int? = null, fileName: String = title): Song {
        val song = mockk<Song>(relaxed = true)
        val name = mockk<Name.Known>(relaxed = true)
        every { name.raw } returns title
        val mockUri = mockk<Uri>(relaxed = true)
        every { mockUri.toString() } returns "https://example.com/$fileName"

        every { song.name } returns name
        every { song.track } returns track
        every { song.uri } returns mockUri
        return song
    }

    @Test
    fun extractsNaturalNumberFromFilenameOrTitle() {
        val s1 = mockSong("オープニング", track = null, fileName = "01_オープニング.mp3")
        val s2 = mockSong("02 会話", track = 1, fileName = "02 会話.mp3") // track 默认为 1
        val s5 = mockSong("特典05", track = null, fileName = "05_特典.mp3")
        val s3 = mockSong("Tr.3 本編", track = null, fileName = "Tr.3 本編.mp3")

        assertEquals(1, NaturalSongComparator.extractNaturalTrackIndex(s1))
        assertEquals(2, NaturalSongComparator.extractNaturalTrackIndex(s2))
        assertEquals(5, NaturalSongComparator.extractNaturalTrackIndex(s5))
        assertEquals(3, NaturalSongComparator.extractNaturalTrackIndex(s3))

        // 验证乱序列表排序后的顺序：01, 02, 03, 05，彻底根除 05 跑到 01 上面
        val unordered = listOf(s5, s2, s1, s3)
        val sorted = unordered.sortedWith(NaturalSongComparator.COMPARATOR)
        assertEquals(listOf(s1, s2, s3, s5), sorted)
    }

    @Test
    fun manualOverrideWinsOverEmbeddedAndFilename() {
        // 用户在单曲弹窗里改过的音轨号是最高优先级，必须压过内嵌 track 与文件名前缀，
        // 否则专辑显示号、排序、播放队列三处会各算各的。
        mockkObject(WebDavDiscOverrideManager)
        try {
            every {
                WebDavDiscOverrideManager.getTrackOverride(any(), any(), any())
            } returns 8
            val s = mockSong("09 曲", track = 2, fileName = "09_曲.mp3")
            assertEquals(8, NaturalSongComparator.extractNaturalTrackIndex(s))
        } finally {
            unmockkObject(WebDavDiscOverrideManager)
        }
    }

    @Test
    fun preservesExplicitValidTrackNumbers() {
        val s1 = mockSong("Song A", track = 2)
        val s2 = mockSong("Song B", track = 3)
        val s3 = mockSong("Song C", track = 4)

        assertEquals(2, NaturalSongComparator.extractNaturalTrackIndex(s1))
        assertEquals(3, NaturalSongComparator.extractNaturalTrackIndex(s2))
        assertEquals(4, NaturalSongComparator.extractNaturalTrackIndex(s3))
    }

    @Test
    fun sortsShikiKoiTracksAccurately() {
        val s2 =
            mockSong(
                "2_ShikiKoi_Fuyu_Track2",
                track = null,
                fileName = "2_ShikiKoi_Fuyu_Track2.flac",
            )
        val s1 =
            mockSong(
                "1_ShikiKoi_Fuyu_Track1",
                track = null,
                fileName = "1_ShikiKoi_Fuyu_Track1.flac",
            )
        val s3 =
            mockSong(
                "3_ShikiKoi_Fuyu_Track3",
                track = null,
                fileName = "3_ShikiKoi_Fuyu_Track3.flac",
            )

        assertEquals(1, NaturalSongComparator.extractNaturalTrackIndex(s1))
        assertEquals(2, NaturalSongComparator.extractNaturalTrackIndex(s2))
        assertEquals(3, NaturalSongComparator.extractNaturalTrackIndex(s3))

        val list = listOf(s2, s1, s3)
        val sorted = list.sortedWith(NaturalSongComparator.COMPARATOR)
        assertEquals(
            "1_ShikiKoi_Fuyu_Track1.flac",
            sorted[0].uri.toString().substringAfterLast('/'),
        )
        assertEquals(
            "2_ShikiKoi_Fuyu_Track2.flac",
            sorted[1].uri.toString().substringAfterLast('/'),
        )
        assertEquals(
            "3_ShikiKoi_Fuyu_Track3.flac",
            sorted[2].uri.toString().substringAfterLast('/'),
        )
    }

    @Test
    fun parenAfterTrackNumberStillSortsInOrder() {
        // 真机 RJ01742637：Track3(R18)/Track5(R18) 括号紧跟数字，旧尾部界定符漏判成 9999，
        // 排到 1,2,4,6 之后变成 124635。修复后必须回到 1,2,3,4,5,6。
        val t1 = mockSong("Track1", track = null, fileName = "Track1.wav")
        val t2 = mockSong("Track2", track = null, fileName = "Track2.wav")
        val t3 = mockSong("Track3(R18)", track = null, fileName = "Track3(R18).wav")
        val t4 = mockSong("Track4", track = null, fileName = "Track4.wav")
        val t5 = mockSong("Track5(R18)", track = null, fileName = "Track5(R18).wav")
        val t6 = mockSong("Track6", track = null, fileName = "Track6.wav")

        assertEquals(3, NaturalSongComparator.extractNaturalTrackIndex(t3))
        assertEquals(5, NaturalSongComparator.extractNaturalTrackIndex(t5))

        val shuffled = listOf(t5, t3, t1, t6, t4, t2)
        val sorted = shuffled.sortedWith(NaturalSongComparator.COMPARATOR)
        assertEquals(listOf(t1, t2, t3, t4, t5, t6), sorted)
    }
}

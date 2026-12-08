/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ParentSortTest.kt is part of Auxio.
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

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Name

/**
 * 段落（艺术家/流派/播放列表）自己不带发行日和入库日，[Sort.Mode.ByDate] 与 [Sort.Mode.ByDateAdded]
 * 是从名下专辑聚合出来的。这里锁住聚合口径：取最早的那天、按专辑去重、空集合不炸。
 */
class ParentSortTest {
    /** 名字一律判等：这一组测试只关心日期聚合，姓名只是实现里的稳定次级排序键。 */
    private fun knownName(text: String) =
        mockk<Name.Known> {
            every { raw } returns text
            every { compareTo(any()) } returns 0
        }

    /** 没有参数的专辑就是「没有发行日」的那一个。 */
    private fun album(vararg days: String) =
        mockk<Album> {
            every { uid } returns mockk<Music.UID>()
            every { dates } returns
                if (days.isEmpty()) {
                    null
                } else {
                    mockk { every { min } returns days.minOf { Date.from(it)!! } }
                }
        }

    private fun song(which: Album, added: Long) =
        mockk<Song> {
            every { album } returns which
            every { addedMs } returns added
        }

    private fun artist(text: String, tracks: List<Song>) =
        mockk<Artist> {
            every { name } returns knownName(text)
            every { songs } returns tracks
        }

    private fun genre(text: String, tracks: List<Song>) =
        mockk<Genre> {
            every { name } returns knownName(text)
            every { songs } returns tracks
        }

    private fun playlist(text: String, tracks: List<Song>) =
        mockk<Playlist> {
            every { name } returns knownName(text)
            every { songs } returns tracks
        }

    private fun sortedArtists(mode: Sort.Mode, direction: Sort.Direction, artists: List<Artist>) =
        Sort(mode, direction).artists(artists).map { (it.name as Name.Known).raw }

    @Test
    fun `日期按名下专辑最早的那天排`() {
        val early = artist("早", listOf(song(album("2019-03-05"), 1_000L)))
        val late = artist("晚", listOf(song(album("2024-01-02"), 2_000L)))
        val middle = artist("中", listOf(song(album("2021-11-30"), 3_000L)))

        assertEquals(
            listOf("早", "中", "晚"),
            sortedArtists(Sort.Mode.ByDate, Sort.Direction.ASCENDING, listOf(late, early, middle)),
        )
        assertEquals(
            listOf("晚", "中", "早"),
            sortedArtists(Sort.Mode.ByDate, Sort.Direction.DESCENDING, listOf(early, middle, late)),
        )
    }

    @Test
    fun `同一张专辑的多首要算成一天，不重复参与比较`() {
        val shared = album("2020-06-01")
        val twoSongs = artist("同人", listOf(song(shared, 1L), song(shared, 1L)))
        val older = artist("别的", listOf(song(album("2018-01-01"), 1L)))

        assertEquals(
            listOf("别的", "同人"),
            sortedArtists(Sort.Mode.ByDate, Sort.Direction.ASCENDING, listOf(twoSongs, older)),
        )
    }

    @Test
    fun `没有日期的段落排在有日期的前面`() {
        val dated = artist("有", listOf(song(album("2022-02-02"), 1L)))
        val undated = artist("无", emptyList())

        // compareValues 把 null 当作最小，所以缺日期的落到了升序开头。
        assertEquals(
            listOf("无", "有"),
            sortedArtists(Sort.Mode.ByDate, Sort.Direction.ASCENDING, listOf(dated, undated)),
        )
    }

    @Test
    fun `添加日期取名下曲目最早入库的那条`() {
        val newest = artist("最新入库", listOf(song(album(), 3_000L), song(album(), 5_000L)))
        val oldest = artist("最早入库", listOf(song(album(), 1_000L)))
        val middle = artist("中间", listOf(song(album(), 2_000L)))

        assertEquals(
            listOf("最早入库", "中间", "最新入库"),
            sortedArtists(
                Sort.Mode.ByDateAdded,
                Sort.Direction.ASCENDING,
                listOf(newest, oldest, middle),
            ),
        )
        assertEquals(
            listOf("最新入库", "中间", "最早入库"),
            sortedArtists(
                Sort.Mode.ByDateAdded,
                Sort.Direction.DESCENDING,
                listOf(oldest, middle, newest),
            ),
        )
    }

    @Test
    fun `空的播放列表排添加日期不抛异常`() {
        val empty = playlist("空歌单", emptyList())
        val filled = playlist("另一个", listOf(song(album(), 9L)))

        val sorted =
            Sort(Sort.Mode.ByDateAdded, Sort.Direction.ASCENDING).playlists(listOf(filled, empty))
        // 空列表的入库日按 0 计（库里从没出现过这条），所以它排在最前。
        assertEquals(listOf("空歌单", "另一个"), sorted.map { it.name.raw })
    }

    @Test
    fun `流派同样按聚合日期排`() {
        val early = genre("旧流派", listOf(song(album("2017-05-05"), 1L)))
        val late = genre("新流派", listOf(song(album("2023-09-09"), 1L)))

        val sorted = Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING).genres(listOf(early, late))
        assertEquals(listOf("新流派", "旧流派"), sorted.map { (it.name as Name.Known).raw })
    }

    @Test
    fun `段落行回显的就是排序用的那个日期`() {
        val early = artist("早", listOf(song(album("2019-03-05"), 1_000L)))
        val context = mockk<android.content.Context>()

        assertEquals(
            "社团 · 2019/03/05",
            SortBasis.artistLine(context, early, Sort.Mode.ByDate, "社团"),
        )
        assertEquals(
            "社团 · 1970/01/01",
            SortBasis.artistLine(context, early, Sort.Mode.ByDateAdded, "社团"),
        )
        // 没有曲目的段落没有入库日，不能把 1970 年写到行上去。
        val empty = artist("空", emptyList())
        assertEquals("社团", SortBasis.artistLine(context, empty, Sort.Mode.ByDateAdded, "社团"))
    }

    @Test
    fun `四套词表各自固定，不在各页分别拼装`() {
        assertEquals(
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByAlbumCount,
                Sort.Mode.ByDateAdded,
            ),
            Sort.Mode.GROUP_MODES,
        )
        assertEquals(
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByArtist,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByDateAdded,
            ),
            Sort.Mode.ALBUM_MODES,
        )
        assertEquals(
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.ByArtist,
                Sort.Mode.ByAlbum,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByDateAdded,
            ),
            Sort.Mode.SONG_MODES,
        )
        // 社团/CV 页在分组网格那套之上多了金额与作品部数，但绝不能并入 GROUP_MODES：
        // 流派与播放列表也用它，而这两个只实现了 sortArtists。
        assertEquals(
            listOf(
                Sort.Mode.ByName,
                Sort.Mode.BySpend,
                Sort.Mode.ByWorkCount,
                Sort.Mode.ByDate,
                Sort.Mode.ByDuration,
                Sort.Mode.ByCount,
                Sort.Mode.ByAlbumCount,
                Sort.Mode.ByDateAdded,
            ),
            Sort.Mode.CIRCLE_MODES,
        )
    }

    @Test
    fun `词表里的每一项对对应类型都真的可排`() {
        // Mode 的默认实现对不支持的类型抛 NotImplementedError，词表一旦放进这种项，
        // 用户在页面上选了它就是崩溃。空列表不会触发比较，所以每项给两条。
        val albums = List(2) { mockk<Album>(relaxed = true) }
        val artists = List(2) { mockk<Artist>(relaxed = true) }
        val genres = List(2) { mockk<Genre>(relaxed = true) }
        val playlists = List(2) { mockk<Playlist>(relaxed = true) }
        val songs = List(2) { mockk<Song>(relaxed = true) }

        for (direction in Sort.Direction.entries) {
            for (mode in Sort.Mode.ALBUM_MODES) {
                Sort(mode, direction).albums(albums)
            }
            for (mode in Sort.Mode.GROUP_MODES) {
                Sort(mode, direction).artists(artists)
                Sort(mode, direction).genres(genres)
                Sort(mode, direction).playlists(playlists)
            }
            for (mode in Sort.Mode.CIRCLE_MODES) {
                Sort(mode, direction).artists(artists)
            }
            for (mode in Sort.Mode.SONG_MODES) {
                Sort(mode, direction).songs(songs)
            }
        }
    }
}

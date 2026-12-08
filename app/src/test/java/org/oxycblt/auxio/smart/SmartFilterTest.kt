/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilterTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartFilterTest {
    private val now = 1_800_000_000_000L
    private val day = 24 * 60 * 60 * 1000L
    private val minute = 60_000L

    private fun subject(
        uid: String = "s1",
        song: String = "Track",
        album: String = "Album",
        artists: List<String> = listOf("Artist"),
        circle: String? = null,
        cvs: List<String> = emptyList(),
        series: String? = null,
        durationMs: Long = 3 * minute,
        addedMs: Long = now,
        rating: Float = 0f,
        playCount: Int = 0,
        lastPlayedMs: Long = 0L,
        downloaded: Boolean = false,
        onSale: Boolean = false,
    ) =
        SmartFilterSubject(
            songUid = uid,
            songName = song,
            albumName = album,
            artistNames = artists,
            circle = circle,
            cvs = cvs,
            series = series,
            durationMs = durationMs,
            addedMs = addedMs,
            rating = rating,
            playCount = playCount,
            lastPlayedMs = lastPlayedMs,
            downloaded = downloaded,
            onSale = onSale,
        )

    @Test
    fun `an empty rule matches everything`() {
        assertTrue(SmartFilter().isEmpty)
        assertTrue(SmartFilterEngine.matches(SmartFilter(), subject(), now))
    }

    @Test
    fun `a rule with any condition is not empty`() {
        assertFalse(SmartFilter(query = "x").isEmpty)
        assertFalse(SmartFilter(downloadedOnly = true).isEmpty)
        assertFalse(SmartFilter(minMinutes = 1).isEmpty)
        // Order alone is not a condition: it still matches the whole library.
        assertTrue(SmartFilter(sort = SmartSort.NAME).isEmpty)
    }

    @Test
    fun `rating is a minimum, not an exact match`() {
        val rule = SmartFilter(rating = SmartRating.FOUR)
        assertTrue(SmartFilterEngine.matches(rule, subject(rating = 4f), now))
        assertTrue(SmartFilterEngine.matches(rule, subject(rating = 5f), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(rating = 3.5f), now))
    }

    @Test
    fun `five stars starts at four and a half`() {
        val rule = SmartFilter(rating = SmartRating.FIVE)
        assertTrue(SmartFilterEngine.matches(rule, subject(rating = 4.5f), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(rating = 4f), now))
    }

    @Test
    fun `listened splits on lifetime play count`() {
        val unplayed = SmartFilter(listened = SmartListened.UNPLAYED)
        val played = SmartFilter(listened = SmartListened.PLAYED)
        assertTrue(SmartFilterEngine.matches(unplayed, subject(playCount = 0), now))
        assertFalse(SmartFilterEngine.matches(unplayed, subject(playCount = 1), now))
        assertTrue(SmartFilterEngine.matches(played, subject(playCount = 1), now))
        assertFalse(SmartFilterEngine.matches(played, subject(playCount = 0), now))
    }

    @Test
    fun `recent means played within thirty days`() {
        val recent = SmartFilter(listened = SmartListened.RECENT)
        assertTrue(
            SmartFilterEngine.matches(recent, subject(playCount = 1, lastPlayedMs = now - day), now)
        )
        assertFalse(
            SmartFilterEngine.matches(
                recent,
                subject(playCount = 1, lastPlayedMs = now - 31 * day),
                now,
            )
        )
        assertFalse(
            SmartFilterEngine.matches(recent, subject(playCount = 0, lastPlayedMs = 0), now)
        )
    }

    @Test
    fun `added window is measured from now`() {
        val week = SmartFilter(addedWindow = SmartAddedWindow.WEEK)
        assertTrue(SmartFilterEngine.matches(week, subject(addedMs = now - 6 * day), now))
        assertFalse(SmartFilterEngine.matches(week, subject(addedMs = now - 8 * day), now))
    }

    @Test
    fun `downloaded and on sale are plain flags`() {
        val rule = SmartFilter(downloadedOnly = true, onSaleOnly = true)
        assertTrue(SmartFilterEngine.matches(rule, subject(downloaded = true, onSale = true), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(downloaded = true), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(onSale = true), now))
    }

    @Test
    fun `circle, cv and series match case insensitive substrings`() {
        val s = subject(circle = "Black Lilith", cvs = listOf("三橋渡", "葵"), series = "催眠シリーズ")
        assertTrue(SmartFilterEngine.matches(SmartFilter(circle = "lilith"), s, now))
        assertFalse(SmartFilterEngine.matches(SmartFilter(circle = "lilith"), subject(), now))
        assertTrue(SmartFilterEngine.matches(SmartFilter(cv = "三橋"), s, now))
        assertTrue(SmartFilterEngine.matches(SmartFilter(cv = "三桥"), s, now))
        assertFalse(SmartFilterEngine.matches(SmartFilter(cv = "三橋"), subject(), now))
        assertTrue(SmartFilterEngine.matches(SmartFilter(series = "シリーズ"), s, now))
        assertFalse(SmartFilterEngine.matches(SmartFilter(series = "シリーズ"), subject(), now))
    }

    @Test
    fun `single character cv requires exact match and does not swallow longer names`() {
        assertTrue(SmartFilterEngine.matches(SmartFilter(cv = "蓮"), subject(cvs = listOf("蓮")), now))
        assertFalse(
            SmartFilterEngine.matches(SmartFilter(cv = "蓮"), subject(cvs = listOf("不知火蓮")), now)
        )
        assertFalse(
            SmartFilterEngine.matches(SmartFilter(cv = "蓮"), subject(cvs = listOf("恋津田蓮也")), now)
        )
    }

    @Test
    fun `a combined cv rule requires every name it holds`() {
        // 拆分前保存的规则可能还是「三橋渡／葵」；拆分后的专辑记着两个人，旧规则仍要命中。
        val s = subject(cvs = listOf("三橋渡", "葵"))
        assertTrue(SmartFilterEngine.matches(SmartFilter(cv = "三橋渡／葵"), s, now))
        assertTrue(SmartFilterEngine.matches(SmartFilter(cv = "三橋渡 / 葵"), s, now))
        assertFalse(
            SmartFilterEngine.matches(SmartFilter(cv = "三橋渡／葵"), subject(cvs = listOf("三橋渡")), now)
        )
    }

    @Test
    fun `duration limits count whole minutes`() {
        val rule = SmartFilter(minMinutes = 2, maxMinutes = 4)
        assertTrue(SmartFilterEngine.matches(rule, subject(durationMs = 3 * minute), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(durationMs = 1 * minute), now))
        assertFalse(SmartFilterEngine.matches(rule, subject(durationMs = 5 * minute), now))
    }

    @Test
    fun `every query token must appear somewhere in the subject`() {
        val s =
            subject(
                song = "雨の日",
                album = "催眠音声",
                artists = listOf("三橋渡"),
                circle = "Black Lilith",
                cvs = listOf("葵"),
                series = "シリーズ",
            )
        assertTrue(SmartFilterEngine.matches(SmartFilter(query = "催眠 三橋"), s, now))
        assertTrue(SmartFilterEngine.matches(SmartFilter(query = "lilith 葵"), s, now))
        assertFalse(SmartFilterEngine.matches(SmartFilter(query = "催眠 存在しない"), s, now))
    }

    @Test
    fun `apply keeps only matches and sorts by the requested order`() {
        val a = subject(uid = "a", song = "Alpha", addedMs = now - day, rating = 3f, playCount = 9)
        val b = subject(uid = "b", song = "Beta", addedMs = now, rating = 5f, playCount = 1)
        val c =
            subject(uid = "c", song = "Gamma", addedMs = now - 2 * day, rating = 4f, playCount = 5)
        val all = listOf(a, b, c)

        assertEquals(
            listOf("b", "a", "c"),
            SmartFilterEngine.apply(SmartFilter(sort = SmartSort.ADDED_DESC), all, now).map {
                it.songUid
            },
        )
        assertEquals(
            listOf("b", "c", "a"),
            SmartFilterEngine.apply(SmartFilter(sort = SmartSort.RATING_DESC), all, now).map {
                it.songUid
            },
        )
        assertEquals(
            listOf("a", "c", "b"),
            SmartFilterEngine.apply(SmartFilter(sort = SmartSort.PLAYS_DESC), all, now).map {
                it.songUid
            },
        )
        assertEquals(
            listOf("a", "b", "c"),
            SmartFilterEngine.apply(SmartFilter(sort = SmartSort.NAME), all, now).map { it.songUid },
        )
    }

    @Test
    fun `apply does not modify the input list`() {
        val a = subject(uid = "a", rating = 1f)
        val b = subject(uid = "b", rating = 5f)
        val input = mutableListOf(a, b)
        SmartFilterEngine.apply(SmartFilter(rating = SmartRating.FIVE), input, now)
        assertEquals(listOf(a, b), input)
    }

    @Test
    fun `sort by album groups tracks of one work together`() {
        val x = subject(uid = "x", album = "B Works", song = "A")
        val y = subject(uid = "y", album = "A Works", song = "Z")
        val z = subject(uid = "z", album = "B Works", song = "B")
        assertEquals(
            listOf("y", "x", "z"),
            SmartFilterEngine.apply(SmartFilter(sort = SmartSort.ALBUM), listOf(x, y, z), now).map {
                it.songUid
            },
        )
    }

    @Test
    fun `saved rules survive an encode decode round trip`() {
        val saved =
            listOf(
                SavedSmartFilter(
                    id = "id-1",
                    filter =
                        SmartFilter(
                            name = "催眠 高分",
                            query = "\"雨\"\n\t第二行",
                            rating = SmartRating.FOUR,
                            listened = SmartListened.RECENT,
                            addedWindow = SmartAddedWindow.MONTH,
                            downloadedOnly = true,
                            onSaleOnly = true,
                            circle = "Black Lilith",
                            cv = "三橋渡",
                            series = "シリーズ",
                            minMinutes = 5,
                            maxMinutes = 90,
                            sort = SmartSort.PLAYS_DESC,
                        ),
                    updatedMs = 1_700_000_000_123L,
                ),
                SavedSmartFilter(
                    id = "id-2",
                    filter = SmartFilter(name = "Unplayed", listened = SmartListened.UNPLAYED),
                    updatedMs = 1_700_000_000_456L,
                ),
            )

        val decoded = decodeSmartFilters(encodeSmartFilters(saved))
        assertEquals(saved.sortedBy { it.filter.name }, decoded)
    }

    @Test
    fun `a damaged line is skipped instead of losing every rule`() {
        val body =
            encodeSmartFilters(listOf(SavedSmartFilter("keep", SmartFilter(name = "Keep"), 1L))) +
                "{not json}\n" +
                "{\"t\":\"f\",\"i\":\"\",\"n\":\"blank id\"}\n"
        val decoded = decodeSmartFilters(body)
        assertEquals(1, decoded.size)
        assertEquals("keep", decoded[0].id)
    }

    @Test
    fun `unknown enum ids fall back instead of failing a rule`() {
        val body =
            "{\"t\":\"f\",\"i\":\"x\",\"r\":\"nope\",\"l\":\"nope\",\"w\":\"nope\",\"z\":\"nope\"}\n"
        val decoded = decodeSmartFilters(body).single()
        assertEquals(SmartRating.ANY, decoded.filter.rating)
        assertEquals(SmartListened.ANY, decoded.filter.listened)
        assertEquals(SmartAddedWindow.ANY, decoded.filter.addedWindow)
        assertEquals(SmartSort.ADDED_DESC, decoded.filter.sort)
    }
}

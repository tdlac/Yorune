/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListenStatsSnapshotTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.stats

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenStatsSnapshotTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.parse("2026-11-03")

    private val albumA = TrackFact("A 曲", "alb-a", "专辑 A", "社团 A", listOf("CV 甲"), 600, 3)
    private val albumB = TrackFact("B 曲", "alb-b", "专辑 B", "社团 A", listOf("CV 甲", "CV 乙"), 900, 1)

    @Test
    fun `a range with no time shard reports no seconds rather than an estimate`() {
        val empty =
            snapshot(
                events = listOf(dayEvents("2026-11-01", "a" to ListenSources.LOCAL)),
                seconds = emptyList(),
            )
        assertNull(empty.listenSeconds)

        val filled =
            snapshot(
                events = listOf(dayEvents("2026-11-01", "a" to ListenSources.LOCAL)),
                seconds = listOf(daySeconds("2026-11-01", "a" to ListenSources.LOCAL to 120)),
            )
        assertEquals(120, filled.listenSeconds)
    }

    @Test
    fun `seconds and plays split by source and never merge into one number`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents(
                            "2026-11-01",
                            "a" to ListenSources.LOCAL,
                            "b" to ListenSources.WEBDAV,
                            "b" to ListenSources.WEBDAV,
                        )
                    ),
                seconds =
                    listOf(
                        daySeconds(
                            "2026-11-01",
                            "a" to ListenSources.LOCAL to 300,
                            "b" to ListenSources.WEBDAV to 45,
                        )
                    ),
            )
        assertEquals(300, result.localSeconds)
        assertEquals(45, result.webdavSeconds)
        assertEquals(1, result.localPlays)
        assertEquals(2, result.webdavPlays)
        assertEquals(345, result.listenSeconds)
        assertEquals(3, result.totalListens)
    }

    @Test
    fun `a streak survives a today that has not been listened to yet`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-10-31", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-02", "a" to ListenSources.LOCAL),
                    ),
                range = ListenRange.Month,
            )
        assertEquals(3, result.currentStreak)
        assertEquals(3, result.activeDays)
    }

    @Test
    fun `a gap breaks the longest streak but not the current one`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-10-29", "a" to ListenSources.LOCAL),
                        dayEvents("2026-10-30", "a" to ListenSources.LOCAL),
                        dayEvents("2026-10-31", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-02", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-03", "a" to ListenSources.LOCAL),
                    ),
                range = ListenRange.Month,
            )
        assertEquals(2, result.currentStreak)
        assertEquals(3, result.longestStreak)
    }

    @Test
    fun `a streak cannot reach back past the range window`() {
        val eightDays =
            (0..7).map { offset ->
                dayEvents(today.minusDays(offset.toLong()).toString(), "a" to ListenSources.LOCAL)
            }
        assertEquals(8, snapshot(events = eightDays, range = ListenRange.Month).currentStreak)
        assertEquals(7, snapshot(events = eightDays, range = ListenRange.Week).currentStreak)
    }

    @Test
    fun `rankings order by seconds and keep plays as the side note`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL),
                        dayEvents(
                            "2026-11-02",
                            "b" to ListenSources.LOCAL,
                            "b" to ListenSources.LOCAL,
                            "b" to ListenSources.LOCAL,
                        ),
                    ),
                seconds =
                    listOf(
                        daySeconds("2026-11-01", "a" to ListenSources.LOCAL to 500),
                        daySeconds("2026-11-02", "b" to ListenSources.LOCAL to 30),
                    ),
            )
        assertEquals(listOf("A 曲", "B 曲"), result.topTracks.map { it.title })
        assertEquals(listOf(1, 3), result.topTracks.map { it.plays })
        // One long listen on album A still outranks three skips of B for the album board too.
        assertEquals(listOf("专辑 A", "专辑 B"), result.topAlbums.map { it.label })
    }

    @Test
    fun `a track the library dropped still counts toward the totals`() {
        val result =
            snapshot(
                events = listOf(dayEvents("2026-11-01", "gone" to ListenSources.LOCAL)),
                seconds = listOf(daySeconds("2026-11-01", "gone" to ListenSources.LOCAL to 600)),
            )
        assertEquals(600, result.listenSeconds)
        assertEquals(1, result.totalListens)
        assertEquals(0, result.tracksHeard)
        assertTrue(result.topTracks.isEmpty())
        assertTrue(result.topAlbums.isEmpty())
    }

    @Test
    fun `coverage counts distinct heard tracks and keeps the album size for the gate`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-02", "a2" to ListenSources.LOCAL),
                    ),
                seconds =
                    listOf(
                        daySeconds("2026-11-01", "a" to ListenSources.LOCAL to 100),
                        daySeconds("2026-11-02", "a2" to ListenSources.LOCAL to 100),
                        // A second listen of the same track must not inflate k.
                        daySeconds("2026-11-03", "a" to ListenSources.LOCAL to 50),
                        daySeconds("2026-11-03", "b" to ListenSources.LOCAL to 10),
                    ),
            )
        val album = result.topAlbums.first { it.key == "alb-a" }
        assertEquals(2, album.tracksHeard)
        assertEquals(3, album.tracksTotal)
        assertEquals(250, album.seconds)
        // A one track album still reports its size; the UI is what hides the fraction below two.
        val single = result.topAlbums.first { it.key == "alb-b" }
        assertEquals(1, single.tracksTotal)
    }

    @Test
    fun `circles and CVs merge across albums`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-02", "b" to ListenSources.WEBDAV),
                    ),
                seconds =
                    listOf(
                        daySeconds("2026-11-01", "a" to ListenSources.LOCAL to 400),
                        daySeconds("2026-11-02", "b" to ListenSources.WEBDAV to 100),
                    ),
            )
        val circle = result.topCircles.single()
        assertEquals("社团 A", circle.label)
        assertEquals(500, circle.seconds)
        assertEquals(2, circle.albumsHeard)
        assertEquals(2, circle.tracksHeard)

        val shared = result.topCvs.first { it.label == "CV 甲" }
        assertEquals(500, shared.seconds)
        assertEquals(2, shared.albumsHeard)
        val solo = result.topCvs.first { it.label == "CV 乙" }
        assertEquals(100, solo.seconds)
        assertEquals(1, solo.albumsHeard)
    }

    @Test
    fun `the weekday grid starts on Sunday and buckets by local hour`() {
        val result =
            snapshot(
                events =
                    listOf(
                        // 2026-11-02 is a Monday; 2026-11-01 is a Sunday.
                        dayEvents("2026-11-02", "a" to ListenSources.LOCAL, hour = 0, minute = 30),
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL, hour = 23),
                    )
            )
        assertEquals(168, result.weekHours.size)
        assertEquals(1, result.weekHours[23]) // Sunday, 23:00
        assertEquals(1, result.weekHours[1 * 24]) // Monday, 00:00
        assertEquals(0, result.weekHours[6 * 24 + 23])
    }

    @Test
    fun `a short range buckets per day and a long one per week`() {
        val seconds =
            listOf(
                daySeconds("2026-11-03", "a" to ListenSources.LOCAL to 60),
                daySeconds("2026-10-27", "a" to ListenSources.LOCAL to 60),
            )
        val month = snapshot(events = emptyList(), seconds = seconds, range = ListenRange.Month)
        assertEquals(30, month.dayBuckets.size)
        assertEquals(60, month.dayBuckets.last().seconds)
        assertEquals(LocalDate.parse("2026-10-05"), month.dayBuckets.first().from)
        assertEquals(120, month.dayBuckets.sumOf { it.seconds })

        val year = snapshot(events = emptyList(), seconds = seconds, range = ListenRange.Year)
        assertEquals(53, year.dayBuckets.size)
        assertEquals(120, year.dayBuckets.sumOf { it.seconds })
    }

    @Test
    fun `monthly buckets group calendar months and stay in order across a year end`() {
        val result =
            snapshot(
                events = emptyList(),
                seconds =
                    listOf(
                        daySeconds("2026-01-05", "a" to ListenSources.LOCAL to 10),
                        daySeconds("2025-12-20", "a" to ListenSources.LOCAL to 20),
                        daySeconds("2026-01-31", "a" to ListenSources.LOCAL to 5),
                    ),
                range = ListenRange.All,
                firstRecordDay = LocalDate.parse("2025-12-01"),
            )
        assertEquals(
            listOf(LocalDate.parse("2025-12-01") to 20, LocalDate.parse("2026-01-01") to 15),
            result.monthBuckets.map { it.from to it.seconds },
        )
    }

    @Test
    fun `the weekly note counts down and then disappears`() {
        val three =
            snapshot(
                events =
                    (1..3).map { offset ->
                        dayEvents(
                            today.minusDays(offset.toLong()).toString(),
                            "a" to ListenSources.LOCAL,
                        )
                    },
                range = ListenRange.Month,
            )
        assertTrue(three.showWeeklyNote)
        assertEquals(4, three.daysToWeeklyNote)

        val seven =
            snapshot(
                events =
                    (1..7).map { offset ->
                        dayEvents(
                            today.minusDays(offset.toLong()).toString(),
                            "a" to ListenSources.LOCAL,
                        )
                    },
                range = ListenRange.Month,
            )
        assertFalse(seven.showWeeklyNote)
        assertEquals(0, seven.daysToWeeklyNote)
    }

    @Test
    fun `plays outside the window are not counted`() {
        val events =
            listOf(
                dayEvents("2026-10-01", "a" to ListenSources.LOCAL),
                dayEvents("2026-11-03", "a" to ListenSources.LOCAL),
            )
        val month = snapshot(events = events, range = ListenRange.Month)
        assertEquals(1, month.totalListens)
        assertEquals(1, month.activeDays)
        assertEquals(2, snapshot(events = events, range = ListenRange.All).totalListens)
    }

    @Test
    fun `the heaviest day is separate from the day buckets the chart draws`() {
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents("2026-11-01", "a" to ListenSources.LOCAL),
                        dayEvents("2026-11-02", "a" to ListenSources.LOCAL),
                    ),
                seconds =
                    listOf(
                        daySeconds("2026-11-01", "a" to ListenSources.LOCAL to 300),
                        daySeconds(
                            "2026-11-02",
                            "a" to ListenSources.LOCAL to 900,
                            "b" to ListenSources.WEBDAV to 100,
                        ),
                    ),
            )
        assertEquals(1000, result.maxDaySeconds)
    }

    @Test
    fun `boards keep every entry so a plays ordering is not decided by the seconds cut`() {
        val heard = (1..25).map { "t$it" }
        val result =
            snapshot(
                events =
                    listOf(
                        dayEvents(
                            "2026-11-01",
                            *heard.map { it to ListenSources.LOCAL }.toTypedArray(),
                        )
                    ),
                seconds =
                    listOf(
                        daySeconds(
                            "2026-11-01",
                            *heard
                                .mapIndexed { index, uid ->
                                    (uid to ListenSources.LOCAL) to (index + 1)
                                }
                                .toTypedArray(),
                        )
                    ),
                extraFacts =
                    heard.associateWith {
                        TrackFact("曲 $it", "alb-x", "专辑 X", "社团 X", listOf("CV 丙"), 60, 1)
                    },
            )
        assertEquals(25, result.topTracks.size)
        assertEquals(25, result.tracksHeard)
        assertEquals("t25", result.topTracks.first().trackUid)
        assertEquals(25, result.topTracks.first().seconds)
    }

    private fun snapshot(
        events: List<DayEvents>,
        seconds: List<DaySeconds> = emptyList(),
        range: ListenRange = ListenRange.Month,
        firstRecordDay: LocalDate? = LocalDate.parse("2025-11-04"),
        extraFacts: Map<String, TrackFact> = emptyMap(),
    ): ListenStatsSnapshot {
        val facts =
            mutableMapOf("a" to albumA, "b" to albumB, "a2" to albumA, "a3" to albumA).apply {
                putAll(extraFacts)
            }
        return aggregateListenStats(
            events = events,
            seconds = seconds,
            facts = facts::get,
            range = range,
            today = today,
            zone = zone,
            libraryTotalSeconds = 4_787_658,
            firstRecordDay = firstRecordDay,
        )
    }

    private fun dayEvents(
        day: String,
        vararg plays: Pair<String, String>,
        hour: Int = 21,
        minute: Int = 5,
    ) =
        DayEvents(
            LocalDate.parse(day),
            plays.map { (uid, source) -> PlayEvent(uid, ts(day, hour, minute), source) },
        )

    private fun daySeconds(day: String, vararg rows: Pair<Pair<String, String>, Int>) =
        DaySeconds(
            LocalDate.parse(day),
            rows.map { (track, seconds) -> TrackSeconds(track.first, track.second, seconds) },
        )

    private fun ts(day: String, hour: Int, minute: Int) =
        LocalDate.parse(day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
}

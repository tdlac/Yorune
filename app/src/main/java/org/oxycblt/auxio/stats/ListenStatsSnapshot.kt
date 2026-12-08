/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListenStatsSnapshot.kt is part of Auxio.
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

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The ranges the statistics page offers. Null [days] means every shard on disk. */
enum class ListenRange(val days: Int?) {
    Week(7),
    Month(30),
    Quarter(90),
    HalfYear(180),
    Year(365),
    All(null),
}

/**
 * What the statistics need from the live library about one track. Resolved at compute time rather
 * than stored in the log, so a rescan or a rename cannot leave stale attribution behind.
 */
data class TrackFact(
    val title: String,
    val albumUid: String,
    val albumName: String,
    val circle: String,
    val cvs: List<String>,
    val durationSeconds: Int,
    val albumTrackCount: Int,
)

/** Lifetime plays of one track, plus when it was last started. */
data class TrackPlayStats(val plays: Int, val lastPlayedMs: Long)

/** One day's event rows, as filed under `stats/events/<day>.ndjson`. */
data class DayEvents(val day: LocalDate, val events: List<PlayEvent>)

/**
 * Fold every play event into per-track counts.
 *
 * Deliberately range-free: a smart list asks "have I ever played this", not "how much this month".
 * The per-day shards are already the log; this only reshapes them.
 */
fun aggregateTrackPlays(events: List<DayEvents>): Map<String, TrackPlayStats> {
    val out = HashMap<String, TrackPlayStats>()
    for ((_, rows) in events) {
        for (event in rows) {
            val previous = out[event.trackUid]
            out[event.trackUid] =
                TrackPlayStats(
                    plays = (previous?.plays ?: 0) + 1,
                    lastPlayedMs = maxOf(previous?.lastPlayedMs ?: 0L, event.timestampMs),
                )
        }
    }
    return out
}

/** One day's listen time rows, as filed under `stats/time/<day>.ndjson`. */
data class DaySeconds(val day: LocalDate, val rows: List<TrackSeconds>)

/** One bar of a histogram. The UI owns the label: a bucket is a date range, not a string. */
data class Bucket(val from: LocalDate, val seconds: Int)

/** A ranked track. [durationSeconds] is 0 when the library has no length for it. */
data class TopTrack(
    val trackUid: String,
    val title: String,
    val subtitle: String,
    val seconds: Int,
    val plays: Int,
    val durationSeconds: Int,
)

/**
 * A ranked album, circle, or CV. Which extra field the UI shows depends on the tab: albums carry
 * coverage, circles and CVs carry how many albums they touched.
 */
data class TopEntry(
    val key: String,
    val label: String,
    val seconds: Int,
    val plays: Int,
    val tracksHeard: Int,
    val tracksTotal: Int,
    val albumsHeard: Int,
)

/**
 * Everything the statistics page draws, computed in one pass over the shards.
 *
 * [listenSeconds] is nullable on purpose: this fork records from the day it was installed, so a
 * range that predates the very first shard has no precise answer, and guessing one from `duration x
 * plays` would be a different number wearing the same label.
 */
data class ListenStatsSnapshot(
    val range: ListenRange,
    val listenSeconds: Int?,
    val totalListens: Int,
    val activeDays: Int,
    /** The heaviest single day in the range; 0 when nothing was listened to. */
    val maxDaySeconds: Int,
    val currentStreak: Int,
    val longestStreak: Int,
    val firstRecordDay: LocalDate?,
    val tracksHeard: Int,
    val albumsHeard: Int,
    val libraryTotalSeconds: Int,
    val localSeconds: Int,
    val webdavSeconds: Int,
    val localPlays: Int,
    val webdavPlays: Int,
    val topTracks: List<TopTrack>,
    val topAlbums: List<TopEntry>,
    val topCircles: List<TopEntry>,
    val topCvs: List<TopEntry>,
    val dayBuckets: List<Bucket>,
    val monthBuckets: List<Bucket>,
    /** 7 days x 24 hours of play counts, Sunday first: index = dayOfWeek * 24 + hour. */
    val weekHours: List<Int>,
) {
    /** How many more days of listening the weekly note is still waiting for. */
    val daysToWeeklyNote: Int
        get() = (WEEKLY_NOTE_DAYS - activeDays).coerceAtLeast(0)

    val showWeeklyNote: Boolean
        get() = activeDays < WEEKLY_NOTE_DAYS

    companion object {
        const val WEEKLY_NOTE_DAYS = 7
        /**
         * How many rows the page draws when the board is collapsed; the lists themselves are full.
         */
        const val TOP_COUNT = 20
    }
}

/**
 * Compute the page from the rows already narrowed to [range] by the caller.
 *
 * Attribution arrives through [facts] so this stays a pure function of its inputs: the same rows
 * plus the same library always produce the same snapshot, which is what makes the口径 testable
 * without a device, a player, or a database.
 *
 * A track the library no longer knows is still counted in the totals (the seconds really were
 * listened to) but drops out of the ranked lists, since there is no title to show for it.
 */
fun aggregateListenStats(
    events: List<DayEvents>,
    seconds: List<DaySeconds>,
    facts: (String) -> TrackFact?,
    range: ListenRange,
    today: LocalDate,
    zone: ZoneId,
    libraryTotalSeconds: Int,
    firstRecordDay: LocalDate?,
): ListenStatsSnapshot {
    val start = range.days?.let { today.minusDays((it - 1).toLong()) } ?: firstRecordDay ?: today

    val playsByTrack = HashMap<String, Int>()
    val playsByDay = HashMap<LocalDate, Int>()
    val weekHours = IntArray(7 * 24)
    var localPlays = 0
    var webdavPlays = 0
    for ((day, rows) in events) {
        if (day.isBefore(start) || day.isAfter(today)) {
            continue
        }
        for (event in rows) {
            playsByTrack[event.trackUid] = (playsByTrack[event.trackUid] ?: 0) + 1
            playsByDay[day] = (playsByDay[day] ?: 0) + 1
            if (event.source == ListenSources.WEBDAV) {
                webdavPlays += 1
            } else {
                localPlays += 1
            }
            val heard = Instant.ofEpochMilli(event.timestampMs).atZone(zone)
            // Sunday-first, matching the weekday grid the page draws.
            weekHours[(heard.dayOfWeek.value % 7) * 24 + heard.hour] += 1
        }
    }

    val secondsByTrack = HashMap<String, Int>()
    val secondsByDay = HashMap<LocalDate, Int>()
    var localSeconds = 0
    var webdavSeconds = 0
    var listenTotal = 0
    for ((day, rows) in seconds) {
        if (day.isBefore(start) || day.isAfter(today)) {
            continue
        }
        for (row in rows) {
            secondsByTrack[row.trackUid] = (secondsByTrack[row.trackUid] ?: 0) + row.seconds
            secondsByDay[day] = (secondsByDay[day] ?: 0) + row.seconds
            listenTotal += row.seconds
            if (row.source == ListenSources.WEBDAV) {
                webdavSeconds += row.seconds
            } else {
                localSeconds += row.seconds
            }
        }
    }

    val ranked = rank(secondsByTrack, playsByTrack, facts)

    return ListenStatsSnapshot(
        range = range,
        listenSeconds = if (seconds.isEmpty()) null else listenTotal,
        totalListens = playsByTrack.values.sum(),
        activeDays = playsByDay.size,
        maxDaySeconds = secondsByDay.values.maxOrNull() ?: 0,
        currentStreak = currentStreak(playsByDay.keys, start, today),
        longestStreak = longestStreak(playsByDay.keys, start, today),
        firstRecordDay = firstRecordDay,
        tracksHeard = ranked.tracksHeard,
        albumsHeard = ranked.albumsHeard,
        libraryTotalSeconds = libraryTotalSeconds,
        localSeconds = localSeconds,
        webdavSeconds = webdavSeconds,
        localPlays = localPlays,
        webdavPlays = webdavPlays,
        topTracks = ranked.tracks,
        topAlbums = ranked.albums,
        topCircles = ranked.circles,
        topCvs = ranked.cvs,
        dayBuckets = buckets(start, today, secondsByDay),
        monthBuckets = monthBuckets(secondsByDay),
        weekHours = weekHours.toList(),
    )
}

/** The ranked half of the snapshot: what a track's seconds and plays add up to per entity. */
private class Ranked(
    val tracks: List<TopTrack>,
    val albums: List<TopEntry>,
    val circles: List<TopEntry>,
    val cvs: List<TopEntry>,
    val tracksHeard: Int,
    val albumsHeard: Int,
)

/** Mutable accumulator behind a [TopEntry]. */
private class EntryAgg(val key: String, val label: String) {
    var seconds = 0
    var plays = 0
    val tracks = HashSet<String>()
    val albums = HashSet<String>()

    fun toTopEntry(tracksTotal: Int = 0) =
        TopEntry(
            key = key,
            label = label,
            seconds = seconds,
            plays = plays,
            tracksHeard = tracks.size,
            tracksTotal = tracksTotal,
            albumsHeard = albums.size,
        )
}

private fun rank(
    secondsByTrack: Map<String, Int>,
    playsByTrack: Map<String, Int>,
    facts: (String) -> TrackFact?,
): Ranked {
    val tracks = ArrayList<TopTrack>()
    val albums = HashMap<String, EntryAgg>()
    val circles = HashMap<String, EntryAgg>()
    val cvs = HashMap<String, EntryAgg>()
    val albumTrackTotals = HashMap<String, Int>()
    var heard = 0

    for (uid in (secondsByTrack.keys + playsByTrack.keys)) {
        val seconds = secondsByTrack[uid] ?: 0
        val plays = playsByTrack[uid] ?: 0
        val fact = facts(uid) ?: continue
        heard += 1

        tracks +=
            TopTrack(
                trackUid = uid,
                title = fact.title,
                subtitle = fact.circle,
                seconds = seconds,
                plays = plays,
                durationSeconds = fact.durationSeconds,
            )

        val album = albums.getOrPut(fact.albumUid) { EntryAgg(fact.albumUid, fact.albumName) }
        val circle = circles.getOrPut(fact.circle) { EntryAgg(fact.circle, fact.circle) }
        albumTrackTotals[fact.albumUid] = fact.albumTrackCount
        accumulate(album, seconds, plays, uid, fact.albumUid)
        accumulate(circle, seconds, plays, uid, fact.albumUid)
        for (cv in fact.cvs) {
            accumulate(cvs.getOrPut(cv) { EntryAgg(cv, cv) }, seconds, plays, uid, fact.albumUid)
        }
    }

    return Ranked(
        tracks = tracks.bySeconds(TopTrack::seconds, TopTrack::plays),
        albums =
            albums.values
                .map { it.toTopEntry(albumTrackTotals[it.key] ?: 0) }
                .bySeconds(TopEntry::seconds, TopEntry::plays),
        circles =
            circles.values.map { it.toTopEntry() }.bySeconds(TopEntry::seconds, TopEntry::plays),
        cvs = cvs.values.map { it.toTopEntry() }.bySeconds(TopEntry::seconds, TopEntry::plays),
        tracksHeard = heard,
        albumsHeard = albums.size,
    )
}

/**
 * Seconds order the boards; plays only break a tie.
 *
 * Nothing is dropped here: the page can switch a board to plays order, and a list already narrowed
 * by seconds would have thrown the frequent-but-short entries away before the switch ever happened.
 */
private fun <T> List<T>.bySeconds(seconds: (T) -> Int, plays: (T) -> Int): List<T> =
    sortedWith(compareByDescending<T> { seconds(it) }.thenByDescending { plays(it) })

private fun accumulate(
    entry: EntryAgg,
    seconds: Int,
    plays: Int,
    trackUid: String,
    albumUid: String,
) {
    entry.seconds += seconds
    entry.plays += plays
    entry.tracks += trackUid
    entry.albums += albumUid
}

/**
 * Consecutive days with a play, ending today. A day that has not been listened to yet does not
 * break the run, so opening the page in the morning still shows last week's streak.
 */
private fun currentStreak(activeDays: Set<LocalDate>, start: LocalDate, today: LocalDate): Int {
    if (activeDays.isEmpty()) {
        return 0
    }
    var cursor = if (activeDays.contains(today)) today else today.minusDays(1)
    var streak = 0
    while (!cursor.isBefore(start) && activeDays.contains(cursor)) {
        streak += 1
        cursor = cursor.minusDays(1)
    }
    return streak
}

private fun longestStreak(activeDays: Set<LocalDate>, start: LocalDate, today: LocalDate): Int {
    var best = 0
    var run = 0
    var previous: LocalDate? = null
    for (day in activeDays.toSortedSet()) {
        if (day.isBefore(start) || day.isAfter(today)) {
            continue
        }
        run = if (previous != null && ChronoUnit.DAYS.between(previous, day) == 1L) run + 1 else 1
        best = maxOf(best, run)
        previous = day
    }
    return best
}

/**
 * One bar per day for a short range, otherwise one per week: 365 bars is not a chart, and the page
 * keeps the same "how much did I listen that day" meaning either way.
 */
private fun buckets(
    start: LocalDate,
    today: LocalDate,
    secondsByDay: Map<LocalDate, Int>,
): List<Bucket> {
    val span = ChronoUnit.DAYS.between(start, today).toInt() + 1
    if (span <= 0) {
        return emptyList()
    }
    if (span <= 31) {
        return (0 until span).map { offset ->
            val day = start.plusDays(offset.toLong())
            Bucket(day, secondsByDay[day] ?: 0)
        }
    }
    val width = 7L
    val count = ((span + width - 1) / width).toInt()
    return (0 until count).map { index ->
        val from = start.plusDays(index * width)
        val seconds =
            (0 until width)
                .map { from.plusDays(it) }
                .takeWhile { !it.isAfter(today) }
                .sumOf { secondsByDay[it] ?: 0 }
        Bucket(from, seconds)
    }
}

private fun monthBuckets(secondsByDay: Map<LocalDate, Int>): List<Bucket> =
    secondsByDay.entries.groupBy({ YearMonth.from(it.key) }, { it.value }).toSortedMap().map {
        (month, values) ->
        Bucket(month.atDay(1), values.sum())
    }

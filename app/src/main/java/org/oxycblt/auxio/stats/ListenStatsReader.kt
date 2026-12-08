/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListenStatsReader.kt is part of Auxio.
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

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Resolves a logged track identifier to the metadata the rankings need. */
fun interface ListenAttribution {
    fun factOf(trackUid: String): TrackFact?
}

/**
 * Turns the shards under `filesDir/stats/` into a [ListenStatsSnapshot].
 *
 * Reads happen on the caller's thread; this is a page opening over a handful of small files, not a
 * query engine. The one cost worth guarding is recompute, so the last result is kept in a single
 * slot and reused while the shards behind it are byte-identical.
 */
@Singleton
class ListenStatsReader
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val listenStats: ListenStatsStore,
) {
    private var cachedKey: String? = null
    private var cachedSnapshot: ListenStatsSnapshot? = null

    /**
     * Compute the page for [range]. [attribution] and [libraryTotalSeconds] come from the live
     * library, which is why they are passed in rather than resolved here: a rescan changes them
     * without touching a single shard, and the caller is the one that knows when that happened.
     */
    fun read(
        range: ListenRange,
        attribution: ListenAttribution,
        libraryTotalSeconds: Int,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ListenStatsSnapshot {
        // Hand the sub-window seconds that are still in memory to disk, then drain the writer, so
        // the numbers on the page match what the player has heard up to this moment.
        listenStats.flush()
        listenStats.awaitWrites()

        val eventShards = shards(EVENTS_DIR, range, today)
        val timeShards = shards(TIME_DIR, range, today)
        val key =
            listOf(
                    range.name,
                    // The library total is an input like any other: a read made while the loader
                    // was still working would otherwise be reused for the rest of the session.
                    libraryTotalSeconds.toString(),
                    signature(allShards(EVENTS_DIR)),
                    signature(allShards(TIME_DIR)),
                )
                .joinToString(separator = "|")
        cachedSnapshot?.let { if (cachedKey == key) return it }

        val events =
            eventShards.mapNotNull { file ->
                dayOf(file)?.let { DayEvents(it, readPlayEvents(file)) }
            }
        val seconds =
            timeShards.mapNotNull { file ->
                dayOf(file)?.let { DaySeconds(it, readTrackSeconds(file)) }
            }
        val firstRecordDay =
            (allShards(EVENTS_DIR) + allShards(TIME_DIR)).mapNotNull(::dayOf).sorted().firstOrNull()

        val snapshot =
            aggregateListenStats(
                events = events,
                seconds = seconds,
                facts = attribution::factOf,
                range = range,
                today = today,
                zone = zone,
                libraryTotalSeconds = libraryTotalSeconds,
                firstRecordDay = firstRecordDay,
            )
        cachedKey = key
        cachedSnapshot = snapshot
        return snapshot
    }

    private var cachedPlaysKey: String? = null
    private var cachedPlays: Map<String, TrackPlayStats>? = null

    /**
     * Lifetime per-track play counts, independent of any statistics range.
     *
     * This is the same event log the page reads, just not narrowed to a window: a smart list asks
     * whether a track was ever played. The shard signature memo keeps a page that recomputes on a
     * rating change from re-parsing the whole history each time.
     */
    fun readTrackPlays(): Map<String, TrackPlayStats> {
        listenStats.flush()
        listenStats.awaitWrites()
        val files = allShards(EVENTS_DIR)
        val key = signature(files)
        synchronized(this) { cachedPlays?.let { if (cachedPlaysKey == key) return it } }
        val events =
            files.mapNotNull { file -> dayOf(file)?.let { DayEvents(it, readPlayEvents(file)) } }
        val plays = aggregateTrackPlays(events)
        synchronized(this) {
            cachedPlaysKey = key
            cachedPlays = plays
        }
        return plays
    }

    /** Drop the memo. Called when the library behind [attribution] is no longer what it was. */
    fun invalidate() {
        cachedKey = null
        cachedSnapshot = null
        synchronized(this) {
            cachedPlaysKey = null
            cachedPlays = null
        }
    }

    private fun shards(subdir: String, range: ListenRange, today: LocalDate): List<File> {
        val files = allShards(subdir)
        val start = range.days?.let { today.minusDays((it - 1).toLong()) } ?: return files
        return files.filter { day ->
            val day_ = dayOf(day)
            day_ != null && !day_.isBefore(start) && !day_.isAfter(today)
        }
    }

    private fun allShards(subdir: String): List<File> {
        val dir = File(File(context.filesDir, ListenStatsStore.STATS_DIR), subdir)
        return dir.listFiles { file -> file.isFile && file.name.endsWith(SHARD_SUFFIX) }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    private fun dayOf(file: File): LocalDate? =
        runCatching { LocalDate.parse(file.nameWithoutExtension) }.getOrNull()

    /** Name, length, and mtime of every shard: cheap to build and enough to catch a rewrite. */
    private fun signature(files: List<File>): String =
        files.joinToString(separator = ";") { "${it.name}:${it.length()}:${it.lastModified()}" }

    private companion object {
        const val EVENTS_DIR = ListenStatsStore.EVENTS_DIR
        const val TIME_DIR = ListenStatsStore.TIME_DIR
        const val SHARD_SUFFIX = ".ndjson"
    }
}

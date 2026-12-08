/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListenStatsStore.kt is part of Auxio.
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
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.webdav.NdJson
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** Which library a played [Song] came from. Statistics are split by these two, nothing else. */
object ListenSources {
    const val LOCAL = "local"
    const val WEBDAV = "webdav"

    fun of(song: Song): String = if (song is WebDavSong) WEBDAV else LOCAL
}

/**
 * One 'started listening' entry.
 *
 * Only the identifier is kept: title, duration and the circle/CV attribution are resolved from the
 * live library when the snapshot is computed, so a rescan cannot leave stale metadata in the log.
 */
data class PlayEvent(val trackUid: String, val timestampMs: Long, val source: String)

/** Seconds accrued for one track inside one day's shard. */
data class TrackSeconds(val trackUid: String, val source: String, val seconds: Int)

/** Accumulator key of the daily listen time table: one track, played from one source. */
data class TrackKey(val trackUid: String, val source: String)

/**
 * The fact source of the listening statistics: a per-play event log and a per-day, per-track listen
 * time table, both sharded by local calendar day under `filesDir/stats/`.
 *
 * Counts and seconds are deliberately two separate datasets. Deriving seconds from `duration x
 * plays` is an estimate that breaks as soon as a 60 minute audio work is half listened to, and the
 * reverse is not recoverable.
 * - `stats/events/yyyy-MM-dd.ndjson` is append-only, one line per play, so a kill cannot lose more
 *   than the line being written.
 * - `stats/time/yyyy-MM-dd.ndjson` holds the whole day map and is rewritten atomically every
 *   [FLUSH_SECONDS] accrued seconds, so a crash costs at most that window and cannot corrupt it. A
 *   rewrite is the day's existing rows plus what this process accrued, so a restart mid-day adds to
 *   the shard rather than replacing it.
 *
 * Disk work runs on one FIFO worker, off the player thread.
 */
@Singleton
class ListenStatsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val worker =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AuxioListenStatsWriter").apply { isDaemon = true }
        }

    /** Cumulative seconds for [pendingDay]; the daily shard is a snapshot of this, not a delta. */
    private val pending = LinkedHashMap<TrackKey, Int>()

    /**
     * What the open day's shard held when this process first wrote it. The daily file is a
     * whole-day rewrite, so without this a process restart would replace the day with only the
     * seconds accrued after the restart. Re-reads are keyed by day, never by write.
     */
    private var baselineDay: String? = null
    private var baseline: Map<TrackKey, Int> = emptyMap()

    private var pendingDay: String? = null
    private var secondsSinceWrite = 0

    /**
     * The local day a shard is written under. Injectable because crediting seconds to the wrong day
     * at midnight is the one failure mode here that a caller-side test cannot otherwise reach.
     */
    internal var dayProvider: () -> String = { LocalDate.now().toString() }

    /** Log that the user started listening to [song]. */
    fun recordPlay(song: Song) {
        val day = dayProvider()
        val event =
            PlayEvent(song.uid.toString(), System.currentTimeMillis(), ListenSources.of(song))
        submit {
            eventShard(day).appendText(encodePlayEvent(event) + "\n", UTF8)
            _revision.update { it + 1 }
        }
    }

    /**
     * Add [seconds] of wall-clock listening for [song]. Callers drive this from a loop that only
     * advances while the player is actually playing, so pausing, seeking and buffering do not
     * accrue. A null song (queue emptied, item not resolved) freezes the counter rather than
     * crediting the track that just finished.
     */
    fun accrue(song: Song?, seconds: Int) {
        if (song == null || seconds <= 0) {
            return
        }
        val key = TrackKey(song.uid.toString(), ListenSources.of(song))
        val day = dayProvider()
        // The decision is made entirely under the lock; only the disk work leaves it.
        val due: List<Pair<String, Map<TrackKey, Int>>> =
            synchronized(pending) {
                val writes = ArrayList<Pair<String, Map<TrackKey, Int>>>(2)
                val closedDay = pendingDay
                if (closedDay != null && closedDay != day) {
                    writes += closedDay to LinkedHashMap(pending)
                    pending.clear()
                    secondsSinceWrite = 0
                }
                pendingDay = day
                pending[key] = (pending[key] ?: 0) + seconds
                secondsSinceWrite += seconds
                if (secondsSinceWrite >= FLUSH_SECONDS) {
                    writes += day to LinkedHashMap(pending)
                    secondsSinceWrite = 0
                }
                writes
            }
        for ((shardDay, entries) in due) {
            submit { writeDay(shardDay, entries) }
        }
    }

    /** Hand the accrued seconds to the worker. Called when playback pauses. */
    fun flush() {
        val snapshot = takeSnapshot() ?: return
        submit { writeDay(snapshot.first, snapshot.second) }
    }

    /**
     * Block until the accrued seconds reach disk. Called before the process is expected to die, so
     * that a write still queued behind the kill is not lost. The shard is a handful of lines, so
     * the few milliseconds this costs at teardown are cheap; if the worker cannot be reached in
     * time the write happens here instead, which is safe to repeat since a rewrite is a merge, not
     * a delta.
     */
    fun flushNow() {
        val snapshot = takeSnapshot() ?: return
        val day = snapshot.first
        val accrued = snapshot.second
        val written =
            try {
                worker
                    .submit<Boolean> {
                        runCatching { writeDay(day, accrued) }
                            .onFailure { L.e(it, "Failed to write $day") }
                        true
                    }
                    .get(5, TimeUnit.SECONDS)
            } catch (exception: Exception) {
                L.e(exception, "Listen stats teardown write did not settle")
                false
            }
        if (!written) {
            runCatching { writeDay(day, accrued) }.onFailure { L.e(it, "Failed to write $day") }
        }
    }

    /**
     * 备份恢复之后丢掉这个进程对当天的全部记忆。恢复把当天分片整份换成了备份里的那一份，而内存里的 基线和累计时长还是恢复之前的：下一笔 [accrue] 落盘就会把刚恢复的内容顶回去。
     *
     * 代价是本次进程今天听出来的时长就此作废——恢复备份本来就是要用备份覆盖这一天。先排空队列再清， 否则恢复之前那次已经交出去的整日重写会在清空之后才落盘，照样顶掉备份。
     */
    suspend fun reloadAfterRestore() =
        withContext(Dispatchers.IO) {
            runCatching { awaitWrites() }
                .onFailure { L.e(it, "Stats writes did not settle before reload") }
            synchronized(pending) {
                pending.clear()
                pendingDay = null
                secondsSinceWrite = 0
                baselineDay = null
                baseline = emptyMap()
            }
        }

    /**
     * Block until the worker has processed everything queued so far. One FIFO thread means a marker
     * task is a complete drain, which is what both the tests and the snapshot layer need before
     * they read a shard back.
     */
    internal fun awaitWrites() {
        val drained =
            try {
                worker.submit<Boolean> { true }.get(5, TimeUnit.SECONDS)
            } catch (exception: Exception) {
                L.e(exception, "Listen stats writer did not drain")
                false
            }
        check(drained) { "Listen stats writes did not settle" }
    }

    internal fun eventShard(day: String) = shard(EVENTS_DIR, day)

    internal fun timeShard(day: String) = shard(TIME_DIR, day)

    private fun shard(subdir: String, day: String): File {
        val dir = File(File(context.filesDir, STATS_DIR), subdir).apply { mkdirs() }
        return File(dir, "$day.ndjson")
    }

    private fun takeSnapshot(): Pair<String, LinkedHashMap<TrackKey, Int>>? =
        synchronized(pending) {
            val openDay = pendingDay
            if (openDay == null || pending.isEmpty()) {
                null
            } else {
                secondsSinceWrite = 0
                openDay to LinkedHashMap(pending)
            }
        }

    private fun submit(block: () -> Unit) {
        worker.execute { runCatching(block).onFailure { L.e(it, "Listen stats write failed") } }
    }

    /** Rewrite [day] as the seconds already on disk plus the ones this process has accrued. */
    private fun writeDay(day: String, accrued: Map<TrackKey, Int>) {
        writeTimeShard(day, mergedWithBaseline(day, accrued))
    }

    /**
     * The baseline is read once per day per process, on the first write of that day, and cached so
     * every later rewrite of the same day stays byte-stable and idempotent.
     */
    private fun mergedWithBaseline(day: String, accrued: Map<TrackKey, Int>): Map<TrackKey, Int> =
        synchronized(pending) {
            if (baselineDay != day) {
                baselineDay = day
                baseline =
                    runCatching {
                            readTrackSeconds(timeShard(day)).associate {
                                TrackKey(it.trackUid, it.source) to it.seconds
                            }
                        }
                        .getOrDefault(emptyMap())
            }
            if (baseline.isEmpty()) {
                accrued
            } else {
                val merged = LinkedHashMap(baseline)
                for ((key, seconds) in accrued) {
                    merged[key] = (merged[key] ?: 0) + seconds
                }
                merged
            }
        }

    private fun writeTimeShard(day: String, entries: Map<TrackKey, Int>) {
        val file = shard(TIME_DIR, day)
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(encodeTrackSeconds(entries), UTF8)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    internal companion object {
        const val FLUSH_SECONDS = 20
        const val STATS_DIR = "stats"
        const val EVENTS_DIR = "events"
        const val TIME_DIR = "time"
        val UTF8 = StandardCharsets.UTF_8
    }
}

/** Read one day's event shard. A damaged line is skipped, never fatal: the rest still counts. */
internal fun readPlayEvents(shard: File): List<PlayEvent> =
    if (!shard.exists()) {
        emptyList()
    } else {
        runCatching { shard.readText(ListenStatsStore.UTF8).let(::decodePlayEvents) }
            .onFailure { L.e(it, "Failed to read event shard ${shard.name}") }
            .getOrDefault(emptyList())
    }

/** Read one day's listen time shard. */
internal fun readTrackSeconds(shard: File): List<TrackSeconds> =
    if (!shard.exists()) {
        emptyList()
    } else {
        runCatching { shard.readText(ListenStatsStore.UTF8).let(::decodeTrackSecondsBody) }
            .onFailure { L.e(it, "Failed to read time shard ${shard.name}") }
            .getOrDefault(emptyList())
    }

internal fun encodePlayEvent(event: PlayEvent): String =
    "{\"u\":${NdJson.quote(event.trackUid)},\"ts\":${event.timestampMs},\"s\":${NdJson.quote(event.source)}}"

internal fun decodePlayEvent(line: String): PlayEvent? {
    val obj = runCatching { NdJson.parseObject(line) }.getOrNull() ?: return null
    val uid = obj["u"] as? String ?: return null
    // NdJson hands numbers back as their literal text, so the caller picks the width.
    val timestampMs = (obj["ts"] as? String)?.toLongOrNull() ?: return null
    return PlayEvent(uid, timestampMs, obj["s"] as? String ?: ListenSources.LOCAL)
}

internal fun decodePlayEvents(text: String): List<PlayEvent> =
    text.lineSequence().filter { it.isNotBlank() }.mapNotNull(::decodePlayEvent).toList()

/** Sorted so a rewritten day shard stays byte-stable and diffs stay readable. */
internal fun encodeTrackSeconds(entries: Map<TrackKey, Int>): String =
    entries.entries.sortedWith(compareBy({ it.key.source }, { it.key.trackUid })).joinToString(
        separator = ""
    ) {
        encodeTrackSeconds(TrackSeconds(it.key.trackUid, it.key.source, it.value)) + "\n"
    }

internal fun encodeTrackSeconds(seconds: TrackSeconds): String =
    "{\"u\":${NdJson.quote(seconds.trackUid)},\"s\":${NdJson.quote(seconds.source)},\"sec\":${seconds.seconds}}"

internal fun decodeTrackSeconds(line: String): TrackSeconds? {
    val obj = runCatching { NdJson.parseObject(line) }.getOrNull() ?: return null
    val uid = obj["u"] as? String ?: return null
    val seconds = (obj["sec"] as? String)?.toIntOrNull() ?: return null
    if (seconds < 0) {
        return null
    }
    return TrackSeconds(uid, obj["s"] as? String ?: ListenSources.LOCAL, seconds)
}

internal fun decodeTrackSecondsBody(text: String): List<TrackSeconds> =
    text.lineSequence().filter { it.isNotBlank() }.mapNotNull(::decodeTrackSeconds).toList()

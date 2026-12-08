/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ListenStatsStoreTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

class ListenStatsStoreTest {
    private val day = "2026-11-02"
    private val otherDay = "2026-11-03"

    @Test
    fun `a play event survives an encode decode round trip`() {
        val event = PlayEvent(uid(1).toString(), 1_730_500_000_000L, ListenSources.WEBDAV)
        assertEquals(event, decodePlayEvent(encodePlayEvent(event)))
    }

    @Test
    fun `a damaged event line is skipped instead of losing the day`() {
        val body =
            encodePlayEvent(PlayEvent(uid(1).toString(), 1L, ListenSources.LOCAL)) +
                "\n{not json}\n\n" +
                encodePlayEvent(PlayEvent(uid(2).toString(), 2L, ListenSources.LOCAL)) +
                "\n"
        val decoded = decodePlayEvents(body)
        assertEquals(2, decoded.size)
        assertEquals(uid(1).toString(), decoded[0].trackUid)
        assertEquals(uid(2).toString(), decoded[1].trackUid)
    }

    @Test
    fun `seconds are not on disk until the flush window fills`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            repeat(ListenStatsStore.FLUSH_SECONDS - 1) { store.accrue(song(1), 1) }
            store.awaitWrites()
            assertFalse(store.timeShard(day).exists())

            store.accrue(song(1), 1)
            store.awaitWrites()
            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 20)),
                readTrackSeconds(store.timeShard(day)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the daily shard is the whole day, not the last window`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            repeat(2) { repeat(ListenStatsStore.FLUSH_SECONDS) { store.accrue(song(1), 1) } }
            store.awaitWrites()
            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 40)),
                readTrackSeconds(store.timeShard(day)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a restart adds to the day instead of replacing it`() {
        val dir = tempDir()
        try {
            val first = storeIn(dir)
            first.accrue(song(1), 25)
            first.awaitWrites()
            assertEquals(25, readTrackSeconds(first.timeShard(day)).single().seconds)

            // A new process over the same filesDir: the shard already holds a full window.
            val second = storeIn(dir)
            second.accrue(song(1), 10)
            second.flushNow()
            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 35)),
                readTrackSeconds(second.timeShard(day)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `streams and local files are counted apart`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            store.accrue(song(1), 30)
            store.accrue(streamSong(2), 12)
            store.flushNow()
            val rows = readTrackSeconds(store.timeShard(day))
            assertEquals(2, rows.size)
            assertEquals(
                ListenSources.WEBDAV,
                rows.first { it.trackUid == uid(2).toString() }.source,
            )
            assertEquals(30, rows.first { it.trackUid == uid(1).toString() }.seconds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a day change closes the old shard before crediting the new day`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            store.accrue(song(1), 5)
            store.dayProvider = { otherDay }
            store.accrue(song(1), 1)
            store.awaitWrites()

            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 5)),
                readTrackSeconds(store.timeShard(day)),
            )
            // The new day is still below the window, so only a teardown flush puts it on disk.
            assertFalse(store.timeShard(otherDay).exists())
            store.flushNow()
            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 1)),
                readTrackSeconds(store.timeShard(otherDay)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `flushNow writes a partial window at once`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            store.accrue(song(1), 7)
            store.flushNow()
            assertEquals(
                listOf(TrackSeconds(uid(1).toString(), ListenSources.LOCAL, 7)),
                readTrackSeconds(store.timeShard(day)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `no song means no seconds and no shard`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            store.accrue(null, 600)
            store.flushNow()
            store.awaitWrites()
            assertFalse(store.timeShard(day).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `plays are appended to the day they happened in`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            store.recordPlay(song(1))
            store.recordPlay(streamSong(2))
            store.awaitWrites()
            val events = readPlayEvents(store.eventShard(day))
            assertEquals(2, events.size)
            assertEquals(ListenSources.LOCAL, events[0].source)
            assertEquals(ListenSources.WEBDAV, events[1].source)
            assertTrue(events[0].timestampMs > 0L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `play revision advances after events are persisted`() {
        val dir = tempDir()
        try {
            val store = storeIn(dir)
            assertEquals(0, store.revision.value)
            store.recordPlay(song(1))
            store.awaitWrites()
            assertEquals(1, store.revision.value)
            store.recordPlay(song(2))
            store.awaitWrites()
            assertEquals(2, store.revision.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tempDir() = File.createTempFile("stats", "").apply { delete() }.apply { mkdirs() }

    private fun storeIn(dir: File): ListenStatsStore {
        val context = mockk<Context>()
        every { context.filesDir } returns dir
        return ListenStatsStore(context).apply { dayProvider = { day } }
    }

    private fun uid(seed: Int) =
        Music.UID.fromString("uas00000000-0000-0000-0000-00000000000$seed")
            ?: throw IllegalStateException("Test uid $seed is not parseable")

    private fun song(seed: Int): Song {
        val song = mockk<Song>(relaxed = true)
        every { song.uid } returns uid(seed)
        return song
    }

    private fun streamSong(seed: Int): Song {
        val song = mockk<org.oxycblt.auxio.webdav.WebDavSong>(relaxed = true)
        every { song.uid } returns uid(seed)
        return song
    }
}

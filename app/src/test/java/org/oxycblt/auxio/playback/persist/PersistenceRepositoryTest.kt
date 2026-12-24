/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PersistenceRepositoryTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.persist

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.state.PlaybackStateHolder
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.PlaybackStateManagerImpl
import org.oxycblt.auxio.playback.state.RawQueue
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.state.StateAck
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song

class PersistenceRepositoryTest {
    private lateinit var stateDao: PlaybackStateDao
    private lateinit var queueDao: QueueDao
    private lateinit var musicRepository: MusicRepository
    private lateinit var library: Library
    private lateinit var songs: List<Song>
    private lateinit var album: Album
    private lateinit var repository: PersistenceRepositoryImpl

    @Before
    fun setUp() {
        stateDao = mockk(relaxed = true)
        queueDao = mockk(relaxed = true)
        musicRepository = mockk(relaxed = true)
        library = mockk(relaxed = true)

        songs = listOf(song(), song(), song(), song())
        every { library.empty() } returns false
        every { library.findSong(any()) } returns null
        songs.forEach { song -> every { library.findSong(song.uid) } returns song }
        album = mockk { every { uid } returns uid('a') }
        every { musicRepository.library } returns library
        every { musicRepository.find(any()) } returns null
        every { musicRepository.find(album.uid) } returns album

        repository = PersistenceRepositoryImpl(stateDao, queueDao, musicRepository)
    }

    @Test
    fun `saveState nukes old tables then writes encoded state and queue`() = runBlocking {
        val saved =
            savedState(
                positionMs = 12_345L,
                repeatMode = RepeatMode.ALL,
                parent = album,
                heap = songs.take(3),
                shuffledMapping = listOf(2, 0, 1),
                index = 1,
                songUid = songs[1].uid,
            )
        val stateSlot = slot<PlaybackState>()
        val heapSlot = slot<List<QueueHeapItem>>()
        val mappingSlot = slot<List<QueueShuffledMappingItem>>()

        assertTrue(repository.saveState(saved))

        coVerifyOrder {
            stateDao.nukeState()
            queueDao.nukeHeap()
            queueDao.nukeShuffledMapping()
            stateDao.insertState(capture(stateSlot))
            queueDao.insertHeap(capture(heapSlot))
            queueDao.insertShuffledMapping(capture(mappingSlot))
        }
        assertEquals(
            PlaybackState(
                id = 0,
                index = 1,
                positionMs = 12_345L,
                repeatMode = RepeatMode.ALL,
                songUid = songs[1].uid,
                parentUid = album.uid,
            ),
            stateSlot.captured,
        )
        assertEquals(
            listOf(
                QueueHeapItem(0, songs[0].uid),
                QueueHeapItem(1, songs[1].uid),
                QueueHeapItem(2, songs[2].uid),
            ),
            heapSlot.captured,
        )
        assertEquals(
            listOf(
                QueueShuffledMappingItem(0, 2),
                QueueShuffledMappingItem(1, 0),
                QueueShuffledMappingItem(2, 1),
            ),
            mappingSlot.captured,
        )
    }

    @Test
    fun `saveState null only clears tables`() = runBlocking {
        assertTrue(repository.saveState(null))

        coVerify(exactly = 1) {
            stateDao.nukeState()
            queueDao.nukeHeap()
            queueDao.nukeShuffledMapping()
        }
        coVerify(exactly = 0) {
            stateDao.insertState(any())
            queueDao.insertHeap(any())
            queueDao.insertShuffledMapping(any())
        }
    }

    @Test
    fun `saveState returns false when clearing fails`() = runBlocking {
        coEvery { queueDao.nukeHeap() } throws IllegalStateException("disk locked")

        assertEquals(false, repository.saveState(savedState(songUid = songs[0].uid)))

        coVerify(exactly = 0) {
            stateDao.insertState(any())
            queueDao.insertHeap(any())
            queueDao.insertShuffledMapping(any())
        }
    }

    @Test
    fun `saveState returns false when insert fails`() = runBlocking {
        coEvery { queueDao.insertShuffledMapping(any()) } throws RuntimeException("full")

        assertEquals(
            false,
            repository.saveState(
                savedState(heap = songs.take(2), shuffledMapping = listOf(1, 0), songUid = songs[1].uid)
            ),
        )
        coVerify(exactly = 1) {
            stateDao.nukeState()
            queueDao.nukeHeap()
            queueDao.nukeShuffledMapping()
        }
    }

    @Test
    fun `readState restores index position repeat mode and shuffled mapping`() = runBlocking {
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 2,
                    positionMs = 98_765L,
                    repeatMode = RepeatMode.TRACK,
                    songUid = songs[2].uid,
                    parentUid = null,
                ),
            heap = songs.take(3).mapIndexed { i, song -> QueueHeapItem(i, song.uid) },
            mapping = listOf(QueueShuffledMappingItem(0, 2), QueueShuffledMappingItem(1, 0)),
        )

        val restored = repository.readState()

        assertEquals(2, restored?.index)
        assertEquals(98_765L, restored?.positionMs)
        assertEquals(RepeatMode.TRACK, restored?.repeatMode)
        assertEquals(songs[2].uid, restored?.songUid)
        assertNull(restored?.parent)
        assertEquals(songs.take(3), restored?.heap)
        assertEquals(listOf(2, 0), restored?.shuffledMapping)
    }

    @Test
    fun `readState restores parent playback source`() = runBlocking {
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 0,
                    positionMs = 500L,
                    repeatMode = RepeatMode.ALL,
                    songUid = songs[0].uid,
                    parentUid = album.uid,
                ),
            heap = listOf(QueueHeapItem(0, songs[0].uid)),
        )

        val restored = repository.readState()

        assertSame(album, restored?.parent)
        assertEquals(RepeatMode.ALL, restored?.repeatMode)
    }

    @Test
    fun `readState drops parent when missing or not a MusicParent`() = runBlocking {
        val missingParentUid = uid('a')
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 0,
                    positionMs = 0L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[0].uid,
                    parentUid = missingParentUid,
                ),
            heap = listOf(QueueHeapItem(0, songs[0].uid)),
        )
        assertNull(repository.readState()?.parent)

        // A song UID resolves to a Music but is not a MusicParent, so the cast must degrade to null.
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 0,
                    positionMs = 0L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[0].uid,
                    parentUid = songs[0].uid,
                ),
            heap = listOf(QueueHeapItem(0, songs[0].uid)),
        )
        every { musicRepository.find(songs[0].uid) } returns songs[0]

        assertNull(repository.readState()?.parent)
    }

    @Test
    fun `readState returns null for empty database or unavailable library`() = runBlocking {
        coEvery { stateDao.getState() } returns null
        assertNull(repository.readState())
        coVerify(exactly = 0) { queueDao.getHeap() }

        every { musicRepository.library } returns null
        assertNull(repository.readState())

        val emptyLibrary = mockk<Library> { every { empty() } returns true }
        every { musicRepository.library } returns emptyLibrary
        assertNull(repository.readState())
        coVerify(exactly = 1) { stateDao.getState() }
    }

    @Test
    fun `readState degrades missing song to null and corrects index`() = runBlocking {
        val missingUid = uid('s')
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 3,
                    positionMs = 7_000L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[3].uid,
                    parentUid = null,
                ),
            heap =
                listOf(
                    QueueHeapItem(0, songs[0].uid),
                    QueueHeapItem(1, missingUid),
                    QueueHeapItem(2, songs[2].uid),
                    QueueHeapItem(3, songs[3].uid),
                ),
        )

        val restored = repository.readState()!!
        assertEquals(listOf<Song?>(songs[0], null, songs[2], songs[3]), restored.heap)
        assertEquals(3, restored.index)

        val holder = mockk<PlaybackStateHolder>(relaxed = true)
        val manager = PlaybackStateManagerImpl()
        manager.registerStateHolder(holder)
        manager.applySavedState(restored, false)

        val rawQueue = slot<RawQueue>()
        verify { holder.applySavedState(any(), capture(rawQueue), any(), any(), any()) }
        assertEquals(RawQueue(listOf(songs[0], songs[2], songs[3]), emptyList(), 2), rawQueue.captured)
    }

    @Test
    fun `readState adjusts shuffled mapping and index around missing songs`() = runBlocking {
        val missingUid = uid('s')
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 3,
                    positionMs = 1_000L,
                    repeatMode = RepeatMode.ALL,
                    songUid = songs[2].uid,
                    parentUid = null,
                ),
            heap =
                listOf(
                    QueueHeapItem(0, songs[0].uid),
                    QueueHeapItem(1, missingUid),
                    QueueHeapItem(2, songs[2].uid),
                    QueueHeapItem(3, songs[3].uid),
                ),
            mapping =
                listOf(
                    QueueShuffledMappingItem(0, 2),
                    QueueShuffledMappingItem(1, 0),
                    QueueShuffledMappingItem(2, 3),
                    QueueShuffledMappingItem(3, 1),
                ),
        )

        val restored = repository.readState()!!
        assertEquals(listOf(2, 0, 3, 1), restored.shuffledMapping)

        val holder = mockk<PlaybackStateHolder>(relaxed = true)
        val manager = PlaybackStateManagerImpl()
        manager.registerStateHolder(holder)
        manager.applySavedState(restored, false)

        val rawQueue = slot<RawQueue>()
        verify { holder.applySavedState(any(), capture(rawQueue), any(), any(), any()) }
        assertEquals(RawQueue(listOf(songs[0], songs[2], songs[3]), listOf(1, 0, 2), 1), rawQueue.captured)
    }

    @Test
    fun `readState with missing current song resets playback instead of crashing`() = runBlocking {
        val missingUid = uid('s')
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 1,
                    positionMs = 3_000L,
                    repeatMode = RepeatMode.NONE,
                    songUid = missingUid,
                    parentUid = null,
                ),
            heap = listOf(QueueHeapItem(0, songs[0].uid), QueueHeapItem(1, missingUid)),
        )

        val restored = repository.readState()!!
        assertEquals(listOf<Song?>(songs[0], null), restored.heap)

        val holder = mockk<PlaybackStateHolder>(relaxed = true)
        val manager = PlaybackStateManagerImpl()
        manager.registerStateHolder(holder)
        manager.applySavedState(restored, false)

        verify { holder.reset(StateAck.NewPlayback) }
        verify(exactly = 0) { holder.applySavedState(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `readState tolerates corrupted mapping and out of bounds index`() = runBlocking {
        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = -1,
                    positionMs = 0L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[0].uid,
                    parentUid = null,
                ),
            heap = songs.take(3).mapIndexed { i, song -> QueueHeapItem(i, song.uid) },
            mapping =
                listOf(
                    QueueShuffledMappingItem(0, -1),
                    QueueShuffledMappingItem(1, 999),
                    QueueShuffledMappingItem(2, 3),
                ),
        )
        val corrupted = repository.readState()!!
        assertEquals(listOf(-1, 999, 3), corrupted.shuffledMapping)
        assertEquals(-1, corrupted.index)

        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 10,
                    positionMs = 0L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[1].uid,
                    parentUid = null,
                ),
            heap = songs.take(3).mapIndexed { i, song -> QueueHeapItem(i, song.uid) },
        )
        val outOfBounds = repository.readState()!!
        assertEquals(10, outOfBounds.index)

        val holder = mockk<PlaybackStateHolder>(relaxed = true)
        val manager = PlaybackStateManagerImpl()
        manager.registerStateHolder(holder)
        manager.applySavedState(outOfBounds, false)

        val rawQueue = slot<RawQueue>()
        verify { holder.applySavedState(any(), capture(rawQueue), any(), any(), any()) }
        assertEquals(RawQueue(songs.take(3), emptyList(), 1), rawQueue.captured)
    }

    @Test
    fun `readState returns null when any DAO throws`() = runBlocking {
        coEvery { stateDao.getState() } throws RuntimeException("corrupt state")
        assertNull(repository.readState())

        stubStoredState(
            state =
                PlaybackState(
                    id = 0,
                    index = 0,
                    positionMs = 0L,
                    repeatMode = RepeatMode.NONE,
                    songUid = songs[0].uid,
                    parentUid = null,
                ),
            heap = listOf(QueueHeapItem(0, songs[0].uid)),
        )
        coEvery { queueDao.getHeap() } throws RuntimeException("corrupt heap")
        assertNull(repository.readState())

        coEvery { queueDao.getHeap() } returns listOf(QueueHeapItem(0, songs[0].uid))
        coEvery { queueDao.getShuffledMapping() } throws RuntimeException("corrupt mapping")
        assertNull(repository.readState())
    }

    @Test
    fun `save then read round trip preserves the full playback state`() = runBlocking {
        var storedState: PlaybackState? = null
        var storedHeap: List<QueueHeapItem> = emptyList()
        var storedMapping: List<QueueShuffledMappingItem> = emptyList()
        coEvery { stateDao.getState() } answers { storedState }
        coEvery { stateDao.nukeState() } answers { storedState = null }
        coEvery { stateDao.insertState(any()) } answers { storedState = firstArg() }
        coEvery { queueDao.getHeap() } answers { storedHeap }
        coEvery { queueDao.nukeHeap() } answers { storedHeap = emptyList() }
        coEvery { queueDao.insertHeap(any()) } answers { storedHeap = firstArg() }
        coEvery { queueDao.getShuffledMapping() } answers { storedMapping }
        coEvery { queueDao.nukeShuffledMapping() } answers { storedMapping = emptyList() }
        coEvery { queueDao.insertShuffledMapping(any()) } answers { storedMapping = firstArg() }

        val original =
            savedState(
                positionMs = 42_424L,
                repeatMode = RepeatMode.TRACK,
                parent = album,
                heap = songs.take(3),
                shuffledMapping = listOf(2, 0, 1),
                index = 1,
                songUid = songs[1].uid,
            )

        assertTrue(repository.saveState(original))
        assertEquals(original, repository.readState())
    }

    private fun stubStoredState(
        state: PlaybackState,
        heap: List<QueueHeapItem> = emptyList(),
        mapping: List<QueueShuffledMappingItem> = emptyList(),
    ) {
        coEvery { stateDao.getState() } returns state
        coEvery { queueDao.getHeap() } returns heap
        coEvery { queueDao.getShuffledMapping() } returns mapping
    }

    private fun savedState(
        positionMs: Long = 0L,
        repeatMode: RepeatMode = RepeatMode.NONE,
        parent: org.oxycblt.musikr.MusicParent? = null,
        heap: List<Song?> = emptyList(),
        shuffledMapping: List<Int> = emptyList(),
        index: Int = -1,
        songUid: Music.UID = uid('s'),
    ) =
        PlaybackStateManager.SavedState(
            positionMs = positionMs,
            repeatMode = repeatMode,
            parent = parent,
            heap = heap,
            shuffledMapping = shuffledMapping,
            index = index,
            songUid = songUid,
        )

    private fun song(): Song =
        mockk { every { uid } returns uid('s') }

    private fun uid(itemChar: Char): Music.UID = Music.UID.auxio(itemChar, UUID.randomUUID())!!
}

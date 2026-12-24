/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackStateManagerTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.state

import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * 纯 JVM 单测：覆盖 [RepeatMode] 的循环/编解码、[RawQueue] 的映射解析，以及 [PlaybackStateManagerImpl]
 * 借助 [PlaybackStateHolder] 驱动的状态镜像、队列变更与 [PlaybackStateManager.Listener] 通知。
 *
 * 由于没有 Robolectric，真实 ExoPlayer 持有者不可用；这里用纯 Kotlin 内存 [FakeStateHolder] 模拟
 * ExoPlaybackStateHolder 的 ack/resolveQueue 契约，不依赖 Android 运行时、JSONObject 或 Uri.parse。
 */
class PlaybackStateManagerTest {
    private lateinit var manager: PlaybackStateManagerImpl
    private lateinit var holder: FakeStateHolder
    private lateinit var listener: RecordingListener

    @Before
    fun setUp() {
        manager = PlaybackStateManagerImpl()
        holder = FakeStateHolder(manager)
        listener = RecordingListener()
        manager.registerStateHolder(holder)
        manager.addListener(listener)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    // --- RepeatMode ---

    @Test
    fun repeatMode_incrementCyclesNoneAllTrack() {
        assertEquals(RepeatMode.ALL, RepeatMode.NONE.increment())
        assertEquals(RepeatMode.TRACK, RepeatMode.ALL.increment())
        assertEquals(RepeatMode.NONE, RepeatMode.TRACK.increment())
    }

    @Test
    fun repeatMode_intCodeRoundTripsForEveryMode() {
        RepeatMode.entries.forEach { mode ->
            assertEquals(mode, RepeatMode.fromIntCode(mode.intCode))
        }
        assertEquals(3, RepeatMode.entries.map { it.intCode }.toSet().size)
    }

    @Test
    fun repeatMode_fromIntCodeRejectsInvalidCodes() {
        assertNull(RepeatMode.fromIntCode(-1))
        assertNull(RepeatMode.fromIntCode(0))
        assertNull(RepeatMode.fromIntCode(IntegerTable.REPEAT_MODE_TRACK + 1))
        assertNull(RepeatMode.fromIntCode(Int.MAX_VALUE))
    }

    // --- RawQueue ---

    @Test
    fun rawQueue_nilIsEmptyAndUnshuffled() {
        val nil = RawQueue.nil()
        assertFalse(nil.isShuffled)
        assertTrue(nil.resolveSongs().isEmpty())
        assertEquals(-1, nil.resolveIndex())
    }

    @Test
    fun rawQueue_resolvesShuffledMappingAndIndex() {
        val heap = listOf(song(), song(), song())
        val shuffled = RawQueue(heap, listOf(2, 0, 1), heapIndex = 0)
        assertTrue(shuffled.isShuffled)
        assertEquals(listOf(heap[2], heap[0], heap[1]), shuffled.resolveSongs())
        assertEquals(1, shuffled.resolveIndex())

        val ordered = RawQueue(heap, emptyList(), heapIndex = 2)
        assertFalse(ordered.isShuffled)
        assertEquals(heap, ordered.resolveSongs())
        assertEquals(2, ordered.resolveIndex())
    }

    // --- PlaybackStateManagerImpl ---

    @Test
    fun play_mirrorsNewPlaybackAndExposesAudioSession() {
        val songs = listOf(song(), song(), song())

        manager.play(TestCommand(song = songs[1], queue = songs, initialPositionMs = 1500L))

        assertEquals(songs, manager.queue)
        assertEquals(1, manager.index)
        assertSame(songs[1], manager.currentSong)
        assertFalse(manager.isShuffled)
        assertNull(manager.parent)
        assertEquals(FakeStateHolder.SESSION_ID, manager.currentAudioSessionId)
        assertEquals(1, listener.newPlaybacks.size)
        assertEquals(songs, listener.newPlaybacks[0].queue)
        assertEquals(1, listener.newPlaybacks[0].index)
        assertTrue(listener.repeatModes.isEmpty())

        manager.updateSongDuration(1000L)
        assertEquals(listOf(songs[1]), listener.songUpdates)

        manager.unregisterStateHolder(holder)
        assertNull(manager.currentAudioSessionId)
    }

    @Test
    fun operationsWithoutStateHolderAreNoOps() {
        val bare = PlaybackStateManagerImpl()
        val s = song()
        bare.play(TestCommand(song = s, queue = listOf(s)))
        bare.next()
        bare.prev()
        bare.goto(0)
        bare.shuffled(true)
        bare.repeatMode(RepeatMode.TRACK)
        bare.playing(true)
        bare.playNext(s)
        bare.addToQueue(s)
        bare.moveQueueItem(0, 1)
        bare.removeQueueItem(0)

        assertTrue(bare.queue.isEmpty())
        assertEquals(-1, bare.index)
        assertNull(bare.currentSong)
        assertFalse(bare.isShuffled)
        assertEquals(RepeatMode.NONE, bare.repeatMode)
        assertNull(bare.toSavedState())
    }

    @Test
    fun next_advancesQueueAndHonorsRepeatModeBoundaries() {
        val songs = listOf(song(), song(), song())
        manager.play(TestCommand(song = songs[0], queue = songs))

        manager.next()
        assertEquals(1, manager.index)
        assertSame(songs[1], manager.currentSong)
        manager.next()
        assertEquals(2, manager.index)

        // NONE: wrap to first song and pause.
        manager.next()
        assertEquals(0, manager.index)
        assertFalse(manager.progression.isPlaying)

        // ALL: wrap to first song and keep playing.
        manager.repeatMode(RepeatMode.ALL)
        assertEquals(RepeatMode.ALL, manager.repeatMode)
        assertEquals(listOf(RepeatMode.ALL), listener.repeatModes)
        manager.next()
        manager.next()
        assertEquals(2, manager.index)
        manager.next()
        assertEquals(0, manager.index)
        assertTrue(manager.progression.isPlaying)

        // TRACK: stay on the current song.
        manager.repeatMode(RepeatMode.TRACK)
        manager.next()
        assertEquals(0, manager.index)
        assertSame(songs[0], manager.currentSong)
        assertEquals(listOf(RepeatMode.ALL, RepeatMode.TRACK), listener.repeatModes)
    }

    @Test
    fun prev_movesBackwardAndStopsAtFirstSong() {
        val songs = listOf(song(), song(), song())
        manager.play(TestCommand(song = songs[2], queue = songs))

        manager.prev()
        assertEquals(1, manager.index)
        manager.prev()
        assertEquals(0, manager.index)
        manager.prev()
        assertEquals(0, manager.index)
        assertSame(songs[0], manager.currentSong)
        assertEquals(
            listOf(1 to true, 0 to true, 0 to true),
            listener.indexMoves,
        )
    }

    @Test
    fun goto_movesToRequestedIndexWithManualFlag() {
        val songs = listOf(song(), song(), song())
        manager.play(TestCommand(song = songs[0], queue = songs))

        manager.goto(2)
        assertSame(songs[2], manager.currentSong)
        manager.goto(1)
        assertSame(songs[1], manager.currentSong)
        assertEquals(listOf(2 to true, 1 to true), listener.indexMoves)
    }

    @Test
    fun shuffled_toggleReordersThenRestoresOriginalQueueOrder() {
        val songs = listOf(song(), song(), song(), song())
        manager.play(TestCommand(song = songs[1], queue = songs))

        manager.shuffled(true)
        assertTrue(manager.isShuffled)
        assertSame(songs[1], manager.currentSong)
        assertEquals(1, manager.index)
        assertNotEquals(songs, manager.queue)
        assertEquals(1, listener.reorders.size)
        assertEquals(songs.size, listener.reorders[0].queue.size)
        assertEquals(1, listener.reorders[0].index)
        assertTrue(listener.reorders[0].isShuffled)

        manager.shuffled(false)
        assertFalse(manager.isShuffled)
        assertEquals(songs, manager.queue)
        assertSame(songs[1], manager.currentSong)
        assertEquals(1, manager.index)
        assertEquals(2, listener.reorders.size)
        assertFalse(listener.reorders[1].isShuffled)
    }

    @Test
    fun playNext_insertsImmediatelyAfterCurrentSong() {
        val songs = listOf(song(), song(), song())
        val insert = song()
        manager.play(TestCommand(song = songs[0], queue = songs))

        manager.playNext(insert)

        assertEquals(listOf(songs[0], insert, songs[1], songs[2]), manager.queue)
        assertEquals(0, manager.index)
        assertSame(songs[0], manager.currentSong)
        assertEquals(
            QueueChange(QueueChange.Type.MAPPING, UpdateInstructions.Add(1, 1)),
            listener.queueChanges.single().change,
        )
    }

    @Test
    fun addToQueue_appendsToEndWithoutChangingCurrentSong() {
        val songs = listOf(song(), song(), song())
        val tail = listOf(song(), song())
        manager.play(TestCommand(song = songs[1], queue = songs))

        manager.addToQueue(tail)

        assertEquals(songs + tail, manager.queue)
        assertEquals(1, manager.index)
        assertSame(songs[1], manager.currentSong)
        assertEquals(
            QueueChange(QueueChange.Type.MAPPING, UpdateInstructions.Add(3, 2)),
            listener.queueChanges.single().change,
        )
    }

    @Test
    fun removeQueueItem_updatesIndexAndReportsChangeType() {
        val songs = listOf(song(), song(), song(), song())
        manager.play(TestCommand(song = songs[2], queue = songs))

        // Removing an item before the current song shifts the index without changing the song.
        manager.removeQueueItem(0)
        assertEquals(listOf(songs[1], songs[2], songs[3]), manager.queue)
        assertEquals(1, manager.index)
        assertSame(songs[2], manager.currentSong)
        assertEquals(
            QueueChange(QueueChange.Type.INDEX, UpdateInstructions.Remove(0, 1)),
            listener.queueChanges[0].change,
        )

        // Removing the current song switches to the next song.
        manager.removeQueueItem(1)
        assertEquals(listOf(songs[1], songs[3]), manager.queue)
        assertEquals(1, manager.index)
        assertSame(songs[3], manager.currentSong)
        assertEquals(
            QueueChange(QueueChange.Type.SONG, UpdateInstructions.Remove(1, 1)),
            listener.queueChanges[1].change,
        )
    }

    @Test
    fun moveQueueItem_reordersAndReportsIndexOrMappingChange() {
        val songs = listOf(song(), song(), song(), song())
        manager.play(TestCommand(song = songs[0], queue = songs))

        manager.moveQueueItem(0, 2)
        assertEquals(listOf(songs[1], songs[2], songs[0], songs[3]), manager.queue)
        assertEquals(2, manager.index)
        assertSame(songs[0], manager.currentSong)
        assertEquals(
            QueueChange(QueueChange.Type.INDEX, UpdateInstructions.Move(0, 2)),
            listener.queueChanges[0].change,
        )

        manager.moveQueueItem(3, 3)
        assertEquals(listOf(songs[1], songs[2], songs[0], songs[3]), manager.queue)
        assertEquals(2, manager.index)
        assertEquals(
            QueueChange(QueueChange.Type.MAPPING, UpdateInstructions.Move(3, 3)),
            listener.queueChanges[1].change,
        )
    }

    @Test
    fun playNextAndAddToQueueWithNoPlaybackStartNewPlayback() {
        val first = song()
        val nextManager = PlaybackStateManagerImpl()
        nextManager.registerStateHolder(FakeStateHolder(nextManager))
        val nextListener = RecordingListener()
        nextManager.addListener(nextListener)

        nextManager.playNext(first)
        assertEquals(listOf(first), nextManager.queue)
        assertEquals(0, nextManager.index)
        assertSame(first, nextManager.currentSong)
        assertEquals(1, nextListener.newPlaybacks.size)
        assertNull(nextListener.newPlaybacks[0].parent)
        assertFalse(nextListener.newPlaybacks[0].isShuffled)

        val second = song()
        val tailManager = PlaybackStateManagerImpl()
        tailManager.registerStateHolder(FakeStateHolder(tailManager))
        val tailListener = RecordingListener()
        tailManager.addListener(tailListener)

        tailManager.addToQueue(second)
        assertEquals(listOf(second), tailManager.queue)
        assertEquals(0, tailManager.index)
        assertSame(second, tailManager.currentSong)
        assertEquals(1, tailListener.newPlaybacks.size)
    }

    @Test
    fun addListener_initializesLateListenerAndRemoveListenerStopsUpdates() {
        val songs = listOf(song(), song())
        manager.play(TestCommand(song = songs[0], queue = songs))
        val late = RecordingListener()

        manager.addListener(late)
        assertEquals(1, late.newPlaybacks.size)
        assertEquals(songs, late.newPlaybacks[0].queue)
        assertEquals(0, late.newPlaybacks[0].index)
        assertEquals(1, late.progressions.size)
        assertEquals(1, late.repeatModes.size)

        manager.repeatMode(RepeatMode.TRACK)
        assertEquals(listOf(RepeatMode.NONE, RepeatMode.TRACK), late.repeatModes)
        manager.endSession()
        assertEquals(1, late.sessionEndedCount)

        manager.removeListener(late)
        manager.repeatMode(RepeatMode.ALL)
        assertEquals(RepeatMode.ALL, manager.repeatMode)
        assertEquals(listOf(RepeatMode.NONE, RepeatMode.TRACK), late.repeatModes)
        assertEquals(1, late.sessionEndedCount)
    }

    @Test
    fun emptyQueueOperationsAreSafeAndRecoverViaPlayNext() {
        manager.next()
        manager.prev()
        manager.goto(0)
        manager.shuffled(true)
        manager.repeatMode(RepeatMode.ALL)
        manager.playNext(emptyList())
        manager.addToQueue(emptyList())
        manager.removeQueueItem(0)
        manager.moveQueueItem(0, 1)
        manager.updateSongDuration(1000L)

        assertTrue(manager.queue.isEmpty())
        assertEquals(-1, manager.index)
        assertNull(manager.currentSong)
        assertNull(manager.toSavedState())

        val s = song()
        manager.playNext(s)
        assertEquals(listOf(s), manager.queue)
        assertEquals(0, manager.index)
        assertSame(s, manager.currentSong)
    }

    private fun song(): Song {
        val uid = Music.UID.auxio('s', UUID.randomUUID())!!
        return mockk<Song>(relaxed = true) { every { this@mockk.uid } returns uid }
    }

    private class TestCommand(
        override val song: Song?,
        override val queue: List<Song>,
        override val parent: MusicParent? = null,
        override val shuffled: Boolean = false,
        override val initialPositionMs: Long = 0L,
    ) : PlaybackCommand

    private data class NewPlaybackEvent(
        val parent: MusicParent?,
        val queue: List<Song>,
        val index: Int,
        val isShuffled: Boolean,
    )

    private data class QueueChangedEvent(
        val queue: List<Song>,
        val index: Int,
        val change: QueueChange,
    )

    private data class QueueReorderedEvent(
        val queue: List<Song>,
        val index: Int,
        val isShuffled: Boolean,
    )

    private class RecordingListener : PlaybackStateManager.Listener {
        val indexMoves = mutableListOf<Pair<Int, Boolean>>()
        val queueChanges = mutableListOf<QueueChangedEvent>()
        val reorders = mutableListOf<QueueReorderedEvent>()
        val newPlaybacks = mutableListOf<NewPlaybackEvent>()
        val progressions = mutableListOf<Progression>()
        val repeatModes = mutableListOf<RepeatMode>()
        val songUpdates = mutableListOf<Song>()
        var sessionEndedCount = 0

        override fun onIndexMoved(index: Int, manual: Boolean) {
            indexMoves.add(index to manual)
        }

        override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
            queueChanges.add(QueueChangedEvent(queue, index, change))
        }

        override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
            reorders.add(QueueReorderedEvent(queue, index, isShuffled))
        }

        override fun onNewPlayback(
            parent: MusicParent?,
            queue: List<Song>,
            index: Int,
            isShuffled: Boolean,
        ) {
            newPlaybacks.add(NewPlaybackEvent(parent, queue, index, isShuffled))
        }

        override fun onProgressionChanged(progression: Progression) {
            progressions.add(progression)
        }

        override fun onRepeatModeChanged(repeatMode: RepeatMode) {
            repeatModes.add(repeatMode)
        }

        override fun onSessionEnded() {
            sessionEndedCount++
        }

        override fun onSongUpdated(song: Song) {
            songUpdates.add(song)
        }
    }

    /**
     * 纯 JVM 的 [PlaybackStateHolder] 替身：维护有序队列、随机映射与重复模式边界，并通过 [ack] 同步
     * 镜像回 [PlaybackStateManagerImpl]，行为对齐 ExoPlaybackStateHolder 的持有者契约。
     */
    private class FakeStateHolder(private val manager: PlaybackStateManagerImpl) :
        PlaybackStateHolder {
        private var queueState = mutableListOf<Song>()
        private var savedOrder = emptyList<Song>()
        private var index = -1
        private var isShuffled = false
        private var isPlaying = false

        override var progression: Progression = Progression.nil()
        override var repeatMode: RepeatMode = RepeatMode.NONE
        override var parent: MusicParent? = null
        override val audioSessionId: Int = SESSION_ID

        override fun resolveQueue(): RawQueue =
            RawQueue(
                heap = queueState.toList(),
                shuffledMapping = if (isShuffled) queueState.indices.toList() else emptyList(),
                heapIndex = index,
            )

        override fun newPlayback(command: PlaybackCommand) {
            parent = command.parent
            queueState = command.queue.toMutableList()
            savedOrder = queueState.toList()
            index = command.song?.let { queueState.indexOf(it) } ?: if (queueState.isEmpty()) -1 else 0
            isShuffled = false
            isPlaying = true
            progression = Progression.from(true, true, command.initialPositionMs)
            if (command.shuffled) {
                isShuffled = true
                shuffleAnchored()
            }
            manager.ack(this, StateAck.NewPlayback)
        }

        override fun playing(playing: Boolean) {
            setPlaying(playing, 0L)
        }

        override fun seekTo(positionMs: Long) {
            setPlaying(isPlaying, positionMs)
        }

        override fun repeatMode(repeatMode: RepeatMode) {
            this.repeatMode = repeatMode
            manager.ack(this, StateAck.RepeatModeChanged)
        }

        override fun next() {
            if (queueState.isNotEmpty()) {
                when (repeatMode) {
                    RepeatMode.TRACK -> Unit
                    RepeatMode.NONE, RepeatMode.ALL -> {
                        if (index < queueState.lastIndex) {
                            index++
                        } else {
                            index = 0
                            setPlaying(repeatMode == RepeatMode.ALL, 0L)
                        }
                    }
                }
            }
            manager.ack(this, StateAck.IndexMoved(manual = true))
        }

        override fun prev() {
            if (queueState.isNotEmpty() && index > 0) {
                index--
            }
            manager.ack(this, StateAck.IndexMoved(manual = true))
        }

        override fun goto(index: Int) {
            if (queueState.isNotEmpty() && index in queueState.indices) {
                this.index = index
            }
            manager.ack(this, StateAck.IndexMoved(manual = true))
        }

        override fun playNext(songs: List<Song>, ack: StateAck.PlayNext) {
            if (songs.isNotEmpty()) {
                val insertAt = (index + 1).coerceAtMost(queueState.size)
                queueState.addAll(insertAt, songs)
                if (!isShuffled) savedOrder = queueState.toList()
            }
            manager.ack(this, ack)
        }

        override fun addToQueue(songs: List<Song>, ack: StateAck.AddToQueue) {
            if (songs.isNotEmpty()) {
                queueState.addAll(songs)
                if (!isShuffled) savedOrder = queueState.toList()
            }
            manager.ack(this, ack)
        }

        override fun move(from: Int, to: Int, ack: StateAck.Move) {
            if (from in queueState.indices && to in queueState.indices) {
                val currentSong = queueState.getOrNull(index)
                val moved = queueState.removeAt(from)
                queueState.add(to, moved)
                index = currentSong?.let { queueState.indexOf(it) } ?: -1
                if (!isShuffled) savedOrder = queueState.toList()
            }
            manager.ack(this, ack)
        }

        override fun remove(at: Int, ack: StateAck.Remove) {
            if (at in queueState.indices) {
                val currentSong = queueState.getOrNull(index)
                queueState.removeAt(at)
                val survivingIndex = currentSong?.let { queueState.indexOf(it) } ?: -1
                index =
                    when {
                        queueState.isEmpty() -> -1
                        survivingIndex >= 0 -> survivingIndex
                        else -> at.coerceIn(0, queueState.lastIndex)
                    }
                if (!isShuffled) savedOrder = queueState.toList()
            }
            manager.ack(this, ack)
        }

        override fun shuffled(shuffled: Boolean) {
            if (shuffled != isShuffled) {
                val currentSong = queueState.getOrNull(index)
                if (shuffled) {
                    savedOrder = queueState.toList()
                    shuffleAnchored()
                } else {
                    val retained = savedOrder.filter { it in queueState }
                    val remainder = queueState.filter { it !in retained }
                    queueState = (retained + remainder).toMutableList()
                    index = currentSong?.let { queueState.indexOf(it) } ?: -1
                }
                isShuffled = shuffled
            }
            manager.ack(this, StateAck.QueueReordered)
        }

        override fun handleDeferred(action: DeferredPlayback) = false

        override fun applySavedState(
            parent: MusicParent?,
            rawQueue: RawQueue,
            positionMs: Long,
            repeatMode: RepeatMode,
            ack: StateAck.NewPlayback?,
        ) {
            this.parent = parent
            queueState = rawQueue.resolveSongs().toMutableList()
            savedOrder = rawQueue.heap.toList()
            index = rawQueue.resolveIndex()
            isShuffled = rawQueue.isShuffled
            this.repeatMode = repeatMode
            progression = Progression.from(isPlaying, isPlaying, positionMs)
            ack?.let { manager.ack(this, it) }
        }

        override fun endSession() {
            playing(false)
            manager.ack(this, StateAck.SessionEnded)
        }

        override fun reset(ack: StateAck.NewPlayback) {
            queueState.clear()
            savedOrder = emptyList()
            index = -1
            isShuffled = false
            parent = null
            progression = Progression.nil()
            manager.ack(this, ack)
        }

        private fun setPlaying(playing: Boolean, positionMs: Long) {
            isPlaying = playing
            progression = Progression.from(playing, playing, positionMs)
            manager.ack(this, StateAck.ProgressionChanged)
        }

        /** 保持当前歌曲锚定在原位，确定性地轮转其余歌曲，保证可重复断言。 */
        private fun shuffleAnchored() {
            if (queueState.size <= 1 || index < 0) return
            val currentSong = queueState[index]
            val others = queueState.filterIndexed { i, _ -> i != index }
            val rotated = if (others.size > 1) others.drop(1) + others.first() else others
            queueState = (rotated.take(index) + currentSong + rotated.drop(index)).toMutableList()
        }

        companion object {
            const val SESSION_ID = 42
        }
    }
}

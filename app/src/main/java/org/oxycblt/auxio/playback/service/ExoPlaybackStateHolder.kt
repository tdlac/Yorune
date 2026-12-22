/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * ExoPlaybackStateHolder.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.oxycblt.auxio.R
import org.oxycblt.auxio.image.ImageSettings
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.SpeakerMuteState
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.playback.equalizer.EqualizerController
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.persist.PersistenceRepository
import org.oxycblt.auxio.playback.replaygain.ReplayGainAudioProcessor
import org.oxycblt.auxio.playback.shouldMuteOnSpeaker
import org.oxycblt.auxio.playback.state.DeferredPlayback
import org.oxycblt.auxio.playback.state.PlaybackCommand
import org.oxycblt.auxio.playback.state.PlaybackStateHolder
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.playback.state.RawQueue
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.state.ShuffleMode
import org.oxycblt.auxio.playback.state.StateAck
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

@OptIn(UnstableApi::class)
class ExoPlaybackStateHolder(
    private val context: Context,
    private val player: ExoPlayer,
    private val playbackManager: PlaybackStateManager,
    private val persistenceRepository: PersistenceRepository,
    private val playbackSettings: PlaybackSettings,
    private val commandFactory: PlaybackCommand.Factory,
    private val replayGainProcessors: List<ReplayGainAudioProcessor>,
    private val musicRepository: MusicRepository,
    private val imageSettings: ImageSettings,
    private val lyricRepository: LyricRepository,
    private val listenStats: ListenStatsStore,
    private val speakerMuteState: SpeakerMuteState,
    private val equalizerController: EqualizerController,
    private val workProgress: WorkProgressStore,
    private val audioClipStore: org.oxycblt.auxio.playback.clip.AudioClipStore,
) :
    PlaybackStateHolder,
    Player.Listener,
    MusicRepository.UpdateListener,
    PlaybackSettings.Listener,
    ImageSettings.Listener {
    private val saveJob = Job()
    private val saveScope = CoroutineScope(Dispatchers.IO + saveJob)
    private val restoreScope = CoroutineScope(Dispatchers.IO + saveJob)
    private var currentSaveJob: Job? = null
    private var openAudioEffectSession = false

    private val lyricJob = Job()
    private val lyricScope = CoroutineScope(Dispatchers.Main + lyricJob)
    private var fetchLyricJob: Job? = null
    private var prefetchLyricJob: Job? = null
    private var lyricTimerJob: Job? = null
    private var clipMonitorJob: Job? = null
    private var currentLyric: Lyric = Lyric()
    private var currentSongUid: org.oxycblt.musikr.Music.UID? = null
    private var loadedLyricSongUid: org.oxycblt.musikr.Music.UID? = null
    private var lastLoggedLyricLine: LyricLine? = null

    /**
     * Listening statistics are accrued here, not in the UI: the 100ms position flow in
     * PlaybackViewModel stops when the last screen goes away, and listening does not.
     */
    private val statsJob = Job()
    private val statsScope = CoroutineScope(Dispatchers.Main + statsJob)
    private var statsTimerJob: Job? = null

    /**
     * The song whose listen has not been logged yet. A transition that happens while the player is
     * paused is not a listen: the cold start queue restore lands on a stale item and immediately
     * transitions to the real one, and only the second of the two is ever heard.
     */
    private var statsPendingUid: org.oxycblt.musikr.Music.UID? = null

    private val _currentLyricLine = MutableStateFlow<LyricLine?>(null)
    val currentLyricLine: StateFlow<LyricLine?> = _currentLyricLine.asStateFlow()

    var sessionOngoing = false
        private set

    /**
     * The position each [Song] was at when it was skipped away from. ExoPlayer does not remember
     * positions per media item, so seeking back into a queue item always lands on 0 without this.
     * Scoped to this playback session, and keyed by [org.oxycblt.musikr.Music.UID] since queue
     * reconstruction invalidates indices.
     */
    private val rememberedPositions = hashMapOf<org.oxycblt.musikr.Music.UID, Long>()

    private val muteJob = Job()
    private val muteScope = CoroutineScope(Dispatchers.Main + muteJob)
    private val audioRouteMonitor = AudioRouteMonitor(context) { updateSpeakerMute() }

    /** Whether the silence applied by [updateSpeakerMute] is currently in effect. */
    private var speakerMuted = false

    fun attach() {
        playbackManager.registerStateHolder(this)
        musicRepository.addUpdateListener(this)
        player.addListener(this)
        replayGainProcessors.forEach { it.attach() }
        equalizerController.attach(player.audioSessionId)
        player.setPlaybackSpeed(playbackSettings.playbackSpeed)
        playbackSettings.registerListener(this)
        imageSettings.registerListener(this)
        muteScope.launch { speakerMuteState.speakerAllowed.collect { updateSpeakerMute() } }
        lyricScope.launch {
            lyricRepository.currentLyric.collect { lyric ->
                currentLyric = lyric ?: Lyric()
                updateLyricLine(force = true)
            }
        }
        audioRouteMonitor.attach()
        onSongChanged(player.currentMediaItem?.song)
        updateLyricTimer(player.isPlaying)
        updateListenTimer(player.isPlaying)
        startClipMonitor()
    }

    private fun startClipMonitor() {
        clipMonitorJob?.cancel()
        clipMonitorJob =
            lyricScope.launch {
                while (isActive) {
                    delay(200)
                    if (!player.isPlaying) continue
                    val session = audioClipStore.activeSession.value ?: continue
                    val clip = session.currentClip ?: continue
                    val curSongUid = player.currentMediaItem?.song?.uid?.toString()
                    if (curSongUid != clip.songUid) {
                        audioClipStore.clearSession()
                        continue
                    }
                    val pos = player.currentPosition
                    if (pos >= clip.endMs) {
                        if (session.loopSingle) {
                            player.seekTo(clip.startMs)
                        } else {
                            val next = audioClipStore.advanceSession()
                            if (next == null) {
                                player.pause()
                            } else if (next.songUid == curSongUid) {
                                player.seekTo(next.startMs)
                            } else {
                                val nextSong =
                                    musicRepository.library?.songs?.firstOrNull {
                                        it.uid.toString() == next.songUid
                                    }
                                if (nextSong != null) {
                                    commandFactory.song(nextSong, ShuffleMode.OFF)?.let { cmd ->
                                        playbackManager.play(cmd)
                                    }
                                    delay(300)
                                    player.seekTo(next.startMs)
                                } else {
                                    audioClipStore.clearSession()
                                    player.pause()
                                }
                            }
                        }
                    }
                }
            }
    }

    fun release() {
        recordProgress()
        saveJob.cancel()
        prefetchLyricJob?.cancel()
        lyricJob.cancel()
        muteJob.cancel()
        audioRouteMonitor.release()
        speakerMuteState.publishMuted(false)
        statsTimerJob?.cancel()
        statsJob.cancel()
        listenStats.flushNow()
        playbackManager.unregisterStateHolder(this)
        musicRepository.removeUpdateListener(this)
        player.removeListener(this)
        replayGainProcessors.forEach { it.release() }
        equalizerController.release()
        imageSettings.unregisterListener(this)
        playbackSettings.unregisterListener(this)
        player.release()
    }

    override var parent: MusicParent? = null
        private set

    override val progression: Progression
        get() {
            val mediaItem = player.currentMediaItem ?: return Progression.nil()
            val song = mediaItem.song
            val playerDur = player.duration.takeIf { it > 0 && it != C.TIME_UNSET }
            val songDur = song?.durationMs?.takeIf { it > 0 }
            val duration =
                playerDur
                    ?: songDur
                    ?: (mediaItem.mediaMetadata.extras?.getLong("durationMs")?.takeIf { it > 0 }
                        ?: 0L)
            val rawPosition = player.currentPosition.coerceAtLeast(0)
            val clampedPosition =
                if (duration > 0) rawPosition.coerceAtMost(duration) else rawPosition
            return Progression.from(player.playWhenReady, player.isPlaying, clampedPosition)
        }

    override val repeatMode
        get() =
            when (val repeatMode = player.repeatMode) {
                Player.REPEAT_MODE_OFF -> RepeatMode.NONE
                Player.REPEAT_MODE_ONE -> RepeatMode.TRACK
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> throw IllegalStateException("Unknown repeat mode: $repeatMode")
            }

    override val audioSessionId: Int
        get() = player.audioSessionId

    override fun resolveQueue(): RawQueue {
        val library =
            musicRepository.library
                // No library, cannot do anything.
                ?: return RawQueue(emptyList(), emptyList(), 0)
        val heap = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val shuffledMapping =
            if (player.shuffleModeEnabled) {
                player.unscrambleQueueIndices()
            } else {
                emptyList()
            }
        return RawQueue(heap.mapNotNull { it.song }, shuffledMapping, player.currentMediaItemIndex)
    }

    override fun handleDeferred(action: DeferredPlayback): Boolean {
        val library =
            musicRepository.library?.takeIf { !it.empty() }
                // No library, cannot do anything.
                ?: return false

        when (action) {
            // Restore state -> Start a new restoreState job
            is DeferredPlayback.RestoreState -> {
                L.d("Restoring playback state")
                restoreScope.launch {
                    val state = persistenceRepository.readState()
                    withContext(Dispatchers.Main) {
                        if (state != null) {
                            // Apply the saved state on the main thread to prevent code expecting
                            // state updates on the main thread from crashing.
                            playbackManager.applySavedState(state, false)
                            if (action.play) {
                                playbackManager.playing(true)
                            }
                        } else if (action.fallback != null) {
                            playbackManager.playDeferred(action.fallback)
                        }
                    }
                }
            }
            // Shuffle all -> Start new playback from all songs
            is DeferredPlayback.ShuffleAll -> {
                L.d("Shuffling all tracks")
                playbackManager.play(
                    requireNotNull(commandFactory.all(ShuffleMode.ON)) {
                        "Invalid playback parameters"
                    }
                )
            }
            // Open -> Try to find the Song for the given file and then play it from all songs
            is DeferredPlayback.Open -> {
                L.d("Opening specified file")
                context.applicationContext.contentResolver
                    .query(
                        action.uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )
                    ?.use { cursor ->
                        val displayNameIndex =
                            cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)
                        if (cursor.moveToFirst()) {
                            val displayName = cursor.getString(displayNameIndex)
                            val size = cursor.getLong(sizeIndex)
                            val song =
                                library.songs.find {
                                    it.path.name == displayName && it.size == size
                                }
                            if (song != null) {
                                val command =
                                    requireNotNull(
                                        commandFactory.songFromAll(song, ShuffleMode.IMPLICIT)
                                    ) {
                                        "Invalid playback command"
                                    }
                                playbackManager.play(command)
                            }
                        }
                    }
            }
        }

        return true
    }

    private fun prepareIfIdle() {
        if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
    }

    override fun playing(playing: Boolean) {
        if (playing) {
            prepareIfIdle()
        }
        player.playWhenReady = playing
    }

    override fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
        deferSave()
        updateLyricLine()
        // Ack handled w/ExoPlayer events
    }

    override fun repeatMode(repeatMode: RepeatMode) {
        player.repeatMode =
            when (repeatMode) {
                RepeatMode.NONE -> Player.REPEAT_MODE_OFF
                RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                RepeatMode.TRACK -> Player.REPEAT_MODE_ONE
            }
        updatePauseOnRepeat()
        playbackManager.ack(this, StateAck.RepeatModeChanged)
        deferSave()
    }

    override fun newPlayback(command: PlaybackCommand) {
        // Must run before setMediaItems discards the current item.
        val previousUid = rememberCurrentPosition()
        parent = command.parent
        player.shuffleModeEnabled = command.shuffled
        player.setMediaItems(command.queue.map { it.buildMediaItem() })
        val startIndex =
            command.song
                ?.let { command.queue.indexOf(it) }
                .also { check(it != -1) { "Start song not in queue" } }
        if (command.shuffled) {
            player.setShuffleOrder(BetterShuffleOrder(command.queue.size, startIndex ?: -1))
        }
        val target = startIndex ?: player.currentTimeline.getFirstWindowIndex(command.shuffled)
        val startPositionMs = command.initialPositionMs.takeIf { it > 0 }
        player.seekTo(target, startPositionMs ?: C.TIME_UNSET)
        player.prepare()
        player.play()
        // An explicit resume point wins over the position remembered within this session.
        if (startPositionMs == null) {
            resumeRememberedPosition(previousUid)
        }
        playbackManager.ack(this, StateAck.NewPlayback)
        deferSave()
    }

    override fun shuffled(shuffled: Boolean) {
        player.setShuffleModeEnabled(shuffled)
        if (player.shuffleModeEnabled) {
            // Have to manually refresh the shuffle seed and anchor it to the new current songs
            player.setShuffleOrder(
                BetterShuffleOrder(player.mediaItemCount, player.currentMediaItemIndex)
            )
        }
        playbackManager.ack(this, StateAck.QueueReordered)
        deferSave()
    }

    /**
     * Saves the current song and position as this work's resume point, independently of the single
     * persisted queue. Safe to call at any time; missing items are simply ignored.
     */
    private fun recordProgress() {
        if (!playbackSettings.rememberPosition) return
        val song = player.currentMediaItem?.song ?: return
        workProgress.recordPosition(song.album, song, player.currentPosition.coerceAtLeast(0L))
    }

    /**
     * Stores where the currently played [Song] was, to be resumed later. Must be called before the
     * player moves to another item.
     *
     * @return The [org.oxycblt.musikr.Music.UID] of the song that was left, or null if the player
     *   has no current item.
     */
    private fun rememberCurrentPosition(): org.oxycblt.musikr.Music.UID? {
        recordProgress()
        val song = player.currentMediaItem?.song ?: return null

        if (!playbackSettings.rememberPosition) return song.uid

        val positionMs = player.currentPosition
        val durationMs = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: song.durationMs

        // Forget the head and the tail of a song. The head is trivially resumed at 0, and resuming
        // into the tail would immediately advance the queue again.
        if (
            positionMs < MIN_REMEMBERED_POSITION_MS ||
                (durationMs > 0 && positionMs > durationMs - MIN_REMEMBERED_POSITION_MS)
        ) {
            rememberedPositions.remove(song.uid)
            return song.uid
        }

        rememberedPositions[song.uid] = positionMs
        return song.uid
    }

    /**
     * Seeks the newly reached [Song] back to the position it was previously skipped away from, if
     * any.
     *
     * @param previousUid The [org.oxycblt.musikr.Music.UID] left by [rememberCurrentPosition]. The
     *   same song is not resumed, which keeps rewind-on-prev and re-tapping the current song
     *   working like before.
     */
    private fun resumeRememberedPosition(previousUid: org.oxycblt.musikr.Music.UID?) {
        if (!playbackSettings.rememberPosition) return

        val song = player.currentMediaItem?.song ?: return
        if (song.uid == previousUid) return

        val positionMs = rememberedPositions[song.uid] ?: return
        if (abs(player.currentPosition - positionMs) <= 1000L) return

        L.d("ExoPlayer: resuming ${song.name.raw} at ${positionMs}ms")
        player.seekTo(positionMs)
    }

    override fun next() {
        prepareIfIdle()
        val previousUid = rememberCurrentPosition()
        // Replicate the old pseudo-circular queue behavior when no repeat option is implemented.
        // Basically, you can't skip back and wrap around the queue, but you can skip forward and
        // wrap around the queue, albeit playback will be paused.
        if (player.repeatMode == Player.REPEAT_MODE_ALL || player.hasNextMediaItem()) {
            player.seekToNext()
            if (!playbackSettings.rememberPause) {
                player.play()
            }
        } else {
            player.seekTo(
                player.currentTimeline.getFirstWindowIndex(player.shuffleModeEnabled),
                C.TIME_UNSET,
            )
            // TODO: Dislike the UX implications of this, I feel should I bite the bullet
            //  and switch to dynamic skip enable/disable?
            if (!playbackSettings.rememberPause) {
                player.pause()
            }
        }
        resumeRememberedPosition(previousUid)
        playbackManager.ack(this, StateAck.IndexMoved(manual = true))
        deferSave()
    }

    override fun prev() {
        prepareIfIdle()
        val previousUid = rememberCurrentPosition()
        if (playbackSettings.rewindWithPrev) {
            // Media3's 3 second default cannot be configured here, and drama tracks are long, so
            // implement the rewind window directly: restart the current track unless the listener
            // is already near its start, in which case go back one track.
            if (player.currentPosition > playbackSettings.prevRewindWindowMs) {
                player.seekTo(0)
            } else if (player.hasPreviousMediaItem()) {
                player.seekToPreviousMediaItem()
            } else {
                player.seekTo(0)
            }
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            player.seekTo(0)
        }
        if (!playbackSettings.rememberPause) {
            player.play()
        }
        resumeRememberedPosition(previousUid)
        playbackManager.ack(this, StateAck.IndexMoved(manual = true))
        deferSave()
    }

    override fun goto(index: Int) {
        prepareIfIdle()
        val indices = player.unscrambleQueueIndices()
        if (indices.isEmpty()) {
            return
        }

        val previousUid = rememberCurrentPosition()
        val trueIndex = indices[index]
        player.seekTo(trueIndex, C.TIME_UNSET) // Handles remaining custom logic
        if (!playbackSettings.rememberPause) {
            player.play()
        }
        resumeRememberedPosition(previousUid)
        playbackManager.ack(this, StateAck.IndexMoved(manual = true))
        deferSave()
    }

    override fun playNext(songs: List<Song>, ack: StateAck.PlayNext) {
        val currTimeline = player.currentTimeline
        val nextIndex =
            if (currTimeline.isEmpty) {
                C.INDEX_UNSET
            } else {
                currTimeline.getNextWindowIndex(
                    player.currentMediaItemIndex,
                    Player.REPEAT_MODE_OFF,
                    player.shuffleModeEnabled,
                )
            }

        if (nextIndex == C.INDEX_UNSET) {
            player.addMediaItems(songs.map { it.buildMediaItem() })
        } else {
            player.addMediaItems(nextIndex, songs.map { it.buildMediaItem() })
        }
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun addToQueue(songs: List<Song>, ack: StateAck.AddToQueue) {
        player.addMediaItems(songs.map { it.buildMediaItem() })
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun move(from: Int, to: Int, ack: StateAck.Move) {
        val indices = player.unscrambleQueueIndices()
        if (indices.isEmpty()) {
            return
        }

        val trueFrom = indices[from]
        val trueTo = indices[to]
        // ExoPlayer does not actually update it's ShuffleOrder when moving items. Retain a
        // semblance of "normalcy" by doing a weird no-op swap that actually moves the item.
        when {
            trueFrom > trueTo -> {
                player.moveMediaItem(trueFrom, trueTo)
                player.moveMediaItem(trueTo + 1, trueFrom)
            }
            trueTo > trueFrom -> {
                player.moveMediaItem(trueFrom, trueTo)
                player.moveMediaItem(trueTo - 1, trueFrom)
            }
        }
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun remove(at: Int, ack: StateAck.Remove) {
        val indices = player.unscrambleQueueIndices()
        if (indices.isEmpty()) {
            return
        }

        val trueIndex = indices[at]
        val songWillChange = player.currentMediaItemIndex == trueIndex
        player.removeMediaItem(trueIndex)
        if (songWillChange && !playbackSettings.rememberPause) {
            player.play()
        }
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun applySavedState(
        parent: MusicParent?,
        rawQueue: RawQueue,
        positionMs: Long,
        repeatMode: RepeatMode,
        ack: StateAck.NewPlayback?,
    ) {
        var sendNewPlaybackEvent = false
        var shouldSeek = false
        if (this.parent != parent) {
            this.parent = parent
            sendNewPlaybackEvent = true
        }
        if (rawQueue != resolveQueue()) {
            player.setMediaItems(rawQueue.heap.map { it.buildMediaItem() })
            if (rawQueue.isShuffled) {
                player.shuffleModeEnabled = true
                player.setShuffleOrder(BetterShuffleOrder(rawQueue.shuffledMapping.toIntArray()))
            } else {
                player.shuffleModeEnabled = false
            }
            player.seekTo(rawQueue.heapIndex, C.TIME_UNSET)
            player.prepare()
            player.pause()
            sendNewPlaybackEvent = true
            shouldSeek = true
        }

        repeatMode(repeatMode)
        // See if we differ by more than a second. This allows us to avoid a meaningless seek
        // in the case of a "tight restore" (i.e music was reloaded).
        // In the case that this is a false positive, it's not very percievable (at least compared
        // to skipping when updating the library).
        // TODO: Introduce a better state management system rather than do something finicky like
        // this.
        if (shouldSeek || abs(player.currentPosition - positionMs) > 1000L) {
            player.seekTo(positionMs)
        }

        if (sendNewPlaybackEvent) {
            ack?.let { playbackManager.ack(this, it) }
        }
    }

    override fun endSession() {
        // This session has ended, so we need to reset this flag for when the next
        // session starts.
        playbackManager.playing(false)
        save {
            // User could feasibly start playing again if they were fast enough, so
            // we need to avoid stopping the foreground state if that's the case.
            if (!playbackManager.progression.isPlaying) {
                sessionOngoing = false
                playbackManager.ack(this, StateAck.SessionEnded)
            }
        }
    }

    override fun reset(ack: StateAck.NewPlayback) {
        player.setMediaItems(listOf())
        playbackManager.ack(this, ack)
        deferSave()
    }

    // --- PLAYER OVERRIDES ---

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        super.onPlayWhenReadyChanged(playWhenReady, reason)

        if (player.playWhenReady) {
            // Mark that we have started playing so that the notification can now be posted.
            L.d("Player has started playing")
            sessionOngoing = true
            // Re-check the route immediately: some devices never deliver a device callback for
            // bluetooth, and this is the last moment before audio reaches the speaker.
            updateSpeakerMute()
            if (!openAudioEffectSession) {
                // Convention to start an audioeffect session on play/pause rather than
                // start/stop
                L.d("Opening audio effect session")
                broadcastAudioEffectAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                openAudioEffectSession = true
            }
        } else if (openAudioEffectSession) {
            // Make sure to close the audio session when we stop playback.
            L.d("Closing audio effect session")
            broadcastAudioEffectAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            openAudioEffectSession = false
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)

        if (playbackState == Player.STATE_READY) {
            checkAndCorrectDuration()
        }

        if (playbackState == Player.STATE_ENDED && player.repeatMode == Player.REPEAT_MODE_OFF) {
            goto(0)
            player.pause()
        }
    }

    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
        super.onTimelineChanged(timeline, reason)
        checkAndCorrectDuration()
    }

    private fun checkAndCorrectDuration() {
        val realDuration = player.duration
        if (realDuration > 0 && realDuration != C.TIME_UNSET) {
            val currSong = player.currentMediaItem?.song ?: playbackManager.currentSong
            // 不在这里改写 currSong.durationMs：那会让 PlaybackStateManager.updateSongDuration 的
            // "时长是否变化"守卫短路，onSongUpdated 永远广播不到 UI
            if (currSong != null && currSong.durationMs != realDuration) {
                L.d(
                    "ExoPlayer: correcting duration for ${currSong.name.raw}: ${currSong.durationMs}ms -> ${realDuration}ms"
                )
                playbackManager.updateSongDuration(realDuration)
                playbackManager.ack(this, StateAck.ProgressionChanged)
                saveScope.launch { musicRepository.updateSongDuration(currSong, realDuration) }
            }
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        super.onPositionDiscontinuity(oldPosition, newPosition, reason)

        // A song that ended on its own has no position worth resuming. Our own skip operations
        // clear entries through rememberCurrentPosition, but this one never goes through them.
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
            oldPosition.mediaItem?.song?.let { rememberedPositions.remove(it.uid) }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        super.onMediaItemTransition(mediaItem, reason)

        onSongChanged(mediaItem?.song)

        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            playbackManager.ack(this, StateAck.IndexMoved(manual = false))
            deferSave()
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        super.onEvents(player, events)

        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            onSongChanged(player.currentMediaItem?.song)
        }
        if (
            events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_TIMELINE_CHANGED)
        ) {
            if (player.playbackState == Player.STATE_READY) {
                checkAndCorrectDuration()
            }
        }
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
            updateLyricTimer(player.isPlaying)
            updateListenTimer(player.isPlaying)
            if (player.isPlaying) {
                // The effect can only bind once the output has a live audio track, so this is the
                // first point where a failed attach (e.g. before playback) can be retried.
                equalizerController.attach(audioSessionId)
                creditListenStatsSong()
            }
        }
        if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {
            updateLyricLine()
        }

        // So many actions trigger progression changes that it becomes easier just to handle it
        // in an ExoPlayer callback anyway. This doesn't really cause issues anywhere.
        if (
            events.containsAny(
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
            )
        ) {
            L.d("Player state changed, must synchronize state")
            playbackManager.ack(this, StateAck.ProgressionChanged)
        }
    }

    /**
     * Log the start of a listen, exactly once per listen. A single transition reaches
     * [onSongChanged] twice — from onMediaItemTransition and from the matching
     * EVENT_MEDIA_ITEM_TRANSITION in onEvents — and the pending key absorbs both, since the second
     * call finds nothing left to credit. Logging is deferred until the player actually plays, so a
     * skip made while paused costs nothing and a track that only starts after buffering is still
     * counted, once.
     */
    private fun markListenStatsSong(song: Song?) {
        val uid = song?.uid
        if (uid == statsPendingUid) {
            return
        }
        statsPendingUid = uid
        if (song != null && player.isPlaying) {
            creditListenStatsEvent(song)
        }
    }

    /** Credit the pending song, if any. Called when playback actually starts. */
    private fun creditListenStatsSong() {
        val uid = statsPendingUid ?: return
        val song = player.currentMediaItem?.song ?: return
        if (song.uid != uid) {
            return
        }
        creditListenStatsEvent(song)
    }

    private fun creditListenStatsEvent(song: Song) {
        statsPendingUid = null
        if (playbackSettings.rememberPosition) {
            workProgress.markHeard(song.album, song)
        }
        if (!playbackSettings.recordListenStats) {
            return
        }
        listenStats.recordPlay(song)
    }

    private fun onSongChanged(song: Song?) {
        markListenStatsSong(song)
        if (song == null) {
            fetchLyricJob?.cancel()
            prefetchLyricJob?.cancel()
            currentSongUid = null
            loadedLyricSongUid = null
            currentLyric = Lyric()
            lastLoggedLyricLine = null
            _currentLyricLine.value = null
            lyricRepository.clearCurrentLyric()
            return
        }
        val requestedUid = song.uid
        if (
            requestedUid == currentSongUid &&
                (fetchLyricJob?.isActive == true || loadedLyricSongUid == requestedUid)
        ) {
            return
        }
        currentSongUid = requestedUid
        loadedLyricSongUid = null
        fetchLyricJob?.cancel()
        prefetchLyricJob?.cancel()
        currentLyric = Lyric()
        lastLoggedLyricLine = null
        _currentLyricLine.value = null
        org.oxycblt.auxio.playback.PlaybackHistoryManager.recordSong(context, requestedUid)

        val cachedBundle = lyricRepository.getCachedBundle(song)
        if (cachedBundle != null) {
            loadedLyricSongUid = requestedUid
            lyricRepository.setCurrentBundle(cachedBundle)
            scheduleUpcomingLyricPrefetch(requestedUid)
            return
        }

        lyricRepository.beginLoading()
        fetchLyricJob =
            lyricScope.launch {
                val bundle = lyricRepository.getLyricBundle(song)
                if (currentSongUid == requestedUid) {
                    loadedLyricSongUid = requestedUid
                    lyricRepository.setCurrentBundle(bundle)
                    scheduleUpcomingLyricPrefetch(requestedUid)
                }
            }
    }

    private fun scheduleUpcomingLyricPrefetch(activeUid: org.oxycblt.musikr.Music.UID) {
        val count = player.mediaItemCount
        val currentIdx = player.currentMediaItemIndex
        if (count <= 0 || currentIdx < 0) return

        val upcoming = mutableListOf<Song>()
        for (offset in 1..2) {
            val nextIdx = currentIdx + offset
            if (nextIdx >= count) break
            val nextSong = player.getMediaItemAt(nextIdx).song ?: continue
            if (nextSong.uid != activeUid && lyricRepository.getCachedBundle(nextSong) == null) {
                upcoming.add(nextSong)
            }
        }
        if (upcoming.isEmpty()) return

        prefetchLyricJob =
            lyricScope.launch(Dispatchers.IO) {
                for (nextSong in upcoming) {
                    if (!isActive || currentSongUid != activeUid) break
                    lyricRepository.prefetchLyricBundle(nextSong)
                }
            }
    }

    private fun updateLyricTimer(isPlaying: Boolean) {
        lyricTimerJob?.cancel()
        if (isPlaying) {
            lyricTimerJob =
                lyricScope.launch {
                    while (isActive) {
                        updateLyricLine()
                        delay(150L)
                    }
                }
        } else {
            updateLyricLine()
        }
    }

    /**
     * Count listening time while the player is actually playing. Wall clock rather than position: a
     * 30 minute seek forward would otherwise be credited as 30 minutes listened. The anchor absorbs
     * the drift of [delay]: a tick that lands 1.01 seconds late pays out the accumulated remainder
     * on the next round, so ordinary scheduling jitter costs nothing. Only a gap longer than
     * [MAX_TICK_SECONDS] is truncated, since a stall that long is the process being frozen rather
     * than audio going unrendered.
     */
    private fun updateListenTimer(isPlaying: Boolean) {
        statsTimerJob?.cancel()
        if (isPlaying) {
            statsTimerJob =
                statsScope.launch {
                    var anchored = SystemClock.elapsedRealtime()
                    var sinceProgressSave = 0L
                    while (isActive) {
                        delay(1000L)
                        val now = SystemClock.elapsedRealtime()
                        val elapsed = ((now - anchored) / 1000L).coerceAtMost(MAX_TICK_SECONDS)
                        if (elapsed <= 0L) {
                            continue
                        }
                        if (playbackSettings.recordListenStats) {
                            listenStats.accrue(player.currentMediaItem?.song, elapsed.toInt())
                        }
                        sinceProgressSave += elapsed
                        if (sinceProgressSave >= PROGRESS_SAVE_SECONDS) {
                            sinceProgressSave = 0L
                            recordProgress()
                        }
                        // Re-anchor even while switched off, so a mid-play enable resumes at the
                        // next tick instead of paying out every second spent disabled.
                        anchored += elapsed * 1000L
                    }
                }
        } else {
            recordProgress()
            listenStats.flush()
        }
    }

    private fun updateLyricLine(force: Boolean = false) {
        val pos = player.currentPosition
        val idx = currentLyric.findCurrentLineIndex(pos)
        val currentLine = if (idx >= 0) currentLyric.lines[idx] else null
        val nextLine =
            if (idx >= 0 && idx + 1 < currentLyric.lines.size) currentLyric.lines[idx + 1] else null

        if (force || currentLine != _currentLyricLine.value) {
            _currentLyricLine.value = currentLine
            lyricRepository.updateCurrentLine(currentLine, nextLine)
            if (currentLine != null && currentLine != lastLoggedLyricLine) {
                lastLoggedLyricLine = currentLine
                val min = currentLine.timeMs / 60000
                val sec = (currentLine.timeMs % 60000) / 1000
                val ms = currentLine.timeMs % 1000
                android.util.Log.d(
                    "LyricEngine",
                    String.format("[%02d:%02d.%03d] %s", min, sec, ms, currentLine.text),
                )
            }
        }
    }

    private fun isNetworkError(error: PlaybackException): Boolean {
        val networkCodes =
            setOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            )
        if (error.errorCode in networkCodes) {
            return true
        }

        val currentUriScheme = player.currentMediaItem?.localConfiguration?.uri?.scheme?.lowercase()
        val isNetworkStream = currentUriScheme == "http" || currentUriScheme == "https"

        var cause: Throwable? = error
        while (cause != null) {
            val className = cause.javaClass.simpleName
            if (
                cause is HttpDataSource.HttpDataSourceException ||
                    className == "BehindLiveWindowException" ||
                    cause is java.net.SocketException ||
                    cause is java.net.SocketTimeoutException ||
                    cause is java.net.UnknownHostException ||
                    cause is java.net.ConnectException ||
                    cause is java.net.ProtocolException
            ) {
                return true
            }
            if (isNetworkStream && (cause is java.io.IOException || cause is DataSourceException)) {
                return true
            }
            cause = cause.cause
        }

        if (isNetworkStream && error.errorCode in 2000..2999) {
            return true
        }

        return false
    }

    override fun onPlayerError(error: PlaybackException) {
        L.e("Player error occurred")
        L.e(error.stackTraceToString())

        if (isNetworkError(error)) {
            android.util.Log.e(
                "WebDavStream",
                "Error loading stream from AList: ${error.message}",
                error,
            )
            WebDavDataSource.resetConnections()
            player.pause()
            player.stop()
            playbackManager.playing(false)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                        context.applicationContext,
                        context.getString(R.string.msg_webdav_stream_failed),
                        android.widget.Toast.LENGTH_LONG,
                    )
                    .show()
            }
            return
        }

        player.prepare()
        playbackManager.next()
    }

    private fun broadcastAudioEffectAction(event: String) {
        L.d("Broadcasting AudioEffect event: $event")
        context.sendBroadcast(
            Intent(event)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        )
    }

    // --- MUSICREPOSITORY METHODS ---

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary && musicRepository.library?.takeIf { !it.empty() } != null) {
            // We now have a library, see if we have anything we need to do.
            L.d("Library obtained, requesting action")
            playbackManager.requestAction(this)
        }
    }

    // --- PLAYBACKSETTINGS OVERRIDES ---

    override fun onPauseOnRepeatChanged() {
        super.onPauseOnRepeatChanged()
        updatePauseOnRepeat()
    }

    override fun onPlaybackSpeedChanged() {
        super.onPlaybackSpeedChanged()
        player.setPlaybackSpeed(playbackSettings.playbackSpeed)
    }

    private fun updatePauseOnRepeat() {
        player.pauseAtEndOfMediaItems =
            player.repeatMode == Player.REPEAT_MODE_ONE && playbackSettings.pauseOnRepeat
    }

    override fun onMuteOnSpeakerChanged() {
        super.onMuteOnSpeakerChanged()
        updateSpeakerMute()
    }

    /**
     * Keep the player silent while the phone's own speaker is the only output the system can reach,
     * so that starting a song without headphones does not broadcast it.
     */
    private fun updateSpeakerMute() {
        val hasPrivateOutput = audioRouteMonitor.hasPrivateOutput()
        if (hasPrivateOutput) {
            // A private output is reachable again, the out-loud exception is spent.
            speakerMuteState.revokeSpeakerAllowance()
        }
        val mute =
            shouldMuteOnSpeaker(
                playbackSettings.muteOnSpeaker,
                hasPrivateOutput,
                speakerMuteState.speakerAllowed.value,
            )
        player.volume = if (mute) 0f else 1f
        speakerMuteState.publishMuted(mute)
        if (mute && !speakerMuted && playbackManager.currentSong != null) {
            muteScope.launch { context.showToast(R.string.msg_speaker_muted) }
        }
        speakerMuted = mute
    }

    private fun save(cb: () -> Unit) {
        recordProgress()
        saveJob {
            if (sessionOngoing) {
                persistenceRepository.saveState(playbackManager.toSavedState())
            }
            withContext(Dispatchers.Main) { cb() }
        }
    }

    private fun deferSave() {
        recordProgress()
        saveJob {
            L.d("Waiting for save buffer")
            delay(SAVE_BUFFER)
            yield()
            L.d("Committing saved state")
            if (sessionOngoing) {
                persistenceRepository.saveState(playbackManager.toSavedState())
            }
        }
    }

    private fun saveJob(block: suspend () -> Unit) {
        currentSaveJob?.let {
            L.d("Discarding prior save job")
            it.cancel()
        }
        currentSaveJob = saveScope.launch { block() }
    }

    private fun Song.buildMediaItem() = MediaItem.Builder().setUri(uri).setTag(this).build()

    private val MediaItem.song: Song?
        get() = this.localConfiguration?.tag as? Song?

    private fun Player.unscrambleQueueIndices(): List<Int> {
        val timeline = currentTimeline
        if (timeline.isEmpty) {
            return emptyList()
        }
        val queue = mutableListOf<Int>()

        // Add the active queue item.
        val currentMediaItemIndex = currentMediaItemIndex
        queue.add(currentMediaItemIndex)

        // Fill queue alternating with next and/or previous queue items.
        var firstMediaItemIndex = currentMediaItemIndex
        var lastMediaItemIndex = currentMediaItemIndex
        val shuffleModeEnabled = shuffleModeEnabled
        while ((firstMediaItemIndex != C.INDEX_UNSET || lastMediaItemIndex != C.INDEX_UNSET)) {
            // Begin with next to have a longer tail than head if an even sized queue needs to be
            // trimmed.
            if (lastMediaItemIndex != C.INDEX_UNSET) {
                lastMediaItemIndex =
                    timeline.getNextWindowIndex(
                        lastMediaItemIndex,
                        Player.REPEAT_MODE_OFF,
                        shuffleModeEnabled,
                    )
                if (lastMediaItemIndex != C.INDEX_UNSET) {
                    queue.add(lastMediaItemIndex)
                }
            }
            if (firstMediaItemIndex != C.INDEX_UNSET) {
                firstMediaItemIndex =
                    timeline.getPreviousWindowIndex(
                        firstMediaItemIndex,
                        Player.REPEAT_MODE_OFF,
                        shuffleModeEnabled,
                    )
                if (firstMediaItemIndex != C.INDEX_UNSET) {
                    queue.add(0, firstMediaItemIndex)
                }
            }
        }

        return queue
    }

    class Factory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val playbackManager: PlaybackStateManager,
        private val persistenceRepository: PersistenceRepository,
        private val playbackSettings: PlaybackSettings,
        private val commandFactory: PlaybackCommand.Factory,
        private val mediaSourceFactory: MediaSource.Factory,
        private val replayGainProcessor: ReplayGainAudioProcessor,
        private val musicRepository: MusicRepository,
        private val imageSettings: ImageSettings,
        private val lyricRepository: LyricRepository,
        private val listenStats: ListenStatsStore,
        private val speakerMuteState: SpeakerMuteState,
        private val equalizerController: EqualizerController,
        private val workProgress: WorkProgressStore,
        private val audioClipStore: org.oxycblt.auxio.playback.clip.AudioClipStore,
    ) {
        fun create(): ExoPlaybackStateHolder {
            // Probe bundled FFmpeg native decoder safely. On future 16 KB page-size devices
            // that reject 4 KB-aligned .so libs, FfmpegLibrary.isAvailable() returns false instead
            // of crashing, so we gracefully fall back to the system MediaCodecAudioRenderer.
            val ffmpegAvailable =
                runCatching { FfmpegLibrary.isAvailable() }
                    .onFailure { L.w(it, "Bundled FFmpeg audio decoder unavailable; falling back to system MediaCodec") }
                    .getOrDefault(false)

            val flacAwareCodecSelector =
                MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    val decoders =
                        MediaCodecSelector.DEFAULT.getDecoderInfos(
                            mimeType,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder,
                        )
                    if (mimeType.equals(MimeTypes.AUDIO_FLAC, ignoreCase = true)) {
                        val filtered =
                            if (ffmpegAvailable) {
                                decoders.filterNot { info ->
                                    info.name.equals("OMX.qti.audio.decoder.flac", ignoreCase = true)
                                }
                            } else {
                                decoders
                            }
                        filtered.sortedBy { info ->
                            when {
                                info.name.equals("OMX.qti.audio.decoder.flac", ignoreCase = true) ->
                                    2
                                info.name.startsWith("OMX.google.", ignoreCase = true) ||
                                    info.name.startsWith("c2.android.", ignoreCase = true) -> 0
                                else -> 1
                            }
                        }
                    } else {
                        decoders
                    }
                }

            // Give each audio renderer its own ReplayGainAudioProcessor instance because
            // BaseAudioProcessor holds mutable format/buffer state that must not be shared
            // across concurrent AudioSinks during cross-renderer transitions (e.g. MP3 -> FLAC).
            val ffmpegReplayGain =
                if (ffmpegAvailable) {
                    ReplayGainAudioProcessor(playbackManager, playbackSettings)
                } else {
                    null
                }

            val audioRenderer = RenderersFactory { handler, _, audioListener, _, _ ->
                val renderers = ArrayList<BaseRenderer>(2)
                renderers.add(
                    MediaCodecAudioRenderer(
                        context,
                        MediaCodecAdapter.Factory.DEFAULT,
                        flacAwareCodecSelector,
                        /* enableDecoderFallback= */ true,
                        handler,
                        audioListener,
                        DefaultAudioSink.Builder(context)
                            .setAudioProcessors(arrayOf(replayGainProcessor))
                            .build(),
                    )
                )
                if (ffmpegReplayGain != null) {
                    renderers.add(
                        FfmpegAudioRenderer(
                            handler,
                            audioListener,
                            DefaultAudioSink.Builder(context)
                                .setAudioProcessors(arrayOf(ffmpegReplayGain))
                                .build(),
                        )
                    )
                }
                renderers.toTypedArray()
            }

            // A session id is assigned up front so the equalizer can bind before the first track
            // creates the audio track it belongs to.
            val audioSessionId =
                runCatching {
                        context.getSystemService(AudioManager::class.java).generateAudioSessionId()
                    }
                    .getOrDefault(0)

            // 缩短音频流起播/Seek 缓冲门槛（Media3 默认 2500ms/5000ms），加速云盘高码率 FLAC/WAV 起播，
            // 同时保持 15s~60s 的长时播放缓冲窗口确保弱网不断流。
            val loadControl =
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs= */ 15_000,
                        /* maxBufferMs= */ 60_000,
                        /* bufferForPlaybackMs= */ 750,
                        /* bufferForPlaybackAfterRebufferMs= */ 1_500,
                    )
                    .build()

            val exoPlayer =
                ExoPlayer.Builder(context, audioRenderer)
                    .setLoadControl(loadControl)
                    .setMediaSourceFactory(mediaSourceFactory)
                    // Enable automatic WakeLock support
                    .setWakeMode(C.WAKE_MODE_LOCAL)
                    .setAudioAttributes(
                        // Signal that we are a music player.
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                            .build(),
                        true,
                    )
                    .build()
                    .apply {
                        if (audioSessionId > 0) {
                            setAudioSessionId(audioSessionId)
                        }
                    }

            return ExoPlaybackStateHolder(
                context,
                exoPlayer,
                playbackManager,
                persistenceRepository,
                playbackSettings,
                commandFactory,
                listOfNotNull(replayGainProcessor, ffmpegReplayGain),
                musicRepository,
                imageSettings,
                lyricRepository,
                listenStats,
                speakerMuteState,
                equalizerController,
                workProgress,
                audioClipStore,
            )
        }
    }

    private companion object {
        const val SAVE_BUFFER = 5000L
        const val MIN_REMEMBERED_POSITION_MS = 3000L
        /**
         * The listen timer counts whole seconds. Scheduling jitter is paid back in full; a gap
         * longer than this is truncated rather than caught up, so that a starved process can never
         * invent listening time.
         */
        const val MAX_TICK_SECONDS = 5L

        /** How often work-level resume points are written while playing, in seconds. */
        const val PROGRESS_SAVE_SECONDS = 15L
    }
}

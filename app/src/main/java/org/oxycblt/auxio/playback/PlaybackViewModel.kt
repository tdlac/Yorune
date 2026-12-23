/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.content.Context
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.playback.lyrics.Lyric
import org.oxycblt.auxio.playback.lyrics.LyricBundle
import org.oxycblt.auxio.playback.lyrics.LyricDisplayMode
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.playback.lyrics.LyricRepository
import org.oxycblt.auxio.playback.lyrics.ResolvedLyric
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTaskManager
import org.oxycblt.auxio.playback.lyrics.ai.SubtitleTaskState
import org.oxycblt.auxio.playback.state.DeferredPlayback
import org.oxycblt.auxio.playback.state.PlaybackCommand
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.playback.state.QueueChange
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.state.ShuffleMode
import org.oxycblt.auxio.ui.accent.AccentPalette
import org.oxycblt.auxio.ui.accent.CoverAccentExtractor
import org.oxycblt.auxio.util.Event
import org.oxycblt.auxio.util.MutableEvent
import org.oxycblt.auxio.webdav.WebDavCoverSetter
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * An [ViewModel] that provides a safe UI frontend for the current playback state.
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Debug subtle backwards movement of position on pause
 */
@HiltViewModel
class PlaybackViewModel
@Inject
constructor(
    private val playbackManager: PlaybackStateManager,
    private val playbackSettings: PlaybackSettings,
    private val commandFactory: PlaybackCommand.Factory,
    private val listSettings: ListSettings,
    private val lyricRepository: LyricRepository,
    private val subtitleTaskManager: SubtitleTaskManager,
    private val speakerMuteState: SpeakerMuteState,
    private val sleepTimerState: org.oxycblt.auxio.playback.timer.SleepTimerState,
    private val coverSetter: WebDavCoverSetter,
    private val imageLoader: ImageLoader,
    @ApplicationContext private val context: Context,
) : ViewModel(), PlaybackStateManager.Listener, PlaybackSettings.Listener {
    private var lastPositionJob: Job? = null
    private var coverAccentJob: Job? = null
    // LruCache rejects null values, so wrap nullable fallback results.
    private val coverAccentCache = LruCache<String, CachedCoverAccent>(64)

    val isLyricsLoading: StateFlow<Boolean> = lyricRepository.isLoading
    val currentLyric: StateFlow<Lyric?> = lyricRepository.currentLyric
    val currentLyricLine: StateFlow<LyricLine?> = lyricRepository.currentLyricLine
    val currentLyricBundle: StateFlow<LyricBundle> = lyricRepository.currentLyricBundle
    val lyricDisplayMode: StateFlow<LyricDisplayMode> = lyricRepository.displayMode
    val resolvedLyric: StateFlow<ResolvedLyric> = lyricRepository.resolvedLyric
    val subtitleTaskState: StateFlow<SubtitleTaskState> = subtitleTaskManager.state

    fun setLyricDisplayMode(mode: LyricDisplayMode) {
        lyricRepository.setDisplayMode(mode)
    }

    fun selectLyricTrack(trackId: String) {
        lyricRepository.selectSingleTrack(trackId)
    }

    /** Playback is silenced because the phone's own speaker is the only output available. */
    val isSpeakerMuted: StateFlow<Boolean> = speakerMuteState.muted

    private val _playbackSpeed = MutableStateFlow(playbackSettings.playbackSpeed)
    /** Current playback speed multiplier (0.5f..2.0f). */
    val playbackSpeed: StateFlow<Float> = _playbackSpeed

    val sleepTimerConfig: StateFlow<org.oxycblt.auxio.playback.timer.SleepTimerConfig> =
        sleepTimerState.config

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        playbackSettings.playbackSpeed = clamped
        _playbackSpeed.value = clamped
    }

    fun quickStartLastSleepTimer(): org.oxycblt.auxio.playback.timer.SleepTimerConfig? {
        if (sleepTimerState.config.value.isActive) return null
        return sleepTimerState.quickStartLast(
            playbackManager.index,
            playbackManager.queue.map { it.uid },
        )
    }

    /** Allow the current speaker route to play out loud until the audio route changes again. */
    fun allowSpeakerAudio() {
        speakerMuteState.allowSpeaker()
    }

    private val _song = MutableStateFlow<Song?>(null)
    /** The currently playing song. */
    val song: StateFlow<Song?>
        get() = _song

    private val _durationMs = MutableStateFlow(0L)
    /** The duration of the currently playing song in milliseconds. */
    val durationMs: StateFlow<Long>
        get() = _durationMs

    private val _parent = MutableStateFlow<MusicParent?>(null)
    /** The [MusicParent] currently being played. Null if playback is occurring from all songs. */
    val parent: StateFlow<MusicParent?> = _parent
    private val _isPlaying = MutableStateFlow(false)
    /** Whether playback is ongoing or paused. */
    val isPlaying: StateFlow<Boolean>
        get() = _isPlaying

    private val _positionDs = MutableStateFlow(0L)
    /** The current position, in deci-seconds (1/10th of a second). */
    val positionDs: StateFlow<Long>
        get() = _positionDs

    private val _repeatMode = MutableStateFlow(RepeatMode.NONE)
    /** The current [RepeatMode]. */
    val repeatMode: StateFlow<RepeatMode>
        get() = _repeatMode

    private val _isShuffled = MutableStateFlow(false)
    /** Whether the queue is shuffled or not. */
    val isShuffled: StateFlow<Boolean>
        get() = _isShuffled

    private val _currentBarAction = MutableStateFlow(playbackSettings.barAction)
    /** The current secondary action to show alongside the play button in the playback bar. */
    val currentBarAction: StateFlow<ActionMode>
        get() = _currentBarAction

    private val _layoutPreset = MutableStateFlow(playbackSettings.layoutPreset)
    /** The active structural layout preset for the playback panel. */
    val layoutPreset: StateFlow<PlaybackLayoutPreset> = _layoutPreset

    private val _bottomActions = MutableStateFlow(playbackSettings.bottomActions)
    /** The selected playback actions, in display order. */
    val bottomActions: StateFlow<List<PlaybackBottomAction>> = _bottomActions

    private val _compactMetaFields = MutableStateFlow(playbackSettings.compactMetaFields)
    /** The selected doujin metadata rows in compact layout, in display order. */
    val compactMetaFields: StateFlow<List<CompactMetaField>> = _compactMetaFields

    private val _coverAccentEnabled = MutableStateFlow(playbackSettings.coverAccentEnabled)
    /** Whether playback accents follow the current cover. */
    val coverAccentEnabled: StateFlow<Boolean> = _coverAccentEnabled

    private val _playbackAccent = MutableStateFlow<Int?>(null)
    /** Cover-derived accent, or null when the current theme accent should be used. */
    val playbackAccent: StateFlow<Int?> = _playbackAccent

    private val _openPanel = MutableEvent<OpenPanel>()
    /**
     * A [OpenPanel] command that is awaiting a view capable of responding to it. Null if none
     * currently.
     */
    val openPanel: Event<OpenPanel>
        get() = _openPanel

    private val _inlineLyrics = MutableEvent<Unit>()
    /** A command to show inline lyrics in the playback panel. */
    val inlineLyrics: Event<Unit>
        get() = _inlineLyrics

    private val _isInlineLyricsOpen = MutableStateFlow(false)
    /** True when inline lyrics overlay is shown in Cover-First or Compact-Info playback panel. */
    val isInlineLyricsOpen: StateFlow<Boolean> = _isInlineLyricsOpen

    private val _closeInlineLyrics = MutableEvent<Unit>()
    /** Request to return from inline lyrics back to cover/meta inside the playback panel. */
    val closeInlineLyrics: Event<Unit>
        get() = _closeInlineLyrics

    private var pendingReopenPlaybackOnReturn = false

    private val _pagerQueue = MutableStateFlow(PagerQueue(listOf(), 0))
    /** The current queue in a special bundled format suitable for the cover ViewPager2. */
    val pagerQueue: StateFlow<PagerQueue> = _pagerQueue

    private val _pagerCommand = MutableEvent<PagerCommand>()
    /** Specialized ViewPager2-friendly queue commands */
    val pagerCommand: Event<PagerCommand>
        get() = _pagerCommand

    private val _playbackDecision = MutableEvent<PlaybackDecision>()
    /**
     * A [PlaybackDecision] command that is awaiting a view capable of responding to it. Null if
     * none currently.
     */
    val playbackDecision: Event<PlaybackDecision>
        get() = _playbackDecision

    /**
     * The current audio session ID of the internal player. Null if no audio player is available.
     */
    val currentAudioSessionId: Int?
        get() = playbackManager.currentAudioSessionId

    init {
        playbackManager.addListener(this)
        playbackSettings.registerListener(this)
        viewModelScope.launch {
            coverSetter.coverChanged.collect { albumUid ->
                coverAccentCache
                    .snapshot()
                    .keys
                    .filter { it.startsWith("$albumUid:") }
                    .forEach(coverAccentCache::remove)
                val song = _song.value
                if (song?.album?.uid == albumUid) {
                    updateCoverAccent(forceReload = true)
                }
            }
        }
        updateCoverAccent()
    }

    override fun onCleared() {
        coverAccentJob?.cancel()
        playbackManager.removeListener(this)
        playbackSettings.unregisterListener(this)
    }

    override fun onIndexMoved(index: Int, manual: Boolean) {
        L.d("Index moved, updating current song")
        _positionDs.value = playbackManager.progression.calculateElapsedPositionMs().msToDs()
        val curr = playbackManager.currentSong
        _song.value = curr
        _durationMs.value = curr?.durationMs?.coerceAtLeast(0L) ?: 0L
        updateCoverAccent()

        _pagerCommand.put(PagerCommand(update = null, scroll = index))
        _pagerQueue.value = _pagerQueue.value.copy(index = index)
    }

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        // Other types of queue changes preserve the current song.
        if (change.type == QueueChange.Type.SONG) {
            L.d("Queue changed, updating current song")
            val curr = playbackManager.currentSong
            _song.value = curr
            _durationMs.value = curr?.durationMs?.coerceAtLeast(0L) ?: 0L
            updateCoverAccent()
        }

        _pagerCommand.put(
            PagerCommand(
                update = change.instructions,
                scroll = index.takeIf { change.type != QueueChange.Type.MAPPING },
            )
        )
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        L.d("Queue completely changed, updating current song")
        _isShuffled.value = isShuffled

        _pagerCommand.put(PagerCommand(update = UpdateInstructions.Replace(0), scroll = index))
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        L.d("New playback started, updating playback information")
        val curr = playbackManager.currentSong
        _song.value = curr
        _durationMs.value = curr?.durationMs?.coerceAtLeast(0L) ?: 0L
        updateCoverAccent()
        _parent.value = parent
        _isShuffled.value = isShuffled

        _pagerCommand.put(PagerCommand(update = UpdateInstructions.Replace(0), scroll = index))
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onSongUpdated(song: Song) {
        if (_song.value?.uid == song.uid) {
            L.d("Current song updated: ${song.name.raw}, duration=${song.durationMs}ms")
            _durationMs.value = song.durationMs.coerceAtLeast(0L)
            _song.value = song
            updateCoverAccent()
        }
    }

    override fun onProgressionChanged(progression: Progression) {
        L.d("Player state changed, starting new position polling")
        _isPlaying.value = progression.isPlaying
        // Still need to update the position now due to co-routine launch delays
        _positionDs.value = progression.calculateElapsedPositionMs().msToDs()
        // Replace the previous position co-routine with a new one that uses the new
        // state information.
        lastPositionJob?.cancel()
        lastPositionJob =
            viewModelScope.launch {
                while (true) {
                    _positionDs.value = progression.calculateElapsedPositionMs().msToDs()
                    // Wait a deci-second for the next position tick.
                    delay(100)
                }
            }
    }

    override fun onRepeatModeChanged(repeatMode: RepeatMode) {
        _repeatMode.value = repeatMode
    }

    override fun onBarActionChanged() {
        _currentBarAction.value = playbackSettings.barAction
    }

    override fun onPlaybackLayoutChanged() {
        _layoutPreset.value = playbackSettings.layoutPreset
        _bottomActions.value = playbackSettings.bottomActions
        _compactMetaFields.value = playbackSettings.compactMetaFields
    }

    override fun onPlaybackAccentChanged() {
        _coverAccentEnabled.value = playbackSettings.coverAccentEnabled
        updateCoverAccent()
    }

    override fun onPlaybackSpeedChanged() {
        _playbackSpeed.value = playbackSettings.playbackSpeed
    }

    private fun updateCoverAccent(forceReload: Boolean = false) {
        coverAccentJob?.cancel()
        val song = _song.value
        if (!_coverAccentEnabled.value || song == null) {
            _playbackAccent.value = null
            return
        }
        val key = coverAccentKey(song)
        if (!forceReload && coverAccentCache.snapshot().containsKey(key)) {
            _playbackAccent.value = coverAccentCache.get(key)?.accent
            return
        }
        _playbackAccent.value = null
        coverAccentJob =
            viewModelScope.launch {
                val result = loadCoverAccent(song, forceReload)
                if (!_coverAccentEnabled.value || _song.value?.uid != song.uid) return@launch
                if (result.cacheable) coverAccentCache.put(key, CachedCoverAccent(result.accent))
                _playbackAccent.value = result.accent
            }
    }

    private fun coverAccentKey(song: Song) = "${song.album.uid}:${song.cover?.id}"

    private data class CoverAccentResult(val accent: Int?, val cacheable: Boolean)

    private data class CachedCoverAccent(val accent: Int?)

    private suspend fun loadCoverAccent(song: Song, forceReload: Boolean): CoverAccentResult {
        val cover = song.cover ?: return CoverAccentResult(null, true)
        val request =
            ImageRequest.Builder(context)
                .data(cover)
                .size(CoverAccentExtractor.SAMPLE_EDGE, CoverAccentExtractor.SAMPLE_EDGE)
                .allowHardware(false)
                .apply {
                    if (forceReload) {
                        memoryCachePolicy(CachePolicy.DISABLED)
                        diskCachePolicy(CachePolicy.DISABLED)
                    }
                }
                .build()
        val result = imageLoader.execute(request) as? SuccessResult
        val bitmap = result?.image?.toBitmap() ?: return CoverAccentResult(null, false)
        val seed = withContext(Dispatchers.Default) { CoverAccentExtractor.extractSeed(bitmap) }
        return CoverAccentResult(seed?.let { AccentPalette.playbackColors(it).accent }, true)
    }

    // --- PLAYING FUNCTIONS ---

    fun play(song: Song, with: PlaySong) {
        L.d("Playing $song with $with")
        playWithImpl(song, with, ShuffleMode.IMPLICIT)
    }

    fun playExplicit(song: Song, with: PlaySong) {
        playWithImpl(song, with, ShuffleMode.OFF)
    }

    fun shuffleExplicit(song: Song, with: PlaySong) {
        playWithImpl(song, with, ShuffleMode.ON)
    }

    /** Shuffle all songs in the music library. */
    fun shuffleAll() {
        L.d("Shuffling all songs")
        playFromAllImpl(null, ShuffleMode.ON)
    }

    /**
     * Play a [Song] from one of it's [Artist]s.
     *
     * @param song The [Song] to play.
     * @param artist The [Artist] to play from. Must be linked to the [Song]. If null, the user will
     *   be prompted on what artist to play. Defaults to null.
     */
    fun playFromArtist(song: Song, artist: Artist? = null) {
        playFromArtistImpl(song, artist, ShuffleMode.IMPLICIT)
    }

    /**
     * Play a [Song] from one of it's [Genre]s.
     *
     * @param song The [Song] to play.
     * @param genre The [Genre] to play from. Must be linked to the [Song]. If null, the user will
     *   be prompted on what artist to play. Defaults to null.
     */
    fun playFromGenre(song: Song, genre: Genre? = null) {
        playFromGenreImpl(song, genre, ShuffleMode.IMPLICIT)
    }

    private fun playWithImpl(song: Song, with: PlaySong, shuffle: ShuffleMode) {
        when (with) {
            is PlaySong.FromAll -> playFromAllImpl(song, shuffle)
            is PlaySong.FromAlbum -> playFromAlbumImpl(song, shuffle)
            is PlaySong.FromArtist -> playFromArtistImpl(song, with.which, shuffle)
            is PlaySong.FromGenre -> playFromGenreImpl(song, with.which, shuffle)
            is PlaySong.FromPlaylist -> playFromPlaylistImpl(song, with.which, shuffle)
            is PlaySong.ByItself -> playItselfImpl(song, shuffle)
        }
    }

    private fun playItselfImpl(song: Song, shuffle: ShuffleMode) {
        playbackManager.play(
            requireNotNull(commandFactory.song(song, shuffle)) {
                "Invalid playback parameters [$song $shuffle]"
            }
        )
    }

    private fun playFromAllImpl(song: Song?, shuffle: ShuffleMode) {
        val params =
            if (song != null) {
                commandFactory.songFromAll(song, shuffle)
            } else {
                commandFactory.all(shuffle)
            }

        playImpl(params)
    }

    private fun playFromAlbumImpl(song: Song, shuffle: ShuffleMode) {
        L.d("Playing $song from album")
        playImpl(commandFactory.songFromAlbum(song, shuffle))
    }

    private fun playFromArtistImpl(song: Song, artist: Artist?, shuffle: ShuffleMode) {
        val params = commandFactory.songFromArtist(song, artist, shuffle)
        if (params != null) {
            playbackManager.play(params)
            return
        }
        L.d(
            "Cannot use given artist parameter for $song [$artist from ${song.artists}], showing choice dialog"
        )
        startPlaybackDecision(PlaybackDecision.PlayFromArtist(song))
    }

    private fun playFromGenreImpl(song: Song, genre: Genre?, shuffle: ShuffleMode) {
        val params = commandFactory.songFromGenre(song, genre, shuffle)
        if (params != null) {
            playbackManager.play(params)
            return
        }
        L.d(
            "Cannot use given genre parameter for $song [$genre from ${song.genres}], showing choice dialog"
        )
        startPlaybackDecision(PlaybackDecision.PlayFromArtist(song))
    }

    private fun playFromPlaylistImpl(song: Song, playlist: Playlist, shuffle: ShuffleMode) {
        L.d("Playing $song from $playlist")
        playImpl(commandFactory.songFromPlaylist(song, playlist, shuffle))
    }

    private fun startPlaybackDecision(decision: PlaybackDecision) {
        val existing = _playbackDecision.flow.value
        if (existing != null) {
            L.d("Already handling decision $existing, ignoring $decision")
            return
        }
        _playbackDecision.put(decision)
    }

    /**
     * Play an [Album].
     *
     * @param album The [Album] to play.
     */
    fun play(album: Album) {
        L.d("Playing $album")
        playImpl(commandFactory.album(album, ShuffleMode.OFF))
    }

    /**
     * Resume an [Album] from the saved position of [song].
     *
     * @param album The [Album] to play.
     * @param song The track to start at.
     * @param positionMs The position within [song] to start at, in milliseconds.
     */
    fun resume(album: Album, song: Song, positionMs: Long) {
        L.d("Resuming $album at $song ($positionMs ms)")
        playImpl(commandFactory.album(album, ShuffleMode.OFF, song, positionMs))
    }

    /**
     * Shuffle an [Album].
     *
     * @param album The [Album] to shuffle.
     */
    fun shuffle(album: Album) {
        L.d("Shuffling $album")
        playImpl(commandFactory.album(album, ShuffleMode.ON))
    }

    /**
     * Play an [Artist].
     *
     * @param artist The [Artist] to play.
     */
    fun play(artist: Artist) {
        L.d("Playing $artist")
        playImpl(commandFactory.artist(artist, ShuffleMode.OFF))
    }

    /**
     * Play a subset of songs from an [Artist].
     *
     * @param artist The [Artist] to play.
     * @param songs The subset of [Song]s to play.
     */
    fun play(artist: Artist, songs: List<Song>) {
        L.d("Playing ${songs.size} songs from $artist")
        playImpl(
            commandFactory.artist(artist, songs, ShuffleMode.OFF)
                ?: commandFactory.artist(artist, ShuffleMode.OFF)
        )
    }

    /**
     * Shuffle an [Artist].
     *
     * @param artist The [Artist] to shuffle.
     */
    fun shuffle(artist: Artist) {
        L.d("Shuffling $artist")
        playImpl(commandFactory.artist(artist, ShuffleMode.ON))
    }

    /**
     * Shuffle a subset of songs from an [Artist].
     *
     * @param artist The [Artist] to shuffle.
     * @param songs The subset of [Song]s to shuffle.
     */
    fun shuffle(artist: Artist, songs: List<Song>) {
        L.d("Shuffling ${songs.size} songs from $artist")
        playImpl(
            commandFactory.artist(artist, songs, ShuffleMode.ON)
                ?: commandFactory.artist(artist, ShuffleMode.ON)
        )
    }

    /**
     * Play a [Song] from a subset of songs of an [Artist].
     *
     * @param song The [Song] to play.
     * @param artist The [Artist] to play.
     * @param songs The subset of [Song]s to play from.
     */
    fun playFromArtistSubset(song: Song, artist: Artist, songs: List<Song>) {
        val params =
            commandFactory.songFromArtistSubset(song, artist, songs, ShuffleMode.IMPLICIT)
                ?: commandFactory.songFromArtist(song, artist, ShuffleMode.IMPLICIT)
        if (params != null) {
            playbackManager.play(params)
            return
        }
        L.d("Cannot play $song from artist $artist subset, showing choice dialog")
        startPlaybackDecision(PlaybackDecision.PlayFromArtist(song))
    }

    /**
     * Play a [Genre].
     *
     * @param genre The [Genre] to play.
     */
    fun play(genre: Genre) {
        L.d("Playing $genre")
        playImpl(commandFactory.genre(genre, ShuffleMode.OFF))
    }

    /**
     * Shuffle a [Genre].
     *
     * @param genre The [Genre] to shuffle.
     */
    fun shuffle(genre: Genre) {
        L.d("Shuffling $genre")
        playImpl(commandFactory.genre(genre, ShuffleMode.ON))
    }

    /**
     * Play a [Playlist].
     *
     * @param playlist The [Playlist] to play.
     */
    fun play(playlist: Playlist) {
        L.d("Playing $playlist")
        playImpl(commandFactory.playlist(playlist, ShuffleMode.OFF))
    }

    /**
     * Shuffle a [Playlist].
     *
     * @param playlist The [Playlist] to shuffle.
     */
    fun shuffle(playlist: Playlist) {
        L.d("Shuffling $playlist")
        playImpl(commandFactory.playlist(playlist, ShuffleMode.ON))
    }

    /**
     * Play a list of [Song]s.
     *
     * @param songs The [Song]s to play.
     */
    fun play(songs: List<Song>) {
        L.d("Playing ${songs.size} songs")
        playImpl(commandFactory.songs(songs, ShuffleMode.OFF))
    }

    /** 播放专辑内指定子目录的音轨子集，队列仅包含当前文件夹下的曲目。 */
    fun playFromAlbumSubset(song: Song, album: Album, songs: List<Song>) {
        L.d("Playing $song from album subset (${songs.size} songs)")
        playImpl(commandFactory.songFromAlbumSubset(song, album, songs, ShuffleMode.OFF))
    }

    /**
     * Shuffle a list of [Song]s.
     *
     * @param songs The [Song]s to shuffle.
     */
    fun shuffle(songs: List<Song>) {
        L.d("Shuffling ${songs.size} songs")
        playImpl(commandFactory.songs(songs, ShuffleMode.ON))
    }

    private fun playImpl(command: PlaybackCommand?) {
        playbackManager.play(requireNotNull(command) { "Invalid playback parameters" })
    }

    /**
     * Start the given [DeferredPlayback] to be completed eventually. This can be used to enqueue a
     * playback action at startup to then occur when the music library is fully loaded.
     *
     * @param action The [DeferredPlayback] to perform eventually.
     */
    fun playDeferred(action: DeferredPlayback) {
        L.d("Starting action $action")
        playbackManager.playDeferred(action)
    }

    // --- PLAYER FUNCTIONS ---

    /**
     * Seek to the given position in the currently playing [Song].
     *
     * @param positionDs The position to seek to, in deci-seconds (1/10th of a second).
     */
    fun seekTo(positionDs: Long) {
        L.d("Seeking to ${positionDs}ds")
        playbackManager.seekTo(positionDs.dsToMs())
    }

    /**
     * Seek to the given position in the currently playing [Song].
     *
     * @param positionMs The position to seek to, in milliseconds.
     */
    fun seekToMs(positionMs: Long) {
        L.d("Seeking to ${positionMs}ms")
        playbackManager.seekTo(positionMs)
    }

    /** Step back by 10 seconds in the current song. */
    fun stepBackwards() {
        L.d("Stepping back 10 seconds")
        val currentPositionMs = playbackManager.progression.calculateElapsedPositionMs()
        val newPositionMs = (currentPositionMs - 10000).coerceAtLeast(0)
        playbackManager.seekTo(newPositionMs)
    }

    /** Step forward by 10 seconds in the current song. */
    fun stepForward() {
        L.d("Stepping forward 10 seconds")
        val currentPositionMs = playbackManager.progression.calculateElapsedPositionMs()
        val currentSong = playbackManager.currentSong
        if (currentSong != null) {
            val newPositionMs =
                (currentPositionMs + STEP_INCREMENT).coerceAtMost(currentSong.durationMs)
            playbackManager.seekTo(newPositionMs)
        }
    }

    // --- QUEUE FUNCTIONS ---

    /** Skip to the next [Song]. */
    fun next() {
        L.d("Skipping to next song")
        playbackManager.next()
    }

    /** Skip to the previous [Song]. */
    fun prev() {
        L.d("Skipping to previous song")
        playbackManager.prev()
    }

    /**
     * Add a [Song] to the top of the queue.
     *
     * @param song The [Song] to add.
     */
    fun playNext(song: Song) {
        L.d("Playing $song next")
        playbackManager.playNext(song)
    }

    /**
     * Add a [Album] to the top of the queue.
     *
     * @param album The [Album] to add.
     */
    fun playNext(album: Album) {
        L.d("Playing $album next")
        playbackManager.playNext(listSettings.albumSongSort.songs(album.songs))
    }

    /**
     * Add a [Artist] to the top of the queue.
     *
     * @param artist The [Artist] to add.
     */
    fun playNext(artist: Artist) {
        L.d("Playing $artist next")
        playbackManager.playNext(listSettings.artistSongSort.songs(artist.songs))
    }

    /**
     * Add a [Genre] to the top of the queue.
     *
     * @param genre The [Genre] to add.
     */
    fun playNext(genre: Genre) {
        L.d("Playing $genre next")
        playbackManager.playNext(listSettings.genreSongSort.songs(genre.songs))
    }

    /**
     * Add a [Playlist] to the top of the queue.
     *
     * @param playlist The [Playlist] to add.
     */
    fun playNext(playlist: Playlist) {
        L.d("Playing $playlist next")
        playbackManager.playNext(playlist.songs)
    }

    /**
     * Add [Song]s to the top of the queue.
     *
     * @param songs The [Song]s to add.
     */
    fun playNext(songs: List<Song>) {
        L.d("Playing ${songs.size} songs next")
        playbackManager.playNext(songs)
    }

    /**
     * Add a [Song] to the end of the queue.
     *
     * @param song The [Song] to add.
     */
    fun addToQueue(song: Song) {
        L.d("Adding $song to queue")
        playbackManager.addToQueue(song)
    }

    /**
     * Add a [Album] to the end of the queue.
     *
     * @param album The [Album] to add.
     */
    fun addToQueue(album: Album) {
        L.d("Adding $album to queue")
        playbackManager.addToQueue(listSettings.albumSongSort.songs(album.songs))
    }

    /**
     * Add a [Artist] to the end of the queue.
     *
     * @param artist The [Artist] to add.
     */
    fun addToQueue(artist: Artist) {
        L.d("Adding $artist to queue")
        playbackManager.addToQueue(listSettings.artistSongSort.songs(artist.songs))
    }

    /**
     * Add a [Genre] to the end of the queue.
     *
     * @param genre The [Genre] to add.
     */
    fun addToQueue(genre: Genre) {
        L.d("Adding $genre to queue")
        playbackManager.addToQueue(listSettings.genreSongSort.songs(genre.songs))
    }

    /**
     * Add a [Playlist] to the end of the queue.
     *
     * @param playlist The [Playlist] to add.
     */
    fun addToQueue(playlist: Playlist) {
        L.d("Adding $playlist to queue")
        playbackManager.addToQueue(playlist.songs)
    }

    /**
     * Add [Song]s to the end of the queue.
     *
     * @param songs The [Song]s to add.
     */
    fun addToQueue(songs: List<Song>) {
        L.d("Adding ${songs.size} songs to queue")
        playbackManager.addToQueue(songs)
    }

    // --- STATUS FUNCTIONS ---

    /** Toggle [isPlaying] (i.e from playing to paused) */
    fun togglePlaying() {
        L.d("Toggling playing state")
        playbackManager.playing(!playbackManager.progression.isPlaying)
    }

    /** Toggle [isShuffled] (ex. from on to off) */
    fun toggleShuffled() {
        L.d("Toggling shuffled state")
        playbackManager.shuffled(!playbackManager.isShuffled)
    }

    /**
     * Toggle [repeatMode] (ex. from [RepeatMode.NONE] to [RepeatMode.TRACK])
     *
     * @see RepeatMode.increment
     */
    fun toggleRepeatMode() {
        L.d("Toggling repeat mode")
        playbackManager.repeatMode(playbackManager.repeatMode.increment())
    }

    // --- UI CONTROL ---

    /** Open the main panel, closing all other panels. */
    fun openMain() = openImpl(OpenPanel.MAIN)

    /** Open the playback panel, closing the queue panel if needed. */
    fun openPlayback() = openImpl(OpenPanel.PLAYBACK)

    /**
     * Open the queue panel, assuming that it exists in the current layout, is collapsed, and with
     * the playback panel already being expanded.
     */
    fun openQueue() = openImpl(OpenPanel.QUEUE)

    /** Open the playback panel and reveal its inline lyrics. */
    fun showInlineLyrics() {
        openPlayback()
        _inlineLyrics.put(Unit)
    }

    fun setInlineLyricsOpen(open: Boolean) {
        _isInlineLyricsOpen.value = open
    }

    fun closeInlineLyrics() {
        _closeInlineLyrics.put(Unit)
    }

    /** Remember that an outer destination (e.g. Equalizer) was opened from the playback panel. */
    fun markReturnToPlaybackPanel() {
        pendingReopenPlaybackOnReturn = true
    }

    /** Consume and return whether the playback panel should reopen upon returning to MainFragment. */
    fun consumeReturnToPlaybackPanel(): Boolean {
        val pending = pendingReopenPlaybackOnReturn
        pendingReopenPlaybackOnReturn = false
        return pending
    }

    private fun openImpl(panel: OpenPanel) {
        val existing = openPanel.flow.value
        if (existing != null) {
            L.d("Already opening $existing, ignoring opening $panel")
            return
        }
        _openPanel.put(panel)
    }

    private companion object {
        private const val STEP_INCREMENT = 10000 // ms
    }
}

data class PagerQueue(val queue: List<Song>, val index: Int)

data class PagerCommand(val update: UpdateInstructions?, val scroll: Int?)

/**
 * Command for controlling the main playback panel UI.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
enum class OpenPanel {
    /** Open the main view, collapsing all other panels. */
    MAIN,
    /** Open the playback panel, collapsing the queue panel if applicable. */
    PLAYBACK,
    /**
     * Open the queue panel, assuming that it exists in the current layout, is collapsed, and with
     * the playback panel already being expanded. Do nothing if these conditions are not met.
     */
    QUEUE,
}

/**
 * Command for opening decision dialogs when playback from a [Song] is ambiguous.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface PlaybackDecision {
    /** The [Song] currently attempting to be played from. */
    val song: Song

    /** Navigate to a dialog to determine which [Artist] a [Song] should be played from. */
    class PlayFromArtist(override val song: Song) : PlaybackDecision

    /** Navigate to a dialog to determine which [Genre] a [Song] should be played from. */
    class PlayFromGenre(override val song: Song) : PlaybackDecision
}

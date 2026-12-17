/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * PlaybackCommand.kt is part of Auxio.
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

import javax.inject.Inject
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * A playback command that can be passed to [PlaybackStateManager] to start new playback.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
interface PlaybackCommand {
    /** A particular [Song] to play, or null to play the first [Song] in the new queue. * */
    val song: Song?
    /**
     * The [MusicParent] to play from, or null if to play from an non-specific collection of "All
     * [Song]s". *
     */
    val parent: MusicParent?
    /** The queue of [Song]s to play from. * */
    val queue: List<Song>
    /** Whether to shuffle or not. * */
    val shuffled: Boolean
    /** Position within [song] to start at, in milliseconds. 0 starts at the beginning. * */
    val initialPositionMs: Long

    interface Factory {
        fun song(song: Song, shuffle: ShuffleMode): PlaybackCommand?

        fun songFromAll(song: Song, shuffle: ShuffleMode): PlaybackCommand?

        fun songFromAlbum(song: Song, shuffle: ShuffleMode): PlaybackCommand?

        fun songFromArtist(song: Song, artist: Artist?, shuffle: ShuffleMode): PlaybackCommand?

        fun songFromGenre(song: Song, genre: Genre?, shuffle: ShuffleMode): PlaybackCommand?

        fun songFromPlaylist(song: Song, playlist: Playlist, shuffle: ShuffleMode): PlaybackCommand?

        fun all(shuffle: ShuffleMode): PlaybackCommand?

        fun songs(songs: List<Song>, shuffle: ShuffleMode): PlaybackCommand?

        /**
         * Play an [Album].
         *
         * @param album The [Album] to play.
         * @param shuffle Whether to shuffle.
         * @param startSong The [Song] to start at, or null for the first track.
         * @param startPositionMs The position within [startSong] to start at.
         */
        fun album(
            album: Album,
            shuffle: ShuffleMode,
            startSong: Song? = null,
            startPositionMs: Long = 0L,
        ): PlaybackCommand?

        /** 从 [songs] 子集中播放指定 [Song]，队列不扩到 [Album] 全集（用于压缩包/子目录分层播放）。 */
        fun songFromAlbumSubset(
            song: Song,
            album: Album,
            songs: List<Song>,
            shuffle: ShuffleMode,
        ): PlaybackCommand?

        fun artist(artist: Artist, shuffle: ShuffleMode): PlaybackCommand?

        /** 播放某个 [Artist] 的子集，parent 仍为该 [Artist]（用于流派过滤页）。 */
        fun artist(artist: Artist, songs: List<Song>, shuffle: ShuffleMode): PlaybackCommand?

        /** 从 [songs] 子集中播放指定 [Song]，队列不扩到 [Artist] 全集。 */
        fun songFromArtistSubset(
            song: Song,
            artist: Artist,
            songs: List<Song>,
            shuffle: ShuffleMode,
        ): PlaybackCommand?

        fun genre(genre: Genre, shuffle: ShuffleMode): PlaybackCommand?

        fun playlist(playlist: Playlist, shuffle: ShuffleMode): PlaybackCommand?
    }
}

enum class ShuffleMode {
    ON,
    OFF,
    IMPLICIT,
}

class PlaybackCommandFactoryImpl
@Inject
constructor(
    val playbackManager: PlaybackStateManager,
    val playbackSettings: PlaybackSettings,
    val listSettings: ListSettings,
    val musicRepository: MusicRepository,
) : PlaybackCommand.Factory {
    data class PlaybackCommandImpl(
        override val song: Song?,
        override val parent: MusicParent?,
        override val queue: List<Song>,
        override val shuffled: Boolean,
        override val initialPositionMs: Long,
    ) : PlaybackCommand {
        // Only show queue count to reduce memory use
        override fun toString() =
            "PlaybackCommand(song=$song, parent=$parent, queue=${queue.size} songs, shuffled=$shuffled)"
    }

    override fun song(song: Song, shuffle: ShuffleMode) =
        newCommand(song, null, listOf(song), shuffle)

    override fun songFromAll(song: Song, shuffle: ShuffleMode) = newCommand(song, shuffle)

    override fun songFromAlbum(song: Song, shuffle: ShuffleMode) =
        newCommand(song, song.album, listSettings.albumSongSort, shuffle)

    override fun songFromArtist(song: Song, artist: Artist?, shuffle: ShuffleMode) =
        newCommand(song, artist, song.artists, listSettings.artistSongSort, shuffle)

    override fun songFromGenre(song: Song, genre: Genre?, shuffle: ShuffleMode) =
        newCommand(song, genre, song.genres, listSettings.genreSongSort, shuffle)

    override fun songFromPlaylist(song: Song, playlist: Playlist, shuffle: ShuffleMode) =
        newCommand(song, playlist, playlist.songs, shuffle)

    override fun all(shuffle: ShuffleMode) = newCommand(null, shuffle)

    override fun songs(songs: List<Song>, shuffle: ShuffleMode) =
        newCommand(null, null, songs, shuffle)

    override fun album(
        album: Album,
        shuffle: ShuffleMode,
        startSong: Song?,
        startPositionMs: Long,
    ) = newCommand(startSong, album, listSettings.albumSongSort, shuffle, startPositionMs)

    override fun songFromAlbumSubset(
        song: Song,
        album: Album,
        songs: List<Song>,
        shuffle: ShuffleMode,
    ) = newCommand(song, album, songs, shuffle)

    override fun artist(artist: Artist, shuffle: ShuffleMode) =
        newCommand(null, artist, listSettings.artistSongSort, shuffle)

    override fun artist(artist: Artist, songs: List<Song>, shuffle: ShuffleMode) =
        newCommand(null, artist, songs, listSettings.artistSongSort, shuffle)

    override fun songFromArtistSubset(
        song: Song,
        artist: Artist,
        songs: List<Song>,
        shuffle: ShuffleMode,
    ) = newCommand(song, artist, songs, listSettings.artistSongSort, shuffle)

    override fun genre(genre: Genre, shuffle: ShuffleMode) =
        newCommand(null, genre, listSettings.genreSongSort, shuffle)

    override fun playlist(playlist: Playlist, shuffle: ShuffleMode) =
        newCommand(null, playlist, playlist.songs, shuffle)

    private fun <T : MusicParent> newCommand(
        song: Song,
        parent: T?,
        parents: List<T>,
        sort: Sort,
        shuffle: ShuffleMode,
    ): PlaybackCommand? {
        return if (parent != null) {
            newCommand(song, parent, sort, shuffle)
        } else if (song.genres.size == 1) {
            newCommand(song, parents.first(), sort, shuffle)
        } else {
            null
        }
    }

    private fun newCommand(
        song: Song?,
        parent: MusicParent,
        sort: Sort,
        shuffle: ShuffleMode,
        initialPositionMs: Long,
    ): PlaybackCommand? {
        val songs = sort.songs(parent.songs)
        return newCommand(song, parent, songs, shuffle, initialPositionMs)
    }

    private fun newCommand(song: Song?, shuffle: ShuffleMode): PlaybackCommand? {
        val library = musicRepository.library ?: return null
        return newCommand(song, null, library.songs, listSettings.songSort, shuffle)
    }

    private fun newCommand(
        song: Song?,
        parent: MusicParent,
        sort: Sort,
        shuffle: ShuffleMode,
    ): PlaybackCommand? {
        val songs = sort.songs(parent.songs)
        return newCommand(song, parent, songs, sort, shuffle)
    }

    private fun newCommand(
        song: Song?,
        parent: MusicParent?,
        queue: Collection<Song>,
        sort: Sort,
        shuffle: ShuffleMode,
        initialPositionMs: Long = 0L,
    ): PlaybackCommand? {
        if (queue.isEmpty() || (song != null && song !in queue)) {
            return null
        }
        return newCommand(song, parent, sort.songs(queue), shuffle, initialPositionMs)
    }

    private fun newCommand(
        song: Song?,
        parent: MusicParent?,
        queue: List<Song>,
        shuffle: ShuffleMode,
        initialPositionMs: Long = 0L,
    ): PlaybackCommand {
        return PlaybackCommandImpl(
            song,
            parent,
            queue,
            isShuffled(shuffle, parent),
            initialPositionMs,
        )
    }

    private fun isShuffled(shuffle: ShuffleMode, parent: MusicParent?) =
        when (shuffle) {
            ShuffleMode.ON -> true
            ShuffleMode.OFF -> false
            // An album scoped queue has its own play order. Inheriting the global shuffle would
            // silently scramble the tracks the listener just picked.
            ShuffleMode.IMPLICIT ->
                parent !is Album && playbackSettings.keepShuffle && playbackManager.isShuffled
        }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatsViewModel.kt is part of Auxio.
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Song

/**
 * A [ViewModel] that supplies the listening statistics page.
 *
 * The shards are read on [Dispatchers.IO] rather than cached in here: they are a handful of small
 * files and [ListenStatsReader] already memoizes the last result, so the only thing worth keeping
 * is the chosen range.
 */
@HiltViewModel
class StatsViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val listenStats: ListenStatsReader,
) : ViewModel(), MusicRepository.UpdateListener, MusicRepository.IndexingListener {
    private val _range = MutableStateFlow(ListenRange.Month)
    val range: StateFlow<ListenRange> = _range.asStateFlow()

    private val _snapshot = MutableStateFlow<ListenStatsSnapshot?>(null)
    val snapshot: StateFlow<ListenStatsSnapshot?> = _snapshot.asStateFlow()

    /** Incremented on the main thread by every [refresh]; the IO body only compares against it. */
    private var latestRequest = 0

    /** Set when a [refresh] had to run without a library, cleared once one arrives. */
    private var awaitingLibrary = false

    init {
        musicRepository.addUpdateListener(this)
        musicRepository.addIndexingListener(this)
    }

    override fun onCleared() {
        musicRepository.removeUpdateListener(this)
        musicRepository.removeIndexingListener(this)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (!changes.deviceLibrary) {
            return
        }
        // A rescan changes the attribution and the library total behind the memo, and a deleted
        // file leaves the shard it was logged under readable by a uid that no longer resolves.
        listenStats.invalidate()
        refresh()
    }

    override fun onIndexingStateChanged() {
        // Indexing callbacks come from the loader's thread, while the range and the request counter
        // are only touched on the main thread.
        viewModelScope.launch(Dispatchers.Main) {
            // The library dispatch and the indexing completion are separate events, and the page
            // can be opened in the gap between them; retry once a library actually exists.
            if (awaitingLibrary && musicRepository.library != null) {
                awaitingLibrary = false
                refresh()
            }
        }
    }

    fun updateRange(range: ListenRange) {
        if (_range.value == range) {
            return
        }
        _range.value = range
        refresh()
    }

    /**
     * Recompute the page. Called on entry as well, since the seconds accrued by the last listening
     * session may still be in the player's memory rather than on disk.
     */
    fun refresh() {
        val library = musicRepository.library
        val totalSeconds = library?.songs?.sumOf { it.durationMs }?.div(1000L) ?: 0L
        val attribution = LibraryListenAttribution(library, context)
        val range = _range.value
        awaitingLibrary = library == null
        // Two quick range taps put two reads on the IO pool at once, and the older one can finish
        // last; only the newest request is allowed to publish.
        val request = ++latestRequest
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = listenStats.read(range, attribution, totalSeconds.toInt())
            if (request == latestRequest) {
                _snapshot.value = snapshot
            }
        }
    }
}

/**
 * Resolve the identifiers logged by [ListenStatsStore] against the live [library].
 *
 * Built per read instead of shared, because a rescan swaps the [Library] instance and an index kept
 * across that swap would go on naming files that are gone.
 */
private class LibraryListenAttribution(
    private val library: Library?,
    private val context: Context,
) : ListenAttribution {
    private val byUid: Map<String, Song> by lazy {
        library?.songs?.associateBy { it.uid.toString() }.orEmpty()
    }

    override fun factOf(trackUid: String): TrackFact? = byUid[trackUid]?.toTrackFact(context)
}

/**
 * The circle is the album's artist credit, since [Album.artists] already prefers the album artist
 * tag; the CVs are the song's own artists, where the song-level tag wins. A WebDAV album carries an
 * explicit circle that the generic tag merge can lose, so it takes priority when present.
 */
private fun Song.toTrackFact(context: Context) =
    TrackFact(
        title = name.resolve(context),
        albumUid = album.uid.toString(),
        albumName = album.name.resolve(context),
        circle =
            (album as? WebDavAlbum)?.albumArtist?.name?.resolve(context).orEmpty().ifBlank {
                album.artists.resolveNames(context)
            },
        cvs = artists.map { it.name.resolve(context) },
        durationSeconds = (durationMs / 1000L).toInt(),
        albumTrackCount = album.songs.size,
    )

/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * SearchViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.list.BasicHeader
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.PlainDivider
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * An [ViewModel] that keeps performs search operations and tracks their results.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class SearchViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val searchEngine: SearchEngine,
    private val searchSettings: SearchSettings,
    private val listSettings: ListSettings,
    private val playbackSettings: PlaybackSettings,
) : ViewModel(), MusicRepository.UpdateListener {
    private var lastQuery: String? = null
    private var currentSearchJob: Job? = null

    private var appliedSorts = currentSorts()

    /** The [Sort]s the running search applied; rows read their basis from here at bind time. */
    val searchSorts: SearchSorts
        get() = appliedSorts

    private val _searchResults = MutableStateFlow(listOf<Item>())
    /** The results of the last [search] call, if any. */
    val searchResults: StateFlow<List<Item>>
        get() = _searchResults

    /** The [PlaySong] instructions to use when playing a [Song]. */
    val playWith
        get() = playbackSettings.playInListWith

    /** Check if an artist UID belongs to the albumArtists (circles) collection. */
    fun isAlbumArtist(uid: Music.UID): Boolean {
        val library = musicRepository.library ?: return false
        return library.albumArtists.any { it.uid == uid }
    }

    init {
        musicRepository.addUpdateListener(this)
    }

    override fun onCleared() {
        super.onCleared()
        musicRepository.removeUpdateListener(this)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary || changes.userLibrary) {
            L.d("Music changed, re-searching library")
            search(lastQuery, debounce = false)
        }
    }

    /**
     * Asynchronously search the music library. Results will be pushed to [searchResults]. Will
     * cancel any previous search operations started prior.
     *
     * @param query The query to search the music library for.
     * @param debounce Whether to debounce rapid keystrokes before running the search.
     */
    fun search(query: String?, debounce: Boolean = true) {
        // Cancel the previous background search.
        currentSearchJob?.cancel()
        lastQuery = query

        val library = musicRepository.library
        if (query.isNullOrEmpty() || library == null) {
            L.d("Cannot search for the current query, aborting")
            _searchResults.value = listOf()
            return
        }

        // Searching is time-consuming, so debounce rapid input and run off the main thread.
        L.d("Searching music library for $query")
        currentSearchJob =
            viewModelScope.launch {
                if (debounce) {
                    delay(SEARCH_DEBOUNCE_MS)
                }
                val (sorts, items) = withContext(Dispatchers.Default) { searchImpl(library, query) }
                appliedSorts = sorts
                _searchResults.value = items
            }
    }

    private suspend fun searchImpl(
        library: Library,
        query: String,
    ): Pair<SearchSorts, List<Item>> {
        // 每次搜索现读各列的排序偏好：搜索页没有排序入口，改设置后下一次搜索生效即可
        val sorts = currentSorts()
        val filters = searchSettings.filters

        val items =
            if (!filters.isEmpty()) {
                SearchEngine.Items(
                    songs = if (MusicType.SONGS in filters) library.songs else null,
                    albums = if (MusicType.ALBUMS in filters) library.albums else null,
                    artists = if (MusicType.ARTISTS in filters) library.artists else null,
                    albumArtists =
                        if (MusicType.ALBUM_ARTISTS in filters) library.albumArtists else null,
                    genres = if (MusicType.GENRES in filters) library.genres else null,
                    playlists = if (MusicType.PLAYLISTS in filters) library.playlists else null,
                )
            } else {
                SearchEngine.Items(
                    songs = library.songs,
                    albums = library.albums,
                    artists = library.artists,
                    albumArtists = library.albumArtists,
                    genres = library.genres,
                    playlists = library.playlists,
                )
            }

        val results = searchEngine.search(items, query)

        val itemsList = buildList {
            results.artists?.let {
                L.d("Adding ${it.size} artists to search results")
                val header = BasicHeader(R.string.lbl_artists)
                add(header)
                addAll(sorts.artists.artists(it))
            }
            results.albumArtists?.let {
                L.d("Adding ${it.size} album artists to search results")
                val header = BasicHeader(R.string.lbl_album_artists)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }
                add(header)
                addAll(sorts.albumArtists.artists(it))
            }
            results.albums?.let {
                L.d("Adding ${it.size} albums to search results")
                val header = BasicHeader(R.string.lbl_albums)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(sorts.albums.albums(it))
            }
            results.playlists?.let {
                L.d("Adding ${it.size} playlists to search results")
                val header = BasicHeader(R.string.lbl_playlists)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(sorts.playlists.playlists(it))
            }
            results.genres?.let {
                L.d("Adding ${it.size} genres to search results")
                val header = BasicHeader(R.string.lbl_genres)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(sorts.genres.genres(it))
            }
            results.songs?.let {
                L.d("Adding ${it.size} songs to search results")
                val header = BasicHeader(R.string.lbl_songs)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(sorts.songs.songs(it))
            }
        }
        return sorts to itemsList
    }

    /** The current filters used for search. */
    val filters: Set<MusicType>
        get() = searchSettings.filters

    /**
     * Update the filters used by search. Will trigger a research.
     *
     * @param filters The new filters to use.
     */
    fun updateFilters(filters: Set<MusicType>) {
        searchSettings.filters = filters
        search(lastQuery, debounce = false)
    }

    /** Each section follows the sort the user picked for that list in settings. */
    private fun currentSorts() =
        SearchSorts(
            songs = listSettings.songSort,
            albums = listSettings.albumSort,
            artists = listSettings.artistSort,
            albumArtists = listSettings.albumArtistSort,
            genres = listSettings.genreSort,
            playlists = listSettings.playlistSort,
        )

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 180L
    }
}

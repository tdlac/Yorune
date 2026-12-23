/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * HomeViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.oxycblt.auxio.home.modules.HomeModuleRepository
import org.oxycblt.auxio.home.modules.HomeModuleUiModel
import org.oxycblt.auxio.home.tabs.Tab
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumGroupBy
import org.oxycblt.auxio.list.AlbumGroupedResult
import org.oxycblt.auxio.list.AlbumGrouping
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentStats
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SongFilter
import org.oxycblt.auxio.list.SongMetaSnapshot
import org.oxycblt.auxio.list.SongViewConfig
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.list.normalizedFor
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.BookmarkStore
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackHistoryManager
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.playback.favoriteSongUids
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.review.UserReview
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.auxio.util.Event
import org.oxycblt.auxio.util.MutableEvent
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * The ViewModel for managing the tab data and lists of the home view.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class HomeViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val listSettings: ListSettings,
    private val playbackSettings: PlaybackSettings,
    private val homeSettings: HomeSettings,
    private val moduleRepository: HomeModuleRepository,
    private val reviewStore: ReviewStore,
    private val listenStatsStore: ListenStatsStore,
    private val workProgressStore: WorkProgressStore,
    private val bookmarkStore: BookmarkStore,
    private val musicRepository: MusicRepository,
    private val privacyStore: org.oxycblt.auxio.privacy.PrivacyStore,
    private val workCollectionStore: org.oxycblt.auxio.collection.WorkCollectionStore,
    homeGeneratorFactory: HomeGenerator.Factory,
) : ViewModel(), HomeGenerator.Invalidator {
    private val _allSongList = MutableStateFlow(listOf<Song>())
    private val _songList = MutableStateFlow(listOf<Song>())
    /** A list of [Song]s, sorted by the preferred [Sort], to be shown in the home view. */
    val songList: StateFlow<List<Song>>
        get() = _songList

    private val _songInstructions = MutableEvent<UpdateInstructions>()
    /** Instructions for how to update [songList] in the UI. */
    val songInstructions: Event<UpdateInstructions>
        get() = _songInstructions

    /** The current [Sort] used for [songList]. */
    val songSort: Sort
        get() = listSettings.songSort

    private val _songViewConfig =
        MutableStateFlow(listSettings.songViewConfig.normalizedFor(MusicType.SONGS))
    val songViewConfig: StateFlow<SongViewConfig>
        get() = _songViewConfig

    private val _favoriteSongUids = MutableStateFlow(emptySet<Music.UID>())
    val favoriteSongUids: StateFlow<Set<Music.UID>>
        get() = _favoriteSongUids

    val songMetaSnapshot: StateFlow<SongMetaSnapshot> =
        combine(_favoriteSongUids, bookmarkStore.songBookmarksMap) { favorites, bookmarks ->
                SongMetaSnapshot(favorites, bookmarks)
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, SongMetaSnapshot())

    /** The [PlaySong] instructions to use when playing a [Song]. */
    val playWith
        get() = playbackSettings.playInListWith

    private val _allAlbumList = MutableStateFlow(listOf<Album>())
    private val _albumList = MutableStateFlow(listOf<Album>())
    /** A list of [Album]s, sorted and filtered for the main album view. */
    val albumList: StateFlow<List<Album>>
        get() = _albumList

    private val _collapsedAlbumGroups = MutableStateFlow(emptySet<String>())
    private val _albumGrouped = MutableStateFlow(AlbumGroupedResult.EMPTY)
    /** Grouped and flattened entries for the main album view. */
    val albumGrouped: StateFlow<AlbumGroupedResult>
        get() = _albumGrouped

    private val _albumInstructions = MutableEvent<UpdateInstructions>()
    /** Instructions for how to update [albumList] in the UI. */
    val albumInstructions: Event<UpdateInstructions>
        get() = _albumInstructions

    /** The current [Sort] used for [albumList]. */
    val albumSort: Sort
        get() = listSettings.albumSort

    private val _albumGridSpan = MutableStateFlow(listSettings.albumGridSpan)
    /** The number of columns for the album view (1 for list, 2..6 for grid). */
    val albumGridSpan: StateFlow<Int>
        get() = _albumGridSpan

    private val _albumViewConfig =
        MutableStateFlow(listSettings.albumViewConfig.normalizedFor(MusicType.ALBUMS))
    /** Density, metadata fields, and listening filter for the main album view. */
    val albumViewConfig: StateFlow<AlbumViewConfig>
        get() = _albumViewConfig

    /** Album ratings, or an empty map until the review store has loaded. */
    val albumRatingMap: StateFlow<Map<String, Float>> =
        combine(reviewStore.reviews, reviewStore.loadState) { reviews, loaded ->
                projectAlbumRatings(reviews, loaded)
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Batch metadata shared by every visible album card. */
    val albumMetaSnapshot: StateFlow<AlbumCardSnapshot> =
        combine(
                workProgressStore.progressMap,
                bookmarkStore.countMap,
                albumRatingMap,
            ) { progress, bookmarks, ratings ->
                AlbumCardSnapshot(progress, bookmarks, ratings)
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, AlbumCardSnapshot())

    private val _artistGridSpan = MutableStateFlow(listSettings.artistGridSpan)
    /** The number of columns for the artist view (1 for list, 2..6 for grid). */
    val artistGridSpan: StateFlow<Int>
        get() = _artistGridSpan

    private val _albumArtistGridSpan = MutableStateFlow(listSettings.albumArtistGridSpan)
    /** The number of columns for the album artist view (1 for list, 2..6 for grid). */
    val albumArtistGridSpan: StateFlow<Int>
        get() = _albumArtistGridSpan

    private val _genreGridSpan = MutableStateFlow(listSettings.genreGridSpan)
    /** The number of columns for the genre view (1 for list, 2..6 for grid). */
    val genreGridSpan: StateFlow<Int>
        get() = _genreGridSpan

    private val _albumArtistViewConfig =
        MutableStateFlow(
            listSettings.albumArtistViewConfig.normalizedFor(MusicType.ALBUM_ARTISTS)
        )
    val albumArtistViewConfig: StateFlow<ParentViewConfig>
        get() = _albumArtistViewConfig

    private val _artistViewConfig =
        MutableStateFlow(listSettings.artistViewConfig.normalizedFor(MusicType.ARTISTS))
    val artistViewConfig: StateFlow<ParentViewConfig>
        get() = _artistViewConfig

    private val _genreViewConfig =
        MutableStateFlow(listSettings.genreViewConfig.normalizedFor(MusicType.GENRES))
    val genreViewConfig: StateFlow<ParentViewConfig>
        get() = _genreViewConfig

    private val _parentMetaSnapshot = MutableStateFlow(ParentMetaSnapshot())
    val parentMetaSnapshot: StateFlow<ParentMetaSnapshot>
        get() = _parentMetaSnapshot

    private val _albumArtistList = MutableStateFlow(listOf<Artist>())
    val albumArtistList: StateFlow<List<Artist>>
        get() = _albumArtistList

    private val _albumArtistInstructions = MutableEvent<UpdateInstructions>()
    val albumArtistInstructions: Event<UpdateInstructions>
        get() = _albumArtistInstructions

    /** The current [Sort] used for [albumArtistList]. */
    val albumArtistSort: Sort
        get() = listSettings.albumArtistSort

    private val _artistList = MutableStateFlow(listOf<Artist>())
    /**
     * A list of [Artist]s, sorted by the preferred [Sort], to be shown in the home view. Note that
     * if "Hide collaborators" is on, this list will not include collaborator [Artist]s.
     */
    val artistList: MutableStateFlow<List<Artist>>
        get() = _artistList

    private val _artistInstructions = MutableEvent<UpdateInstructions>()
    /** Instructions for how to update [artistList] in the UI. */
    val artistInstructions: Event<UpdateInstructions>
        get() = _artistInstructions

    /** The current [Sort] used for [artistList]. */
    val artistSort: Sort
        get() = listSettings.artistSort

    private val _genreList = MutableStateFlow(listOf<Genre>())
    /** A list of [Genre]s, sorted by the preferred [Sort], to be shown in the home view. */
    val genreList: StateFlow<List<Genre>>
        get() = _genreList

    private val _genreInstructions = MutableEvent<UpdateInstructions>()
    /** Instructions for how to update [genreList] in the UI. */
    val genreInstructions: Event<UpdateInstructions>
        get() = _genreInstructions

    /** The current [Sort] used for [genreList]. */
    val genreSort: Sort
        get() = listSettings.genreSort

    private val _playlistList = MutableStateFlow(listOf<Playlist>())
    /** A list of [Playlist]s, sorted by the preferred [Sort], to be shown in the home view. */
    val playlistList: StateFlow<List<Playlist>>
        get() = _playlistList

    private val _empty = MutableStateFlow(false)
    val empty: StateFlow<Boolean>
        get() = _empty

    private val _playlistInstructions = MutableEvent<UpdateInstructions>()
    /** Instructions for how to update [genreList] in the UI. */
    val playlistInstructions: Event<UpdateInstructions>
        get() = _playlistInstructions

    /** The current [Sort] used for [genreList]. */
    val playlistSort: Sort
        get() = listSettings.playlistSort

    private val _homeModules = MutableStateFlow(emptyList<HomeModuleUiModel>())
    /** The configured Discover modules, ready to render. */
    val homeModules: StateFlow<List<HomeModuleUiModel>>
        get() = _homeModules

    private val _showAlbumsTab = MutableEvent<Unit>()
    /** Request from a module's "More" button; the fragment maps it to the pager. */
    val showAlbumsTab: Event<Unit>
        get() = _showAlbumsTab

    private val _returnToStartTab = MutableEvent<Unit>()
    /** Request from root back navigation to return to the first library tab. */
    val returnToStartTab: Event<Unit>
        get() = _returnToStartTab

    private val _scrollToTop = MutableEvent<MusicType>()
    /** Request from re-tapping the active tab to smoothly scroll its list to top. */
    val scrollToTop: Event<MusicType>
        get() = _scrollToTop

    private val moduleRequests =
        MutableSharedFlow<Unit>(
            replay = 0,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    private val homeGenerator = homeGeneratorFactory.create(this)

    /**
     * A list of [MusicType] corresponding to the current [Tab] configuration, excluding invisible
     * [Tab]s.
     */
    var currentTabTypes = homeGenerator.tabs()
        private set

    private val _currentTabType =
        MutableStateFlow(currentTabTypes.firstOrNull() ?: MusicType.DISCOVER)
    /** The [MusicType] of the currently shown [Tab]. */
    val currentTabType: StateFlow<MusicType> = _currentTabType

    private val _currentTabPosition = MutableStateFlow(0)
    /** Zero-based ViewPager2 position of the currently shown [Tab]. */
    val currentTabPosition: StateFlow<Int> = _currentTabPosition

    private val _shouldRecreate = MutableEvent<Unit>()
    /**
     * A marker to re-create all library tabs, usually initiated by a settings change. When this
     * flag is true, all tabs (and their respective ViewPager2 fragments) will be re-created from
     * scratch.
     */
    val recreateTabs: Event<Unit>
        get() = _shouldRecreate

    private val _isFastScrolling = MutableStateFlow(false)
    /** A marker for whether the user is fast-scrolling in the home view or not. */
    val isFastScrolling: StateFlow<Boolean> = _isFastScrolling

    private val _showOuter = MutableEvent<Outer>()
    val showOuter: Event<Outer>
        get() = _showOuter

    private val _chooseMusicLocations = MutableEvent<Unit>()
    val chooseMusicLocations: Event<Unit>
        get() = _chooseMusicLocations

    init {
        homeGenerator.attach()
        viewModelScope.launch { moduleRequests.collect { loadHomeModules() } }
        invalidateHomeModules()
        // Scores only become meaningful once the initial disk read has finished.
        viewModelScope.launch {
            combine(reviewStore.loadState, reviewStore.reviews) { _, _ -> Unit }
                .drop(1)
                .collect { invalidateHomeModules() }
        }
        viewModelScope.launch {
            workProgressStore.progressMap.collect { refreshAlbums(UpdateInstructions.Replace(0)) }
        }
        viewModelScope.launch {
            bookmarkStore.songBookmarksMap.collect {
                refreshSongs(UpdateInstructions.Replace(0))
            }
        }
        viewModelScope.launch {
            PlaybackHistoryManager.revision.collect { invalidateHomeModules() }
        }
        viewModelScope.launch {
            listenStatsStore.revision.drop(1).collect { invalidateHomeModules() }
        }
        viewModelScope.launch {
            privacyStore.hiddenAlbumIds
                .drop(1)
                .collect {
                    refreshAlbums(UpdateInstructions.Replace(0))
                    invalidateHomeModules()
                }
        }
        viewModelScope.launch {
            workCollectionStore.collections.drop(1).collect { invalidateHomeModules() }
        }
    }

    private suspend fun loadHomeModules() {
        val layout = homeSettings.homeModules
        _homeModules.value =
            moduleRepository.load(layout, currentTabTypes.contains(MusicType.ALBUMS))
    }

    override fun invalidateHomeModules() {
        moduleRequests.tryEmit(Unit)
    }

    override fun invalidateAlbumViewConfig() {
        val next = listSettings.albumViewConfig.normalizedFor(MusicType.ALBUMS)
        if (next.groupBy != _albumViewConfig.value.groupBy) {
            _collapsedAlbumGroups.value = emptySet()
        }
        _albumViewConfig.value = next
        refreshAlbums(UpdateInstructions.Replace(0))
    }

    override fun invalidateSongViewConfig() {
        _songViewConfig.value = listSettings.songViewConfig.normalizedFor(MusicType.SONGS)
        refreshSongs(UpdateInstructions.Replace(0))
    }

    override fun invalidateAlbumArtistViewConfig() {
        _albumArtistViewConfig.value =
            listSettings.albumArtistViewConfig.normalizedFor(MusicType.ALBUM_ARTISTS)
        _albumArtistInstructions.put(UpdateInstructions.Replace(0))
    }

    override fun invalidateArtistViewConfig() {
        _artistViewConfig.value =
            listSettings.artistViewConfig.normalizedFor(MusicType.ARTISTS)
        _artistInstructions.put(UpdateInstructions.Replace(0))
    }

    override fun invalidateGenreViewConfig() {
        _genreViewConfig.value = listSettings.genreViewConfig.normalizedFor(MusicType.GENRES)
        _genreInstructions.put(UpdateInstructions.Replace(0))
    }

    private fun refreshSongs(instructions: UpdateInstructions) {
        val filtered =
            filterSongs(
                _allSongList.value,
                _songViewConfig.value.filter,
                _favoriteSongUids.value,
                bookmarkStore.songBookmarksMap.value.keys,
            )
        if (filtered != _songList.value) {
            _songList.value = filtered
            _songInstructions.put(instructions)
        }
    }

    private fun refreshFavoriteSongUids() {
        val favorites = musicRepository.library?.favoriteSongUids(context).orEmpty()
        if (_favoriteSongUids.value != favorites) {
            _favoriteSongUids.value = favorites
            refreshSongs(UpdateInstructions.Replace(0))
        }
    }

    private fun refreshAlbums(instructions: UpdateInstructions) {
        val progress = workProgressStore.progressMap.value
        val config = _albumViewConfig.value
        val filtered =
            _allAlbumList.value.filter { album ->
                !privacyStore.isAlbumHidden(album) &&
                    config.matches(album, progress[album.uid.toString()])
            }
        val grouped = AlbumGrouping.build(filtered, config.groupBy, _collapsedAlbumGroups.value)
        if (filtered != _albumList.value || grouped != _albumGrouped.value) {
            _albumList.value = filtered
            _albumGrouped.value = grouped
            _albumInstructions.put(instructions)
        }
    }

    /** Re-evaluate date-based modules when Discover becomes visible again. */
    fun refreshHomeModules() = invalidateHomeModules()

    /**
     * Re-read every grid span after a configuration change (rotation or multi-window resize) so
     * that the value remembered for the new orientation takes effect immediately.
     */
    fun syncGridSpansForConfig(isLandscape: Boolean, screenWidthDp: Int) {
        _albumGridSpan.value = listSettings.getAlbumGridSpan(isLandscape, screenWidthDp)
        _artistGridSpan.value = listSettings.getArtistGridSpan(isLandscape, screenWidthDp)
        _albumArtistGridSpan.value =
            listSettings.getAlbumArtistGridSpan(isLandscape, screenWidthDp)
        _genreGridSpan.value = listSettings.getGenreGridSpan(isLandscape, screenWidthDp)
    }

    fun showAlbumsTab() {
        _showAlbumsTab.put(Unit)
    }

    fun returnToStartTab() {
        _returnToStartTab.put(Unit)
    }

    fun requestScrollToTop(tabType: MusicType) {
        _scrollToTop.put(tabType)
    }

    override fun onCleared() {
        super.onCleared()
        homeGenerator.release()
    }

    private var parentMetaJob: kotlinx.coroutines.Job? = null
    private val listSortJobs = mutableMapOf<MusicType, kotlinx.coroutines.Job>()

    override fun invalidateEmpty() {
        val library = musicRepository.library
        _empty.value = library?.empty() ?: true
        refreshFavoriteSongUids()
        parentMetaJob?.cancel()
        if (library == null) {
            _parentMetaSnapshot.value = ParentMetaSnapshot()
            return
        }
        val parentCount = library.albumArtists.size + library.artists.size + library.genres.size
        if (parentCount <= SYNC_COMPUTE_THRESHOLD) {
            _parentMetaSnapshot.value = buildParentMetaSnapshot(library)
        } else {
            parentMetaJob =
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    val computed = buildParentMetaSnapshot(library)
                    _parentMetaSnapshot.value = computed
                }
        }
    }

    override fun invalidateMusic(type: MusicType, instructions: UpdateInstructions) {
        if (type == MusicType.DISCOVER) return
        if (type == MusicType.PLAYLISTS) {
            refreshFavoriteSongUids()
            _playlistInstructions.put(instructions)
            _playlistList.value = homeGenerator.playlists()
            return
        }
        val library = musicRepository.library
        val itemCount =
            runCatching {
                    when (type) {
                        MusicType.SONGS -> library?.songs?.size ?: 0
                        MusicType.ALBUMS -> library?.albums?.size ?: 0
                        MusicType.ALBUM_ARTISTS -> library?.albumArtists?.size ?: 0
                        MusicType.ARTISTS -> library?.artists?.size ?: 0
                        MusicType.GENRES -> library?.genres?.size ?: 0
                        MusicType.DISCOVER, MusicType.PLAYLISTS -> 0
                    }
                }
                .getOrDefault(0)
        listSortJobs.remove(type)?.cancel()
        if (itemCount <= SYNC_COMPUTE_THRESHOLD) {
            applyMusicListSync(type, instructions)
            return
        }
        listSortJobs[type] =
            viewModelScope.launch {
                val sorted =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        when (type) {
                            MusicType.SONGS -> homeGenerator.songs()
                            MusicType.ALBUMS -> homeGenerator.albums()
                            MusicType.ALBUM_ARTISTS -> homeGenerator.albumArtists()
                            MusicType.ARTISTS -> homeGenerator.artists()
                            MusicType.GENRES -> homeGenerator.genres()
                            MusicType.DISCOVER, MusicType.PLAYLISTS -> emptyList()
                        }
                    }
                @Suppress("UNCHECKED_CAST")
                when (type) {
                    MusicType.SONGS -> {
                        _allSongList.value = sorted as List<Song>
                        refreshSongs(instructions)
                    }
                    MusicType.ALBUMS -> {
                        _allAlbumList.value = sorted as List<Album>
                        refreshAlbums(instructions)
                    }
                    MusicType.ALBUM_ARTISTS -> {
                        _albumArtistInstructions.put(instructions)
                        _albumArtistList.value = sorted as List<Artist>
                    }
                    MusicType.ARTISTS -> {
                        _artistInstructions.put(instructions)
                        _artistList.value = sorted as List<Artist>
                    }
                    MusicType.GENRES -> {
                        _genreInstructions.put(instructions)
                        _genreList.value = sorted as List<Genre>
                    }
                    MusicType.DISCOVER, MusicType.PLAYLISTS -> {}
                }
            }
    }

    private fun applyMusicListSync(type: MusicType, instructions: UpdateInstructions) {
        when (type) {
            MusicType.SONGS -> {
                _allSongList.value = homeGenerator.songs()
                refreshSongs(instructions)
            }
            MusicType.ALBUMS -> {
                _allAlbumList.value = homeGenerator.albums()
                refreshAlbums(instructions)
            }
            MusicType.ALBUM_ARTISTS -> {
                _albumArtistInstructions.put(instructions)
                _albumArtistList.value = homeGenerator.albumArtists()
            }
            MusicType.ARTISTS -> {
                _artistInstructions.put(instructions)
                _artistList.value = homeGenerator.artists()
            }
            MusicType.GENRES -> {
                _genreInstructions.put(instructions)
                _genreList.value = homeGenerator.genres()
            }
            MusicType.DISCOVER, MusicType.PLAYLISTS -> {}
        }
    }

    override fun invalidateTabs() {
        currentTabTypes = homeGenerator.tabs()
        _currentTabPosition.value = 0
        _currentTabType.value = currentTabTypes.firstOrNull() ?: MusicType.DISCOVER
        _shouldRecreate.put(Unit)
        // The album tab may have been hidden, which changes which modules show "More".
        invalidateHomeModules()
    }

    /**
     * Apply a new [Sort] to [songList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applySongSort(sort: Sort) {
        listSettings.songSort = sort
    }

    /**
     * Apply a new [Sort] to [albumList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyAlbumSort(sort: Sort) {
        listSettings.albumSort = sort
    }

    /**
     * Apply a new column count for the album view (1 for list, 2..6 for grid).
     *
     * @param span The new column count.
     * @param isLandscape When non-null, store the value for that specific orientation; when null,
     *   use the legacy orientation-agnostic setter.
     */
    fun setAlbumGridSpan(span: Int, isLandscape: Boolean? = null) {
        val coerced = span.coerceIn(1, 6)
        if (isLandscape == null) {
            listSettings.albumGridSpan = coerced
        } else {
            listSettings.setAlbumGridSpan(coerced, isLandscape)
        }
        _albumGridSpan.value = coerced
    }

    /** Clear the stored album span for this orientation and fall back to the screen-size default. */
    fun resetAlbumGridSpan(isLandscape: Boolean, screenWidthDp: Int) {
        _albumGridSpan.value = listSettings.resetAlbumGridSpan(isLandscape, screenWidthDp)
    }

    /** Apply a new main-album display configuration and listening filter. */
    fun setAlbumViewConfig(config: AlbumViewConfig) {
        val normalized = config.normalizedFor(MusicType.ALBUMS)
        if (normalized.groupBy != _albumViewConfig.value.groupBy) {
            _collapsedAlbumGroups.value = emptySet()
        }
        listSettings.albumViewConfig = normalized
        _albumViewConfig.value = normalized
        refreshAlbums(UpdateInstructions.Replace(0))
    }

    fun updateAlbumViewConfig(update: (AlbumViewConfig) -> AlbumViewConfig) {
        setAlbumViewConfig(update(_albumViewConfig.value))
    }

    fun toggleAlbumGroup(groupKey: String) {
        val current = _collapsedAlbumGroups.value
        val updated = if (groupKey in current) current - groupKey else current + groupKey
        _collapsedAlbumGroups.value = updated
        _albumGrouped.value =
            AlbumGrouping.build(_albumList.value, _albumViewConfig.value.groupBy, updated)
        _albumInstructions.put(UpdateInstructions.Diff)
    }

    fun toggleAllAlbumGroups() {
        val current = _albumGrouped.value
        if (current.allGroupKeys.isEmpty()) {
            return
        }
        val updated = if (current.allCollapsed) emptySet() else current.allGroupKeys
        _collapsedAlbumGroups.value = updated
        _albumGrouped.value =
            AlbumGrouping.build(_albumList.value, _albumViewConfig.value.groupBy, updated)
        _albumInstructions.put(UpdateInstructions.Diff)
    }

    fun clearAlbumGrouping() {
        updateAlbumViewConfig { it.copy(groupBy = AlbumGroupBy.NONE) }
    }

    fun setSongViewConfig(config: SongViewConfig) {
        val normalized = config.normalizedFor(MusicType.SONGS)
        listSettings.songViewConfig = normalized
        _songViewConfig.value = normalized
        refreshSongs(UpdateInstructions.Replace(0))
    }

    fun updateSongViewConfig(update: (SongViewConfig) -> SongViewConfig) {
        setSongViewConfig(update(_songViewConfig.value))
    }

    /**
     * Apply a new column count for the artist view (1 for list, 2..6 for grid).
     *
     * @param span The new column count.
     * @param isLandscape When non-null, store the value for that specific orientation; when null,
     *   use the legacy orientation-agnostic setter.
     */
    fun setArtistGridSpan(span: Int, isLandscape: Boolean? = null) {
        val coerced = span.coerceIn(1, 6)
        if (isLandscape == null) {
            listSettings.artistGridSpan = coerced
        } else {
            listSettings.setArtistGridSpan(coerced, isLandscape)
        }
        _artistGridSpan.value = coerced
    }

    /** Clear the stored artist span for this orientation and fall back to the screen-size default. */
    fun resetArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int) {
        _artistGridSpan.value = listSettings.resetArtistGridSpan(isLandscape, screenWidthDp)
    }

    /**
     * Apply a new column count for the album artist view (1 for list, 2..6 for grid).
     *
     * @param span The new column count.
     * @param isLandscape When non-null, store the value for that specific orientation; when null,
     *   use the legacy orientation-agnostic setter.
     */
    fun setAlbumArtistGridSpan(span: Int, isLandscape: Boolean? = null) {
        val coerced = span.coerceIn(1, 6)
        if (isLandscape == null) {
            listSettings.albumArtistGridSpan = coerced
        } else {
            listSettings.setAlbumArtistGridSpan(coerced, isLandscape)
        }
        _albumArtistGridSpan.value = coerced
    }

    /**
     * Clear the stored album artist span for this orientation and fall back to the screen-size
     * default.
     */
    fun resetAlbumArtistGridSpan(isLandscape: Boolean, screenWidthDp: Int) {
        _albumArtistGridSpan.value =
            listSettings.resetAlbumArtistGridSpan(isLandscape, screenWidthDp)
    }

    /**
     * Apply a new column count for the genre view (1 for list, 2..6 for grid).
     *
     * @param span The new column count.
     * @param isLandscape When non-null, store the value for that specific orientation; when null,
     *   use the legacy orientation-agnostic setter.
     */
    fun setGenreGridSpan(span: Int, isLandscape: Boolean? = null) {
        val coerced = span.coerceIn(1, 6)
        if (isLandscape == null) {
            listSettings.genreGridSpan = coerced
        } else {
            listSettings.setGenreGridSpan(coerced, isLandscape)
        }
        _genreGridSpan.value = coerced
    }

    /** Clear the stored genre span for this orientation and fall back to the screen-size default. */
    fun resetGenreGridSpan(isLandscape: Boolean, screenWidthDp: Int) {
        _genreGridSpan.value = listSettings.resetGenreGridSpan(isLandscape, screenWidthDp)
    }

    fun setAlbumArtistViewConfig(config: ParentViewConfig) {
        val normalized = config.normalizedFor(MusicType.ALBUM_ARTISTS)
        listSettings.albumArtistViewConfig = normalized
        _albumArtistViewConfig.value = normalized
        _albumArtistInstructions.put(UpdateInstructions.Replace(0))
    }

    fun updateAlbumArtistViewConfig(update: (ParentViewConfig) -> ParentViewConfig) {
        setAlbumArtistViewConfig(update(_albumArtistViewConfig.value))
    }

    fun setArtistViewConfig(config: ParentViewConfig) {
        val normalized = config.normalizedFor(MusicType.ARTISTS)
        listSettings.artistViewConfig = normalized
        _artistViewConfig.value = normalized
        _artistInstructions.put(UpdateInstructions.Replace(0))
    }

    fun updateArtistViewConfig(update: (ParentViewConfig) -> ParentViewConfig) {
        setArtistViewConfig(update(_artistViewConfig.value))
    }

    fun setGenreViewConfig(config: ParentViewConfig) {
        val normalized = config.normalizedFor(MusicType.GENRES)
        listSettings.genreViewConfig = normalized
        _genreViewConfig.value = normalized
        _genreInstructions.put(UpdateInstructions.Replace(0))
    }

    fun updateGenreViewConfig(update: (ParentViewConfig) -> ParentViewConfig) {
        setGenreViewConfig(update(_genreViewConfig.value))
    }

    /**
     * Apply a new [Sort] to [artistList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyArtistSort(sort: Sort) {
        listSettings.artistSort = sort
    }

    /**
     * Apply a new [Sort] to [albumArtistList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyAlbumArtistSort(sort: Sort) {
        listSettings.albumArtistSort = sort
    }

    /**
     * Apply a new [Sort] to [genreList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreSort(sort: Sort) {
        listSettings.genreSort = sort
    }

    /**
     * Apply a new [Sort] to [playlistList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyPlaylistSort(sort: Sort) {
        listSettings.playlistSort = sort
    }

    /**
     * Update [currentTabType] to reflect a new ViewPager2 position
     *
     * @param pagerPos The new position of the ViewPager2 instance.
     */
    fun synchronizeTabPosition(pagerPos: Int) {
        val tabType = currentTabTypes.getOrNull(pagerPos) ?: return
        L.d("Updating current tab to $tabType")
        _currentTabPosition.value = pagerPos
        _currentTabType.value = tabType
    }

    /**
     * Update whether the user is fast scrolling or not in the home view.
     *
     * @param isFastScrolling true if the user is currently fast scrolling, false otherwise.
     */
    fun setFastScrolling(isFastScrolling: Boolean) {
        L.d("Updating fast scrolling state: $isFastScrolling")
        _isFastScrolling.value = isFastScrolling
    }

    fun startChooseMusicLocations() {
        _chooseMusicLocations.put(Unit)
    }

    fun showSettings() {
        _showOuter.put(Outer.Settings)
    }

    fun showStats() {
        _showOuter.put(Outer.Stats)
    }

    fun showAbout() {
        _showOuter.put(Outer.About)
    }

    private companion object {
        private const val SYNC_COMPUTE_THRESHOLD = 128
    }
}

internal fun filterSongs(
    songs: List<Song>,
    filter: SongFilter,
    favoriteSongUids: Set<Music.UID>,
    bookmarkedSongUids: Set<String>,
): List<Song> =
    when (filter) {
        SongFilter.ALL -> songs
        SongFilter.FAVORITE -> songs.filter { it.uid in favoriteSongUids }
        SongFilter.BOOKMARKED -> songs.filter { it.uid.toString() in bookmarkedSongUids }
    }

internal fun buildParentMetaSnapshot(library: Library): ParentMetaSnapshot {
    val albumDetails = mutableMapOf<String, ParentAlbumDetails>()
    fun detailsOf(album: Album): ParentAlbumDetails =
        albumDetails.getOrPut(album.uid.toString()) {
            val meta = DoujinAggregator.metaOf(album)
            ParentAlbumDetails(
                spendJpy = meta?.spendJpy,
                latestReleaseDate =
                    SortBasis.normalizeIsoDate(meta?.releaseDate)
                        ?: SortBasis.normalizeIsoDate(album.dates?.max?.toString()),
                latestAddedMs = album.addedMs.takeIf { it > 0 },
                purchaseDate = SortBasis.normalizeIsoDate(meta?.purchaseDate),
                circle = DoujinAggregator.circleOf(album)?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

    val stats = mutableMapOf<String, ParentStats>()
    val parents = library.albumArtists + library.artists + library.genres
    for (parent in parents) {
        val songs = parent.songs.distinctBy { it.uid }
        val albums = songs.map { it.album }.distinctBy { it.uid }
        var spend: Int? = null
        for (album in albums) {
            val amount = detailsOf(album).spendJpy ?: continue
            spend = (spend ?: 0) + amount
        }
        stats[parent.uid.toString()] =
            ParentStats(
                albumCount = albums.size,
                songCount = songs.size,
                totalDurationMs = songs.sumOf { it.durationMs },
                totalSpendJpy = spend,
                latestReleaseDate =
                    albums.mapNotNull { detailsOf(it).latestReleaseDate }.maxOrNull(),
                latestAddedMs = albums.mapNotNull { detailsOf(it).latestAddedMs }.maxOrNull(),
                purchaseDate = albums.mapNotNull { detailsOf(it).purchaseDate }.minOrNull(),
                circle = albums.mapNotNull { detailsOf(it).circle }.minOrNull(),
            )
    }
    return ParentMetaSnapshot(stats)
}

private data class ParentAlbumDetails(
    val spendJpy: Int?,
    val latestReleaseDate: String?,
    val latestAddedMs: Long?,
    val purchaseDate: String?,
    val circle: String?,
)

internal fun projectAlbumRatings(
    reviews: Map<String, UserReview>,
    loaded: Boolean,
): Map<String, Float> {
    if (!loaded) {
        return emptyMap()
    }
    return reviews.entries.mapNotNull { (key, review) ->
        val score = review.effectiveRating
        if (!key.startsWith(ALBUM_REVIEW_PREFIX) || score <= 0f) {
            null
        } else {
            key.removePrefix(ALBUM_REVIEW_PREFIX) to score
        }
    }.toMap()
}

private const val ALBUM_REVIEW_PREFIX = "a:"

sealed interface Outer {
    data object Settings : Outer

    data object Stats : Outer

    data object About : Outer
}

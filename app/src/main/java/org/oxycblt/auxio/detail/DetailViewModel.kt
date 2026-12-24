/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * DetailViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.detail.list.DiscDivider
import org.oxycblt.auxio.detail.list.DiscHeader
import org.oxycblt.auxio.detail.list.EditHeader
import org.oxycblt.auxio.detail.list.SongProperty
import org.oxycblt.auxio.detail.list.SortHeader
import org.oxycblt.auxio.list.BasicHeader
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.list.PlainDivider
import org.oxycblt.auxio.list.PlainHeader
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.util.Event
import org.oxycblt.auxio.util.MutableEvent
import org.oxycblt.auxio.util.unlikelyToBeNull
import org.oxycblt.auxio.webdav.AlbumDownloadState
import org.oxycblt.auxio.webdav.WebDavDownload
import org.oxycblt.auxio.webdav.WebDavSong
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * [ViewModel] that manages the Song, Album, Artist, and Genre detail views. Keeps track of the
 * current item they are showing, sub-data to display, and configuration.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class DetailViewModel
@Inject
constructor(
    private val listSettings: ListSettings,
    private val musicRepository: MusicRepository,
    private val playbackSettings: PlaybackSettings,
    private val webDavDownload: WebDavDownload,
    detailGeneratorFactory: DetailGenerator.Factory,
) : ViewModel(), DetailGenerator.Invalidator {
    private val _toShow = MutableEvent<Show>()

    /**
     * A [Show] command that is awaiting a view capable of responding to it. Null if none currently.
     */
    val toShow: Event<Show>
        get() = _toShow

    // --- SONG ---

    private val _currentSong = MutableStateFlow<Song?>(null)

    /** The current [Song] to display. Null if there is nothing to show. */
    val currentSong: StateFlow<Song?>
        get() = _currentSong

    private val _currentSongProperties = MutableStateFlow<List<SongProperty>>(listOf())

    /** The current properties of [currentSong]. Empty if nothing to show. */
    val currentSongProperties: StateFlow<List<SongProperty>>
        get() = _currentSongProperties

    // --- ALBUM ---

    private val _currentAlbum = IdentityStateFlow<Album?>(null)

    /** The current [Album] to display. Null if there is nothing to show. */
    val currentAlbum: StateFlow<Album?>
        get() = _currentAlbum

    private val _albumSongList = MutableStateFlow(listOf<Item>())

    /** The current list data derived from [currentAlbum]. */
    val albumSongList: StateFlow<List<Item>>
        get() = _albumSongList

    private val _albumSongInstructions = MutableEvent<UpdateInstructions>()

    /** Instructions for updating [albumSongList] in the UI. */
    val albumSongInstructions: Event<UpdateInstructions>
        get() = _albumSongInstructions

    /** The current [Sort] used for [Song]s in [albumSongList]. */
    val albumSongSort: Sort
        get() = listSettings.albumSongSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Album] details. */
    val playInAlbumWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromAlbum

    private val _albumDownloadState = MutableStateFlow<AlbumDownloadState?>(null)
    private var albumPrefetchJob: kotlinx.coroutines.Job? = null

    /**
     * The offline status of [currentAlbum], or null when the album is entirely local and has
     * nothing to fetch. Flattened here so the page reads one value instead of polling the download
     * manager.
     */
    val albumDownloadState: StateFlow<AlbumDownloadState?>
        get() = _albumDownloadState

    // --- ARTIST ---

    private val _currentArtist = IdentityStateFlow<Artist?>(null)

    /** The current [Artist] to display. Null if there is nothing to show. */
    val currentArtist: StateFlow<Artist?>
        get() = _currentArtist

    private val _artistGenreFilter = MutableStateFlow<Music.UID?>(null)

    /** 非空表示当前艺术家页是"从某个流派进入"的，只展示该流派内的专辑/歌曲。 */
    val artistGenreFilter: StateFlow<Music.UID?>
        get() = _artistGenreFilter

    private val _artistDetail = MutableStateFlow<Detail<Artist>?>(null)

    /** 艺术家页当前实际展示的分区集合（已含流派过滤），头部计数与播放子集的唯一来源。 */
    val artistDetail: StateFlow<Detail<Artist>?>
        get() = _artistDetail

    fun artistGenreName(): String? =
        _artistGenreFilter.value?.let {
            (musicRepository.library?.findGenre(it)?.name as? org.oxycblt.musikr.tag.Name.Known)
                ?.raw
        }

    private val _artistSongList = MutableStateFlow(listOf<Item>())

    /** The current list derived from [currentArtist]. */
    val artistSongList: StateFlow<List<Item>> = _artistSongList

    private val _artistSongInstructions = MutableEvent<UpdateInstructions>()

    /** Instructions for updating [artistSongList] in the UI. */
    val artistSongInstructions: Event<UpdateInstructions>
        get() = _artistSongInstructions

    /** 艺术家页标签条当前要展示的区段。null 是分栏布局：标签没有意义，全部区段同屏； 空集是资料页，列表本身不留内容。 */
    private var artistTabKinds: Set<SectionKind>? = null

    /**
     * Choose which sections [artistSongList] shows. The fragment calls this on every attach so that
     * a rotation into the dual-pane layout can drop a stale single-tab filter.
     */
    fun setArtistTab(kinds: Set<SectionKind>?) {
        if (artistTabKinds == kinds) return
        artistTabKinds = kinds
        val detail = _artistDetail.value ?: return
        refreshDetail(detail, _currentArtist, _artistSongList, _artistSongInstructions, null, kinds)
    }

    /** The current [Sort] used for [Song]s in [artistSongList]. */
    val artistSongSort: Sort
        get() = listSettings.artistSongSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Artist] details. */
    val playInArtistWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromArtist(currentArtist.value)

    // --- GENRE ---

    private val _currentGenre = IdentityStateFlow<Genre?>(null)

    /** The current [Genre] to display. Null if there is nothing to show. */
    val currentGenre: StateFlow<Genre?>
        get() = _currentGenre

    private var genreDetailCache: Detail<Genre>? = null

    /** 流派页标签条当前要展示的区段，语义同 [setArtistTab]。 */
    private var genreTabKinds: Set<SectionKind>? = null

    /**
     * 流派页排序弹窗当前该排哪一段。三个标签各有各的依据（[genreSongSort]、
     * [genreAlbumSort]、[genreArtistSort]），排序入口有两个（工具栏上的按钮与区段标题上的按钮），
     * 所以得记住此刻要排的是哪一段，弹窗才能给出对应的词表、写到对应的设置里。
     *
     * 分栏布局下三段同屏，没有单一「当前段」，这时按曲目排（与区段标题上的排序按钮一致）。
     */
    val genreSortTarget: StateFlow<SectionKind>
        get() = genreSortTargetFlow

    private val genreSortTargetFlow = MutableStateFlow(SectionKind.Songs)

    /** 记下流派页下一次排序要作用的那一段。 */
    fun setGenreSortTarget(target: SectionKind) {
        if (genreSortTargetFlow.value != target) {
            genreSortTargetFlow.value = target
        }
    }

    /** 流派页三个区段的标题：各自带排序入口，所以那一栏的标题行不再是单纯的 BasicHeader。 标签条已经写明这一栏是什么，标题只留排序按钮的位置。 */
    private fun genreSectionHeader(section: DetailSection.PlainSection<*>): PlainHeader? =
        when (section.kind) {
            SectionKind.Albums -> SortHeader(section.stringRes, SectionKind.Albums)
            SectionKind.Artists -> SortHeader(section.stringRes, SectionKind.Artists)
            SectionKind.Songs -> SortHeader(section.stringRes, SectionKind.Songs)
        }

    fun setGenreTab(kinds: Set<SectionKind>?) {
        if (genreTabKinds == kinds) return
        genreTabKinds = kinds
        // 单一区段时排那一段；分栏（kinds == null）时三段同屏，排序入口跟曲目区段的标题按钮走。
        val target =
            when {
                kinds == null -> SectionKind.Songs
                SectionKind.Albums in kinds -> SectionKind.Albums
                SectionKind.Artists in kinds -> SectionKind.Artists
                else -> SectionKind.Songs
            }
        setGenreSortTarget(target)
        val detail = genreDetailCache ?: return
        refreshDetail(
            detail,
            _currentGenre,
            _genreSongList,
            _genreSongInstructions,
            null,
            kinds,
            sectionHeader = ::genreSectionHeader,
        )
    }

    private val _genreSongList = MutableStateFlow(listOf<Item>())

    /** The current list data derived from [currentGenre]. */
    val genreSongList: StateFlow<List<Item>> = _genreSongList

    private val _genreSongInstructions = MutableEvent<UpdateInstructions>()

    /** Instructions for updating [artistSongList] in the UI. */
    val genreSongInstructions: Event<UpdateInstructions>
        get() = _genreSongInstructions

    /** The current [Sort] used for [Song]s in [genreSongList]. */
    val genreSongSort: Sort
        get() = listSettings.genreSongSort

    /** The current [Sort] used for [Album]s in the Genre detail view. */
    val genreAlbumSort: Sort
        get() = listSettings.genreAlbumSort

    /** The current [Sort] used for [Artist]s in the Genre detail view. */
    val genreArtistSort: Sort
        get() = listSettings.genreArtistSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Genre] details. */
    val playInGenreWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromGenre(currentGenre.value)

    // --- PLAYLIST ---

    private val _currentPlaylist = IdentityStateFlow<Playlist?>(null)

    /** The current [Playlist] to display. Null if there is nothing to do. */
    val currentPlaylist: StateFlow<Playlist?>
        get() = _currentPlaylist

    private val _playlistSongList = MutableStateFlow(listOf<Item>())

    /** The current list data derived from [currentPlaylist] */
    val playlistSongList: StateFlow<List<Item>> = _playlistSongList

    private val _playlistSongInstructions = MutableEvent<UpdateInstructions>()

    /** Instructions for updating [playlistSongList] in the UI. */
    val playlistSongInstructions: Event<UpdateInstructions>
        get() = _playlistSongInstructions

    private val _editedPlaylist = MutableStateFlow<List<Song>?>(null)

    /**
     * The [Sort.Mode] applied by the current playlist editing session, if any. Song rows echo its
     * value like the home lists do; a saved playlist keeps a manual order, so there is no basis to
     * show once the session ends.
     */
    var playlistSongSortMode: Sort.Mode? = null
        private set

    /**
     * The new playlist songs created during the current editing session. Null if no editing session
     * is occurring.
     */
    val editedPlaylist: StateFlow<List<Song>?>
        get() = _editedPlaylist

    private val _confirmDropPlaylistEdit = MutableEvent<Unit>()
    /** Emitted when leaving playlist edit mode with unsaved changes. */
    val confirmDropPlaylistEdit: Event<Unit>
        get() = _confirmDropPlaylistEdit

    val isPlaylistEditDirty: Boolean
        get() {
            val edited = _editedPlaylist.value ?: return false
            val original = _currentPlaylist.value?.songs ?: return false
            return edited != original
        }

    /** The [PlaySong] instructions to use when playing a [Song] from [Genre] details. */
    val playInPlaylistWith
        get() =
            playbackSettings.inParentPlaybackMode
                ?: PlaySong.FromPlaylist(unlikelyToBeNull(currentPlaylist.value))

    private val detailGenerator = detailGeneratorFactory.create(this)

    init {
        detailGenerator.attach()
        viewModelScope.launch {
            combine(currentAlbum, webDavDownload.downloadedKeys, webDavDownload.activeDownloads) {
                    album,
                    _,
                    _ ->
                    album?.let(webDavDownload::stateOf)
                }
                .collect { _albumDownloadState.value = it }
        }
    }

    override fun onCleared() {
        detailGenerator.release()
    }

    fun refreshCurrentAlbum() {
        val uid = currentAlbum.value?.uid ?: return
        val album = detailGenerator.album(uid)
        refreshDetail(album, _currentAlbum, _albumSongList, _albumSongInstructions, -1)
    }

    override fun invalidate(type: MusicType, replace: Int?, replaceSection: SectionKind?) {
        when (type) {
            MusicType.ALBUMS -> {
                val album = detailGenerator.album(currentAlbum.value?.uid ?: return)
                refreshDetail(album, _currentAlbum, _albumSongList, _albumSongInstructions, replace)
            }
            MusicType.ARTISTS -> {
                val artist =
                    detailGenerator.artist(
                        currentArtist.value?.uid ?: return,
                        _artistGenreFilter.value,
                    )
                _artistDetail.value = artist
                refreshDetail(
                    artist,
                    _currentArtist,
                    _artistSongList,
                    _artistSongInstructions,
                    replace,
                    artistTabKinds,
                )
            }
            MusicType.GENRES -> {
                val genre = detailGenerator.genre(currentGenre.value?.uid ?: return)
                genreDetailCache = genre
                refreshDetail(
                    genre,
                    _currentGenre,
                    _genreSongList,
                    _genreSongInstructions,
                    replace,
                    genreTabKinds,
                    sectionHeader = ::genreSectionHeader,
                    replaceSection = replaceSection,
                )
            }
            MusicType.PLAYLISTS -> {
                refreshPlaylist(currentPlaylist.value?.uid ?: return)
            }
            else -> error("Unexpected music type $type")
        }
    }

    /**
     * Navigate to the details (properties) of a [Song].
     *
     * @param song The [Song] to navigate with.
     */
    fun showSong(song: Song) = showImpl(Show.SongDetails(song))

    /**
     * Navigate to the [Album] details of the given [Song], scrolling to the given [Song] as well.
     *
     * @param song The [Song] to navigate with.
     */
    fun showAlbum(song: Song) = showImpl(Show.SongAlbumDetails(song))

    /**
     * Navigate to the details of an [Album].
     *
     * @param album The [Album] to navigate with.
     */
    fun showAlbum(album: Album) = showImpl(Show.AlbumDetails(album))

    /**
     * Navigate to the details of one of the [Artist]s of a [Song] using the corresponding choice
     * dialog. If there is only one artist, this call is identical to [showArtist].
     *
     * @param song The [Song] to navigate with.
     */
    fun showArtist(song: Song) =
        showImpl(
            if (song.artists.size > 1) {
                Show.SongArtistDecision(song)
            } else {
                Show.ArtistDetails(song.artists.first())
            }
        )

    /**
     * Navigate to the details of one of the [Artist]s of an [Album] using the corresponding choice
     * dialog. If there is only one artist, this call is identical to [showArtist].
     *
     * @param album The [Album] to navigate with.
     */
    fun showArtist(album: Album) =
        showImpl(
            if (album.artists.size > 1) {
                Show.AlbumArtistDecision(album)
            } else {
                Show.ArtistDetails(album.artists.first())
            }
        )

    /**
     * Navigate to the details of an [Artist].
     *
     * @param artist The [Artist] to navigate with.
     */
    fun showArtist(artist: Artist) = showImpl(Show.ArtistDetails(artist))

    /**
     * Navigate to the details of a [Genre].
     *
     * @param genre The [Genre] to navigate with.
     */
    fun showGenre(genre: Genre) = showImpl(Show.GenreDetails(genre))

    /**
     * Navigate to the details of a [Playlist].
     *
     * @param playlist The [Playlist] to navigate with.
     */
    fun showPlaylist(playlist: Playlist) = showImpl(Show.PlaylistDetails(playlist))

    private fun showImpl(show: Show) {
        val existing = toShow.flow.value
        if (existing != null) {
            L.d("Already have pending show command $existing, ignoring $show")
            return
        }
        _toShow.put(show)
    }

    /**
     * Set a new [currentSong] from it's [Music.UID]. [currentSong] will be updated to align with
     * the new [Song].
     *
     * @param uid The UID of the [Song] to load. Must be valid.
     */
    fun setSong(uid: Music.UID) {
        L.d("Opening song $uid")
        _currentSong.value = musicRepository.library?.findSong(uid)?.also(::refreshAudioInfo)
        if (_currentSong.value == null) {
            L.w("Given song UID was invalid")
        }
    }

    /**
     * Set a new [currentAlbum] from it's [Music.UID]. [currentAlbum] and [albumSongList] will be
     * updated to align with the new [Album].
     *
     * @param uid The [Music.UID] of the [Album] to update [currentAlbum] to. Must be valid.
     */
    fun setAlbum(uid: Music.UID) {
        L.d("Opening album $uid")
        // Pay for the ledger read here, off the main thread, so the offline row can distinguish
        // "not downloaded" from "haven't looked yet".
        webDavDownload.ensureLedgerLoaded()
        val album = detailGenerator.album(uid)
        if (album != null && album.parent === _currentAlbum.value) {
            return
        }
        refreshDetail(album, _currentAlbum, _albumSongList, _albumSongInstructions, null)
        val loadedAlbum = _currentAlbum.value
        if (loadedAlbum == null) {
            L.w("Given album UID was invalid")
        } else {
            // 打开专辑详情页时分两级预热直链：优先确保本专辑音轨立即可直连 CDN 播放，再预热特典媒体
            val songUrls =
                loadedAlbum.songs.asSequence().map { it.uri.toString() }.distinct().toList()
            val extraUrls =
                (loadedAlbum as? org.oxycblt.auxio.webdav.WebDavAlbum)
                    ?.extraMedia
                    ?.asSequence()
                    ?.map { it.uri.toString() }
                    ?.distinct()
                    ?.toList()
                    .orEmpty()
            val unwrappedSongUrls =
                songUrls
                    .map { org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(it) ?: it }
                    .distinct()
            val unwrappedExtraUrls =
                extraUrls
                    .map { org.oxycblt.auxio.webdav.zip.ZipUrl.extractRootArchiveUrl(it) ?: it }
                    .distinct()
            val cloudSongUrls =
                unwrappedSongUrls
                    .filter { org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(it) }
                    .take(16)
            val cloudExtraUrls =
                unwrappedExtraUrls
                    .filter { org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(it) }
                    .take(16)
            val quarkSongUrls =
                unwrappedSongUrls
                    .filter { org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(it) }
                    .take(16)
            val quarkExtraUrls =
                unwrappedExtraUrls
                    .filter { org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(it) }
                    .take(16)
            // 切换专辑时立即取消上一张专辑未完成的直链预取，防止快速连点多张专辑触发云盘 QPS 限流
            albumPrefetchJob?.cancel()
            if (
                cloudSongUrls.isNotEmpty() ||
                    cloudExtraUrls.isNotEmpty() ||
                    quarkSongUrls.isNotEmpty() ||
                    quarkExtraUrls.isNotEmpty()
            ) {
                albumPrefetchJob =
                    viewModelScope.launch(Dispatchers.IO) {
                        if (cloudSongUrls.isNotEmpty()) {
                            org.oxycblt.auxio.webdav.cloud139.Cloud139Client.prefetchUrlsSuspend(
                                cloudSongUrls
                            )
                        }
                        if (quarkSongUrls.isNotEmpty()) {
                            org.oxycblt.auxio.webdav.quark.QuarkClient.prefetchUrlsSuspend(
                                quarkSongUrls
                            )
                        }
                        if (cloudExtraUrls.isNotEmpty()) {
                            org.oxycblt.auxio.webdav.cloud139.Cloud139Client.prefetchUrlsSuspend(
                                cloudExtraUrls
                            )
                        }
                        if (quarkExtraUrls.isNotEmpty()) {
                            org.oxycblt.auxio.webdav.quark.QuarkClient.prefetchUrlsSuspend(
                                quarkExtraUrls
                            )
                        }
                    }
            }
        }
    }

    /**
     * Apply a new [Sort] to [albumSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyAlbumSongSort(sort: Sort) {
        listSettings.albumSongSort = sort
        val uid = _currentAlbum.value?.uid
        if (uid != null) {
            val album = detailGenerator.album(uid)
            refreshDetail(album, _currentAlbum, _albumSongList, _albumSongInstructions, -1)
        }
    }

    /**
     * Set a new [currentArtist] from it's [Music.UID]. [currentArtist] and [artistSongList] will be
     * updated to align with the new [Artist].
     *
     * @param uid The [Music.UID] of the [Artist] to update [currentArtist] to. Must be valid.
     * @param genreUid The [Music.UID] of the source [Genre] to filter by, or null for all
     *   albums/songs.
     */
    fun setArtist(uid: Music.UID, genreUid: Music.UID? = null) {
        L.d("Opening artist $uid with genreFilter $genreUid")
        val same = uid == _currentArtist.value?.uid && genreUid == _artistGenreFilter.value
        if (same) {
            return
        }
        _artistGenreFilter.value = genreUid
        val artist = detailGenerator.artist(uid, genreUid)
        _artistDetail.value = artist
        refreshDetail(
            artist,
            _currentArtist,
            _artistSongList,
            _artistSongInstructions,
            null,
            artistTabKinds,
        )
    }

    /** Clear the genre filter applied to the current artist, showing all albums and songs. */
    fun clearArtistGenreFilter() {
        val uid = _currentArtist.value?.uid ?: return
        if (_artistGenreFilter.value == null) return
        _artistGenreFilter.value = null
        val artist = detailGenerator.artist(uid, null)
        _artistDetail.value = artist
        refreshDetail(
            artist,
            _currentArtist,
            _artistSongList,
            _artistSongInstructions,
            null,
            artistTabKinds,
        )
    }

    /**
     * Apply a new [Sort] to [artistSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyArtistSongSort(sort: Sort) {
        listSettings.artistSongSort = sort
    }

    /**
     * Set a new [currentGenre] from it's [Music.UID]. [currentGenre] and [genreSongList] will be
     * updated to align with the new album.
     *
     * @param uid The [Music.UID] of the [Genre] to update [currentGenre] to. Must be valid.
     */
    fun setGenre(uid: Music.UID) {
        L.d("Opening genre $uid")
        if (uid === _currentGenre.value?.uid) {
            return
        }
        val genre = detailGenerator.genre(uid)
        genreDetailCache = genre
        refreshDetail(
            genre,
            _currentGenre,
            _genreSongList,
            _genreSongInstructions,
            null,
            genreTabKinds,
            sectionHeader = ::genreSectionHeader,
        )
    }

    /**
     * Apply a new [Sort] to [genreSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreSongSort(sort: Sort) {
        listSettings.genreSongSort = sort
    }

    /**
     * Apply a new [Sort] to the Genre detail view's album section.
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreAlbumSort(sort: Sort) {
        listSettings.genreAlbumSort = sort
    }

    /**
     * Apply a new [Sort] to the Genre detail view's artist section.
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreArtistSort(sort: Sort) {
        listSettings.genreArtistSort = sort
    }

    /**
     * Set a new [currentPlaylist] from it's [Music.UID]. If the [Music.UID] differs,
     * [currentPlaylist] and [currentPlaylist] will be updated to align with the new album.
     *
     * @param uid The [Music.UID] of the [Playlist] to update [currentPlaylist] to. Must be valid.
     */
    fun setPlaylist(uid: Music.UID) {
        L.d("Opening playlist $uid")
        if (uid === _currentPlaylist.value?.uid) {
            return
        }
        refreshPlaylist(uid)
    }

    /** Start a playlist editing session. Does nothing if a playlist is not being shown. */
    fun startPlaylistEdit() {
        val playlist = _currentPlaylist.value ?: return
        L.d("Starting playlist edit")
        playlistSongSortMode = null
        _editedPlaylist.value = playlist.songs
        refreshPlaylist(playlist.uid)
    }

    /**
     * End a playlist editing session and commits it to the database. Does nothing if there was no
     * prior editing session.
     */
    fun savePlaylistEdit() {
        val playlist = _currentPlaylist.value ?: return
        val editedPlaylist = _editedPlaylist.value ?: return
        L.d("Committing playlist edits")
        viewModelScope.launch {
            musicRepository.rewritePlaylist(playlist, editedPlaylist)
            playlistSongSortMode = null
            // TODO: The user could probably press some kind of button if they were fast enough.
            //  Think of a better way to handle this state.
            _editedPlaylist.value = null
            refreshPlaylist(playlist.uid)
        }
    }

    /**
     * Request leaving playlist edit mode. If edits were made, emits [confirmDropPlaylistEdit] so
     * the UI can ask the user before discarding; otherwise drops immediately.
     */
    fun requestDropPlaylistEdit(): Boolean {
        if (_editedPlaylist.value == null) return false
        if (isPlaylistEditDirty) {
            _confirmDropPlaylistEdit.put(Unit)
            return true
        }
        return dropPlaylistEdit()
    }

    /**
     * End a playlist editing session and keep the prior state. Does nothing if there was no prior
     * editing session.
     *
     * @return true if the session was ended, false otherwise.
     */
    fun dropPlaylistEdit(): Boolean {
        val playlist = _currentPlaylist.value ?: return false
        if (_editedPlaylist.value == null) {
            // Nothing to do.
            return false
        }
        playlistSongSortMode = null
        _editedPlaylist.value = null
        refreshPlaylist(playlist.uid)
        return true
    }

    /**
     * Apply a [Sort] to the edited playlist. Does nothing if not in an editing session.
     *
     * @param sort The [Sort] to apply.
     */
    fun applyPlaylistSongSort(sort: Sort) {
        val playlist = _currentPlaylist.value ?: return
        playlistSongSortMode = sort.mode
        _editedPlaylist.value = sort.songs(_editedPlaylist.value ?: return)
        refreshPlaylist(playlist.uid, UpdateInstructions.Replace(1))
    }

    /**
     * (Visually) move a song in the current playlist. Does nothing if not in an editing session.
     *
     * @param from The start position, in the list adapter data.
     * @param to The destination position, in the list adapter data.
     * @return true if the song was moved, false otherwise.
     */
    fun movePlaylistSongs(from: Int, to: Int): Boolean {
        val playlist = _currentPlaylist.value ?: return false
        val editedPlaylist = (_editedPlaylist.value ?: return false).toMutableList()
        val realFrom = from - 1
        val realTo = to - 1
        if (realFrom !in editedPlaylist.indices || realTo !in editedPlaylist.indices) {
            return false
        }
        L.d("Moving playlist song from $realFrom [$from] to $realTo [$to]")
        editedPlaylist.add(realFrom, editedPlaylist.removeAt(realTo))
        _editedPlaylist.value = editedPlaylist
        refreshPlaylist(playlist.uid, UpdateInstructions.Move(from, to))
        return true
    }

    /**
     * (Visually) remove a song in the current playlist. Does nothing if not in an editing session.
     *
     * @param at The position of the item to remove, in the list adapter data.
     */
    fun removePlaylistSong(at: Int) {
        val playlist = _currentPlaylist.value ?: return
        val editedPlaylist = (_editedPlaylist.value ?: return).toMutableList()
        val realAt = at - 1
        if (realAt !in editedPlaylist.indices) {
            return
        }
        L.d("Removing playlist song at $realAt [$at]")
        editedPlaylist.removeAt(realAt)
        _editedPlaylist.value = editedPlaylist
        refreshPlaylist(
            playlist.uid,
            if (editedPlaylist.isNotEmpty()) {
                UpdateInstructions.Remove(at, 1)
            } else {
                L.d("Playlist will be empty after removal, removing header")
                UpdateInstructions.Remove(at - 1, 3)
            },
        )
    }

    private fun refreshAudioInfo(song: Song) {
        _currentSongProperties.value = buildList {
            add(SongProperty(R.string.lbl_name, SongProperty.Value.MusicName(song)))
            add(SongProperty(R.string.lbl_album, SongProperty.Value.MusicName(song.album)))

            // 专辑艺术家：优先 WebDavSong 的 albumArtist，为空则尝试本地 album.artists；无值时优雅隐藏
            if (song is WebDavSong) {
                val albumArtist = song.albumArtist?.takeIf { it.isNotBlank() }
                if (albumArtist != null) {
                    add(
                        SongProperty(
                            R.string.lbl_album_artist,
                            SongProperty.Value.Text(albumArtist),
                        )
                    )
                }
            } else if (song.album.artists.isNotEmpty() && song.album.artists != song.artists) {
                add(
                    SongProperty(
                        R.string.lbl_album_artist,
                        SongProperty.Value.MusicNames(song.album.artists),
                    )
                )
            }

            add(SongProperty(R.string.lbl_artists, SongProperty.Value.MusicNames(song.artists)))

            // 流派：有值则显示，为空优雅隐藏
            if (song.genres.isNotEmpty()) {
                add(SongProperty(R.string.lbl_genres, SongProperty.Value.MusicNames(song.genres)))
            } else if (song is WebDavSong && !song.genre.isNullOrBlank()) {
                add(SongProperty(R.string.lbl_genre, SongProperty.Value.Text(song.genre)))
            }

            song.date?.let { add(SongProperty(R.string.lbl_date, SongProperty.Value.ItemDate(it))) }

            // 音轨号展示格式：当 trackTotal > 0 时展示 "{trackNo} / {trackTotal}"，否则仅展示 "{trackNo}"
            if (song is WebDavSong) {
                val tNo = if (song.trackNo > 0) song.trackNo else song.track ?: 0
                if (tNo > 0) {
                    val trackText = if (song.trackTotal > 0) "$tNo / ${song.trackTotal}" else "$tNo"
                    add(SongProperty(R.string.lbl_track, SongProperty.Value.Text(trackText)))
                }
            } else {
                song.track?.let {
                    add(SongProperty(R.string.lbl_track, SongProperty.Value.Number(it, null)))
                }
            }

            // 碟片编号展示格式：当 discTotal > 0 时展示 "{discNo} / {discTotal}"，否则仅展示 "{discNo}"
            if (song is WebDavSong) {
                val dNo = if (song.discNo > 0) song.discNo else song.disc?.number ?: 0
                if (dNo > 0) {
                    val discText = if (song.discTotal > 0) "$dNo / ${song.discTotal}" else "$dNo"
                    add(SongProperty(R.string.lbl_disc, SongProperty.Value.Text(discText)))
                }
            } else {
                song.disc?.let {
                    add(
                        SongProperty(
                            R.string.lbl_disc,
                            SongProperty.Value.Number(it.number, it.name),
                        )
                    )
                }
            }

            add(SongProperty(R.string.lbl_path, SongProperty.Value.ItemPath(song.path)))
            add(SongProperty(R.string.lbl_size, SongProperty.Value.Size(song.size)))
            add(SongProperty(R.string.lbl_duration, SongProperty.Value.Duration(song.durationMs)))
            add(SongProperty(R.string.lbl_format, SongProperty.Value.ItemFormat(song.format)))
            add(SongProperty(R.string.lbl_bitrate, SongProperty.Value.Bitrate(song.bitrateKbps)))
            add(
                SongProperty(
                    R.string.lbl_sample_rate,
                    SongProperty.Value.SampleRate(song.sampleRateHz),
                )
            )
            song.replayGainAdjustment.track?.let {
                add(SongProperty(R.string.lbl_replaygain_track, SongProperty.Value.Decibels(it)))
            }
            song.replayGainAdjustment.album?.let {
                add(SongProperty(R.string.lbl_replaygain_album, SongProperty.Value.Decibels(it)))
            }
        }
    }

    private inline fun <T : MusicParent> refreshDetail(
        detail: Detail<T>?,
        parent: IdentityStateFlow<T?>,
        list: MutableStateFlow<List<Item>>,
        instructions: MutableEvent<UpdateInstructions>,
        replace: Int?,
        kinds: Set<SectionKind>? = null,
        /** 每个区段自己的标题。流派页三个标签各自可排，专辑/艺人两段的标题也得带排序入口， 否则那两段改了依据也看不出变化。 */
        sectionHeader: (DetailSection.PlainSection<*>) -> PlainHeader? = { null },
        songHeader: (Int) -> PlainHeader = { SortHeader(it) },
        /** 排序变更后要重排哪一段。null 表示最后一段（多数页面只有一段可排）。 流派页三段各自可排，得指明是哪一段，否则改了专辑依据而重排的是曲目。 */
        replaceSection: SectionKind? = null,
    ) {
        if (detail == null) {
            parent.value = null
            return
        }
        // kinds == null 是分栏布局的情形：标签没有意义，全部区段同屏。
        val visibleSections =
            if (kinds == null) detail.sections else detail.sections.filter { it.kind in kinds }
        val newList = mutableListOf<Item>()
        var newInstructions: UpdateInstructions = UpdateInstructions.Diff
        for ((i, section) in visibleSections.withIndex()) {
            val items =
                when (section) {
                    is DetailSection.PlainSection<*> -> {
                        val header =
                            when {
                                section is DetailSection.Songs -> songHeader(section.stringRes)
                                // 流派页那两段自己给标题（带排序入口）；其余页面这里给 null，
                                // 由下面的多区段分支决定要不要 BasicHeader。
                                else ->
                                    sectionHeader(section)
                                        ?: if (visibleSections.size > 1)
                                            BasicHeader(section.stringRes)
                                        else null
                            }
                        // 标签条已经把这一栏叫什么写在上面了，单区段时不再重复一行标题；
                        // 曲目例外，SortHeader 还是排序入口。
                        if (header != null) {
                            if (newList.isNotEmpty()) {
                                newList.add(PlainDivider(header))
                            }
                            newList.add(header)
                        }
                        section.items
                    }
                    is DetailSection.Discs -> {
                        val header = SortHeader(section.stringRes)
                        if (newList.isNotEmpty()) {
                            newList.add(PlainDivider(header))
                        }
                        newList.add(header)
                        buildList<Item> {
                            for (entry in section.discs) {
                                val discSongs = entry.value
                                val discHeader =
                                    DiscHeader(
                                        inner = entry.key,
                                        songCount = discSongs.size,
                                        totalDurationMs = discSongs.sumOf { it.durationMs },
                                        discNumber = entry.key?.number ?: 1,
                                    )
                                if (isNotEmpty()) {
                                    add(DiscDivider(discHeader))
                                }
                                add(discHeader)
                                addAll(discSongs)
                            }
                        }
                    }
                }
            // 排序变更后要重排的是被排的那一段。流派页三段各自可排，只替换最后一段的话，
            // 改了专辑或艺术家的依据，那一段的顺序根本不会动——用户看着就是「没反应」。
            // 从该段的标题之后开始替换：标题本身留着，点的还是同一个排序按钮。
            val replaceAt =
                if (replace != -1) {
                    -1
                } else {
                    val index =
                        replaceSection?.let { target ->
                            visibleSections.indexOfFirst { it.kind == target }
                        } ?: visibleSections.lastIndex
                    if (index >= 0) index else -1
                }
            if (replace == -1 && i == replaceAt) {
                // Intentional so that the header item isn't replaced with the songs
                newInstructions = UpdateInstructions.Replace(newList.size)
            }
            newList.addAll(items)
        }
        parent.value = detail.parent
        instructions.put(newInstructions)
        list.value = newList
    }

    private fun refreshPlaylist(
        uid: Music.UID,
        instructions: UpdateInstructions = UpdateInstructions.Diff,
    ) {
        L.d("Refreshing playlist list")
        val edited = editedPlaylist.value
        if (edited == null) {
            val playlist = detailGenerator.playlist(uid)
            refreshDetail(
                playlist,
                _currentPlaylist,
                _playlistSongList,
                _playlistSongInstructions,
                null,
                songHeader = { EditHeader(it) },
            )
            return
        }
        val list = mutableListOf<Item>()
        if (edited.isNotEmpty()) {
            val header = EditHeader(R.string.lbl_songs)
            list.add(header)
            list.addAll(edited)
        }
        _playlistSongInstructions.put(instructions)
        _playlistSongList.value = list
    }
}

private class IdentityBox<T>(val value: T) {
    override fun equals(other: Any?): Boolean =
        other is IdentityBox<*> && other.value === value

    override fun hashCode(): Int = System.identityHashCode(value)
}

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class IdentityStateFlow<T>(initial: T) : StateFlow<T> {
    private val backing = MutableStateFlow(IdentityBox(initial))

    override var value: T
        get() = backing.value.value
        set(newValue) {
            backing.value = IdentityBox(newValue)
        }

    override val replayCache: List<T>
        get() = backing.replayCache.map { it.value }

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        backing.collect { collector.emit(it.value) }
    }
}

/**
 * A command for navigation to detail views. These can be handled partially if a certain command
 * cannot occur in a specific view.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface Show {
    /**
     * Navigate to the details (properties) of a [Song].
     *
     * @param song The [Song] to navigate with.
     */
    data class SongDetails(val song: Song) : Show

    /**
     * Navigate to the details of an [Album].
     *
     * @param album The [Album] to navigate with.
     */
    data class AlbumDetails(val album: Album) : Show

    /**
     * Navigate to the [Album] details of the given [Song], scrolling to the given [Song] as well.
     *
     * @param song The [Song] to navigate with.
     */
    data class SongAlbumDetails(val song: Song) : Show

    /**
     * Navigate to the details of an [Artist].
     *
     * @param artist The [Artist] to navigate with.
     */
    data class ArtistDetails(val artist: Artist) : Show

    /**
     * Navigate to the details of one of the [Artist]s of a [Song] using the corresponding choice
     * dialog.
     *
     * @param song The [Song] to navigate with.
     */
    data class SongArtistDecision(val song: Song) : Show

    /**
     * Navigate to the details of one of the [Artist]s of an [Album] using the corresponding
     * decision dialog.
     *
     * @param album The [Album] to navigate with.
     */
    data class AlbumArtistDecision(val album: Album) : Show

    /**
     * Navigate to the details of a [Genre].
     *
     * @param genre The [Genre] to navigate with.
     */
    data class GenreDetails(val genre: Genre) : Show

    /**
     * Navigate to the details of a [Playlist].
     *
     * @param playlist The [Playlist] to navigate with.
     */
    data class PlaylistDetails(val playlist: Playlist) : Show
}

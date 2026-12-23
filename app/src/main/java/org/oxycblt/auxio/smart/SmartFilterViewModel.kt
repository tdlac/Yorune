/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmartFilterViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.smart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.stats.ListenStatsReader
import org.oxycblt.auxio.webdav.AlbumDownloadState
import org.oxycblt.auxio.webdav.WebDavDownload
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.splitCvNames
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

/** Distinct circle, CV and series values that the current library actually contains. */
data class SmartFilterSuggestions(
    val circles: List<String> = emptyList(),
    val cvs: List<String> = emptyList(),
    val series: List<String> = emptyList(),
)

/**
 * Backs the smart-filter page: one live query over the library.
 *
 * The rule is evaluated against facts the app already owns, not a second index: ratings come from
 * [ReviewStore], lifetime play counts from the stats event log, offline availability from the
 * download ledger, and circle/CV/series from the DLsite sidecars. Recomputing is cheap enough that
 * every contributing change (rating, download, rescan) simply re-runs it.
 */
@HiltViewModel
class SmartFilterViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val reviewStore: ReviewStore,
    private val smartFilterStore: SmartFilterStore,
    private val listenStatsReader: ListenStatsReader,
    private val webDavDownload: WebDavDownload,
) : ViewModel(), MusicRepository.UpdateListener {

    private val _filter = MutableStateFlow(SmartFilter())

    /** The rule currently shown. Editing it does not touch the store until [apply] or [save]. */
    val filter: StateFlow<SmartFilter>
        get() = _filter

    private val _selectedId = MutableStateFlow<String?>(null)

    /** The saved list being edited, or null for an unsaved rule. */
    val selectedId: StateFlow<String?>
        get() = _selectedId

    val savedFilters: StateFlow<List<SavedSmartFilter>> = smartFilterStore.filters

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>>
        get() = _songs

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean>
        get() = _loading

    private val _suggestions = MutableStateFlow(SmartFilterSuggestions())

    /** Values offered as completions in the rule dialog. */
    val suggestions: StateFlow<SmartFilterSuggestions>
        get() = _suggestions

    init {
        musicRepository.addUpdateListener(this)
        webDavDownload.ensureLedgerLoaded()
        viewModelScope.launch {
            combine(
                    reviewStore.reviews,
                    webDavDownload.downloadedKeys,
                    webDavDownload.activeDownloads,
                    smartFilterStore.filters,
                ) { _, _, _, _ ->
                    Unit
                }
                .collect { recompute() }
        }
        viewModelScope.launch { _filter.collect { recompute() } }
        recompute()
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        recompute()
    }

    override fun onCleared() {
        musicRepository.removeUpdateListener(this)
    }

    /** Re-read the play log and re-evaluate. Called when the page becomes visible again. */
    fun refresh() {
        listenStatsReader.invalidate()
        recompute()
    }

    fun select(id: String?) {
        _selectedId.value = id
        if (id == null) {
            _filter.value = SmartFilter()
            return
        }
        smartFilterStore.peek(id)?.let { _filter.value = it.filter }
    }

    /** Apply edits from the rule dialog. Keeps the saved list selected so a re-edit updates it. */
    fun apply(filter: SmartFilter) {
        _filter.value = filter
        _selectedId.value?.let { id -> viewModelScope.launch { smartFilterStore.save(id, filter) } }
    }

    /** Save the current rule under [name], creating a new list or renaming the selected one. */
    fun save(name: String) {
        val target = name.trim()
        if (target.isEmpty()) {
            return
        }
        val filter = _filter.value.copy(name = target)
        val id = _selectedId.value
        viewModelScope.launch {
            val saved = smartFilterStore.save(id, filter)
            _selectedId.value = saved.id
            _filter.value = saved.filter
        }
    }

    fun deleteSelected() {
        val id = _selectedId.value ?: return
        _selectedId.value = null
        _filter.value = SmartFilter()
        viewModelScope.launch { smartFilterStore.delete(id) }
    }

    private fun recompute() {
        val filter = _filter.value
        viewModelScope.launch(Dispatchers.Default) {
            val library = musicRepository.library
            val plays =
                withContext(Dispatchers.IO) {
                    runCatching { listenStatsReader.readTrackPlays() }.getOrDefault(emptyMap())
                }
            val reviews = reviewStore.reviews.value
            val now = System.currentTimeMillis()
            val seriesIndex =
                SeriesResolver.resolveIndex(library?.albums.orEmpty())
            val downloadedByAlbum = HashMap<String, Boolean>()
            val subjects =
                library?.songs.orEmpty().map { song ->
                    val album = song.album
                    val downloaded =
                        downloadedByAlbum.getOrPut(album.uid.toString()) {
                            val remote = webDavDownload.isRemote(album)
                            !remote ||
                                webDavDownload.stateOf(album) is AlbumDownloadState.Downloaded
                        }
                    val meta = DoujinAggregator.metaOf(album)
                    SmartFilterSubject(
                        songUid = song.uid.toString(),
                        songName = song.name.raw,
                        albumName = (album.name as? Name.Known)?.raw ?: song.name.raw,
                        artistNames =
                            (song.artists + album.artists).mapNotNull {
                                (it.name as? Name.Known)?.raw
                            },
                        circle =
                            meta?.effectiveCircle?.ifBlank { null }
                                ?: (album as? org.oxycblt.auxio.webdav.WebDavAlbum)
                                    ?.albumArtist
                                    ?.let { (it.name as? Name.Known)?.raw }
                                    ?.takeUnless {
                                        org.oxycblt.auxio.webdav.doujin.isPlaceholderCircleName(it)
                                    },
                        cvs = splitCvNames(meta?.cv.orEmpty()),
                        series = seriesIndex.seriesOf(album)?.name ?: meta?.effectiveSeriesName,
                        durationMs = song.durationMs,
                        addedMs = song.addedMs,
                        rating = effectiveRating(song, album, reviews),
                        playCount = plays[song.uid.toString()]?.plays ?: 0,
                        lastPlayedMs = plays[song.uid.toString()]?.lastPlayedMs ?: 0L,
                        downloaded = downloaded,
                        onSale = meta?.onSale == true,
                    )
                }
            _suggestions.value =
                SmartFilterSuggestions(
                    circles = subjects.distinctValues { it.circle },
                    cvs = subjects.flatMap { it.cvs }.distinctValues { it },
                    series = subjects.distinctValues { it.series },
                )
            val byUid = library?.songs.orEmpty().associateBy { it.uid.toString() }
            val matched = SmartFilterEngine.apply(filter, subjects, now)
            _songs.value = matched.mapNotNull { byUid[it.songUid] }
            _loading.value = false
        }
    }

    /**
     * The track's own stars, falling back to the album's. Most of this library is one work split
     * into tracks; rating the work should be enough to make every track in it rank.
     */
    private fun effectiveRating(
        song: Song,
        album: Album,
        reviews: Map<String, org.oxycblt.auxio.review.UserReview>,
    ): Float {
        val songRating = reviews[ReviewKeys.song(song)]?.effectiveRating ?: 0f
        if (songRating > 0f) {
            return songRating
        }
        return reviews[ReviewKeys.album(album)]?.effectiveRating ?: 0f
    }
}

private fun <T> Iterable<T>.distinctValues(selector: (T) -> String?): List<String> =
    mapNotNull { selector(it)?.trim()?.takeIf(String::isNotEmpty) }
        .distinct()
        .sortedWith(String.CASE_INSENSITIVE_ORDER)

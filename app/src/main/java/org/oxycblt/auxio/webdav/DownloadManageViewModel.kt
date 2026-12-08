/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DownloadManageViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.webdav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.musikr.Album

/**
 * Backs the central offline-download page.
 *
 * The page is just the four-state album bridge ([WebDavDownload.stateOf]) folded over the whole
 * library and filtered to the two states worth managing: in-flight and on-device. It reuses the
 * same ledger and progress flows the album page reads, so the two surfaces can never disagree.
 */
@HiltViewModel
class DownloadManageViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val webDavDownload: WebDavDownload,
) : ViewModel(), MusicRepository.UpdateListener {

    data class Row(val album: Album, val state: AlbumDownloadState)

    private val _rows = MutableStateFlow<List<Row>>(emptyList())
    val rows: StateFlow<List<Row>>
        get() = _rows

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean>
        get() = _loading

    init {
        musicRepository.addUpdateListener(this)
        webDavDownload.ensureLedgerLoaded()
        viewModelScope.launch {
            combine(webDavDownload.downloadedKeys, webDavDownload.activeDownloads) { _, _ -> Unit }
                .collect { recompute() }
        }
        recompute()
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        recompute()
    }

    override fun onCleared() {
        musicRepository.removeUpdateListener(this)
    }

    private fun recompute() {
        viewModelScope.launch(Dispatchers.Default) {
            val library = musicRepository.library
            val rows =
                library?.albums.orEmpty().mapNotNull { album ->
                    when (val state = webDavDownload.stateOf(album)) {
                        is AlbumDownloadState.Downloaded,
                        is AlbumDownloadState.Downloading -> Row(album, state)
                        else -> null
                    }
                }
            _rows.value =
                rows.sortedWith(
                    compareByDescending<Row> { it.state is AlbumDownloadState.Downloading }
                        .thenBy { it.album.name }
                )
            _loading.value = false
        }
    }
}

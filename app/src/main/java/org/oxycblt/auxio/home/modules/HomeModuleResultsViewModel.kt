/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleResultsViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.modules

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.PlaybackHistoryManager
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.stats.ListenStatsStore
import org.oxycblt.musikr.Album
import timber.log.Timber as L

data class HomeModuleResultsUiState(
    val state: HomeModuleState = HomeModuleState.LOADING,
    val albums: List<Album> = emptyList(),
    val ratings: Map<String, Float> = emptyMap(),
)

@HiltViewModel
class HomeModuleResultsViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: HomeModuleRepository,
    private val musicRepository: MusicRepository,
    private val reviewStore: ReviewStore,
    private val listenStatsStore: ListenStatsStore,
) : ViewModel() {
    private val type =
        checkNotNull(HomeModuleType.from(savedStateHandle.get<String>(ARG_MODULE_TYPE)))
    private val value = savedStateHandle.get<String>(ARG_MODULE_VALUE).orEmpty()
    val title = savedStateHandle.get<String>(ARG_TITLE).orEmpty()

    private val _uiState = MutableStateFlow(HomeModuleResultsUiState())
    val uiState: StateFlow<HomeModuleResultsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var ignoreInitialMusicUpdate = true
    private val musicListener =
        object : MusicRepository.UpdateListener {
            override fun onMusicChanges(changes: MusicRepository.Changes) {
                if (ignoreInitialMusicUpdate) {
                    ignoreInitialMusicUpdate = false
                } else if (changes.deviceLibrary) {
                    refresh()
                }
            }
        }

    init {
        load()
        musicRepository.addUpdateListener(musicListener)
        viewModelScope.launch {
            combine(
                    reviewStore.loadState,
                    reviewStore.reviews,
                    PlaybackHistoryManager.revision,
                    listenStatsStore.revision,
                ) { _, _, _, _ ->
                }
                .drop(1)
                .collect { refresh() }
        }
    }

    fun retry() = load()

    fun refresh() = load(reset = false)

    override fun onCleared() {
        musicRepository.removeUpdateListener(musicListener)
        super.onCleared()
    }

    private fun load(reset: Boolean = true) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                if (reset) {
                    _uiState.value = HomeModuleResultsUiState()
                }
                try {
                    val result = repository.loadResults(type, value)
                    _uiState.value =
                        HomeModuleResultsUiState(
                            state =
                                if (result.albums.isEmpty()) HomeModuleState.EMPTY
                                else HomeModuleState.CONTENT,
                            albums = result.albums,
                            ratings = result.ratings,
                        )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Failed to load results for module type $type")
                    _uiState.value = HomeModuleResultsUiState(state = HomeModuleState.ERROR)
                }
            }
    }

    private companion object {
        const val ARG_MODULE_TYPE = "moduleType"
        const val ARG_MODULE_VALUE = "moduleValue"
        const val ARG_TITLE = "title"
    }
}

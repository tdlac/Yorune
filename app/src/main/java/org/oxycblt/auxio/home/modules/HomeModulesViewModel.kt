/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModulesViewModel.kt is part of Auxio.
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.oxycblt.auxio.home.HomeSettings
import org.oxycblt.auxio.home.tabs.Tab
import org.oxycblt.auxio.music.MusicType

/**
 * Owns the draft configuration of the module editor. Nothing is written to [HomeSettings] until
 * [commit] is called, and the draft survives rotation via [SavedStateHandle].
 */
@HiltViewModel
class HomeModulesViewModel
@Inject
constructor(
    private val savedStateHandle: SavedStateHandle,
    private val homeSettings: HomeSettings,
    private val repository: HomeModuleRepository,
) : ViewModel() {
    private val _draft =
        MutableStateFlow(
            savedStateHandle.get<String>(KEY_DRAFT)?.let(HomeModuleLayoutCodec::decode)
                ?: homeSettings.homeModules
        )
    val draft: StateFlow<HomeLayout> = _draft.asStateFlow()

    private val _preview = MutableStateFlow(emptyList<HomeModuleUiModel>())
    /** Rendered with the very same repository and adapter as the production page. */
    val preview: StateFlow<List<HomeModuleUiModel>> = _preview.asStateFlow()

    init {
        viewModelScope.launch {
            draft.collect { layout ->
                _preview.value =
                    repository.load(
                        layout,
                        homeSettings.homeTabs.any {
                            it is Tab.Visible && it.type == MusicType.ALBUMS
                        },
                    )
            }
        }
    }

    fun update(layout: HomeLayout) {
        _draft.value = layout
        savedStateHandle[KEY_DRAFT] = HomeModuleLayoutCodec.encode(layout)
    }

    fun resetDraft() = update(homeSettings.homeModules)

    fun updateDraftModules(at: Int, transform: (HomeModuleConfig) -> HomeModuleConfig) {
        val modules = draft.value.modules.toMutableList()
        if (at !in modules.indices) return
        modules[at] = transform(modules[at])
        update(HomeLayout(modules = modules))
    }

    fun removeModule(at: Int) {
        val modules = draft.value.modules.toMutableList()
        if (at !in modules.indices) return
        modules.removeAt(at)
        update(HomeLayout(modules = modules))
    }

    suspend fun availableValues(type: HomeModuleType) = repository.availableValues(type)

    fun defaultPresentation(type: HomeModuleType) =
        if (type in P0_1_TYPES) ModulePresentation.CAROUSEL else ModulePresentation.GRID

    fun addModule(
        type: HomeModuleType,
        value: String = "",
        title: String? = null,
        maxItems: Int = HomeModuleConfig.DEFAULT_MAX_ITEMS,
        presentation: ModulePresentation = defaultPresentation(type),
    ): Boolean {
        if (draft.value.modules.size >= HomeLayout.MAX_MODULES) return false
        val module =
            HomeModuleConfig(
                id = "user:${type.key}:${System.currentTimeMillis()}",
                type = type,
                titleOverride = title,
                maxItems = maxItems,
                presentation = presentation,
                params = HomeModuleParams(value),
            )
        update(HomeLayout(modules = draft.value.modules + module))
        return true
    }

    fun commit() {
        homeSettings.homeModules = draft.value
    }

    private companion object {
        const val KEY_DRAFT = "home_modules_draft"
        val P0_1_TYPES =
            setOf(HomeModuleType.DAILY, HomeModuleType.RECENT_ADDED, HomeModuleType.RECENT_LISTENED)
    }
}

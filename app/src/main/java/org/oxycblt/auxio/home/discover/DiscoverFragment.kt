/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * DiscoverFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.discover

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.databinding.FragmentDiscoverBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.home.HomeFragmentDirections
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.home.modules.HomeModuleAdapter
import org.oxycblt.auxio.home.modules.HomeModuleMoreAction
import org.oxycblt.auxio.home.modules.HomeModuleUiModel
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.navigateSafe

/** Renders the configured [HomeModuleUiModel] list on the Discover tab. */
@AndroidEntryPoint
class DiscoverFragment : ViewBindingFragment<FragmentDiscoverBinding>() {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()

    @Inject lateinit var reviewStore: ReviewStore

    private lateinit var moduleAdapter: HomeModuleAdapter

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDiscoverBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDiscoverBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        moduleAdapter =
            HomeModuleAdapter(
                reviewStore,
                homeModel.albumGridSpan.value,
                onAlbumClick = { album -> detailModel.showAlbum(album) },
                onMore = ::openMore,
                onRetry = { homeModel.refreshHomeModules() },
            )
        binding.homeModuleRecycler.adapter = moduleAdapter
        collectImmediately(homeModel.homeModules, ::updateModules)
        collectImmediately(homeModel.albumGridSpan, moduleAdapter::setGridSpan)
        collect(homeModel.scrollToTop.flow) { target ->
            if (target != MusicType.DISCOVER) return@collect
            homeModel.scrollToTop.consume()
            val recycler = requireBinding().homeModuleRecycler
            val lm = recycler.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
            if (lm != null && lm.findFirstVisibleItemPosition() > 12) {
                recycler.scrollToPosition(12)
            }
            recycler.smoothScrollToPosition(0)
        }
    }

    override fun onResume() {
        super.onResume()
        // Swiping to this tab does not re-create the fragment; date-based modules must be
        // re-evaluated when the page becomes visible again.
        homeModel.refreshHomeModules()
    }

    private fun openMore(action: HomeModuleMoreAction) {
        when (action) {
            HomeModuleMoreAction.None -> Unit
            HomeModuleMoreAction.AlbumsTab -> homeModel.showAlbumsTab()
            is HomeModuleMoreAction.Results ->
                findNavController()
                    .navigateSafe(
                        HomeFragmentDirections.showHomeModuleResults(
                            action.type.key,
                            action.value,
                            action.title,
                        )
                    )
        }
    }

    private fun updateModules(modules: List<HomeModuleUiModel>) {
        val binding = requireBinding()
        // An empty library keeps the old full-page empty state instead of showing empty rows.
        binding.discoverEmpty.isVisible = homeModel.empty.value && modules.isEmpty()
        binding.homeModuleRecycler.isVisible = !binding.discoverEmpty.isVisible
        moduleAdapter.submitList(modules)
    }

    override fun onDestroyBinding(binding: FragmentDiscoverBinding) {
        super.onDestroyBinding(binding)
        binding.homeModuleRecycler.adapter = null
    }
}

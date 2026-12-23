/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * AlbumArtistListFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.list

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentHomeListBinding
import org.oxycblt.auxio.home.HomeFragmentDirections
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.musikr.Artist

@AndroidEntryPoint
class AlbumArtistListFragment : ViewBindingFragment<FragmentHomeListBinding>() {
    private val homeModel: HomeViewModel by activityViewModels()

    @Inject lateinit var musicRepository: MusicRepository

    private lateinit var albumArtistAdapter: AlbumArtistAdapter

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        val initialSpan = homeModel.albumArtistGridSpan.value.coerceIn(1, 6)
        albumArtistAdapter =
            AlbumArtistAdapter(
                initialSpan,
                { homeModel.albumArtistSort.mode },
                viewConfigProvider = { homeModel.albumArtistViewConfig.value },
                snapshotProvider = { homeModel.parentMetaSnapshot.value },
            ) { artist ->
                findNavController().navigateSafe(HomeFragmentDirections.showAlbumArtist(artist.uid))
            }

        binding.homeRecycler.apply {
            id = R.id.home_album_artist_recycler
            layoutManager = GridLayoutManager(requireContext(), initialSpan)
            adapter = albumArtistAdapter
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_artist_48)
            contentDescription = getString(R.string.lbl_album_artists)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_album_artists)
        binding.homeNoMusicAction.isVisible = false

        collectImmediately(homeModel.albumArtistList, ::updateAlbumArtists)
        collectImmediately(homeModel.albumArtistGridSpan, ::updateGridSpan)
        collectImmediately(homeModel.albumArtistViewConfig) {
            albumArtistAdapter.onViewConfigChanged()
        }
        collectImmediately(homeModel.parentMetaSnapshot) {
            albumArtistAdapter.onMetaSnapshotChanged()
        }
        collect(homeModel.scrollToTop.flow) { target ->
            if (target != MusicType.ALBUM_ARTISTS) return@collect
            homeModel.scrollToTop.consume()
            val recycler = requireBinding().homeRecycler
            val lm = recycler.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
            if (lm != null && lm.findFirstVisibleItemPosition() > 12) {
                recycler.scrollToPosition(12)
            }
            recycler.smoothScrollToPosition(0)
        }
    }

    private fun updateGridSpan(baseSpan: Int) {
        val span = baseSpan.coerceIn(1, 6)
        val recyclerView = requireBinding().homeRecycler
        val currentLayoutManager = recyclerView.layoutManager as? GridLayoutManager
        // Keep the same layout manager so the scroll position survives a column-count change.
        if (currentLayoutManager == null) {
            recyclerView.layoutManager = GridLayoutManager(requireContext(), span)
        } else if (currentLayoutManager.spanCount != span) {
            currentLayoutManager.spanCount = span
        }
        albumArtistAdapter.setSpanCount(span)
        recyclerView.requestLayout()
    }

    private fun updateAlbumArtists(artists: List<Artist>) {
        val binding = requireBinding()
        val isEmpty = artists.isEmpty()
        binding.homeNoMusic.isVisible = isEmpty
        binding.homeRecycler.isInvisible = isEmpty
        albumArtistAdapter.submitList(artists)
    }

    override fun onDestroyBinding(binding: FragmentHomeListBinding) {
        super.onDestroyBinding(binding)
        binding.homeRecycler.adapter = null
    }
}

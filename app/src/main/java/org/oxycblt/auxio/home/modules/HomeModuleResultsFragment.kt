/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleResultsFragment.kt is part of Auxio.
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

import android.content.res.Configuration
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentHomeModuleResultsBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.Show
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.list.recycler.AlbumAdapter
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.enableLongClickToHome
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

@AndroidEntryPoint
class HomeModuleResultsFragment : ListFragment<Album, FragmentHomeModuleResultsBinding>() {
    private val model: HomeModuleResultsViewModel by viewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()

    private lateinit var albumAdapter: AlbumAdapter
    private var pendingScrollState: Parcelable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeModuleResultsBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentHomeModuleResultsBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        homeModel.syncGridSpansForConfig(
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            resources.configuration.screenWidthDp,
        )

        albumAdapter =
            AlbumAdapter(
                this,
                sortMode = { null },
                ratingProvider = { album ->
                    model.uiState.value.ratings[ReviewKeys.album(album)] ?: 0f
                },
            )
        binding.homeModuleResultsList.adapter = albumAdapter
        binding.homeModuleResultsAppbar.liftOnScrollTargetViewId = binding.homeModuleResultsList.id
        pendingScrollState =
            savedInstanceState?.getParcelable(KEY_SCROLL_STATE) ?: pendingScrollState

        binding.homeModuleResultsToolbar.title = model.title
        binding.homeModuleResultsToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.homeModuleResultsToolbar.enableLongClickToHome { findNavController() }
        binding.homeModuleResultsToolbar.setOnMenuItemClickListener(this::onMenuItemClick)
        binding.homeModuleResultsRetry.setOnClickListener { model.retry() }

        collectImmediately(model.uiState, homeModel.albumGridSpan, ::updateResults)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collectImmediately(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding?.homeModuleResultsList?.layoutManager?.onSaveInstanceState()?.let {
            pendingScrollState = it
        }
        outState.putParcelable(KEY_SCROLL_STATE, pendingScrollState)
    }

    override fun getSelectionToolbar(binding: FragmentHomeModuleResultsBinding) =
        binding.homeModuleResultsSelectionToolbar

    override fun onMenuItemClick(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_grid_span -> {
                showGridSpanPicker()
                true
            }
            else -> super.onMenuItemClick(item)
        }

    override fun onRealClick(item: Album) {
        detailModel.showAlbum(item)
    }

    override fun onOpenMenu(item: Album) {
        listModel.openMenu(R.menu.album, item)
    }

    private fun updateResults(state: HomeModuleResultsUiState, albumSpan: Int) {
        val binding = requireBinding()
        val span = albumSpan.coerceIn(MIN_GRID_SPAN, MAX_GRID_SPAN)
        val layoutManager = binding.homeModuleResultsList.layoutManager as? GridLayoutManager
        if (layoutManager == null || layoutManager.spanCount != span) {
            if (layoutManager != null && albumAdapter.currentList.isNotEmpty()) {
                pendingScrollState = layoutManager.onSaveInstanceState()
            }
            val newLayoutManager = GridLayoutManager(requireContext(), span)
            binding.homeModuleResultsList.layoutManager = newLayoutManager
            pendingScrollState?.let(newLayoutManager::onRestoreInstanceState)
            pendingScrollState = null
            albumAdapter.setSpanCount(span)
        }

        val hasContent =
            state.state == HomeModuleState.CONTENT ||
                (state.state == HomeModuleState.LOADING && albumAdapter.currentList.isNotEmpty())
        binding.homeModuleResultsList.isVisible = hasContent
        binding.homeModuleResultsLoading.isVisible =
            state.state == HomeModuleState.LOADING && !hasContent
        binding.homeModuleResultsStatus.isVisible =
            !hasContent &&
                (state.state == HomeModuleState.EMPTY || state.state == HomeModuleState.ERROR)
        binding.homeModuleResultsRetry.isVisible =
            !hasContent && state.state == HomeModuleState.ERROR
        binding.homeModuleResultsMessage.setText(
            if (state.state == HomeModuleState.ERROR) R.string.lbl_module_error
            else R.string.lbl_module_empty
        )

        if (!hasContent) {
            albumAdapter.update(emptyList(), UpdateInstructions.Replace(0))
            return
        }

        if (albumAdapter.currentList.isNotEmpty()) {
            pendingScrollState =
                binding.homeModuleResultsList.layoutManager?.onSaveInstanceState()
                    ?: pendingScrollState
        }
        albumAdapter.update(state.albums, UpdateInstructions.Replace(0)) {
            val saved = pendingScrollState
            if (saved != null) {
                binding.homeModuleResultsList.layoutManager?.onRestoreInstanceState(saved)
                pendingScrollState = null
            }
        }
    }

    private fun updateSelection(selected: List<Music>) {
        val binding = requireBinding()
        albumAdapter.setSelected(selected.filterIsInstanceTo(mutableSetOf()))
        if (selected.isNotEmpty()) {
            binding.homeModuleResultsSelectionToolbar.title =
                getString(R.string.fmt_selected, selected.size)
            if (
                binding.homeModuleResultsToolbars.setVisible(
                    R.id.home_module_results_selection_toolbar
                )
            ) {
                binding.homeModuleResultsAppbar.expandWithScrollingRecycler()
            }
        } else {
            binding.homeModuleResultsToolbars.setVisible(R.id.home_module_results_toolbar)
        }
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        val album = (parent as? Album)?.takeIf { song?.album == it }
        albumAdapter.setPlaying(album, isPlaying)
    }

    private fun handleShow(show: Show?) {
        val directions =
            when (show) {
                is Show.AlbumDetails ->
                    HomeModuleResultsFragmentDirections.showAlbum(show.album.uid)
                is Show.ArtistDetails ->
                    HomeModuleResultsFragmentDirections.showArtist(show.artist.uid)
                is Show.AlbumArtistDecision ->
                    HomeModuleResultsFragmentDirections.showArtistChoices(show.album.uid)
                else -> null
            }
        directions?.let { findNavController().navigateSafe(it) }
    }

    private fun handleMenu(menu: Menu?) {
        val directions =
            when (menu) {
                is Menu.ForAlbum -> HomeModuleResultsFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForSelection ->
                    HomeModuleResultsFragmentDirections.openSelectionMenu(menu.parcel)
                else -> null
            }
        directions?.let { findNavController().navigateSafe(it) }
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        val directions =
            when (decision) {
                is PlaylistDecision.Add ->
                    HomeModuleResultsFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                else -> null
            }
        directions?.let { findNavController().navigateSafe(it) }
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun showGridSpanPicker() {
        val options =
            arrayOf(
                getString(R.string.opt_grid_span_list),
                getString(R.string.fmt_grid_columns, 2),
                getString(R.string.fmt_grid_columns, 3),
                getString(R.string.fmt_grid_columns, 4),
                getString(R.string.fmt_grid_columns, 5),
                getString(R.string.fmt_grid_columns, 6),
            )
        val safeSpan = homeModel.albumGridSpan.value.coerceIn(MIN_GRID_SPAN, MAX_GRID_SPAN)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_grid_span)
            .setSingleChoiceItems(options, safeSpan - 1) { dialog, which ->
                val isLandscape =
                    resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                homeModel.setAlbumGridSpan(which + 1, isLandscape)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    override fun onDestroyBinding(binding: FragmentHomeModuleResultsBinding) {
        super.onDestroyBinding(binding)
        if (albumAdapter.currentList.isNotEmpty()) {
            pendingScrollState =
                binding.homeModuleResultsList.layoutManager?.onSaveInstanceState()
                    ?: pendingScrollState
        }
        binding.homeModuleResultsList.adapter = null
        binding.homeModuleResultsToolbar.setOnMenuItemClickListener(null)
        binding.homeModuleResultsRetry.setOnClickListener(null)
    }

    private companion object {
        const val MIN_GRID_SPAN = 1
        const val MAX_GRID_SPAN = 6
        const val KEY_SCROLL_STATE = "home_module_results_scroll"
    }
}

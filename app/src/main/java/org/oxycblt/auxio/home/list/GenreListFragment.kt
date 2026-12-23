/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * GenreListFragment.kt is part of Auxio.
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
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.GridLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentHomeListBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.recycler.FastScrollRecyclerView
import org.oxycblt.auxio.list.recycler.GenreGridViewHolder
import org.oxycblt.auxio.list.recycler.GenreViewHolder
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.formatDurationMsPopup
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * A [ListFragment] that shows a list of [Genre]s.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class GenreListFragment :
    ListFragment<Genre, FragmentHomeListBinding>(),
    FastScrollRecyclerView.PopupProvider,
    FastScrollRecyclerView.Listener {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val genreAdapter by lazy {
        GenreAdapter(
            this,
            homeModel.genreGridSpan.value,
            { homeModel.genreSort.mode },
            { homeModel.genreViewConfig.value },
            { homeModel.parentMetaSnapshot.value },
        )
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        val initialSpan = homeModel.genreGridSpan.value.coerceIn(1, 6)
        binding.homeRecycler.apply {
            id = R.id.home_genre_recycler
            layoutManager = GridLayoutManager(requireContext(), initialSpan)
            adapter = genreAdapter
            popupProvider = this@GenreListFragment
            listener = this@GenreListFragment
        }
        genreAdapter.setSpanCount(initialSpan)

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_genre_48)
            contentDescription = getString(R.string.lbl_genres)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_genres)

        binding.homeNoMusicAction.setOnClickListener { homeModel.startChooseMusicLocations() }

        collectImmediately(homeModel.genreList, ::updateGenres)
        collectImmediately(homeModel.genreGridSpan, ::updateGridSpan)
        collectImmediately(homeModel.genreViewConfig) { genreAdapter.onViewConfigChanged() }
        collectImmediately(homeModel.parentMetaSnapshot) { genreAdapter.onMetaSnapshotChanged() }
        collectImmediately(homeModel.empty, musicModel.indexingState, ::updateNoMusicIndicator)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(homeModel.scrollToTop.flow) { target ->
            if (target != MusicType.GENRES) return@collect
            homeModel.scrollToTop.consume()
            val recycler = requireBinding().homeRecycler
            val lm = recycler.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
            if (lm != null && lm.findFirstVisibleItemPosition() > 12) {
                recycler.scrollToPosition(12)
            }
            recycler.smoothScrollToPosition(0)
        }
    }

    override fun onDestroyBinding(binding: FragmentHomeListBinding) {
        super.onDestroyBinding(binding)
        binding.homeRecycler.apply {
            adapter = null
            popupProvider = null
            listener = null
        }
    }

    override fun getPopupData(pos: Int): FastScrollRecyclerView.PopupProvider.PopupData? {
        val genre = homeModel.genreList.value.getOrNull(pos) ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.genreSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(genre.name.thumb() ?: "?")

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    genre.durationMs.formatDurationMsPopup()
                )

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                FastScrollRecyclerView.PopupProvider.PopupData(genre.songs.size.toString())

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Genre) {
        detailModel.showGenre(item)
    }

    override fun onOpenMenu(item: Genre) {
        listModel.openMenu(R.menu.parent, item)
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
        genreAdapter.setSpanCount(span)
        recyclerView.requestLayout()
    }

    private fun updateGenres(genres: List<Genre>) {
        genreAdapter.update(genres, homeModel.genreInstructions.consume())
    }

    private fun updateNoMusicIndicator(empty: Boolean, indexingState: IndexingState?) {
        val binding = requireBinding()
        binding.homeRecycler.isInvisible = empty
        binding.homeNoMusic.isInvisible = !empty
        binding.homeNoMusicAction.isVisible =
            indexingState == null || (empty && indexingState is IndexingState.Completed)
    }

    private fun updateSelection(selection: List<Music>) {
        genreAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the genre if it is currently playing, and if the currently
        // playing song is also contained within.
        val genre = (parent as? Genre)?.takeIf { song?.run { genres.contains(it) } ?: false }
        genreAdapter.setPlaying(genre, isPlaying)
    }

    /**
     * A [SelectionIndicatorAdapter] that shows a list or grid of [Genre]s.
     *
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    private class GenreAdapter(
        private val listener: SelectableListListener<Genre>,
        private var spanCount: Int = 2,
        /** Read at bind time: a sort change redraws the rows, and the subtitle must follow. */
        private val sortMode: () -> Sort.Mode = { Sort.Mode.ByName },
        private val viewConfigProvider: () -> ParentViewConfig? = { null },
        private val snapshotProvider: () -> ParentMetaSnapshot? = { null },
    ) :
        SelectionIndicatorAdapter<Genre, SelectionIndicatorAdapter.ViewHolder>(
            GenreViewHolder.DIFF_CALLBACK
        ) {

        fun setSpanCount(newSpanCount: Int) {
            if (spanCount != newSpanCount) {
                spanCount = newSpanCount
                notifyItemRangeChanged(0, itemCount)
            }
        }

        fun onViewConfigChanged() {
            notifyItemRangeChanged(0, itemCount)
        }

        fun onMetaSnapshotChanged() {
            notifyItemRangeChanged(0, itemCount)
        }

        override fun getItemViewType(position: Int): Int {
            return if (spanCount == 1) VIEW_TYPE_LIST else VIEW_TYPE_GRID
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): SelectionIndicatorAdapter.ViewHolder {
            return if (viewType == VIEW_TYPE_GRID) {
                GenreGridViewHolder.from(parent)
            } else {
                GenreViewHolder.from(parent)
            }
        }

        override fun onBindViewHolder(holder: SelectionIndicatorAdapter.ViewHolder, position: Int) {
            val genre = getItem(position)
            val viewConfig = viewConfigProvider()
            val snapshot = snapshotProvider()
            when (holder) {
                is GenreGridViewHolder ->
                    holder.bind(genre, listener, spanCount, sortMode(), viewConfig, snapshot)
                is GenreViewHolder -> holder.bind(genre, listener, sortMode(), viewConfig, snapshot)
            }
        }

        companion object {
            private const val VIEW_TYPE_LIST = 1
            private const val VIEW_TYPE_GRID = 2
        }
    }
}

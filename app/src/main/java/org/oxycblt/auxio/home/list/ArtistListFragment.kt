/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * ArtistListFragment.kt is part of Auxio.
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
import org.oxycblt.auxio.databinding.ItemArtistGridBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.SelectableListListener
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.recycler.ArtistViewHolder
import org.oxycblt.auxio.list.recycler.FastScrollRecyclerView
import org.oxycblt.auxio.list.recycler.ParentCard
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.formatDurationMsPopup
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.inflater
import org.oxycblt.auxio.util.positiveOrNull
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * A [ListFragment] that shows a 3-column circular grid of [Artist]s.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class ArtistListFragment :
    ListFragment<Artist, FragmentHomeListBinding>(),
    FastScrollRecyclerView.PopupProvider,
    FastScrollRecyclerView.Listener {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()

    private val artistAdapter by lazy {
        ArtistAdapter(
            this,
            homeModel.artistGridSpan.value,
            { homeModel.artistSort.mode },
            { homeModel.artistViewConfig.value },
            { homeModel.parentMetaSnapshot.value },
        )
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeRecycler.apply {
            id = R.id.home_artist_recycler
            val initialSpan = homeModel.artistGridSpan.value.coerceIn(1, 6)
            layoutManager = GridLayoutManager(requireContext(), initialSpan)
            adapter = artistAdapter
            artistAdapter.setSpanCount(initialSpan)
            popupProvider = this@ArtistListFragment
            listener = this@ArtistListFragment
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_artist_48)
            contentDescription = getString(R.string.lbl_artists)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_artists)

        binding.homeNoMusicAction.setOnClickListener { homeModel.startChooseMusicLocations() }

        collectImmediately(homeModel.artistList, ::updateArtists)
        collectImmediately(homeModel.artistGridSpan, ::updateGridSpan)
        collectImmediately(homeModel.artistViewConfig) { artistAdapter.onViewConfigChanged() }
        collectImmediately(homeModel.parentMetaSnapshot) { artistAdapter.onMetaSnapshotChanged() }
        collectImmediately(homeModel.empty, musicModel.indexingState, ::updateNoMusicIndicator)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(homeModel.scrollToTop.flow) { target ->
            if (target != MusicType.ARTISTS) return@collect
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
        artistAdapter.setSpanCount(span)
        recyclerView.requestLayout()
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
        val artist = homeModel.artistList.value.getOrNull(pos) ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.artistSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(artist.name.thumb() ?: "?")

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                artist.durationMs?.formatDurationMsPopup()?.let {
                    FastScrollRecyclerView.PopupProvider.PopupData(it)
                }

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                artist.songs.size.positiveOrNull()?.toString()?.let {
                    FastScrollRecyclerView.PopupProvider.PopupData(it)
                }

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Artist) {
        detailModel.showArtist(item)
    }

    override fun onOpenMenu(item: Artist) {
        listModel.openMenu(R.menu.parent, item)
    }

    private fun updateArtists(artists: List<Artist>) {
        artistAdapter.update(artists, homeModel.artistInstructions.consume())
    }

    private fun updateNoMusicIndicator(empty: Boolean, indexingState: IndexingState?) {
        val binding = requireBinding()
        binding.homeRecycler.isInvisible = empty
        binding.homeNoMusic.isInvisible = !empty
        binding.homeNoMusicAction.isVisible =
            indexingState == null || (empty && indexingState is IndexingState.Completed)
    }

    private fun updateSelection(selection: List<Music>) {
        artistAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the artist if it is currently playing, and if the currently
        // playing song is also contained within.
        val artist = (parent as? Artist)?.takeIf { song?.run { artists.contains(it) } ?: false }
        artistAdapter.setPlaying(artist, isPlaying)
    }

    /** A [SelectionIndicatorAdapter] that shows a list or grid of [Artist]s. */
    private class ArtistAdapter(
        private val listener: SelectableListListener<Artist>,
        private var spanCount: Int = 3,
        /** Read at bind time: a sort change redraws the rows, and the subtitle must follow. */
        private val sortMode: () -> Sort.Mode = { Sort.Mode.ByName },
        private val viewConfigProvider: () -> ParentViewConfig? = { null },
        private val snapshotProvider: () -> ParentMetaSnapshot? = { null },
    ) :
        SelectionIndicatorAdapter<Artist, SelectionIndicatorAdapter.ViewHolder>(
            ArtistViewHolder.DIFF_CALLBACK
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
                ArtistGridViewHolder.from(parent)
            } else {
                ArtistViewHolder.from(parent)
            }
        }

        override fun onBindViewHolder(holder: SelectionIndicatorAdapter.ViewHolder, position: Int) {
            val artist = getItem(position)
            val viewConfig = viewConfigProvider()
            val snapshot = snapshotProvider()
            if (holder is ArtistGridViewHolder) {
                holder.bind(artist, listener, spanCount, sortMode(), viewConfig, snapshot)
            } else if (holder is ArtistViewHolder) {
                holder.bind(artist, listener, sortMode(), viewConfig, snapshot)
            }
        }
    }

    /** A [SelectionIndicatorAdapter.ViewHolder] that displays an [Artist] in the grid. */
    private class ArtistGridViewHolder
    private constructor(private val binding: ItemArtistGridBinding) :
        SelectionIndicatorAdapter.ViewHolder(binding.root) {
        private val defaultPaddingStart = binding.root.paddingStart
        private val defaultPaddingTop = binding.root.paddingTop
        private val defaultPaddingEnd = binding.root.paddingEnd
        private val defaultPaddingBottom = binding.root.paddingBottom
        private val defaultNameTextSize = binding.artistName.textSize
        private val defaultInfoTextSize = binding.artistDuration.textSize

        fun bind(
            artist: Artist,
            listener: SelectableListListener<Artist>,
            spanCount: Int,
            sortMode: Sort.Mode?,
            viewConfig: ParentViewConfig?,
            snapshot: ParentMetaSnapshot?,
        ) {
            listener.bind(artist, this, binding.root)
            binding.root.setOnLongClickListener {
                listener.onSelect(artist)
                true
            }

            val context = binding.context
            binding.artistName.text = artist.name.resolve(context)
            binding.artistImage.setOnArtworkBoundsChanged { bounds, viewW, viewH ->
                val bottomInset = -(viewH - bounds.bottom).coerceAtLeast(0f)
                binding.artistBadgePrimary.translationX = bounds.left
                binding.artistBadgePrimary.translationY = bottomInset
                binding.artistBadgeSecondary.translationX = -(viewW - bounds.right).coerceAtLeast(0f)
                binding.artistBadgeSecondary.translationY = bottomInset
            }
            binding.artistImage.bind(artist)

            if (viewConfig != null && snapshot != null) {
                ParentCard.bindGrid(
                    binding.root,
                    binding.artistName,
                    binding.artistDuration,
                    binding.artistBadgePrimary,
                    binding.artistBadgeSecondary,
                    artist,
                    MusicType.ARTISTS,
                    viewConfig,
                    snapshot,
                    sortMode,
                    spanCount,
                )
                return
            }

            binding.root.setPadding(
                defaultPaddingStart,
                defaultPaddingTop,
                defaultPaddingEnd,
                defaultPaddingBottom,
            )
            binding.artistName.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultNameTextSize,
            )
            binding.artistDuration.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                defaultInfoTextSize,
            )
            binding.artistDuration.maxLines = 2
            binding.artistBadgePrimary.isVisible = false
            binding.artistBadgeSecondary.isVisible = false
            val albumCount = artist.explicitAlbums.size
            val songCount = artist.songs.size
            val durationMs = artist.durationMs ?: 0L
            val infoStr =
                when {
                    albumCount > 0 && songCount > 0 -> {
                        context.getString(
                            R.string.fmt_two,
                            context.getPlural(R.plurals.fmt_album_count, albumCount),
                            context.getPlural(R.plurals.fmt_song_count, songCount),
                        )
                    }
                    albumCount > 0 -> context.getPlural(R.plurals.fmt_album_count, albumCount)
                    songCount > 0 && durationMs > 0L -> {
                        context.getString(
                            R.string.fmt_two,
                            context.getPlural(R.plurals.fmt_song_count, songCount),
                            formatArtistDuration(durationMs),
                        )
                    }
                    songCount > 0 -> context.getPlural(R.plurals.fmt_song_count, songCount)
                    durationMs > 0L -> formatArtistDuration(durationMs)
                    else -> ""
                }
            binding.artistDuration.text = SortBasis.artistLine(context, artist, sortMode, infoStr)
            binding.artistDuration.isVisible = binding.artistDuration.text.isNotBlank()
        }

        override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
            binding.root.isSelected = isActive
        }

        override fun updateSelectionIndicator(isSelected: Boolean) {
            binding.root.isActivated = isSelected
        }

        companion object {
            fun from(parent: ViewGroup) =
                ArtistGridViewHolder(
                    ItemArtistGridBinding.inflate(parent.context.inflater, parent, false)
                )
        }
    }

    private companion object {
        const val VIEW_TYPE_LIST = 0
        const val VIEW_TYPE_GRID = 1
    }
}

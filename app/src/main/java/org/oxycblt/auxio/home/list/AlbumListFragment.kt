/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AlbumListFragment.kt is part of Auxio.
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
import androidx.recyclerview.widget.GridLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentHomeListBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.AlbumCardSnapshot
import org.oxycblt.auxio.list.AlbumGroupBy
import org.oxycblt.auxio.list.AlbumGroupedResult
import org.oxycblt.auxio.list.AlbumListEntry
import org.oxycblt.auxio.list.AlbumListenFilter
import org.oxycblt.auxio.list.AlbumViewConfig
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.labelRes
import org.oxycblt.auxio.list.recycler.FastScrollRecyclerView
import org.oxycblt.auxio.list.recycler.GroupedAlbumAdapter
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.formatDurationMsPopup
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * A [ListFragment] that shows a list of [Album]s, optionally grouped by series, circle, CV, or
 * release year with collapsible section headers.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AlbumListFragment :
    ListFragment<Album, FragmentHomeListBinding>(),
    FastScrollRecyclerView.Listener,
    FastScrollRecyclerView.PopupProvider {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val albumAdapter =
        GroupedAlbumAdapter(
            listener = this,
            onToggleGroup = { groupKey -> homeModel.toggleAlbumGroup(groupKey) },
            sortMode = { homeModel.albumSort.mode },
            viewConfigProvider = { homeModel.albumViewConfig.value },
            snapshotProvider = { homeModel.albumMetaSnapshot.value },
        )
    private var renderedSnapshot = AlbumCardSnapshot()

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeRecycler.apply {
            id = R.id.home_album_recycler
            adapter = albumAdapter
            popupProvider = this@AlbumListFragment
            listener = this@AlbumListFragment
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_album_48)
            contentDescription = getString(R.string.lbl_albums)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_albums)

        binding.homeFilterClear.setOnClickListener { clearFilter() }
        binding.homeGroupToggleAll.setOnClickListener { homeModel.toggleAllAlbumGroups() }
        binding.homeGroupClear.setOnClickListener { homeModel.clearAlbumGrouping() }

        collectImmediately(homeModel.albumGrouped, ::updateGroupedAlbums)
        collectImmediately(homeModel.albumGridSpan, ::updateGridSpan)
        collectImmediately(homeModel.albumViewConfig) {
            albumAdapter.onViewConfigChanged()
            updateStatusBanners(
                homeModel.albumList.value,
                homeModel.albumGrouped.value,
                it,
                homeModel.empty.value,
                musicModel.indexingState.value,
            )
        }
        collectImmediately(homeModel.albumMetaSnapshot, ::updateAlbumSnapshot)
        collectImmediately(homeModel.albumList) {
            updateStatusBanners(
                it,
                homeModel.albumGrouped.value,
                homeModel.albumViewConfig.value,
                homeModel.empty.value,
                musicModel.indexingState.value,
            )
        }
        collectImmediately(homeModel.empty, musicModel.indexingState) { empty, indexingState ->
            updateStatusBanners(
                homeModel.albumList.value,
                homeModel.albumGrouped.value,
                homeModel.albumViewConfig.value,
                empty,
                indexingState,
            )
        }
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(homeModel.scrollToTop.flow) { target ->
            if (target != MusicType.ALBUMS) return@collect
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
        val entry = albumAdapter.currentList.getOrNull(pos) ?: return null
        if (homeModel.albumViewConfig.value.groupBy != AlbumGroupBy.NONE) {
            val label =
                when (entry) {
                    is AlbumListEntry.GroupHeader -> entry.fastScrollLabel
                    is AlbumListEntry.AlbumItem -> entry.groupLabel
                }
            return label.takeIf { it.isNotEmpty() }?.let(FastScrollRecyclerView.PopupProvider::PopupData)
        }

        val album = (entry as? AlbumListEntry.AlbumItem)?.album ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.albumSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(album.name.thumb() ?: "?")

            // By Artist -> Use name of first artist
            is Sort.Mode.ByArtist ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    album.artists.firstOrNull()?.name?.thumb() ?: "?"
                )

            // By Circle -> Use first char of circle
            is Sort.Mode.ByCircle ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    DoujinAggregator.circleOf(album)?.trim()?.firstOrNull()?.uppercaseChar()?.toString()
                        ?: "?"
                )

            // Date -> Use year of the range minimum or DoujinMeta release date
            is Sort.Mode.ByDate -> {
                val year =
                    SortBasis.normalizeIsoDate(DoujinAggregator.metaOf(album)?.releaseDate)
                        ?.take(4)
                        ?.toIntOrNull()
                        ?: album.dates?.min?.year
                        ?: return null
                FastScrollRecyclerView.PopupProvider.PopupData(getString(R.string.fmt_number, year))
            }

            // Purchase date -> Use purchase year
            is Sort.Mode.ByPurchaseDate -> {
                val year =
                    SortBasis.normalizeIsoDate(DoujinAggregator.metaOf(album)?.purchaseDate)
                        ?.take(4)
                        ?.toIntOrNull()
                        ?: return null
                FastScrollRecyclerView.PopupProvider.PopupData(getString(R.string.fmt_number, year))
            }

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    album.durationMs.formatDurationMsPopup()
                )

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                FastScrollRecyclerView.PopupProvider.PopupData(album.songs.size.toString())

            // Last added -> Use year
            is Sort.Mode.ByDateAdded -> {
                val calendar = Calendar.getInstance()
                calendar.timeInMillis = album.addedMs
                FastScrollRecyclerView.PopupProvider.PopupData(
                    getString(R.string.fmt_number, calendar.get(Calendar.YEAR))
                )
            }

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Album) {
        detailModel.showAlbum(item)
    }

    override fun onOpenMenu(item: Album) {
        listModel.openMenu(R.menu.album, item)
    }

    private fun updateGridSpan(baseSpan: Int) {
        val span = baseSpan.coerceIn(1, 6)
        val recyclerView = requireBinding().homeRecycler
        val currentLayoutManager = recyclerView.layoutManager as? GridLayoutManager
        // Mutate the existing layout manager instead of replacing it: replacing drops the saved
        // scroll state (and the fast-scroller target) whenever the user switches column count.
        val layoutManager =
            if (currentLayoutManager == null) {
                GridLayoutManager(requireContext(), span).also { recyclerView.layoutManager = it }
            } else {
                if (currentLayoutManager.spanCount != span) {
                    currentLayoutManager.spanCount = span
                }
                currentLayoutManager
            }
        layoutManager.spanSizeLookup =
            object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) =
                    if (albumAdapter.occupiesOneColumn(position)) 1 else span
            }
        layoutManager.spanSizeLookup.invalidateSpanIndexCache()
        albumAdapter.setSpanCount(span)
        recyclerView.requestLayout()
    }

    private fun updateGroupedAlbums(grouped: AlbumGroupedResult) {
        albumAdapter.update(grouped.entries, homeModel.albumInstructions.consume())
        updateStatusBanners(
            homeModel.albumList.value,
            grouped,
            homeModel.albumViewConfig.value,
            homeModel.empty.value,
            musicModel.indexingState.value,
        )
    }

    private fun updateAlbumSnapshot(snapshot: AlbumCardSnapshot) {
        albumAdapter.currentList.forEachIndexed { index, entry ->
            val album = (entry as? AlbumListEntry.AlbumItem)?.album ?: return@forEachIndexed
            val uid = album.uid.toString()
            if (
                renderedSnapshot.progressMap[uid] != snapshot.progressMap[uid] ||
                    renderedSnapshot.bookmarkCountMap[uid] != snapshot.bookmarkCountMap[uid] ||
                    renderedSnapshot.ratingMap[uid] != snapshot.ratingMap[uid]
            ) {
                albumAdapter.notifyItemChanged(index)
            }
        }
        renderedSnapshot = snapshot
    }

    private fun updateStatusBanners(
        albums: List<Album>,
        grouped: AlbumGroupedResult,
        config: AlbumViewConfig,
        libraryEmpty: Boolean,
        indexingState: IndexingState?,
    ) {
        val binding = requireBinding()
        val filterActive = config.listenFilter != AlbumListenFilter.ALL && !libraryEmpty
        val groupActive = config.groupBy != AlbumGroupBy.NONE && !libraryEmpty
        val empty = albums.isEmpty()
        binding.homeRecycler.isInvisible = empty
        binding.homeNoMusic.isInvisible = !empty
        binding.homeFilterBanner.isVisible = filterActive
        binding.homeGroupBanner.isVisible = groupActive

        if (filterActive) {
            binding.homeFilterSummary.text =
                getString(
                    R.string.fmt_album_filter_summary,
                    getString(config.listenFilter.labelRes),
                    albums.size,
                )
            binding.homeNoMusicMsg.text = getString(R.string.lng_empty_album_filter)
            binding.homeNoMusicAction.setText(R.string.lbl_clear)
            binding.homeNoMusicAction.setOnClickListener { clearFilter() }
        } else {
            binding.homeNoMusicMsg.text = getString(R.string.lng_empty_albums)
            binding.homeNoMusicAction.setText(R.string.set_locations)
            binding.homeNoMusicAction.setOnClickListener { homeModel.startChooseMusicLocations() }
        }

        if (groupActive) {
            binding.homeGroupSummary.text =
                getString(
                    R.string.fmt_album_group_summary,
                    getString(config.groupBy.labelRes),
                    grouped.groupCount,
                )
            binding.homeGroupToggleAll.isVisible = grouped.groupCount > 0
            binding.homeGroupToggleAll.setText(
                if (grouped.allCollapsed) R.string.lbl_expand_all else R.string.lbl_collapse_all
            )
        }

        binding.homeNoMusicAction.isVisible =
            filterActive || indexingState == null || indexingState is IndexingState.Completed
    }

    private fun clearFilter() {
        homeModel.updateAlbumViewConfig { it.copy(listenFilter = AlbumListenFilter.ALL) }
    }

    private fun updateSelection(selection: List<Music>) {
        albumAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the album if it is currently playing, and if the currently
        // playing song is also contained within.
        val album = (parent as? Album)?.takeIf { song?.album == it }
        albumAdapter.setPlaying(album, isPlaying)
    }
}

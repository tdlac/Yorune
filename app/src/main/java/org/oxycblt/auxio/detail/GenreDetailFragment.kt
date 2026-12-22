/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * GenreDetailFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import android.os.Bundle
import android.view.MenuItem
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDetailBinding
import org.oxycblt.auxio.detail.list.GenreDetailListAdapter
import org.oxycblt.auxio.home.HomeSettings
import org.oxycblt.auxio.home.modules.HomeLayout
import org.oxycblt.auxio.home.modules.HomeModuleConfig
import org.oxycblt.auxio.home.modules.HomeModuleParams
import org.oxycblt.auxio.home.modules.HomeModuleType
import org.oxycblt.auxio.home.modules.ModulePresentation
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.PlaybackDecision
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ListFragment] that shows information for a particular [Genre].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class GenreDetailFragment : DetailFragment<Genre, Music>() {
    // Information about what genre to display is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel an genre.
    private val args: GenreDetailFragmentArgs by navArgs()
    @Inject lateinit var homeSettings: HomeSettings
    private val genreListAdapter =
        GenreDetailListAdapter(
            this,
            songSortMode = { detailModel.genreSongSort.mode },
            artistSortMode = { detailModel.genreArtistSort.mode },
        )
    private var tabBar: DetailTabBar? = null

    override fun getDetailListAdapter() = genreListAdapter

    override fun getToolbarParent() = detailModel.currentGenre.value

    // 平板使用「顶部宽屏横幅 + 全宽网格」，不再占用左侧资料栏
    override val useDualPaneOnTablet: Boolean = false

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        setupDetailGrid()
        if (binding.detailTabs != null) {
            val bar =
                DetailTabBar(
                    binding.detailTabs,
                    binding.detailRecycler,
                    // 流派页没有资料标签，profile 传 null
                    null,
                    TAB_TITLES,
                    ::applyGenreTab,
                    // 多选进行中换页会连选中一起丢掉，和专辑页一样不接受滑动
                    swipeEnabled = { listModel.selected.value.isEmpty() },
                )
            tabBar = bar
            bar.install(savedInstanceState?.getInt(KEY_TAB, TAB_ALBUMS) ?: TAB_ALBUMS)
            binding.detailTabsDivider?.isVisible = true
        } else {
            // 分栏布局全部区段同屏，把竖屏留下的单标签筛选清掉
            detailModel.setGenreTab(null)
        }

        // --- VIEWMODEL SETUP ---
        // DetailViewModel handles most initialization from the navigation argument.
        detailModel.setGenre(args.genreUid)
        collectImmediately(detailModel.currentGenre, ::updateGenre)
        collectImmediately(detailModel.genreSongList, ::updateList)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collectImmediately(listModel.selected, ::updateSelection)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collect(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        tabBar?.let { outState.putInt(KEY_TAB, it.currentTab) }
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        tabBar?.uninstall()
        tabBar = null
        super.onDestroyBinding(binding)
        // Avoid possible race conditions that could cause a bad replace instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        detailModel.genreSongInstructions.consume()
    }

    override fun onPlayParent(parent: Genre) {
        playbackModel.play(parent)
    }

    override fun onShuffleParent(parent: Genre) {
        playbackModel.shuffle(parent)
    }

    override fun onRealClick(item: Music) {
        when (item) {
            is Artist -> detailModel.showArtist(item)
            is Album -> detailModel.showAlbum(item)
            is Song -> playbackModel.play(item, detailModel.playInGenreWith)
            else -> error("Unexpected datatype: ${item::class.simpleName}")
        }
    }

    override fun onOpenParentMenu() {
        val genre = detailModel.currentGenre.value ?: return
        listModel.openMenu(R.menu.detail_parent, genre)
    }

    override fun onOpenMenu(item: Music) {
        when (item) {
            is Artist -> listModel.openMenu(R.menu.parent, item)
            is Album -> listModel.openMenu(R.menu.album, item)
            is Song -> listModel.openMenu(R.menu.song, item, detailModel.playInGenreWith)
            else -> error("Unexpected datatype: ${item::class.simpleName}")
        }
    }

    /** 流派页三个标签各自可排，区段标题上的排序按钮带着它要排的那一段过来； 工具栏上那个排序按钮没有目标，就按当前标签来。 */
    override fun onOpenSortMenu(sortTarget: SectionKind?) {
        val target = sortTarget ?: detailModel.genreSortTarget.value
        detailModel.setGenreSortTarget(target)
        findNavController().navigateSafe(GenreDetailFragmentDirections.sort())
    }

    private fun updateGenre(genre: Genre?) {
        if (genre == null) {
            L.d("No genre to show, navigating away")
            findNavController().navigateUp()
            return
        }
        val binding = requireBinding()
        val context = requireContext()
        val name = genre.name.resolve(context)
        binding.detailNormalToolbar.title = name
        binding.detailCover.bind(genre)
        binding.detailType.text = context.getString(R.string.lbl_genre)
        binding.detailName.text = genre.name.resolve(context)
        // Nothing about a genre is applicable to the sub-head text.
        binding.detailSubhead.isVisible = false
        // The song and artist count of the genre maps to the info text.
        binding.detailInfo.text =
            context.getString(
                R.string.fmt_two,
                context.getPlural(R.plurals.fmt_artist_count, genre.artists.size),
                context.getPlural(R.plurals.fmt_song_count, genre.songs.size),
            )
        binding.detailPlayButton?.setOnClickListener { playbackModel.play(genre) }
        binding.detailShuffleButton?.setOnClickListener { playbackModel.shuffle(genre) }
        binding.detailQueueButton?.setOnClickListener { playbackModel.addToQueue(genre) }
        updatePinMenuItem(binding, name)
        setToolbarPlaybackButtonsEnabled(true)
        updatePlayback(
            playbackModel.song.value,
            playbackModel.parent.value,
            playbackModel.isPlaying.value,
        )
    }

    private fun updateList(list: List<Item>) {
        genreListAdapter.update(list, detailModel.genreSongInstructions.consume())
    }

    /** 流派页只做三个区段标签，不做资料：Genre 没有任何可展示的描述字段。 */
    private fun applyGenreTab(index: Int) {
        val kinds =
            when (index) {
                TAB_ALBUMS -> setOf(SectionKind.Albums)
                TAB_ARTISTS -> setOf(SectionKind.Artists)
                else -> setOf(SectionKind.Songs)
            }
        detailModel.setGenreTab(kinds)
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController()
                    .navigateSafe(GenreDetailFragmentDirections.showSong(show.song.uid))
            }

            // Songs should be scrolled to if the album matches, or a new detail
            // fragment should be launched otherwise.
            is Show.SongAlbumDetails -> {
                L.d("Navigating to the album of ${show.song}")
                findNavController()
                    .navigateSafe(GenreDetailFragmentDirections.showAlbum(show.song.album.uid))
            }

            // If the album matches, no need to do anything. Otherwise launch a new
            // detail fragment.
            is Show.AlbumDetails -> {
                L.d("Navigating to ${show.album}")
                findNavController()
                    .navigateSafe(GenreDetailFragmentDirections.showAlbum(show.album.uid))
            }

            // Always launch a new ArtistDetailFragment.
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                findNavController()
                    .navigateSafe(
                        GenreDetailFragmentDirections.showArtist(
                            show.artist.uid,
                            detailModel.currentGenre.value?.uid,
                        )
                    )
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(GenreDetailFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(GenreDetailFragmentDirections.showArtistChoices(show.album.uid))
            }
            is Show.GenreDetails -> {
                L.d("Navigated to this genre")
                detailModel.toShow.consume()
            }
            is Show.PlaylistDetails -> {
                error("Unexpected show command $show")
            }
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> GenreDetailFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForArtist -> GenreDetailFragmentDirections.openArtistMenu(menu.parcel)
                is Menu.ForAlbum -> GenreDetailFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForGenre -> GenreDetailFragmentDirections.openGenreMenu(menu.parcel)
                is Menu.ForSelection -> GenreDetailFragmentDirections.openSelectionMenu(menu.parcel)
                is Menu.ForPlaylist -> error("Unexpected menu $menu")
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        genreListAdapter.setSelected(selected.toSet())

        val binding = requireBinding()
        if (selected.isNotEmpty()) {
            binding.detailSelectionToolbar.title = getString(R.string.fmt_selected, selected.size)
            binding.detailToolbar.setVisible(R.id.detail_selection_toolbar)
        } else {
            binding.detailToolbar.setVisible(R.id.detail_normal_toolbar)
        }
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.Add -> {
                    L.d("Adding ${decision.songs.size} songs to a playlist")
                    GenreDetailFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                }
                is PlaylistDecision.New,
                is PlaylistDecision.Import,
                is PlaylistDecision.Rename,
                is PlaylistDecision.Export,
                is PlaylistDecision.Delete -> error("Unexpected playlist decision $decision")
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        val currentGenre = detailModel.currentGenre.value ?: return
        val playingItem =
            when (parent) {
                // Always highlight a playing artist if it's from this genre, and if the currently
                // playing song is contained within.
                is Artist -> parent.takeIf { song?.run { artists.contains(it) } ?: false }
                is Album -> parent.takeIf { song?.album == it }
                // If the parent is the artist itself, use the currently playing song.
                currentGenre -> song
                // Nothing is playing from this artist.
                else -> null
            }
        genreListAdapter.setPlaying(playingItem, isPlaying)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == MENU_ID_PIN_HOME) {
            togglePinGenreToHome()
            return true
        }
        return super.onMenuItemClick(item)
    }

    private fun isGenrePinned(genreName: String): Boolean =
        homeSettings.homeModules.modules.any {
            it.type == HomeModuleType.GENRE && it.params.value.equals(genreName, ignoreCase = true)
        }

    private fun updatePinMenuItem(binding: FragmentDetailBinding, genreName: String) {
        val menu = binding.detailNormalToolbar.menu
        val pinned = isGenrePinned(genreName)
        val item =
            menu.findItem(MENU_ID_PIN_HOME)
                ?: menu
                    .add(0, MENU_ID_PIN_HOME, 0, R.string.lbl_pin_genre_home)
                    .apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
        item.setTitle(if (pinned) R.string.lbl_unpin_genre_home else R.string.lbl_pin_genre_home)
        item.setIcon(
            if (pinned) R.drawable.ic_bookmark_filled_24 else R.drawable.ic_bookmark_24
        )
        binding.detailNormalToolbar.refreshMenu()
    }

    private fun togglePinGenreToHome() {
        val genre = detailModel.currentGenre.value ?: return
        val name = genre.name.resolve(requireContext())
        val layout = homeSettings.homeModules
        val existingIndex =
            layout.modules.indexOfFirst {
                it.type == HomeModuleType.GENRE && it.params.value.equals(name, ignoreCase = true)
            }
        if (existingIndex >= 0) {
            val remaining = layout.modules.toMutableList().apply { removeAt(existingIndex) }
            if (remaining.any { it.visible }) {
                homeSettings.homeModules = HomeLayout(modules = remaining)
                requireContext().showToast(R.string.msg_genre_unpinned_home)
            }
        } else {
            if (layout.modules.size >= HomeLayout.MAX_MODULES) {
                requireContext().showToast(R.string.msg_home_modules_limit)
                return
            }
            val newModule =
                HomeModuleConfig(
                    id = "user:genre:${System.currentTimeMillis()}",
                    type = HomeModuleType.GENRE,
                    visible = true,
                    maxItems = HomeModuleConfig.DEFAULT_MAX_ITEMS,
                    presentation = ModulePresentation.CAROUSEL,
                    params = HomeModuleParams(name),
                )
            homeSettings.homeModules = HomeLayout(modules = layout.modules + newModule)
            requireContext().showToast(R.string.msg_genre_pinned_home)
        }
        binding?.let { updatePinMenuItem(it, name) }
    }

    private companion object {
        const val MENU_ID_PIN_HOME = 0x7F0A9001
        const val KEY_TAB = "genre.tab"
        const val TAB_ALBUMS = 0
        const val TAB_ARTISTS = 1
        const val TAB_SONGS = 2
        val TAB_TITLES =
            intArrayOf(R.string.lbl_albums, R.string.lbl_artists, R.string.lbl_album_tab_songs)
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaybackDecision.PlayFromArtist -> {
                    L.d("Launching play from artist dialog for $decision")
                    GenreDetailFragmentDirections.playFromArtist(decision.song.uid)
                }
                is PlaybackDecision.PlayFromGenre -> error("Unexpected playback decision $decision")
            }
        findNavController().navigateSafe(directions)
    }
}

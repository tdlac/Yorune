/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * ArtistDetailFragment.kt is part of Auxio.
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
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDetailBinding
import org.oxycblt.auxio.detail.list.ArtistDetailListAdapter
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackDecision
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateDetailDeduplicated
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.CV_NAME_SPLIT
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.cvNamesLooselyMatch
import org.oxycblt.auxio.webdav.doujin.personIdentityKey
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * A [ListFragment] that shows information about an [Artist].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class ArtistDetailFragment : DetailFragment<Artist, Music>() {
    // Information about what artist to display is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel an artist.
    private val args: ArtistDetailFragmentArgs by navArgs()
    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var newReleaseTracker: org.oxycblt.auxio.webdav.doujin.NewReleaseTracker
    private val artistListAdapter =
        ArtistDetailListAdapter(this, sortMode = { detailModel.artistSongSort.mode })
    private var tabBar: DetailTabBar? = null
    private var characterViewByCharacter = true

    override fun getDetailListAdapter() = artistListAdapter

    override fun getToolbarParent() = detailModel.currentArtist.value

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        characterViewByCharacter =
            savedInstanceState?.getBoolean(KEY_CHAR_VIEW_BY_CHARACTER, true) ?: true

        setupDetailGrid()
        if (isTabletDualPane) {
            // 平板双栏：资料常驻左栏，右栏只留「作品 / 曲目」两标签，不再有「资料」页。
            binding.detailProfileDivider?.isVisible = true
            binding.detailProfileContent?.isVisible = true
            val bar =
                DetailTabBar(
                    binding.detailTabs,
                    binding.detailRecycler,
                    null,
                    TABLET_TAB_TITLES,
                    ::applyArtistTabletTab,
                    swipeEnabled = { listModel.selected.value.isEmpty() },
                )
            tabBar = bar
            bar.install(savedInstanceState?.getInt(KEY_TAB, TAB_WORKS) ?: TAB_WORKS)
            binding.detailTabsDivider?.isVisible = true
        } else if (binding.detailTabs != null) {
            // 手机端：原「作品 / 资料 / 曲目」三标签逻辑保持不变
            val bar =
                DetailTabBar(
                    binding.detailTabs,
                    binding.detailRecycler,
                    binding.detailProfile,
                    TAB_TITLES,
                    ::applyArtistTab,
                    // 多选进行中换页会连选中一起丢掉，和专辑页一样不接受滑动
                    swipeEnabled = { listModel.selected.value.isEmpty() },
                )
            tabBar = bar
            bar.install(savedInstanceState?.getInt(KEY_TAB, TAB_WORKS) ?: TAB_WORKS)
        } else {
            // 分栏布局全部区段同屏，把竖屏留下的单标签筛选清掉
            detailModel.setArtistTab(null)
        }

        // --- VIEWMODEL SETUP ---
        // DetailViewModel handles most initialization from the navigation argument.
        detailModel.setArtist(args.artistUid, args.genreUid)
        collectImmediately(detailModel.artistGenreFilter) {
            updateArtist(detailModel.currentArtist.value)
        }
        collectImmediately(detailModel.artistDetail) {
            updateArtist(detailModel.currentArtist.value)
        }
        collectImmediately(detailModel.currentArtist, ::updateArtist)
        collectImmediately(detailModel.artistSongList, ::updateList)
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
        outState.putBoolean(KEY_CHAR_VIEW_BY_CHARACTER, characterViewByCharacter)
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        tabBar?.uninstall()
        tabBar = null
        super.onDestroyBinding(binding)
        // Avoid possible race conditions that could cause a bad replace instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        detailModel.artistSongInstructions.consume()
    }

    private fun scopedSongs(): List<Song>? =
        if (detailModel.artistGenreFilter.value == null) null
        else
            detailModel.artistDetail.value
                ?.sections
                ?.filterIsInstance<DetailSection.Songs>()
                ?.firstOrNull()
                ?.items ?: emptyList()

    private fun scopedAlbumCount(): Int? =
        if (detailModel.artistGenreFilter.value == null) null
        else
            detailModel.artistDetail.value
                ?.sections
                ?.filterIsInstance<DetailSection.Albums>()
                ?.sumOf { it.items.size } ?: 0

    override fun onPlayParent(parent: Artist) {
        val scoped = scopedSongs()
        if (scoped != null) playbackModel.play(parent, scoped) else playbackModel.play(parent)
    }

    override fun onShuffleParent(parent: Artist) {
        val scoped = scopedSongs()
        if (scoped != null) playbackModel.shuffle(parent, scoped) else playbackModel.shuffle(parent)
    }

    override fun onRealClick(item: Music) {
        when (item) {
            is Album -> detailModel.showAlbum(item)
            is Song -> {
                val with = detailModel.playInArtistWith
                val scoped = scopedSongs()
                if (scoped != null && with is PlaySong.FromArtist && item in scoped) {
                    val artist = detailModel.currentArtist.value
                    if (artist != null) {
                        playbackModel.playFromArtistSubset(item, with.which ?: artist, scoped)
                    } else {
                        playbackModel.play(item, with)
                    }
                } else {
                    playbackModel.play(item, with)
                }
            }
            else -> error("Unexpected datatype: ${item::class.simpleName}")
        }
    }

    override fun onOpenParentMenu() {
        val currentArtist = detailModel.currentArtist.value ?: return
        listModel.openMenu(R.menu.detail_parent, currentArtist)
    }

    override fun onOpenMenu(item: Music) {
        when (item) {
            is Song -> listModel.openMenu(R.menu.artist_song, item, detailModel.playInArtistWith)
            is Album -> listModel.openMenu(R.menu.artist_album, item)
            else -> error("Unexpected datatype: ${item::class.simpleName}")
        }
    }

    override fun onOpenSortMenu(sortTarget: SectionKind?) {
        findNavController().navigateSafe(ArtistDetailFragmentDirections.sort())
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_clear_genre_filter) {
            detailModel.clearArtistGenreFilter()
            return true
        }
        if (item.itemId == MENU_ID_FOLLOW_RELEASES) {
            val artist = detailModel.currentArtist.value ?: return true
            val name = artist.name.resolve(requireContext())
            val followed =
                newReleaseTracker.toggleFollow(
                    name,
                    org.oxycblt.auxio.webdav.doujin.CreatorKind.CV,
                )
            requireContext()
                .showToast(
                    getString(
                        if (followed) R.string.fmt_release_follow_on
                        else R.string.fmt_release_follow_off,
                        name,
                    )
                )
            if (followed) {
                viewLifecycleOwner.lifecycleScope.launch {
                    newReleaseTracker.checkForNewReleases(notify = false)
                }
            }
            binding?.let { updateFollowReleaseMenu(it, name) }
            return true
        }
        return super.onMenuItemClick(item)
    }

    private fun updateFollowReleaseMenu(binding: FragmentDetailBinding, creatorName: String) {
        val menu = binding.detailNormalToolbar.menu
        val following =
            newReleaseTracker.isFollowing(
                creatorName,
                org.oxycblt.auxio.webdav.doujin.CreatorKind.CV,
            )
        val item =
            menu.findItem(MENU_ID_FOLLOW_RELEASES)
                ?: menu
                    .add(0, MENU_ID_FOLLOW_RELEASES, 0, R.string.lbl_follow_new_releases)
                    .apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM) }
        item.setTitle(
            if (following) R.string.lbl_following_new_releases else R.string.lbl_follow_new_releases
        )
        item.setIcon(
            if (following) R.drawable.ic_notifications_active_24
            else R.drawable.ic_notifications_24
        )
        binding.detailNormalToolbar.refreshMenu()
    }

    private fun updateArtist(artist: Artist?) {
        if (artist == null) {
            L.d("No artist to show, navigating away")
            // 打不开的页面也要把待处理的跳转吃掉：上一页回到 STARTED 时会重新订阅到Show事件，
            // 事件不被消费就会在两页之间反复 push/pop，触摸和返回全部失灵。
            detailModel.toShow.consume()
            findNavController().navigateUp()
            return
        }
        val binding = requireBinding()
        val context = requireContext()
        val name = artist.name.resolve(context)
        binding.detailNormalToolbar.title = name
        updateFollowReleaseMenu(binding, name)
        // 平板双栏模式下资料常驻左栏，进入页面与数据刷新都要重新渲染
        if (isTabletDualPane || binding.detailProfile?.isVisible == true) {
            bindArtistProfile(artist)
        }

        binding.detailCover.bind(artist)
        binding.detailType.text = context.getString(R.string.lbl_artist)
        binding.detailName.text = name

        // Song and album counts map to the info
        val filterUid = detailModel.artistGenreFilter.value
        val albumCount = scopedAlbumCount() ?: artist.explicitAlbums.size
        val songCount = scopedSongs()?.size ?: artist.songs.size
        binding.detailInfo.text =
            context.getString(
                R.string.fmt_two,
                if (albumCount > 0) {
                    context.getPlural(R.plurals.fmt_album_count, albumCount)
                } else {
                    context.getString(R.string.def_album_count)
                },
                if (songCount > 0) {
                    context.getPlural(R.plurals.fmt_song_count, songCount)
                } else {
                    context.getString(R.string.def_song_count)
                },
            )

        binding.detailNormalToolbar.setMenuItemVisible(
            R.id.action_clear_genre_filter,
            filterUid != null,
        )

        if (filterUid != null) {
            val genreName = detailModel.artistGenreName()
            if (genreName != null) {
                binding.detailSubhead.isVisible = true
                binding.detailSubhead.text =
                    context.getString(
                        R.string.fmt_two,
                        context.getString(R.string.lbl_genre),
                        genreName,
                    )
            } else {
                binding.detailSubhead.isVisible = false
            }
            binding.detailPlayButton?.isEnabled = songCount > 0
            binding.detailShuffleButton?.isEnabled = songCount > 0
            setToolbarPlaybackButtonsEnabled(songCount > 0)
        } else if (artist.songs.isNotEmpty()) {
            // Information about the artist's genre(s) map to the sub-head text
            // Hide the subhead if all genres are unknown (no genre tags in music files)
            val hasKnownGenres = artist.genres.any { it.name is Name.Known }
            binding.detailSubhead.isVisible = hasKnownGenres
            if (hasKnownGenres) {
                binding.detailSubhead.text = artist.genres.resolveNames(context)
            }

            // In the case that this header used to he configured to have no songs,
            // we want to reset the visibility of all information that was hidden.
            binding.detailPlayButton?.isEnabled = true
            binding.detailShuffleButton?.isEnabled = true
            setToolbarPlaybackButtonsEnabled(true)
        } else {
            // The artist does not have any songs, so hide functionality that makes no sense.
            // ex. Play and Shuffle, Song Counts, and Genre Information.
            // Artists are always guaranteed to have albums however, so continue to show those.
            L.d("Artist is empty, disabling genres and playback")
            binding.detailSubhead.isVisible = false
            binding.detailPlayButton?.isEnabled = false
            binding.detailShuffleButton?.isEnabled = false
            setToolbarPlaybackButtonsEnabled(false)
        }

        binding.detailPlayButton?.setOnClickListener {
            val scoped = scopedSongs()
            if (scoped != null) playbackModel.play(artist, scoped) else playbackModel.play(artist)
        }
        binding.detailShuffleButton?.setOnClickListener {
            val scoped = scopedSongs()
            if (scoped != null) playbackModel.shuffle(artist, scoped)
            else playbackModel.shuffle(artist)
        }
        binding.detailQueueButton?.setOnClickListener {
            val scoped = scopedSongs()
            if (scoped != null) playbackModel.addToQueue(scoped)
            else playbackModel.addToQueue(artist)
        }
        updatePlayback(
            playbackModel.song.value,
            playbackModel.parent.value,
            playbackModel.isPlaying.value,
        )
    }

    private fun updateList(list: List<Item>) {
        artistListAdapter.update(list, detailModel.artistSongInstructions.consume())
    }

    /** 平板双栏：右栏始终是列表，两标签只切换作品/曲目区段；资料常驻左栏，不参与互斥。 */
    private fun applyArtistTabletTab(index: Int) {
        detailModel.setArtistTab(
            when (index) {
                0 -> setOf(SectionKind.Albums)
                else -> setOf(SectionKind.Songs)
            }
        )
        binding?.detailRecycler?.isVisible = true
    }

    /** 作品与曲目各取一类区段；资料页不铺列表，内容接在标签下方。 */
    private fun applyArtistTab(index: Int) {
        val kinds =
            when (index) {
                TAB_WORKS -> setOf(SectionKind.Albums)
                TAB_INFO -> emptySet()
                else -> setOf(SectionKind.Songs)
            }
        detailModel.setArtistTab(kinds)
        val binding = binding ?: return
        val showInfo = index == TAB_INFO
        binding.detailProfile?.isVisible = showInfo
        binding.detailRecycler.isVisible = !showInfo
        if (showInfo) {
            detailModel.currentArtist.value?.let(::bindArtistProfile)
        }
    }

    /**
     * 资料页只聚合已经落盘的 DLsite 记录：仓库里没有人物页爬虫，所以这里不写任何个人简介， 只列这位艺术家名下作品确实带有的社团、系列与人物表。
     *
     * 版式按「概览 → 年份分布 → 社团标签 → 系列明细 → 登场人物」四级排：社团这种短名字进标签云， 系列逐条摊开成明细（光给一个数字看不出这个系列里有哪几张），人物按所属专辑归组，
     * 免得每行都把整张专辑名重抄一遍。
     */
    private fun bindArtistProfile(artist: Artist) {
        val container =
            binding?.detailProfileContent?.let { DetailProfile(requireContext(), it) } ?: return
        container.reset()
        val context = requireContext()
        val albums =
            detailModel.artistDetail.value
                ?.sections
                ?.filterIsInstance<DetailSection.Albums>()
                ?.flatMap { it.items } ?: emptyList()
        val ownName = artist.name.resolve(context).trim()
        val chronological = albums.sortedByProfileRelease()
        val seriesIndex =
            SeriesResolver.resolveIndex(
                albums = albums,
                referenceAlbums = musicRepository.library?.albums ?: albums,
            )

        val circles = LinkedHashMap<String, CircleStat>()
        val series = LinkedHashMap<String, ArtistSeriesStat>()
        val castInputs = mutableListOf<ArtistCharacterAlbumInput<Album>>()
        val years = LinkedHashMap<String, Int>()
        val inSeriesBlock = mutableSetOf<Music.UID>()
        var durationMs = 0L
        for (album in chronological) {
            durationMs += album.durationMs
            val year = album.profileReleaseDay()?.takeIf { it.length >= 4 }?.take(4)
            if (year != null) {
                years[year] = (years[year] ?: 0) + 1
            }
            // 艺术家本身可能就是一个社团名，不把他自己列进「出演社团」
            var circleStat: CircleStat? = null
            (album as? WebDavAlbum)
                ?.albumArtist
                ?.takeIf { it.uid != artist.uid }
                ?.let { circle ->
                    val name = circle.name.resolve(context).trim()
                    if (name.isNotEmpty()) {
                        val stat = circles.getOrPut(name) { CircleStat(circle.uid) }
                        stat.total++
                        stat.works += album
                        if (year != null) {
                            stat.years[year] = (stat.years[year] ?: 0) + 1
                        }
                        circleStat = stat
                    }
                }
            val resolvedSeries = seriesIndex.seriesOf(album)
            if (resolvedSeries != null) {
                val topStat =
                    series.getOrPut(resolvedSeries.key) {
                        ArtistSeriesStat(
                            resolvedSeries.name,
                            resolvedSeries.latestJapaneseReleaseDate,
                        )
                    }
                topStat.works += album
                // 系列挂在它所属的社团组里聚色展示；记下 uid，顶层只兜底没社团归属的那部分
                circleStat?.let { stat ->
                    val circleSeries =
                        stat.seriesWorks.getOrPut(resolvedSeries.key) {
                            ArtistSeriesStat(
                                resolvedSeries.name,
                                resolvedSeries.latestJapaneseReleaseDate,
                            )
                        }
                    circleSeries.works += album
                    inSeriesBlock += album.uid
                }
            }
            val meta = DoujinAggregator.metaOf(album) ?: continue
            // 一张专辑的 CV 栏可能写了多人，人物表也是整张专辑的，不能算这位艺术家独占
            val splitCvs =
                meta.cv
                    .flatMap { CV_NAME_SPLIT.split(it) }
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
            val distinctCvs = mutableListOf<String>()
            for (cv in splitCvs) {
                if (distinctCvs.none { cvNamesLooselyMatch(it, cv) }) {
                    distinctCvs += cv
                }
            }
            val appears =
                ownName.isNotBlank() && distinctCvs.any { cvNamesLooselyMatch(it, ownName) }
            if (appears) {
                val cast = meta.albumCharacterProfiles
                if (cast.isNotEmpty()) {
                    castInputs +=
                        ArtistCharacterAlbumInput(
                            album = album,
                            title = album.name.resolve(context),
                            detailLine = album.profileDetailLine(),
                            shortLine = album.profileShortLine(),
                            releaseDay = album.profileReleaseDay(),
                            seriesName = resolvedSeries?.name,
                            cast = cast,
                            descriptionsByKey =
                                DetailProfileAggregator.buildCharacterDescriptionIndex(
                                    meta.characters
                                ),
                            isCoStarWork = distinctCvs.size > 1,
                        )
                }
            }
        }

        val characterPartition =
            DetailProfileAggregator.aggregateArtistCharactersPartitioned(castInputs) { list ->
                seriesIndex.deduplicateCanonicalWorks(list).size
            }
        if (circles.isEmpty() && series.isEmpty() && characterPartition.isEmpty) {
            container.showEmpty(R.string.lbl_artist_profile_empty)
            return
        }

        val confirmedCharacterCount = characterPartition.confirmed.size
        val breakdown =
            listOfNotNull(
                context.getPlural(R.plurals.fmt_circle_count, circles.size).takeIf {
                    circles.isNotEmpty()
                },
                context.getPlural(R.plurals.fmt_series_count, series.size).takeIf {
                    series.isNotEmpty()
                },
                context
                    .getPlural(R.plurals.fmt_character_count, confirmedCharacterCount)
                    .takeIf { confirmedCharacterCount > 0 },
            )
        container.addSummary(
            context.getString(
                R.string.fmt_three,
                context.getPlural(R.plurals.fmt_album_count, albums.size),
                context.getPlural(R.plurals.fmt_song_count, albums.sumOf { it.songs.size }),
                formatArtistDuration(durationMs),
            ),
            listOfNotNull(
                    years.yearSpan(context),
                    breakdown.joinToString(" · ").takeIf { it.isNotEmpty() },
                )
                .joinToString(" · "),
        )

        if (years.size >= 2) {
            // 计数写的是有日期的那些张：柱状图本来就画不出没日期的作品
            container.addHeading(
                getString(R.string.lbl_profile_years),
                years.values.sum().toString(),
            )
            container.addHistogram(years.toList())
        }

        fun workEntry(album: Album) =
            DetailProfile.GroupEntry(album.name.resolve(context), album.profileDetailLine()) {
                detailModel.showAlbum(album)
            }
        fun sortSeriesAlbums(items: List<Album>): List<Album> =
            items.sortedWith(
                compareBy<Album> {
                        val title =
                            DoujinAggregator.metaOf(it)?.title?.ifBlank { null }
                                ?: it.name.resolve(context)
                        val jpDate = seriesIndex.japaneseReleaseDateOf(it).orEmpty()
                        SeriesResolver.seriesOrderKey(title, jpDate)
                    }
                    .thenBy { seriesIndex.japaneseReleaseDateOf(it).orEmpty().ifBlank { "9999" } }
            )

        if (circles.isNotEmpty()) {
            // 全资料页统一按规范独立作品去重口径统计合作社团次数与占比
            val totalCanonicalWorks =
                seriesIndex.deduplicateCanonicalWorks(albums).size.coerceAtLeast(1)
            val circleInputs =
                circles.map { (name, stat) ->
                    val canonicalCount =
                        seriesIndex.deduplicateCanonicalWorks(stat.works).size.coerceAtLeast(1)
                    ArtistCircleInput(
                        name = name,
                        canonicalWorkCount = canonicalCount,
                        years = stat.years.keys.toList(),
                        payload = stat,
                    )
                }
            val circleBreakdown =
                DetailProfileAggregator.aggregateArtistCircleStats(circleInputs, totalCanonicalWorks)
            if (!circleBreakdown.isEmpty) {
                container.addHeading(
                    getString(
                        if (circleBreakdown.frequent.isNotEmpty()) R.string.lbl_profile_circles_frequent
                        else R.string.lbl_artist_profile_groups
                    ),
                    circleBreakdown.totalUniqueCircles.toString(),
                )
                if (circleBreakdown.frequent.isNotEmpty()) {
                    val frequentCards =
                        circleBreakdown.frequent.map { cStat ->
                            val stat = cStat.payload
                            val blocks =
                                stat.seriesWorks.values
                                    .sortedWith(
                                        compareByDescending<ArtistSeriesStat> { it.works.size }
                                            .thenByDescending { it.latestJapaneseDate }
                                            .thenBy { it.name }
                                    )
                                    .map { sStat ->
                                        val orderedWorks = sortSeriesAlbums(sStat.works)
                                        val playable =
                                            seriesIndex.deduplicateCanonicalWorks(orderedWorks)
                                        DetailProfile.SeriesBlock(
                                            sStat.name,
                                            orderedWorks.map(::workEntry),
                                            onPlay =
                                                if (playable.size >= 2) {
                                                    {
                                                        val songs = playable.flatMap { it.songs }
                                                        if (songs.isNotEmpty()) {
                                                            playbackModel.play(songs)
                                                        }
                                                    }
                                                } else null,
                                        )
                                    }
                            val standaloneEntries =
                                stat.works.filter { it.uid !in inSeriesBlock }.map(::workEntry)
                            ArtistCircleStat(
                                name = cStat.name,
                                canonicalWorkCount = cStat.canonicalWorkCount,
                                sharePercent = cStat.sharePercent,
                                firstYear = cStat.firstYear,
                                lastYear = cStat.lastYear,
                                payload =
                                    DetailProfile.CircleExpandPayload(
                                        openCircleLabel = getString(R.string.lbl_profile_open_circle),
                                        onOpenCircle = {
                                            findNavController()
                                                .navigateDetailDeduplicated(
                                                    ArtistDetailFragmentDirections.showAlbumArtist(
                                                        stat.uid
                                                    ),
                                                    R.id.album_artist_detail_fragment,
                                                    "albumArtistUid",
                                                    stat.uid,
                                                )
                                        },
                                        seriesBlocks = blocks,
                                        standaloneEntries = standaloneEntries,
                                    ),
                            )
                        }
                    container.addFrequentCirclesCard(frequentCards)
                    if (circleBreakdown.singleWork.isNotEmpty()) {
                        container.addSubheading(getString(R.string.lbl_profile_circles_single))
                        container.addCollapsibleTags(
                            circleBreakdown.singleWork.map { stat ->
                                DetailProfile.Tag(stat.name) {
                                    findNavController()
                                        .navigateDetailDeduplicated(
                                            ArtistDetailFragmentDirections.showAlbumArtist(
                                                stat.payload.uid
                                            ),
                                            R.id.album_artist_detail_fragment,
                                            "albumArtistUid",
                                            stat.payload.uid,
                                        )
                                }
                            }
                        )
                    }
                } else {
                    container.addCollapsibleTags(
                        circleBreakdown.singleWork.map { stat ->
                            DetailProfile.Tag(stat.name) {
                                findNavController()
                                    .navigateDetailDeduplicated(
                                        ArtistDetailFragmentDirections.showAlbumArtist(
                                            stat.payload.uid
                                        ),
                                        R.id.album_artist_detail_fragment,
                                        "albumArtistUid",
                                        stat.payload.uid,
                                    )
                            }
                        }
                    )
                }
            }
        }

        // 无社团归属的独立系列兜底，同样用折叠语义卡片呈现
        val standaloneSeries =
            series.values
                .mapNotNull { sStat ->
                    val uncovered = sStat.works.filter { it.uid !in inSeriesBlock }
                    if (uncovered.isEmpty()) return@mapNotNull null
                    val ordered = sortSeriesAlbums(uncovered)
                    val playable = seriesIndex.deduplicateCanonicalWorks(ordered)
                    val seriesYears =
                        ordered
                            .mapNotNull {
                                it.profileReleaseDay()?.takeIf { day -> day.length >= 4 }?.take(4)
                            }
                            .groupingBy { it }
                            .eachCount()
                            .toSortedMap()
                    DetailProfile.SeriesCardItem(
                        name = sStat.name,
                        canonicalWorkCount = playable.size.coerceAtLeast(1),
                        yearSpan = seriesYears.yearSpan(context),
                        entries = ordered.map(::workEntry),
                        onPlay =
                            if (playable.size >= 2) {
                                {
                                    val songs = playable.flatMap { it.songs }
                                    if (songs.isNotEmpty()) {
                                        playbackModel.play(songs)
                                    }
                                }
                            } else null,
                    )
                }
                .sortedByDescending { it.canonicalWorkCount }
        if (standaloneSeries.isNotEmpty()) {
            container.addHeading(
                getString(R.string.lbl_profile_standalone_series),
                standaloneSeries.size.toString(),
            )
            container.addSeriesCard(standaloneSeries)
        }

        if (!characterPartition.isEmpty) {
            val canonicalCastUids =
                seriesIndex
                    .deduplicateCanonicalWorks(castInputs.map { it.album })
                    .map { it.uid }
                    .toSet()
            val workGroups =
                castInputs
                    .filter { it.album.uid in canonicalCastUids }
                    .asReversed()
                    .map { inp ->
                        DetailProfile.WorkCharacterGroup(
                            album = inp.album,
                            title = inp.title,
                            shortLine = inp.shortLine,
                            characters = inp.cast,
                            isCoStarWork = inp.isCoStarWork,
                        )
                    }
            container.addCharacterDirectory(
                title = getString(R.string.lbl_artist_profile_characters),
                confirmed = characterPartition.confirmed,
                coStarOnly = characterPartition.coStarOnly,
                workGroups = workGroups,
                onOpenAlbum = { detailModel.showAlbum(it) },
                initialByCharacter = characterViewByCharacter,
                onModeChanged = { characterViewByCharacter = it },
            )
        }
    }

    private fun handleShow(show: Show?) {
        val binding = requireBinding()
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController()
                    .navigateSafe(ArtistDetailFragmentDirections.showSong(show.song.uid))
            }

            // Songs should be shown in their album, not in their artist.
            is Show.SongAlbumDetails -> {
                L.d("Navigating to the album of ${show.song}")
                findNavController()
                    .navigateDetailDeduplicated(
                        ArtistDetailFragmentDirections.showAlbum(show.song.album.uid),
                        R.id.album_detail_fragment,
                        "albumUid",
                        show.song.album.uid,
                    )
            }

            // Launch a new detail view for an album, even if it is part of
            // this artist.
            is Show.AlbumDetails -> {
                L.d("Navigating to ${show.album}")
                findNavController()
                    .navigateDetailDeduplicated(
                        ArtistDetailFragmentDirections.showAlbum(show.album.uid),
                        R.id.album_detail_fragment,
                        "albumUid",
                        show.album.uid,
                    )
            }

            // If the artist that should be navigated to is this artist, then
            // scroll back to the top. Otherwise launch a new detail view.
            is Show.ArtistDetails -> {
                if (show.artist == detailModel.currentArtist.value) {
                    L.d("Navigating to the top of this artist")
                    binding.detailRecycler.scrollToPosition(0)
                    detailModel.toShow.consume()
                } else {
                    L.d("Navigating to ${show.artist}")
                    @Suppress("DEPRECATION")
                    findNavController()
                        .navigateDetailDeduplicated(
                            ArtistDetailFragmentDirections.showArtist(show.artist.uid),
                            R.id.artist_detail_fragment,
                            "artistUid",
                            show.artist.uid,
                            extraArgsMatch = { args ->
                                args?.getParcelable<Music.UID>("genreUid") == null
                            },
                        )
                }
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(ArtistDetailFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(ArtistDetailFragmentDirections.showArtistChoices(show.album.uid))
            }
            is Show.GenreDetails,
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
                is Menu.ForSong -> ArtistDetailFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> ArtistDetailFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForArtist -> ArtistDetailFragmentDirections.openArtistMenu(menu.parcel)
                is Menu.ForSelection ->
                    ArtistDetailFragmentDirections.openSelectionMenu(menu.parcel)
                is Menu.ForGenre,
                is Menu.ForPlaylist -> error("Unexpected menu $menu")
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        artistListAdapter.setSelected(selected.toSet())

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
                    ArtistDetailFragmentDirections.addToPlaylist(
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
        val currentArtist = detailModel.currentArtist.value ?: return
        val playingItem =
            when (parent) {
                // Always highlight a playing album if it's from this artist, and if the currently
                // playing song is contained within.
                is Album -> parent.takeIf { song?.album == it }
                // If the parent is the artist itself, use the currently playing song.
                currentArtist -> song
                // Nothing is playing from this artist.
                else -> null
            }
        artistListAdapter.setPlaying(playingItem, isPlaying)
    }

    private data class ArtistSeriesStat(
        val name: String,
        val latestJapaneseDate: String,
        val works: MutableList<Album> = mutableListOf(),
    )

    /** 一个出演社团的累计：总行数与逐年部数，热力图和标签云共用同一份。 */
    private data class CircleStat(
        val uid: Music.UID,
        var total: Int = 0,
        val years: MutableMap<String, Int> = mutableMapOf(),
        val works: MutableList<Album> = mutableListOf(),
        val seriesWorks: LinkedHashMap<String, ArtistSeriesStat> = LinkedHashMap(),
    )

    private companion object {
        const val MENU_ID_FOLLOW_RELEASES = 0x7F0A9021
        const val KEY_TAB = "artist.tab"
        const val KEY_CHAR_VIEW_BY_CHARACTER = "artist.char_view_by_character"
        const val TAB_WORKS = 0
        const val TAB_INFO = 1
        const val TAB_SONGS = 2
        val TAB_TITLES =
            intArrayOf(
                R.string.lbl_tab_works,
                R.string.lbl_album_tab_info,
                R.string.lbl_album_tab_songs,
            )
        // 平板双栏只保留「作品 / 曲目」，资料已在左栏常驻
        val TABLET_TAB_TITLES = intArrayOf(R.string.lbl_tab_works, R.string.lbl_album_tab_songs)
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaybackDecision.PlayFromArtist ->
                    error("Unexpected playback decision $decision")
                is PlaybackDecision.PlayFromGenre -> {
                    L.d("Launching play from artist dialog for $decision")
                    ArtistDetailFragmentDirections.playFromGenre(decision.song.uid)
                }
            }
        findNavController().navigateSafe(directions)
    }
}

/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * AlbumArtistDetailFragment.kt is part of Auxio.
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
import android.view.LayoutInflater
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentAlbumArtistDetailBinding
import org.oxycblt.auxio.home.discover.DiscoverAlbumCardAdapter
import org.oxycblt.auxio.home.discover.DiscoverAlbumCardAdapter.SecondaryLine
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.formatArtistDuration
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.doujin.CV_NAME_SPLIT
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.cvNamesMatch
import org.oxycblt.musikr.Album

@AndroidEntryPoint
class AlbumArtistDetailFragment : ViewBindingFragment<FragmentAlbumArtistDetailBinding>() {
    private val args: AlbumArtistDetailFragmentArgs by navArgs()

    @Inject lateinit var musicRepository: MusicRepository

    @Inject lateinit var reviewStore: ReviewStore
    @Inject lateinit var newReleaseTracker: org.oxycblt.auxio.webdav.doujin.NewReleaseTracker
    private val playbackModel: PlaybackViewModel by activityViewModels()

    private lateinit var albumAdapter: DiscoverAlbumCardAdapter
    private var tabBar: DetailTabBar? = null
    private var offsetListener: AppBarLayout.OnOffsetChangedListener? = null
    private var albums: List<Album> = emptyList()
    private var selectedCv: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentAlbumArtistDetailBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentAlbumArtistDetailBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        // 平板双栏布局没有 AppBarLayout，页头/标签/资料全部同屏；手机竖横屏才有折叠 AppBar。
        val isDualPane = binding.appbar == null

        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }

        // 工具栏锚定在 AppBar 上（不在折叠区内部），不会自动避让状态栏，
        // 需手动补上状态栏高度的上 padding，否则返回键/「更多」键与状态栏图标同行。
        binding.toolbar.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(top = insets.systemBarInsetsCompat.top)
            insets
        }
        ViewCompat.requestApplyInsets(binding.toolbar)

        val artist = musicRepository.library?.findAlbumArtist(args.albumArtistUid)
        if (artist == null) {
            findNavController().navigateUp()
            return
        }

        val context = requireContext()
        val nameText = artist.name.resolve(context)
        binding.toolbar.title = nameText
        binding.toolbar.titleContainer.alpha = if (isDualPane) 1f else 0f
        binding.circleName.text = nameText
        val spacingSmall = context.getDimenPixels(R.dimen.spacing_small).toFloat()
        val listener =
            AppBarLayout.OnOffsetChangedListener { appBarLayout, verticalOffset ->
                val range = appBarLayout.totalScrollRange
                if (range <= 0) return@OnOffsetChangedListener
                val ratio = (abs(verticalOffset.toFloat()) / range.toFloat()).coerceIn(0f, 1f)
                val outRatio = min(ratio * 2f, 1f)
                binding.circleHeader?.let { header ->
                    header.scaleX = 1f - 0.12f * outRatio
                    header.scaleY = 1f - 0.12f * outRatio
                    header.alpha = 1f - outRatio
                }
                val inRatio = ((ratio - 0.72f) / 0.28f).coerceIn(0f, 1f)
                binding.toolbar.titleContainer.apply {
                    alpha = inRatio
                    translationY = spacingSmall * (1f - inRatio)
                }
            }
        offsetListener = listener
        binding.appbar?.addOnOffsetChangedListener(listener)
        binding.circleCover.bind(artist, group = true)
        albums = artist.explicitAlbums.toList()
        binding.circleAlbumCount.text = context.getPlural(R.plurals.fmt_album_count, albums.size)
        val hasSongs = artist.songs.isNotEmpty() || albums.any { it.songs.isNotEmpty() }
        binding.circlePlayButton.isEnabled = hasSongs
        binding.circleShuffleButton.isEnabled = hasSongs
        binding.circlePlayButton.setOnClickListener {
            val cv = selectedCv
            if (cv == null) {
                playbackModel.play(artist)
            } else {
                val songs =
                    albums
                        .filter { album -> cvNamesOf(album).any { cvNamesMatch(it, cv) } }
                        .flatMap { it.songs }
                if (songs.isNotEmpty()) playbackModel.play(artist, songs)
            }
        }
        binding.circleShuffleButton.setOnClickListener {
            val cv = selectedCv
            if (cv == null) {
                playbackModel.shuffle(artist)
            } else {
                val songs =
                    albums
                        .filter { album -> cvNamesOf(album).any { cvNamesMatch(it, cv) } }
                        .flatMap { it.songs }
                if (songs.isNotEmpty()) playbackModel.shuffle(artist, songs)
            }
        }
        // 第三个操作键与艺术家/流派页对齐：把本社团（或当前 CV 筛选后的曲目）追加到队尾
        binding.circleQueueButton.isEnabled = hasSongs
        binding.circleQueueButton.setOnClickListener {
            val cv = selectedCv
            if (cv == null) {
                playbackModel.addToQueue(artist)
            } else {
                val songs =
                    albums
                        .filter { album -> cvNamesOf(album).any { cvNamesMatch(it, cv) } }
                        .flatMap { it.songs }
                if (songs.isNotEmpty()) playbackModel.addToQueue(songs)
            }
        }
        // 工具栏右上角「更多」：社团页不设排序/编辑入口，只做页头三键的等价操作 + 新作追踪开关
        updateCircleFollowMenu(binding, artist.name.resolve(requireContext()))
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_ID_CIRCLE_FOLLOW -> {
                    val circleName = artist.name.resolve(requireContext())
                    val followed =
                        newReleaseTracker.toggleFollow(
                            circleName,
                            org.oxycblt.auxio.webdav.doujin.CreatorKind.CIRCLE,
                        )
                    requireContext()
                        .showToast(
                            getString(
                                if (followed) R.string.fmt_release_follow_on
                                else R.string.fmt_release_follow_off,
                                circleName,
                            )
                        )
                    if (followed) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            newReleaseTracker.checkForNewReleases(notify = false)
                        }
                    }
                    updateCircleFollowMenu(binding, circleName)
                    true
                }
                R.id.action_play -> {
                    binding.circlePlayButton.performClick()
                    true
                }
                R.id.action_shuffle -> {
                    binding.circleShuffleButton.performClick()
                    true
                }
                R.id.action_queue_add -> {
                    binding.circleQueueButton.performClick()
                    true
                }
                else -> false
            }
        }

        albumAdapter =
            DiscoverAlbumCardAdapter(reviewStore, SecondaryLine.CV) { album ->
                findNavController()
                    .navigateSafe(AlbumArtistDetailFragmentDirections.showAlbum(album.uid))
            }

        val effectiveWidthDp =
            if (isDualPane) {
                (resources.configuration.screenWidthDp * 0.68f).toInt()
            } else {
                resources.configuration.screenWidthDp
            }
        val spanCount =
            when {
                effectiveWidthDp >= 840 -> 5
                effectiveWidthDp >= 560 -> 4
                else -> 3
            }
        binding.circleAlbumsRecycler.apply {
            layoutManager = GridLayoutManager(context, spanCount)
            adapter = albumAdapter
        }

        if (isDualPane) {
            // 平板双栏：资料常驻左栏，Tab 栏与「列表/资料互斥」都不再需要。
            // 右栏始终是专辑网格，CV 标签就地筛选只会重排这份网格。
            binding.circleTabs.isVisible = false
            binding.circleAlbumsRecycler.isVisible = true
            tabBar = null
            bindCircleProfile()
        } else {
            val bar =
                DetailTabBar(
                    binding.circleTabs,
                    binding.circleAlbumsRecycler,
                    binding.circleProfile,
                    TAB_TITLES,
                    ::applyCircleTab,
                )
            tabBar = bar
            bar.install(savedInstanceState?.getInt(KEY_TAB, TAB_ALBUMS) ?: TAB_ALBUMS)
        }

        binding.circleCvFilterClear.setOnClickListener { applyCvFilter(null) }
        // 筛选记在页面里，恢复时先按 CV 收窄再决定标签落在哪一页
        applyCvFilter(savedInstanceState?.getString(KEY_CV))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        tabBar?.let { outState.putInt(KEY_TAB, it.currentTab) }
        outState.putString(KEY_CV, selectedCv)
    }

    override fun onDestroyBinding(binding: FragmentAlbumArtistDetailBinding) {
        offsetListener?.let { binding.appbar?.removeOnOffsetChangedListener(it) }
        offsetListener = null
        tabBar?.uninstall()
        super.onDestroyBinding(binding)
        binding.circleAlbumsRecycler.adapter = null
    }

    /** 专辑网格与资料互斥：资料页不铺卡片，系列明细与 CV 名册接在标签下方。 */
    private fun applyCircleTab(index: Int) {
        val binding = binding ?: return
        val showInfo = index == TAB_INFO
        binding.circleProfile.isVisible = showInfo
        binding.circleAlbumsRecycler.isVisible = !showInfo
        if (showInfo) {
            bindCircleProfile()
        }
    }

    /**
     * 资料页只列已经落盘的抓取结果：系列逐条摊开成明细，光给一个数字看不出这个系列里有哪几张； CV 名册点下去是在本页就地筛选，不跳到那位艺术家的页面。
     *
     * 版式和艺术家页的资料标签同一套：概览 → 年份分布 → 系列明细 → CV 标签云。
     */
    private fun bindCircleProfile() {
        val container =
            binding?.circleProfileContent?.let { DetailProfile(requireContext(), it) } ?: return
        container.reset()
        val context = requireContext()
        val seriesIndex =
            SeriesResolver.resolveIndex(
                albums = albums,
                referenceAlbums = musicRepository.library?.albums ?: albums,
            )
        val series = seriesIndex.groups
        val sortedAlbums = albums.sortedByProfileRelease()
        val years = LinkedHashMap<String, Int>()
        var durationMs = 0L
        for (album in sortedAlbums) {
            durationMs += album.durationMs
            album
                .profileReleaseDay()
                ?.takeIf { it.length >= 4 }
                ?.let { day ->
                    val year = day.take(4)
                    years[year] = (years[year] ?: 0) + 1
                }
        }
        // 社团用 CV 统计按规范独立作品去重，避免同一作品的多语言/重制版把合作次数虚高
        val canonicalAlbums = seriesIndex.deduplicateCanonicalWorks(sortedAlbums)
        val cvInputs =
            canonicalAlbums.mapNotNull { album ->
                metaOf(album) ?: return@mapNotNull null
                val cvs = cvNamesOf(album)
                if (cvs.isEmpty()) return@mapNotNull null
                CircleCvWorkInput(
                    cvNames = cvs,
                    releaseYear = album.profileReleaseDay()?.takeIf { it.length >= 4 }?.take(4),
                )
            }
        val cvBreakdown = DetailProfileAggregator.aggregateCircleCvStats(cvInputs)
        if (series.isEmpty() && cvBreakdown.isEmpty) {
            container.showEmpty(R.string.lbl_artist_profile_empty)
            return
        }

        container.addSummary(
            context.getString(
                R.string.fmt_three,
                context.getPlural(R.plurals.fmt_album_count, albums.size),
                context.getPlural(R.plurals.fmt_song_count, albums.sumOf { it.songs.size }),
                formatArtistDuration(durationMs),
            ),
            listOfNotNull(
                    years.yearSpan(context),
                    context.getPlural(R.plurals.fmt_series_count, series.size).takeIf {
                        series.isNotEmpty()
                    },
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

        if (series.isNotEmpty()) {
            container.addHeading(getString(R.string.lbl_circle_series), series.size.toString())
            for (group in series) {
                val playable = seriesIndex.deduplicateCanonicalWorks(group.albums)
                container.addGroupHeading(
                    group.name,
                    context.getPlural(R.plurals.fmt_album_count, group.albums.size),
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
                for (album in group.albums) {
                    container.addEntry(
                        album.name.resolve(context),
                        album.profileDetailLine(),
                        indent = true,
                    ) {
                        findNavController()
                            .navigateSafe(AlbumArtistDetailFragmentDirections.showAlbum(album.uid))
                    }
                }
            }
        }

        if (!cvBreakdown.isEmpty) {
            val selectCvInPlace: (String) -> Unit = { cv ->
                applyCvFilter(cv)
                tabBar?.select(TAB_ALBUMS)
            }
            container.addHeading(
                getString(
                    if (cvBreakdown.featured.isNotEmpty()) R.string.lbl_profile_cv_frequent
                    else R.string.lbl_circle_cv_roster
                ),
                cvBreakdown.totalUniqueCvs.toString(),
            )
            if (cvBreakdown.featured.isNotEmpty()) {
                container.addCvStatsCard(cvBreakdown.featured, selectCvInPlace)
                if (cvBreakdown.remaining.isNotEmpty()) {
                    val allSingle = cvBreakdown.remaining.all { it.workCount == 1 }
                    container.addSubheading(
                        getString(
                            if (allSingle) R.string.lbl_profile_cv_others_single
                            else R.string.lbl_profile_cv_others
                        )
                    )
                    container.addCollapsibleTags(
                        cvBreakdown.remaining.map { stat ->
                            DetailProfile.Tag(
                                label = stat.name,
                                count = stat.workCount.takeIf { it > 1 }?.toString(),
                            ) {
                                selectCvInPlace(stat.name)
                            }
                        }
                    )
                }
            } else {
                container.addCollapsibleTags(
                    cvBreakdown.remaining.map { stat ->
                        DetailProfile.Tag(label = stat.name) { selectCvInPlace(stat.name) }
                    }
                )
            }
        }
    }

    /** 换网格数据不改标签状态，所以筛选和清除都汇到这一条路径上。 */
    private fun applyCvFilter(cv: String?) {
        val binding = binding ?: return
        selectedCv = cv
        binding.circleCvFilter.isVisible = cv != null
        binding.circleCvFilterText.text = cv?.let { getString(R.string.fmt_circle_cv_filter, it) }
        albumAdapter.submitList(
            if (cv == null) albums
            else albums.filter { album -> cvNamesOf(album).any { cvNamesMatch(it, cv) } }
        )
    }

    private fun metaOf(album: Album): DoujinMeta? = DoujinAggregator.metaOf(album)

    /** 一张专辑的 CV 栏可能把多人写进同一个字符串，分隔符各家社团并不统一。 */
    private fun cvNamesOf(album: Album) =
        metaOf(album)
            ?.cv
            .orEmpty()
            .flatMap { CV_NAME_SPLIT.split(it) }
            .map { it.trim() }
            .filter { it.isNotBlank() }

    private fun updateCircleFollowMenu(
        binding: org.oxycblt.auxio.databinding.FragmentAlbumArtistDetailBinding,
        circleName: String,
    ) {
        val menu = binding.toolbar.menu
        val following =
            newReleaseTracker.isFollowing(
                circleName,
                org.oxycblt.auxio.webdav.doujin.CreatorKind.CIRCLE,
            )
        val item =
            menu.findItem(MENU_ID_CIRCLE_FOLLOW)
                ?: menu
                    .add(0, MENU_ID_CIRCLE_FOLLOW, 0, R.string.lbl_follow_new_releases)
                    .apply { setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM) }
        item.setTitle(
            if (following) R.string.lbl_following_new_releases else R.string.lbl_follow_new_releases
        )
        item.setIcon(
            if (following) R.drawable.ic_notifications_active_24
            else R.drawable.ic_notifications_24
        )
        binding.toolbar.refreshMenu()
    }

    private companion object {
        const val MENU_ID_CIRCLE_FOLLOW = 0x7F0A9022
        const val KEY_TAB = "circle.tab"
        const val KEY_CV = "circle.cv"
        const val TAB_ALBUMS = 0
        const val TAB_INFO = 1
        val TAB_TITLES = intArrayOf(R.string.lbl_albums, R.string.lbl_album_tab_info)
    }
}

/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AlbumDetailFragment.kt is part of Auxio.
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

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.format.Formatter
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDetailBinding
import org.oxycblt.auxio.databinding.ItemDetailAlbumCardBinding
import org.oxycblt.auxio.databinding.ItemExtraGroupBinding
import org.oxycblt.auxio.databinding.ViewAlbumDetailContentBinding
import org.oxycblt.auxio.detail.extra.AlbumExtraMediaResolver
import org.oxycblt.auxio.detail.extra.ExtraMediaBottomSheet
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.detail.extra.ImageViewerDialogFragment
import org.oxycblt.auxio.detail.extra.bindExtraTypeIcon
import org.oxycblt.auxio.detail.extra.extraDominantType
import org.oxycblt.auxio.detail.extra.extraMediaCategories
import org.oxycblt.auxio.detail.extra.labelRes
import org.oxycblt.auxio.detail.list.AlbumDetailListAdapter
import org.oxycblt.auxio.detail.list.AlbumFolderEntry
import org.oxycblt.auxio.detail.list.AlbumFolderPathHeader
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.list.sort.SortBasis
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.PlaybackDecision
import org.oxycblt.auxio.playback.WorkProgressStore
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.review.ReviewCard
import org.oxycblt.auxio.review.ReviewKeys
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.ui.attachPressScale
import org.oxycblt.auxio.ui.performCausalHaptic
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateDetailDeduplicated
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.webdav.AlbumDownloadState
import org.oxycblt.auxio.webdav.RjCodeExtractor
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.WebDavCover
import org.oxycblt.auxio.webdav.WebDavCoverSetter
import org.oxycblt.auxio.webdav.WebDavDownload
import org.oxycblt.auxio.webdav.doujin.CV_NAME_SPLIT
import org.oxycblt.auxio.webdav.doujin.CircleSummary
import org.oxycblt.auxio.webdav.doujin.DoujinAggregator
import org.oxycblt.auxio.webdav.doujin.DoujinCard
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinFetchDialog
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.auxio.webdav.doujin.DoujinPaidDialog
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.DoujinSeriesDialog
import org.oxycblt.auxio.webdav.doujin.DoujinSeriesWork
import org.oxycblt.auxio.webdav.doujin.DoujinTextDialogFragment
import org.oxycblt.auxio.webdav.doujin.NewReleaseTracker
import org.oxycblt.auxio.webdav.doujin.SeriesConfidence
import org.oxycblt.auxio.webdav.doujin.SeriesOrder
import org.oxycblt.auxio.webdav.doujin.SeriesResolver
import org.oxycblt.auxio.webdav.doujin.SeriesRosterCache
import org.oxycblt.auxio.webdav.doujin.normalizeCircleKey
import org.oxycblt.auxio.webdav.doujin.personIdentityKey
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import org.oxycblt.auxio.webdav.zip.ZipPasswordStore
import org.oxycblt.auxio.webdav.zip.ZipUrl
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ListFragment] that shows information about an [Album].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AlbumDetailFragment : DetailFragment<Album, Song>(), AlbumDetailListAdapter.FolderListener {
    @Inject lateinit var webDavSettings: WebDavSettings
    @Inject lateinit var reviewStore: ReviewStore
    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var doujinMetaLoader: DoujinMetaLoader
    @Inject lateinit var webDavDownload: WebDavDownload
    @Inject lateinit var workProgress: WorkProgressStore
    @Inject lateinit var coverSetter: WebDavCoverSetter
    @Inject lateinit var seriesRosterCache: SeriesRosterCache
    @Inject lateinit var newReleaseTracker: NewReleaseTracker
    @Inject lateinit var remoteZipReader: RemoteZipReader
    @Inject lateinit var zipPasswordStore: ZipPasswordStore

    // Information about what album to display is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel an album.
    private val args: AlbumDetailFragmentArgs by navArgs()
    private val albumListAdapter = AlbumDetailListAdapter(this, this)

    // 压缩包专辑文件夹层级视图状态
    private var rawAlbumItems: List<Item> = emptyList()
    private var folderAlbumUid: Music.UID? = null
    private var folderModeAvailable: Boolean = false
    private var folderModeEnabled: Boolean = false
    private var currentFolderPath: List<String> = emptyList()
    private var currentFolderSongs: List<Song> = emptyList()
    private var currentZipArchiveUrl: String? = null
    private var zipEncryptedLocked: Boolean = false
    /** 点进嵌套压缩包（DEFLATE/加密内层 ZIP）时按需展开出的虚拟音轨缓存。 */
    private val expandedNestedZipSongs = LinkedHashMap<String, List<Song>>()
    private var zipDurationProbeJob: kotlinx.coroutines.Job? = null
    private var relatedWorksJob: kotlinx.coroutines.Job? = null
    private val zipMetadataParser by lazy { org.oxycblt.auxio.webdav.WebDavMetadataParser() }
    private var folderBackEnabled: Boolean = false
    private fun findMainBackHost(): org.oxycblt.auxio.ChildBackHost? =
        generateSequence(parentFragment) { it.parentFragment }
            .filterIsInstance<org.oxycblt.auxio.ChildBackHost>()
            .firstOrNull()

    private fun updateFolderBackEnabled(enabled: Boolean) {
        folderBackEnabled = enabled
        findMainBackHost()?.invalidateChildBack()
    }

    private var currentExtraMedia: List<ExtraMediaItem>? = null
    private var isDetectingExtras: Boolean = false
    /** 已经对本专辑做过一次深度特典探测，避免每次重绑都打一轮 PROPFIND */
    private var probedExtraAlbumUid: Music.UID? = null
    /** 避免同一 Fragment 实例对同一系列重复触发后台静默检查 */
    private var autoRefreshedSeriesId: String? = null
    /** 当前 albumRelatedWorks 已渲染对应的专辑与货架句柄，用于同专辑刷新时原地 DiffUtil 更新，防止先塌陷跳动并重加载未入库图片 */
    private var relatedWorksRenderedAlbumUid: Music.UID? = null
    private var officialShelfHandle: OfficialShelfHandle? = null
    private var secondaryShelvesSignature: String? = null
    private var albumContent: ViewAlbumDetailContentBinding? = null
    // 常驻标签条只在竖屏布局里，共享的 FragmentDetailBinding 不带这些 id
    private var stickyTabs: LinearLayout? = null
    private var stickyTabStrip: TabLayout? = null
    private var toolbarDivider: View? = null
    private var toolbarDividerVisible = false
    private var concatAdapter: ConcatAdapter? = null
    private var albumTab = TAB_SONGS
    // 简介区的中/日切换态；换专辑时重置，旋转时随 KEY_INTRO_LANG 存活
    private var introInJapanese = false
    private var introLangAlbumUid: Music.UID? = null
    private var suppressTabCallback = false
    private var toolbarTitleVisible = false
    private var currentDownloadState: AlbumDownloadState? = null
    // 换页期间临时摘掉的动画器，见 applyAlbumTab
    private var swapItemAnimator: RecyclerView.ItemAnimator? = null
    private var tabSwipeListener: DetailTabSwipeListener? = null

    /** 页头标签条与顶部常驻标签条共用：任一侧选中都同步另一侧再应用一次 */
    private val tabSelectedListener =
        object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                // 必须回到 selectAlbumTab，让两条标签条选中态保持一致；
                // 直接 applyAlbumTab 会让常驻条停在旧标签上
                if (!suppressTabCallback) selectAlbumTab(tab.position, scrollToTabs = true)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) {
                scrollTabsToTop()
            }
        }

    private val stickyTabsScrollListener =
        object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateStickyTabs()
                updateToolbarTitleVisibility(animate = true)
                updateToolbarDividerVisibility(animate = true)
            }
        }

    override fun onCreateBinding(inflater: LayoutInflater): FragmentDetailBinding {
        val root = inflater.inflate(R.layout.fragment_album_detail, null, false)
        albumContent =
            ViewAlbumDetailContentBinding.bind(root.findViewById(R.id.album_detail_content))
        stickyTabs = root.findViewById(R.id.album_tabs_sticky)
        stickyTabStrip = root.findViewById(R.id.album_tabs_sticky_strip)
        toolbarDivider = root.findViewById(R.id.detail_toolbar_divider)
        return FragmentDetailBinding.bind(root)
    }

    override fun getDetailListAdapter() = albumListAdapter

    override fun getToolbarParent() = detailModel.currentAlbum.value

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.detailToolbar.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(top = insets.systemBarInsetsCompat.top)
            insets
        }
        // The album detail toolbar sits in a plain LinearLayout rather than an
        // AppBarLayout with fitsSystemWindows, so it relies entirely on the listener
        // above for status-bar avoidance. Force an inset dispatch to guarantee the
        // top padding is applied (it may have been consumed before this listener was
        // attached, e.g. on fragment recreation or view reuse), otherwise the overflow
        // "more" button collides with the status bar icons.
        ViewCompat.requestApplyInsets(binding.detailToolbar)
        binding.detailNormalToolbar.titleContainer.alpha = 0f
        toolbarTitleVisible = false
        toolbarDivider?.alpha = 0f
        toolbarDividerVisible = false
        val content = requireNotNull(albumContent)
        content.detailPlayButton.attachPressScale(0.96f)
        content.detailDownloadButton.attachPressScale(0.94f)
        content.detailQueueButton.attachPressScale(0.94f)
        content.detailShuffleButton.attachPressScale(0.94f)
        // 分栏分支也要把标签读回来，否则旋转一次就会把资料页重置成曲目
        albumTab = savedInstanceState?.getInt(KEY_TAB, TAB_SONGS) ?: TAB_SONGS
        introInJapanese = savedInstanceState?.getBoolean(KEY_INTRO_LANG) ?: false
        if (binding.detailPane == null) {
            val contentView = content.root
            (contentView.parent as ViewGroup).removeView(contentView)
            val adapter = ConcatAdapter(AlbumContentAdapter(contentView), albumListAdapter)
            concatAdapter = adapter
            binding.detailRecycler.adapter = adapter
            setupAlbumTabs(albumTab)
        } else {
            // 左右分栏里资料与曲目同屏，标签没有意义
            content.albumTabs.isVisible = false
            content.albumProfile.isVisible = true
            binding.detailPane?.setOnScrollChangeListener(
                NestedScrollView.OnScrollChangeListener { _, _, _, _, _ ->
                    updateToolbarTitleVisibility(animate = true)
                    updateToolbarDividerVisibility(animate = true)
                }
            )
            binding.detailRecycler.addOnScrollListener(stickyTabsScrollListener)
        }

        // -- VIEWMODEL SETUP ---
        // DetailViewModel handles most initialization from the navigation argument.
        detailModel.setAlbum(args.albumUid)
        collectImmediately(detailModel.currentAlbum, ::updateAlbum)
        collectImmediately(detailModel.albumDownloadState, ::updateAlbumDownloadState)
        collectImmediately(detailModel.albumSongList, ::updateList)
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

        // 手动设封面只改内存里的 cover 对象，曲库 equals 按 uid 比不会重发，这里直接补一次绑定
        viewLifecycleOwner.lifecycleScope.launch {
            coverSetter.coverChanged.collect { uid ->
                val current = detailModel.currentAlbum.value ?: return@collect
                if (current.uid == uid) {
                    binding?.detailCover?.bind(current)
                }
            }
        }

        // 从属性弹窗编辑或恢复备份后，详情页内嵌的评价卡同步刷新
        collect(reviewStore.reviews) { reviews ->
            val b = this@AlbumDetailFragment.binding ?: return@collect
            val current = detailModel.currentAlbum.value ?: return@collect
            if (b.reviewCard.root.isVisible) {
                ReviewCard.render(b.reviewCard, reviews[ReviewKeys.album(current)])
            }
        }

        findMainBackHost()
            ?.setChildBackHandler(
                owner = viewLifecycleOwner,
                enabled = { folderBackEnabled },
                onBack = { onFolderNavigateUp() },
            )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val binding = binding ?: return
        outState.putInt(KEY_TAB, albumTab)
        outState.putBoolean(KEY_INTRO_LANG, introInJapanese)
        val recycler = binding.detailRecycler
        val manager = recycler.layoutManager as LinearLayoutManager
        val position = manager.findFirstVisibleItemPosition()
        if (position == RecyclerView.NO_POSITION) return
        val first = manager.findViewByPosition(position) ?: return
        outState.putInt(
            KEY_HEADER_COUNT,
            if (binding.detailPane == null && albumTab == TAB_SONGS) 1 else 0,
        )
        outState.putInt(KEY_SCROLL_POSITION, position)
        outState.putInt(KEY_SCROLL_OFFSET, manager.getDecoratedTop(first) - recycler.paddingTop)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // 恢复到列表中部时页头已滚出，常驻标签条与顶栏标题要立刻补上
        binding?.detailRecycler?.post {
            updateStickyTabs()
            updateToolbarTitleVisibility(animate = false)
            updateToolbarDividerVisibility(animate = false)
        }
        if (savedInstanceState == null || !savedInstanceState.containsKey(KEY_HEADER_COUNT)) return
        val binding = requireBinding()
        val currentHeader = if (binding.detailPane == null && albumTab == TAB_SONGS) 1 else 0
        val previousHeader = savedInstanceState.getInt(KEY_HEADER_COUNT)
        if (currentHeader == previousHeader) return
        val position = savedInstanceState.getInt(KEY_SCROLL_POSITION)
        val offset =
            if (position < previousHeader) 0 else savedInstanceState.getInt(KEY_SCROLL_OFFSET)
        // RecyclerView saves absolute positions, including the portrait-only content item.
        binding.detailRecycler.doOnPreDraw {
            (binding.detailRecycler.layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset(
                    albumScrollPosition(position, previousHeader, currentHeader),
                    offset,
                )
        }
    }

    /** 曲目/资料两个标签共用页头：曲目把歌曲列表接在页头之后，资料则换成介绍与购买信息。 分栏布局没有标签，两个区域常驻。 */
    private fun setupAlbumTabs(initialTab: Int) {
        val binding = requireBinding()
        val tabs = albumContent?.albumTabs ?: return
        val strip = stickyTabStrip ?: return
        // 标签必须在这里建，不能用 <TabItem>：主题里的 android:layout（= fragment_preferences）
        // 会被 TabItem 当作自定义视图，每个标签里塞进一个只有“设置”标题栏的偏好页
        for (tabLayout in arrayOf(tabs, strip)) {
            tabLayout.removeAllTabs()
            tabLayout.addTab(tabLayout.newTab().setText(R.string.lbl_album_tab_songs))
            tabLayout.addTab(tabLayout.newTab().setText(R.string.lbl_album_tab_info))
        }
        tabs.addOnTabSelectedListener(tabSelectedListener)
        strip.addOnTabSelectedListener(tabSelectedListener)
        binding.detailRecycler.addOnScrollListener(stickyTabsScrollListener)
        val swipe =
            DetailTabSwipeListener(requireContext(), ::swipeAlbumTabEnabled, ::swipeAlbumTab)
        tabSwipeListener = swipe
        binding.detailRecycler.addOnItemTouchListener(swipe)
        selectAlbumTab(initialTab, scrollToTabs = false)
    }

    /** 同步更新页头与吸顶标签的曲目数 / 特典数 */
    private fun updateAlbumTabTitles(songCount: Int, extraCount: Int) {
        val songsLabel =
            if (songCount > 0) {
                getString(R.string.fmt_album_tab_songs, songCount)
            } else {
                getString(R.string.lbl_album_tab_songs)
            }
        val infoLabel =
            if (extraCount > 0) {
                getString(R.string.fmt_album_tab_info_extras, extraCount)
            } else {
                getString(R.string.lbl_album_tab_info)
            }
        for (tabLayout in arrayOf(albumContent?.albumTabs, stickyTabStrip)) {
            tabLayout?.getTabAt(TAB_SONGS)?.text = songsLabel
            tabLayout?.getTabAt(TAB_INFO)?.text = infoLabel
        }
    }

    /** 分栏布局两栏同屏，多选态下换页会连选中一起丢掉，这两种情况不接受滑动 */
    private fun swipeAlbumTabEnabled(): Boolean =
        concatAdapter != null && binding?.detailPane == null && listModel.selected.value.isEmpty()

    /** 横向滑动的方向换算成标签序号偏移：-1 向页首，+1 向页尾，两端之外不跳 */
    private fun swipeAlbumTab(delta: Int) {
        val target = (albumTab + delta).coerceIn(TAB_SONGS, TAB_INFO)
        if (target == albumTab) return
        selectAlbumTab(target, scrollToTabs = true)
    }

    private fun selectAlbumTab(index: Int, scrollToTabs: Boolean) {
        val strip = stickyTabStrip
        val tabs = albumContent?.albumTabs
        if (tabs?.selectedTabPosition != index || strip?.selectedTabPosition != index) {
            suppressTabCallback = true
            tabs?.getTabAt(index)?.select()
            strip?.getTabAt(index)?.select()
            suppressTabCallback = false
        }
        applyAlbumTab(index, scrollToTabs)
    }

    /** 页头标签条滚出屏幕后显示顶部常驻条，重新露头时再藏起来，交接点没有两条同时可见 */
    private fun updateStickyTabs() {
        val binding = binding ?: return
        val holder = stickyTabs ?: return
        val content = albumContent ?: return
        val recycler = binding.detailRecycler
        val manager = recycler.layoutManager as? LinearLayoutManager
        val header = manager?.findViewByPosition(0)
        val show =
            binding.detailPane == null &&
                manager != null &&
                (recycler.adapter?.itemCount ?: 0) > 0 &&
                (header == null || header.top + content.albumTabs.top < recycler.paddingTop)
        if (holder.isVisible != show) {
            org.oxycblt.auxio.ui.Effect.FAST.alphaVisibility(
                holder,
                if (show) 1f else 0f,
                View.GONE,
            )
        }
    }

    /** 卡片主标题滚出可视区顶部后才淡入 Toolbar 标题，消除初始态双标题重复 */
    private fun updateToolbarTitleVisibility(animate: Boolean) {
        val binding = binding ?: return
        val content = albumContent ?: return
        val titleView =
            if (content.albumCharacterName.isVisible) content.albumCharacterName
            else content.detailName
        val titleBottom = relativeBottom(titleView, content.root)
        val shouldShow =
            if (binding.detailPane == null) {
                val recycler = binding.detailRecycler
                val manager = recycler.layoutManager as? LinearLayoutManager
                val header = manager?.findViewByPosition(0)
                manager != null &&
                    (recycler.adapter?.itemCount ?: 0) > 0 &&
                    titleBottom > 0 &&
                    (header == null || header.top + titleBottom <= recycler.paddingTop)
            } else {
                val scroll = binding.detailPane
                scroll != null && titleBottom > 0 && scroll.scrollY >= titleBottom
            }

        if (shouldShow == toolbarTitleVisible) return
        toolbarTitleVisible = shouldShow
        val container = binding.detailNormalToolbar.titleContainer
        val target = if (shouldShow) 1f else 0f
        if (animate) {
            org.oxycblt.auxio.ui.Effect.FAST.alpha(container, target)
        } else {
            org.oxycblt.auxio.ui.Effect.cancel(container)
            container.alpha = target
        }
    }

    /** 顶部工具栏底线随内容滚动浮现，初始静止态不挂静态硬横线。 */
    private fun updateToolbarDividerVisibility(animate: Boolean) {
        val binding = binding ?: return
        val divider = toolbarDivider ?: return
        val scrolled =
            binding.detailRecycler.canScrollVertically(-1) || (binding.detailPane?.scrollY ?: 0) > 0
        if (scrolled == toolbarDividerVisible) return
        toolbarDividerVisible = scrolled
        val target = if (scrolled) 1f else 0f
        if (animate) {
            org.oxycblt.auxio.ui.Effect.FAST.alpha(divider, target)
        } else {
            org.oxycblt.auxio.ui.Effect.cancel(divider)
            divider.alpha = target
        }
    }

    private fun relativeBottom(child: View, ancestor: View): Int {
        var bottom = child.bottom
        var parent = child.parent
        while (parent is View && parent !== ancestor) {
            bottom += parent.top
            parent = parent.parent
        }
        return bottom
    }

    private fun applyAlbumTab(index: Int, scrollToTabs: Boolean) {
        val binding = requireBinding()
        if (binding.detailPane != null) return
        val content = albumContent ?: return
        val adapter = concatAdapter ?: return
        albumTab = index
        val showInfo = index == TAB_INFO
        if (showInfo && listModel.selected.value.isNotEmpty()) {
            listModel.dropSelection()
        }
        val recycler = binding.detailRecycler
        // 整段曲目增删如果走默认 item 动画，会被拆成“上半截先白一下再逐行滑下来”，
        // 这一帧先摘掉动画，布局结束再装回去。连续两次换页时动画器要从字段里取，
        // 不能再从已被置空的 recycler 上读，否则装回去的就永远是 null
        val animator = recycler.itemAnimator ?: swapItemAnimator
        swapItemAnimator = animator
        recycler.itemAnimator = null
        content.albumProfile.isVisible = showInfo
        if (showInfo) {
            if (adapter.adapters.contains(albumListAdapter)) {
                adapter.removeAdapter(albumListAdapter)
            }
        } else if (!adapter.adapters.contains(albumListAdapter)) {
            adapter.addAdapter(albumListAdapter)
        }
        if (scrollToTabs) {
            // 钉顶和增删排在同一次布局里；延后一帧会让曲目先按旧偏移露出下半截
            scrollTabsToTop()
        }
        recycler.doOnPreDraw {
            recycler.itemAnimator = animator
            updateStickyTabs()
        }
    }

    /** 切标签后把标签条顶到可视区上沿，曲目列表紧接其下，不再被整页页头推到屏幕外 */
    private fun scrollTabsToTop() {
        val binding = requireBinding()
        val tabs = albumContent?.albumTabs ?: return
        val tabsTop = tabs.top
        if (tabsTop <= 0) return
        val manager = binding.detailRecycler.layoutManager as? LinearLayoutManager ?: return
        binding.detailRecycler.stopScroll()
        manager.scrollToPositionWithOffset(0, -tabsTop)
        binding.detailRecycler.post {
            updateStickyTabs()
            updateToolbarTitleVisibility(animate = true)
        }
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        zipDurationProbeJob?.cancel()
        zipDurationProbeJob = null
        relatedWorksJob?.cancel()
        relatedWorksJob = null
        relatedWorksRenderedAlbumUid = null
        officialShelfHandle = null
        secondaryShelvesSignature = null
        binding.detailRecycler.removeOnScrollListener(stickyTabsScrollListener)
        tabSwipeListener?.let(binding.detailRecycler::removeOnItemTouchListener)
        tabSwipeListener = null
        swapItemAnimator = null
        toolbarDivider?.let(org.oxycblt.auxio.ui.Effect::cancel)
        toolbarDivider = null
        albumContent?.let {
            org.oxycblt.auxio.ui.Effect.cancel(it.detailPlayButton)
            org.oxycblt.auxio.ui.Effect.cancel(it.detailDownloadButton)
            org.oxycblt.auxio.ui.Effect.cancel(it.detailQueueButton)
            org.oxycblt.auxio.ui.Effect.cancel(it.detailShuffleButton)
        }
        super.onDestroyBinding(binding)
        albumContent = null
        stickyTabs = null
        stickyTabStrip = null
        concatAdapter = null
        // Avoid possible race conditions that could cause a bad replace instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        detailModel.albumSongInstructions.consume()
    }

    override fun onPlayParent(parent: Album) {
        albumContent?.detailPlayButton?.performCausalHaptic(strong = true)
        val archiveUrl = currentZipArchiveUrl
        if (archiveUrl != null && zipEncryptedLocked) {
            showZipUnlockDialog(archiveUrl) { onPlayParent(parent) }
            return
        }
        if (folderModeEnabled && currentFolderSongs.isNotEmpty()) {
            playbackModel.playFromAlbumSubset(currentFolderSongs.first(), parent, currentFolderSongs)
        } else {
            playbackModel.play(parent)
        }
    }

    override fun onShuffleParent(parent: Album) {
        playbackModel.shuffle(parent)
    }

    override fun onRealClick(item: Song) {
        val uriStr = item.uri.toString()
        if (ZipUrl.isZipUrl(uriStr)) {
            val layerArchiveUrl = ZipUrl.extractArchiveUrl(uriStr)
            val entryPath = ZipUrl.extractEntryPath(uriStr)
            if (layerArchiveUrl != null && entryPath != null) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val check =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val index = remoteZipReader.loadIndex(layerArchiveUrl)
                                val meta = index.findEntry(entryPath)
                                if (meta == null || !meta.encrypted) {
                                    Triple(false, false, meta)
                                } else {
                                    val saved = remoteZipReader.resolveSavedPassword(layerArchiveUrl)
                                    val ok =
                                        saved != null &&
                                            remoteZipReader.verifyPassword(
                                                index,
                                                saved,
                                                targetEntry = meta,
                                            )
                                    if (!ok && saved != null) {
                                        remoteZipReader.removePassword(layerArchiveUrl)
                                    }
                                    Triple(true, ok, meta)
                                }
                            }
                        }
                    if (!isAdded) return@launch
                    val (isEncrypted, unlocked, meta) =
                        check.getOrElse { err ->
                            val isPwdErr =
                                err is org.oxycblt.auxio.webdav.zip.ZipPasswordException ||
                                    err.cause is org.oxycblt.auxio.webdav.zip.ZipPasswordException
                            if (isPwdErr) {
                                val outerUrl =
                                    ZipUrl.extractArchiveUrl(layerArchiveUrl) ?: layerArchiveUrl
                                remoteZipReader.removePassword(outerUrl)
                                showZipUnlockDialog(outerUrl) { onRealClick(item) }
                            } else {
                                val fmtErr =
                                    err as? org.oxycblt.auxio.webdav.zip.ZipFormatNotSupportedException
                                        ?: err.cause
                                            as? org.oxycblt.auxio.webdav.zip.ZipFormatNotSupportedException
                                if (fmtErr?.message != null) {
                                    context?.showToast(fmtErr.message!!)
                                } else {
                                    context?.showToast(R.string.err_zip_open_failed)
                                }
                            }
                            return@launch
                        }
                    if (isEncrypted && !unlocked) {
                        zipEncryptedLocked = true
                        renderAlbumSongList(null)
                        showZipUnlockDialog(layerArchiveUrl, targetEntry = meta) {
                            onRealClick(item)
                        }
                    } else if (ZipUrl.isZipFileName(entryPath)) {
                        expandNestedZipInAlbum(uriStr, item)
                    } else {
                        playAlbumOrFolderSong(item)
                    }
                }
                return
            }
        }
        playAlbumOrFolderSong(item)
    }

    private fun playAlbumOrFolderSong(item: Song) {
        val album = detailModel.currentAlbum.value
        if (
            folderModeEnabled &&
                album != null &&
                currentFolderSongs.isNotEmpty() &&
                currentFolderSongs.any { it.uid == item.uid }
        ) {
            playbackModel.playFromAlbumSubset(item, album, currentFolderSongs)
        } else {
            playbackModel.play(item, detailModel.playInAlbumWith)
        }
    }

    override fun onOpenParentMenu() {
        val currentAlbum = detailModel.currentAlbum.value ?: return
        listModel.openMenu(R.menu.detail_album, currentAlbum)
    }

    override fun onOpenMenu(item: Song) {
        listModel.openMenu(R.menu.album_song, item, detailModel.playInAlbumWith)
    }

    override fun onOpenSortMenu(sortTarget: SectionKind?) {
        findNavController().navigateSafe(AlbumDetailFragmentDirections.sort())
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_extra_media) {
            onExtraMediaClicked()
            return true
        }
        if (item.itemId == R.id.action_edit_paid) {
            detailModel.currentAlbum.value?.let { showPaidDialog(it) }
            return true
        }
        if (item.itemId == R.id.action_edit_series) {
            detailModel.currentAlbum.value?.let { showSeriesDialog(it) }
            return true
        }
        return super.onMenuItemClick(item)
    }

    private fun onExtraMediaClicked() {
        runCatching {
                val album = detailModel.currentAlbum.value ?: return
                val extras = currentExtraMedia
                if (!extras.isNullOrEmpty()) {
                    showExtraMedia(album, extras, null)
                } else if (isDetectingExtras) {
                    requireContext().showToast(R.string.msg_detecting_extra_media)
                } else {
                    requireContext().showToast(R.string.msg_no_extra_media)
                }
            }
            .onFailure { e -> L.e("Failed to show ExtraMediaBottomSheet", e) }
    }

    private fun showExtraMedia(
        album: Album,
        extras: List<ExtraMediaItem>,
        category: ExtraMediaItem.Category?,
    ) {
        runCatching {
                if (!isAdded || isStateSaved) return
                val name = album.name.resolve(requireContext())
                ExtraMediaBottomSheet.currentItems = extras
                ExtraMediaBottomSheet.newInstance(name, extras, category, album.uid.toString())
                    .show(parentFragmentManager, ExtraMediaBottomSheet.TAG)
            }
            .onFailure { e -> L.e("Failed to show ExtraMediaBottomSheet", e) }
    }

    /** 特典区块：有特典才出现，按台本/画册/视频分行，点一行直接筛到那一类 */
    private fun bindExtraSection(album: Album, extras: List<ExtraMediaItem>) {
        val content = albumContent ?: return
        content.albumExtraSection.isVisible = extras.isNotEmpty()
        content.albumExtraGroups.removeAllViews()
        if (extras.isEmpty()) return
        content.albumExtraHeading.text = getString(R.string.lbl_extra_media_count, extras.size)
        val inflater = LayoutInflater.from(content.albumExtraGroups.context)
        for (category in extraMediaCategories(extras)) {
            val group = extras.filter { it.category == category }
            val row = ItemExtraGroupBinding.inflate(inflater, content.albumExtraGroups, false)
            row.extraGroupLabel.setText(category.labelRes)
            row.extraGroupCount.text =
                requireContext().getPlural(R.plurals.fmt_extra_count, group.size)
            bindExtraTypeIcon(row.extraGroupIconCard, row.extraGroupIcon, extraDominantType(group))
            row.root.setOnClickListener { showExtraMedia(album, extras, category) }
            content.albumExtraGroups.addView(row.root)
        }
    }

    /** 与 CoverView.bind(album) 相同的选封面规则，全屏查看时保持 fitCenter 完整显示 */
    private fun openCoverFullscreen(album: Album) {
        val cover =
            album.covers.covers
                .groupBy { it.id }
                .maxByOrNull { it.value.size }
                ?.value
                ?.firstOrNull()
        if (cover == null) {
            requireContext().showToast(R.string.msg_no_extra_media)
            return
        }
        val item =
            ExtraMediaItem(
                    name = album.name.resolve(requireContext()),
                    uri = if (cover is WebDavCover) Uri.parse(cover.url) else Uri.EMPTY,
                    type = ExtraMediaItem.MediaType.IMAGE,
                    authHeader = (cover as? WebDavCover)?.authHeader,
                )
                .apply { coilData = cover }
        ImageViewerDialogFragment.newInstance(arrayListOf(item), albumUid = album.uid.toString())
            .show(parentFragmentManager, ImageViewerDialogFragment.TAG)
    }

    /** 长按封面：直接进插画图册挑一张设为封面；没有插画时给提示 */
    private fun openCoverPicker(album: Album) {
        runCatching {
                val images = currentExtraMedia?.filter { it.type == ExtraMediaItem.MediaType.IMAGE }
                if (!images.isNullOrEmpty()) {
                    ImageViewerDialogFragment.newInstance(
                            ArrayList(images),
                            albumUid = album.uid.toString(),
                        )
                        .show(parentFragmentManager, ImageViewerDialogFragment.TAG)
                } else if (isDetectingExtras) {
                    requireContext().showToast(R.string.msg_detecting_extra_media)
                } else {
                    requireContext().showToast(R.string.msg_no_extra_media)
                }
            }
            .onFailure { e -> L.e("Failed to open cover picker", e) }
    }

    private fun updateAlbum(album: Album?) {
        if (album == null) {
            L.d("No album to show, navigating away")
            findNavController().navigateUp()
            return
        }

        val binding = requireBinding()
        val context = requireContext()
        val name = album.name.resolve(context)

        binding.detailNormalToolbar.title = name
        binding.detailCover.bind(album)
        // The type text depends on the release type (Album, EP, Single, etc.)
        binding.detailType.text = album.releaseType.resolve(context)
        binding.detailName.text = name
        // 副标题固定按 CV 展示（专辑页口径），无 CV 时才退回社团/艺术家。
        applyAlbumSubhead(album, binding.detailSubhead)

        // 元数据第 2 行：曲目数 · 发行日期 · 离线/体积
        updateDetailInfoLine(album)
        bindAlbumProgress(album)
        initFolderStateForAlbum(album)

        binding.detailCover.setOnClickListener { openCoverFullscreen(album) }
        binding.detailCover.setOnLongClickListener {
            openCoverPicker(album)
            true
        }
        binding.detailShuffleButton?.setOnClickListener { playbackModel.shuffle(album) }
        binding.detailQueueButton?.setOnClickListener {
            playbackModel.addToQueue(album)
            requireContext().showToast(R.string.lng_queue_added)
        }

        val syncExtras = AlbumExtraMediaResolver.resolveSync(album, context)
        if (syncExtras.isNotEmpty()) {
            currentExtraMedia = syncExtras
            binding.detailNormalToolbar.setMenuItemVisible(R.id.action_extra_media, true)
            bindExtraSection(album, syncExtras)
        } else {
            currentExtraMedia = emptyList()
            binding.detailNormalToolbar.setMenuItemVisible(R.id.action_extra_media, false)
            bindExtraSection(album, emptyList())
        }
        updateAlbumTabTitles(album.songs.size, syncExtras.size)

        // 缓存可能只含「音频同目录」的特典，所以每张专辑进页面都做一次深度探测，结果与缓存取并集
        if (probedExtraAlbumUid != album.uid) {
            probedExtraAlbumUid = album.uid
            isDetectingExtras = true
            viewLifecycleOwner.lifecycleScope.launch {
                val authHeader =
                    webDavSettings.configFlow.value.run {
                        if (username.isNotEmpty() || password.isNotEmpty()) {
                            Credentials.basic(username, password)
                        } else null
                    }
                val detected =
                    AlbumExtraMediaResolver.resolveAsync(
                        album = album,
                        context = context,
                        authHeader = authHeader,
                        cloud139RootPath = webDavSettings.cloud139RootPath,
                        quarkRootPath = webDavSettings.quarkRootPath,
                        serverRootUrl = webDavSettings.serverUrl,
                    )
                isDetectingExtras = false
                if (detailModel.currentAlbum.value?.uid != album.uid) return@launch
                currentExtraMedia = detected
                val extrasChanged =
                    detected.map { it.uri.toString() to it.type } !=
                        syncExtras.map { it.uri.toString() to it.type }
                if (album is WebDavAlbum && extrasChanged) {
                    musicRepository.persistWebDavLibrary()
                }
                if (extrasChanged) {
                    binding.detailNormalToolbar.setMenuItemVisible(
                        R.id.action_extra_media,
                        detected.isNotEmpty(),
                    )
                    bindExtraSection(album, detected)
                    updateAlbumTabTitles(album.songs.size, detected.size)
                }
            }
        }

        binding.reviewCard.root.visibility = View.VISIBLE
        ReviewCard.bind(binding.reviewCard, reviewStore, ReviewKeys.album(album), name, this)

        bindDoujinCard(album)

        setToolbarPlaybackButtonsEnabled(true)
        updatePlayback(
            playbackModel.song.value,
            playbackModel.parent.value,
            playbackModel.isPlaying.value,
        )
    }

    /** 元数据第 2 行统一组装：曲目数 · 发行日期 · 离线状态/体积 */
    private fun updateDetailInfoLine(album: Album) {
        val content = albumContent ?: return
        val context = requireContext()
        val parts = ArrayList<String>(3)
        parts.add(context.getPlural(R.plurals.fmt_song_count, album.songs.size))
        val date = SortBasis.displayDate(SortBasis.releaseDateOf(context, album))
        if (!date.isNullOrBlank()) {
            parts.add(date)
        }
        val albumBytes = album.songs.sumOf { it.size }
        val sizePart =
            when (val state = currentDownloadState) {
                is AlbumDownloadState.Downloaded -> {
                    val bytes = if (state.bytes > 0L) state.bytes else albumBytes
                    if (bytes > 0L) {
                        context.getString(
                            R.string.fmt_album_offline_compact,
                            Formatter.formatFileSize(context, bytes),
                        )
                    } else null
                }
                is AlbumDownloadState.Downloading -> {
                    val percent =
                        if (state.totalKnown && state.totalBytes > 0) {
                            ((state.bytesDownloaded * 100) / state.totalBytes)
                                .toInt()
                                .coerceIn(0, 100)
                        } else -1
                    when {
                        state.failed -> context.getString(R.string.lbl_download_interrupted)
                        state.paused -> context.getString(R.string.lbl_download_waiting_wifi)
                        percent >= 0 ->
                            context.getString(R.string.fmt_album_downloading_compact, percent)
                        else -> context.getString(R.string.lbl_album_downloading_compact)
                    }
                }
                AlbumDownloadState.Unknown,
                AlbumDownloadState.NotDownloaded,
                null -> if (albumBytes > 0L) Formatter.formatFileSize(context, albumBytes) else null
            }
        if (!sizePart.isNullOrBlank()) {
            parts.add(sizePart)
        }
        content.detailInfo.text = parts.joinToString(" · ")
    }

    /** 维护元数据第 1 行（CV · 社团）的中间分隔符与整行显隐 */
    private fun updateCastRowVisibility() {
        val content = albumContent ?: return
        val hasCv = content.albumCv.isVisible && !content.albumCv.text.isNullOrBlank()
        val hasCircle = !content.detailSubhead.text.isNullOrBlank()
        content.detailSubhead.isVisible = hasCircle
        content.albumMetaCastSep.isVisible = hasCv && hasCircle
        content.albumMetaRowCast.isVisible = hasCv || hasCircle
    }

    /**
     * Draw the offline affordance. Null means the album is entirely local — its files are already
     * on the device, so the download button stays hidden while size still appears in row 2.
     */
    private fun updateAlbumDownloadState(state: AlbumDownloadState?) {
        currentDownloadState = state
        val content = albumContent ?: return
        val context = requireContext()
        val button = content.detailDownloadButton
        val progress = content.albumDownloadProgress

        button.isVisible = state != null
        button.setOnClickListener(null)
        button.isEnabled = true
        button.setIconResource(R.drawable.ic_download_24)
        progress.isVisible = false

        val albumBytes = detailModel.currentAlbum.value?.songs?.sumOf { it.size } ?: 0L
        val offlineOffer =
            if (albumBytes > 0) {
                context.getString(
                    R.string.fmt_download_album_size,
                    Formatter.formatFileSize(context, albumBytes),
                )
            } else {
                context.getString(R.string.lbl_download_album)
            }
        button.contentDescription = offlineOffer

        when (state) {
            null -> Unit

            AlbumDownloadState.Unknown -> {
                progress.isVisible = true
                progress.isIndeterminate = true
                button.isEnabled = false
            }

            AlbumDownloadState.NotDownloaded -> {
                button.setOnClickListener { withCurrentAlbum(::startAlbumDownload) }
            }

            is AlbumDownloadState.Downloading -> {
                progress.isVisible = true
                button.setIconResource(R.drawable.ic_close_24)
                button.contentDescription = context.getString(R.string.lbl_cancel)
                button.setOnClickListener {
                    withCurrentAlbum { cancelAlbumDownload(it, deleted = false) }
                }
                val percent =
                    if (state.totalKnown && state.totalBytes > 0) {
                        ((state.bytesDownloaded * 100) / state.totalBytes).toInt().coerceIn(0, 100)
                    } else {
                        -1
                    }
                progress.isIndeterminate = percent < 0 && !state.paused
                progress.progress = percent.coerceAtLeast(0)
            }

            is AlbumDownloadState.Downloaded -> {
                val downloaded =
                    context.getString(
                        R.string.fmt_downloaded_album,
                        Formatter.formatFileSize(context, state.bytes),
                    )
                button.setIconResource(R.drawable.ic_check_24)
                button.contentDescription = downloaded
                button.setOnClickListener { withCurrentAlbum(::confirmDeleteOffline) }
            }
        }
        detailModel.currentAlbum.value?.let(::updateDetailInfoLine)
    }

    /** Act on whatever album the page is showing now, not the one that was showing when drawn. */
    private fun withCurrentAlbum(block: (Album) -> Unit) {
        detailModel.currentAlbum.value?.let(block)
    }

    private fun startAlbumDownload(album: Album) {
        viewLifecycleOwner.lifecycleScope.launch {
            val missing = withContext(Dispatchers.IO) { webDavDownload.missingBytes(album) }
            val free = withContext(Dispatchers.IO) { webDavDownload.freeBytes() }
            if (!webDavDownload.hasSpaceFor(missing)) {
                showNoSpaceDialog(album, missing, free)
                return@launch
            }
            val queued = runCatching { webDavDownload.start(album) }.getOrDefault(false)
            requireContext()
                .showToast(
                    if (queued) R.string.lng_download_queued else R.string.msg_download_failed
                )
        }
    }

    /**
     * 购买信息录入：写的是 dlsite.json 的 `paid_jpy` / `purchase_date`（都是受保护字段），
     * 后续任何一次重抓都会原样保留，所以补资料不会把手填的钱冲掉。清空即回到 「按原价估算」，统计里会重新标成估算值。
     */
    private fun showPaidDialog(album: Album) {
        val meta = DoujinAggregator.metaOf(album) ?: return
        DoujinPaidDialog.show(
            host = this,
            meta = meta,
            albumTitle = album.name.resolve(requireContext()),
            paidPending = DoujinAggregator.isPaidPending(album),
            onCommit = { paidJpy, purchaseDate ->
                doujinMetaLoader.updatePaid(album, paidJpy, purchaseDate)
            },
            onCommitted = { result ->
                when (result) {
                    is DoujinMetaLoader.PaidUpdate.Saved -> {
                        // 金额只影响本页的价格行与社团累计，重绑这一页即可，不必重建曲库
                        updateAlbum(album)
                        bindDoujinCard(album)
                    }
                    DoujinMetaLoader.PaidUpdate.Unreachable ->
                        requireContext().showToast(R.string.msg_doujin_paid_unreachable)
                    DoujinMetaLoader.PaidUpdate.Queued -> {
                        updateAlbum(album)
                        bindDoujinCard(album)
                        requireContext().showToast(R.string.msg_doujin_paid_queued)
                    }
                    DoujinMetaLoader.PaidUpdate.Rejected ->
                        requireContext().showToast(R.string.msg_doujin_paid_failed)
                }
            },
        )
    }

    /** 云盘恢复后自动补写金额并立刻换掉「待同步」标记：去拉起 AList 再回来就是这一刻。 */
    override fun onResume() {
        super.onResume()
        val album = detailModel.currentAlbum.value ?: return
        if (!DoujinAggregator.isPaidPending(album)) {
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = doujinMetaLoader.flushPendingPaid(musicRepository.library?.albums.orEmpty())
            if (saved > 0) {
                updateAlbum(album)
                bindDoujinCard(album)
            }
        }
    }

    /** The error itself carries the remedy: clear residue, then re-check and continue. */
    private fun showNoSpaceDialog(album: Album, needed: Long, free: Long) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getString(
                    R.string.msg_download_no_space,
                    Formatter.formatFileSize(requireContext(), needed),
                    Formatter.formatFileSize(requireContext(), free),
                )
            )
            .setPositiveButton(R.string.lbl_clear_residue) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val freed = withContext(Dispatchers.IO) { webDavDownload.clearResidue() }
                    requireContext()
                        .showToast(
                            getString(
                                R.string.msg_residue_cleared,
                                Formatter.formatFileSize(requireContext(), freed),
                            )
                        )
                    startAlbumDownload(album)
                }
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    /** Stop and delete, or only delete: both end with the queue entry and its bytes gone. */
    private fun cancelAlbumDownload(album: Album, deleted: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val done = runCatching { webDavDownload.cancel(album) }.getOrDefault(false)
            requireContext()
                .showToast(
                    when {
                        !done -> R.string.msg_delete_offline_failed
                        deleted -> R.string.lng_download_removed
                        else -> R.string.lng_download_cancelled
                    }
                )
        }
    }

    private fun confirmDeleteOffline(album: Album) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.msg_delete_offline_confirm)
            .setPositiveButton(R.string.lbl_delete_offline) { _, _ ->
                cancelAlbumDownload(album, deleted = true)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    /**
     * Show the DLsite block of this album. Albums the background fill has not reached yet are
     * fetched on the spot, so opening a detail page never has to wait for the whole library. A
     * cloud album with no record at all still shows the card: that is where the 按作品号抓取 entry lives,
     * and without it a folder the PC never processed could not be filled from the phone.
     */
    private fun bindDoujinCard(album: Album) {
        val content = requireNotNull(albumContent)
        val card = requireBinding().doujinCard
        val meta = DoujinAggregator.metaOf(album)
        val names = meta?.albumCharacterDisplayNames.orEmpty()
        val hasCharacters = names.isNotEmpty()
        content.albumCharacterLabel.isVisible = hasCharacters
        content.albumCharacterName.isVisible = hasCharacters
        content.albumCharacterName.text = names.joinToString("・")

        val productId = meta?.productId?.trim().orEmpty()
        val showProductId = productId.isNotEmpty()
        content.albumProductId.isVisible = showProductId
        if (showProductId) {
            content.albumProductId.text = productId
            val lp = content.albumProductId.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.marginStart =
                    if (hasCharacters) (6 * resources.displayMetrics.density).toInt() else 0
                content.albumProductId.layoutParams = lp
            }
            val linkableChip = DLISTE_PRODUCT_ID.matches(productId)
            content.albumProductId.isClickable = linkableChip
            content.albumProductId.isFocusable = linkableChip
            content.albumProductId.setOnClickListener(
                if (linkableChip) View.OnClickListener { openDlsiteWork(productId) } else null
            )
        } else {
            content.albumProductId.setOnClickListener(null)
        }
        content.albumBadgeRow.isVisible = hasCharacters || showProductId

        // 有角色大标题时，下方作品全称退为柔和副标题层级；无角色名时作品名本身是主标题
        content.detailName.setTextColor(
            requireContext()
                .getAttrColorCompat(
                    if (hasCharacters) {
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    } else {
                        com.google.android.material.R.attr.colorOnSurface
                    }
                )
        )
        content.detailName.textSize = if (hasCharacters) 16f else 18f
        bindCvLine(meta)
        bindRelatedWorks(album, meta)
        // 旋转重建后 uid 键是空的，不能把恢复回来的语言态冲掉；只有真换了专辑才重置
        if (introLangAlbumUid != null && introLangAlbumUid != album.uid) {
            introInJapanese = false
        }
        introLangAlbumUid = album.uid
        bindAlbumIntro(meta)
        content.albumWorkInfoHeading.isVisible = meta != null
        val webDavTarget = album as? WebDavAlbum
        val firstSong = album.songs.firstOrNull()
        val folderName = firstSong?.path?.directory?.name.orEmpty()
        // 本地专辑要走同一套补资料流程：记录落 App 私有索引（LocalDoujinStore），展示仍经
        // DoujinAggregator 读取，口径与云端一致。已整理好标签的本地专辑不打扰，只在能看出是
        // 同人作品（目录带作品号 / 还没被标签描述 / 已有记录想重抓）时才亮出入口。
        val localNeedsFetch =
            webDavTarget == null &&
                (meta != null ||
                    RjCodeExtractor.extract(folderName) != null ||
                    album.artists.isEmpty())
        val canFetch = webDavTarget != null || localNeedsFetch
        card.root.setOnClickListener(null)
        card.root.isVisible = meta != null || canFetch
        // 抓取入口：没资料时是唯一入口；已有资料时留着用来重抓，封面这类新字段才补得进来。
        card.doujinFetch.isVisible = canFetch
        if (canFetch) {
            card.doujinFetch.setText(R.string.lbl_doujin_fetch)
            val openFetch =
                View.OnClickListener {
                    L.d("Doujin fetch entry clicked for %s", album.uid)
                    val firstUriStr = firstSong?.uri?.toString()
                    val rootZipUrl =
                        firstUriStr
                            ?.takeIf { ZipUrl.isZipUrl(it) }
                            ?.let { ZipUrl.extractRootArchiveUrl(it) }
                    val initial =
                        meta?.productId?.takeIf { it.isNotBlank() }
                            ?: webDavTarget?.rjCode?.takeIf { it.isNotBlank() }
                            ?: RjCodeExtractor.extract(rootZipUrl)
                            ?: RjCodeExtractor.extract(firstUriStr)
                            ?: RjCodeExtractor.extract(folderName)
                            ?: RjCodeExtractor.extractFromText(album.name.resolve(requireContext()))
                            ?: ""
                    DoujinFetchDialog.show(
                        this,
                        doujinMetaLoader,
                        album,
                        initial,
                        onFetched = {
                            if (webDavTarget != null) {
                                kotlinx.coroutines.CoroutineScope(
                                        kotlinx.coroutines.SupervisorJob() +
                                            kotlinx.coroutines.Dispatchers.Main.immediate
                                    )
                                    .launch {
                                        musicRepository.reloadWebDavLibrary()
                                        if (isAdded && view != null) {
                                            bindDoujinCard(webDavTarget)
                                        }
                                    }
                            } else {
                                kotlinx.coroutines.CoroutineScope(
                                        kotlinx.coroutines.SupervisorJob() +
                                            kotlinx.coroutines.Dispatchers.Main.immediate
                                    )
                                    .launch {
                                        musicRepository.reapplyLocalDoujinMeta(album)
                                        if (isAdded && view != null) {
                                            updateAlbum(album)
                                            bindDoujinCard(album)
                                        }
                                    }
                            }
                        },
                        onCoverReady = { coverUrl ->
                            if (webDavTarget != null) {
                                kotlinx.coroutines.CoroutineScope(
                                        kotlinx.coroutines.SupervisorJob() +
                                            kotlinx.coroutines.Dispatchers.Main.immediate
                                    )
                                    .launch {
                                        coverSetter.applyFetchedCover(webDavTarget, coverUrl)
                                    }
                            }
                        },
                    )
                }
            card.doujinFetch.setOnClickListener(openFetch)
            // 没有资料时整张卡片就是入口：只让一小行字可点，手指偏一点就什么都没发生。
            if (meta == null) {
                card.root.setOnClickListener(openFetch)
            }
        }
        if (meta == null) {
            card.doujinProduct.isVisible = false
            card.doujinSale.isVisible = false
            card.doujinPrices.isVisible = false
            card.doujinRelated.isVisible = false
            card.doujinEditPaid.isVisible = false
            card.doujinCast.isVisible = false
            card.doujinBody.isVisible = false
            card.doujinToggle.isVisible = false
            card.doujinActionsRow.isVisible = card.doujinFetch.isVisible
            requireBinding().detailNormalToolbar.setMenuItemVisible(R.id.action_edit_paid, false)
            requireBinding().detailNormalToolbar.setMenuItemVisible(R.id.action_edit_series, false)
            if (webDavTarget == null) {
                return
            }
            viewLifecycleOwner.lifecycleScope.launch {
                if (
                    doujinMetaLoader.loadInto(webDavTarget) &&
                        detailModel.currentAlbum.value === webDavTarget
                ) {
                    bindDoujinCard(webDavTarget)
                }
            }
            return
        }
        card.doujinProduct.isVisible = true
        card.doujinPrices.isVisible = true
        requireBinding().detailNormalToolbar.setMenuItemVisible(R.id.action_edit_paid, true)
        requireBinding().detailNormalToolbar.setMenuItemVisible(R.id.action_edit_series, true)
        if (meta.title.isNotBlank()) {
            content.detailName.text = meta.title
        }
        // 人物名比作品全名短得多，放在工具栏里不再被省略号截断，也更贴合人物页
        val toolbarTitle = meta.albumCharacterNames.joinToString("・").ifBlank { meta.title }
        if (toolbarTitle.isNotBlank()) {
            requireBinding().detailNormalToolbar.title = toolbarTitle
        }
        // 副标题仍按 CV 展示（与 updateAlbum 同口径），不再被这里改回纯社团。
        applyAlbumSubhead(album, content.detailSubhead)
        DoujinCard.bind(
            card,
            requireContext(),
            meta,
            circleSummary(album, meta),
            onEditPaid = { showPaidDialog(album) },
            paidPending = DoujinAggregator.isPaidPending(album),
        )
        // DLsite 任一分区的 URL 都 301 到本尊（实测 girls→maniax、girls→girls-drama），
        // 所以 openDlsiteWork 写死的 girls 前缀对本库全部 561 部都成立。
        val linkable = DLISTE_PRODUCT_ID.matches(meta.productId)
        card.doujinProduct.setOnClickListener(
            if (linkable) View.OnClickListener { openDlsiteWork(meta.productId) } else null
        )
        card.doujinProduct.isFocusable = linkable
        card.doujinProduct.setTextColor(
            requireContext()
                .getAttrColorCompat(
                    if (linkable) {
                        AppCompatR.attr.colorPrimary
                    } else {
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    }
                )
        )
        if (meta.paidJpy == null && !meta.isFree && meta.officialPriceJpy != null) {
            card.doujinPrices.append(" ${getString(R.string.lbl_album_price_estimate)}")
        }
        card.doujinCast.isVisible = false
        card.doujinBody.isVisible = false
        card.doujinToggle.isVisible = false
        card.doujinPrices.maxLines = Int.MAX_VALUE
        card.doujinRelated.maxLines = Int.MAX_VALUE
        card.doujinActionsRow.isVisible = card.doujinEditPaid.isVisible || card.doujinFetch.isVisible
    }

    /**
     * The model's introductions as one block of prose. One character needs no name line because the
     * 人物 row above already names her; several would otherwise run together with no way to tell
     * whose 介绍 is whose.
     */
    private fun characterIntroText(characters: List<DoujinCharacter>): String =
        if (characters.size == 1) {
            characters.single().description
        } else {
            characters.joinToString("\n\n") { "${it.name}\n${it.description}" }
        }

    /** 简介区在两套资料间切换：中文=模型写的人物介绍，日文=页面原文。 只有两套都在才立切换入口；只有一套时照旧显示那一套，不留点了没反应的按钮。 */
    private fun bindAlbumIntro(meta: DoujinMeta?) {
        val content = requireNotNull(albumContent)
        val intros = meta?.characters.orEmpty().filter { it.description.isNotBlank() }
        val switchable = meta != null && meta.hasChineseIntro && meta.hasJapaneseBody
        if (!switchable) {
            introInJapanese = false
        }
        val japanese = switchable && introInJapanese
        val intro = meta?.albumIntroduction
        val introText =
            when {
                japanese ->
                    meta?.preview?.text.orEmpty().ifBlank {
                        meta?.sections?.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
                    }
                intros.isNotEmpty() -> characterIntroText(intros)
                else -> intro?.text.orEmpty()
            }
        content.albumIntroSection.isVisible = introText.isNotBlank()
        content.albumIntro.text = introText
        // 模型写的介绍是完整的成段文字，页面上不能再用 6 行截断；原文预览仍按原来的行数收起。
        val fullProse = !japanese && intros.isNotEmpty()
        content.albumIntro.maxLines = if (fullProse) Int.MAX_VALUE else 6
        content.albumIntro.ellipsize =
            if (fullProse) null else android.text.TextUtils.TruncateAt.END
        content.albumIntroHeading.setText(
            when {
                japanese -> R.string.lbl_album_description
                intros.isNotEmpty() || intro?.kind == DoujinSectionKind.CAST ->
                    R.string.lbl_album_character_intro
                else -> R.string.lbl_album_description
            }
        )
        content.albumIntroLang.isVisible = switchable
        content.albumIntroLang.setText(
            if (japanese) R.string.lbl_doujin_lang_zh else R.string.lbl_doujin_lang_ja
        )
        content.albumIntroLang.setOnClickListener {
            introInJapanese = !introInJapanese
            bindAlbumIntro(meta)
        }
        content.albumReadFull.setOnClickListener(
            if (meta != null)
                View.OnClickListener {
                    DoujinTextDialogFragment.show(childFragmentManager, meta, japanese)
                }
            else null
        )
    }

    /**
     * 专辑页副标题就是社团那一行——本页版式已固定为「人物 → 专辑名 → CV → 社团」： CV 由上方独立的 [album_cv] 行（见 [bindCvLine]）承担，副标题再写一遍
     * CV 就成了两行 CV。
     *
     * 社团名优先取 dlsite 记录的官方社团（[DoujinAggregator.circleOf]），再退标签派生的
     * albumArtist：手机端用作品号抓取的专辑往往还没写出社团实体，只有记录里有名字， 不从这里取就会回落成 RJ 号；实在没有社团的普通专辑才退到 album.artists。
     *
     * updateAlbum 与 bindDoujinCard 都会写副标题，后者覆盖前者——两处共用本函数，避免口径不一。
     */
    private fun applyAlbumSubhead(album: Album, subhead: android.widget.TextView) {
        val ctx = subhead.context
        val circleArtist = (album as? WebDavAlbum)?.albumArtist
        val circleName =
            (DoujinAggregator.circleOf(album) ?: circleArtist?.name?.resolve(ctx))?.trim()?.takeIf {
                it.isNotEmpty()
            }
        val circleOwner = circleArtist ?: circleName?.let { findByName(it) }

        // 每次重绑都可能换分支，先把上一轮留下的点击方式清干净
        subhead.setOnClickListener(null)
        subhead.movementMethod = null

        when {
            !circleName.isNullOrBlank() -> {
                subhead.text = circleName
                if (circleOwner != null) {
                    subhead.setOnClickListener { openCircleAlbums(circleOwner) }
                }
            }
            album.artists.isNotEmpty() -> {
                subhead.text = album.artists.resolveNames(ctx)
                subhead.setOnClickListener { detailModel.showArtist(album) }
            }
            else -> subhead.text = ""
        }
        updateCastRowVisibility()
    }

    /**
     * 社团名点开社团页。社团只登记在 library.albumArtists 里，交给 [DetailViewModel.showArtist] 会被艺术家详情页的 findArtist
     * 查空并立刻退回，未消费的跳转命令又让本页反复重发， 于是滑动和返回全部失灵。
     */
    private fun openCircleAlbums(circle: Artist?) {
        if (circle == null) return
        findNavController()
            .navigateDetailDeduplicated(
                AlbumDetailFragmentDirections.showAlbumArtist(circle.uid),
                R.id.album_artist_detail_fragment,
                "albumArtistUid",
                circle.uid,
            )
    }

    /** 标签里没记社团、或社团写法与记录不同时，按姓名在社团列表里再认一次 */
    private fun findByName(name: String): Artist? {
        val key = normalizeCircleKey(name)
        if (key.isBlank()) return null
        val context = requireContext()
        return musicRepository.library?.albumArtists?.firstOrNull {
            normalizeCircleKey(it.name.resolve(context)) == key
        }
    }

    /** CV 行按姓名逐个建链接：认得出的点开该 CV 的全部专辑，认不出的保持普通文本， 免得留下点了没反应的入口。 */
    private fun bindCvLine(meta: DoujinMeta?) {
        val cv = requireNotNull(albumContent).albumCv
        val names =
            meta
                ?.cv
                .orEmpty()
                .flatMap { CV_NAME_SPLIT.split(it) }
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { personIdentityKey(it) }
        cv.isVisible = names.isNotEmpty()
        if (names.isEmpty()) {
            cv.text = null
            cv.movementMethod = null
            updateCastRowVisibility()
            return
        }
        // 用占位符取出本地化前缀，格式串里的名字部分改成自己拼的 spannable
        val label = getString(R.string.fmt_album_cv, NAME_MARK).substringBefore(NAME_MARK)
        val context = requireContext()
        val artists = musicRepository.library?.artists.orEmpty()
        val builder = SpannableStringBuilder(label)
        for ((index, name) in names.withIndex()) {
            if (index > 0) {
                builder.append(" / ")
            }
            val key = normalizeCircleKey(name)
            val artist = artists.firstOrNull { normalizeCircleKey(it.name.resolve(context)) == key }
            val start = builder.length
            builder.append(name)
            if (artist == null) continue
            builder.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        detailModel.showArtist(artist)
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        // 整行本来就是主色，再画下划线只会让 CV 行看着像一排链接
                        ds.isUnderlineText = false
                    }
                },
                start,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        cv.text = builder
        cv.movementMethod = LinkMovementMethod.getInstance()
        updateCastRowVisibility()
    }

    private data class ResolvedOfficialWork(
        val work: DoujinSeriesWork,
        val local: Pair<Album, DoujinMeta>?,
        val dedupKey: String,
        val allIds: Set<String>,
    )

    private sealed interface RelatedCardItem {
        val stableKey: String
        val coverKey: String

        fun hasSameContentAs(other: RelatedCardItem): Boolean

        data class Official(val resolved: ResolvedOfficialWork) : RelatedCardItem {
            override val stableKey: String
                get() = resolved.dedupKey

            override val coverKey: String
                get() =
                    resolved.local?.first?.uid?.toString()?.let { "local:$it" }
                        ?: "remote:${resolved.work.coverUrl.trim()}"

            override fun hasSameContentAs(other: RelatedCardItem): Boolean {
                if (other !is Official) return false
                val a = resolved
                val b = other.resolved
                val aTitle = a.local?.second?.title?.ifBlank { a.work.title } ?: a.work.title
                val bTitle = b.local?.second?.title?.ifBlank { b.work.title } ?: b.work.title
                val aDate = a.local?.second?.releaseDate ?: a.work.releaseDate
                val bDate = b.local?.second?.releaseDate ?: b.work.releaseDate
                val aPid = a.local?.second?.productId?.ifBlank { a.work.productId } ?: a.work.productId
                val bPid = b.local?.second?.productId?.ifBlank { b.work.productId } ?: b.work.productId
                return (a.local?.first?.uid == b.local?.first?.uid) &&
                    coverKey == other.coverKey &&
                    aTitle == bTitle &&
                    aDate == bDate &&
                    aPid == bPid
            }
        }

        data class Local(
            val album: Album,
            val meta: DoujinMeta,
            val isCurrent: Boolean,
        ) : RelatedCardItem {
            override val stableKey: String
                get() = "local:${album.uid}"

            override val coverKey: String
                get() = "local:${album.uid}"

            override fun hasSameContentAs(other: RelatedCardItem): Boolean {
                if (other !is Local) return false
                return album.uid == other.album.uid &&
                    meta.title == other.meta.title &&
                    meta.releaseDate == other.meta.releaseDate &&
                    meta.productId == other.meta.productId &&
                    isCurrent == other.isCurrent
            }
        }
    }

    private inner class RelatedWorkShelfAdapter(
        initialItems: List<RelatedCardItem>,
        private val cardWidthPx: Int,
        private val marginEndPx: Int,
    ) : RecyclerView.Adapter<RelatedWorkShelfAdapter.CardViewHolder>() {

        private var items: List<RelatedCardItem> = initialItems
        private val badgeBgColor = android.graphics.Color.argb(184, 20, 20, 24)
        private val badgeRadius = 999f * resources.displayMetrics.density

        inner class CardViewHolder(val binding: ItemDetailAlbumCardBinding) :
            RecyclerView.ViewHolder(binding.root) {
            var boundCoverKey: String? = null
        }

        fun submitItems(newItems: List<RelatedCardItem>) {
            val oldItems = items
            if (
                oldItems.size == newItems.size &&
                    oldItems.indices.all { i ->
                        oldItems[i].stableKey == newItems[i].stableKey &&
                            oldItems[i].hasSameContentAs(newItems[i])
                    }
            ) {
                items = newItems
                return
            }
            val diff =
                DiffUtil.calculateDiff(
                    object : DiffUtil.Callback() {
                        override fun getOldListSize(): Int = oldItems.size

                        override fun getNewListSize(): Int = newItems.size

                        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                            oldItems[oldPos].stableKey == newItems[newPos].stableKey

                        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                            oldItems[oldPos].hasSameContentAs(newItems[newPos])
                    },
                    false,
                )
            items = newItems
            diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder {
            val binding = ItemDetailAlbumCardBinding.inflate(layoutInflater, parent, false)
            binding.root.layoutParams =
                RecyclerView.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = marginEndPx
                }
            // 固定 2 行标题高度，避免横向滚动不同标题长度的卡片时整个货架高度上下抖动；
            // 禁止子卡片抢占焦点，防止嵌套 RecyclerView 触发外层 detailRecycler 自动跳滚。
            binding.albumTitle.minLines = 2
            binding.root.isFocusable = false
            binding.root.isFocusableInTouchMode = false
            binding.albumCover.setOnArtworkBoundsChanged { bounds, _, _ ->
                binding.albumCoverBadge.translationX = bounds.left
                binding.albumCoverBadge.translationY = bounds.top
            }
            return CardViewHolder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: CardViewHolder, position: Int) {
            val card = holder.binding
            val context = card.root.context
            val item = items[position]
            val styleCoverKey = "${item.coverKey}|${card.albumCover.currentStyleKey}"
            when (item) {
                is RelatedCardItem.Official -> {
                    val work = item.resolved.work
                    val local = item.resolved.local
                    val title = local?.second?.title?.ifBlank { work.title } ?: work.title
                    if (local != null) {
                        card.albumCover.alpha = 1f
                        if (holder.boundCoverKey != styleCoverKey) {
                            card.albumCover.bind(local.first)
                            holder.boundCoverKey = styleCoverKey
                        }
                        card.albumCoverBadge.isVisible = false
                    } else {
                        card.albumCover.alpha = 0.78f
                        if (holder.boundCoverKey != styleCoverKey) {
                            card.albumCover.bindRemoteCover(
                                work.coverUrl,
                                getString(R.string.desc_album_cover, title.ifBlank { work.productId }),
                            )
                            holder.boundCoverKey = styleCoverKey
                        }
                        card.albumCoverBadge.isVisible = true
                        card.albumCoverBadge.text = getString(R.string.lbl_album_not_in_library)
                        if (card.albumCoverBadge.background == null) {
                            card.albumCoverBadge.background =
                                android.graphics.drawable.GradientDrawable().apply {
                                    setColor(badgeBgColor)
                                    cornerRadius = badgeRadius
                                }
                        }
                    }
                    card.albumTitle.text = title.ifBlank { work.productId }
                    card.albumArtist.text =
                        SortBasis.displayStoreDate(local?.second?.releaseDate ?: work.releaseDate)
                    card.albumSubArtist.isVisible = true
                    card.albumSubArtist.text =
                        if (local != null) {
                            local.second.productId.ifBlank { work.productId }
                        } else {
                            "${work.productId} · ${getString(R.string.lbl_album_not_in_library)}"
                        }
                    card.root.setOnClickListener {
                        if (local != null) {
                            detailModel.showAlbum(local.first)
                        } else {
                            openDlsiteWork(work.productId)
                        }
                    }
                }
                is RelatedCardItem.Local -> {
                    card.albumCover.alpha = 1f
                    card.albumCoverBadge.isVisible = false
                    if (holder.boundCoverKey != styleCoverKey) {
                        card.albumCover.bind(item.album)
                        holder.boundCoverKey = styleCoverKey
                    }
                    card.albumTitle.text =
                        item.meta.title.ifBlank { item.album.name.resolve(context) }
                    card.albumArtist.text = SortBasis.displayStoreDate(item.meta.releaseDate)
                    card.albumSubArtist.isVisible = true
                    card.albumSubArtist.text =
                        if (item.isCurrent) {
                            "${getString(R.string.lbl_album_current_work)} · ${item.meta.productId}"
                        } else item.meta.productId
                    card.root.setOnClickListener { detailModel.showAlbum(item.album) }
                }
            }
        }
    }

    private class OfficialShelfHandle(
        val seriesId: String,
        val titleView: TextView,
        val playActionView: TextView,
        val refreshPill: TextView?,
        val adapter: RelatedWorkShelfAdapter,
        var baselineIds: Set<String>,
        var orderedPlayAlbums: List<Album>,
    )

    private val relatedWorksViewPool =
        RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 12) }

    private fun createRelatedShelfRecyclerView(
        items: List<RelatedCardItem>
    ): Pair<RecyclerView, RelatedWorkShelfAdapter> {
        val context = requireContext()
        val density = resources.displayMetrics.density
        val cardWidthPx = (152 * density).toInt()
        val marginEndPx = (6 * density).toInt()
        val shelfAdapter = RelatedWorkShelfAdapter(items, cardWidthPx, marginEndPx)
        val recycler =
            RecyclerView(context).apply {
                layoutManager =
                    LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false).apply {
                        initialPrefetchItemCount = 4
                    }
                setRecycledViewPool(relatedWorksViewPool)
                isHorizontalScrollBarEnabled = false
                isNestedScrollingEnabled = false
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                overScrollMode = View.OVER_SCROLL_NEVER
                itemAnimator = null
                adapter = shelfAdapter
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
            }
        return recycler to shelfAdapter
    }

    private data class RelatedWorksPrepared(
        val seriesIndex: org.oxycblt.auxio.webdav.doujin.SeriesIndex,
        val resolvedSeries: org.oxycblt.auxio.webdav.doujin.ResolvedAlbumSeries?,
        val albums: List<Pair<Album, DoujinMeta>>,
        val relations: AlbumWorkRelations,
        val officialSeriesId: String,
        val hasFreshOfficialCache: Boolean,
        val mergedOfficialSeriesWorks: List<DoujinSeriesWork>,
        val officialWorks: List<ResolvedOfficialWork>,
        val officialIds: Set<String>,
    )

    private fun clearRelatedWorksUi(content: ViewAlbumDetailContentBinding) {
        content.albumRelatedWorks.removeAllViews()
        content.albumRelatedWorks.isVisible = false
        content.albumSeries.isVisible = false
        relatedWorksRenderedAlbumUid = null
        officialShelfHandle = null
        secondaryShelvesSignature = null
    }

    private fun bindRelatedWorks(album: Album, meta: DoujinMeta?) {
        relatedWorksJob?.cancel()
        relatedWorksJob = null
        val content = requireNotNull(albumContent)
        if (meta == null) {
            clearRelatedWorksUi(content)
            return
        }
        // 同专辑刷新（后台名册更新、点「检查更新」、修改实付等）绝不先清空塌陷，
        // 保留屏幕上的系列货架直到后台重算完毕后原地 DiffUtil 刷新。
        if (relatedWorksRenderedAlbumUid != album.uid) {
            clearRelatedWorksUi(content)
        }
        val repoAlbums = musicRepository.library?.albums
        relatedWorksJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val prepared =
                    withContext(Dispatchers.Default) {
                        computeRelatedWorks(album, meta, repoAlbums)
                    }
                if (!isAdded || albumContent == null || detailModel.currentAlbum.value?.uid != album.uid) {
                    return@launch
                }
                renderRelatedWorks(album, meta, prepared)
            }
    }

    private fun computeRelatedWorks(
        album: Album,
        meta: DoujinMeta,
        repoAlbums: Collection<Album>?,
    ): RelatedWorksPrepared {
        // 尽量直接传 library.albums 原集合，保证 100% 命中 SeriesResolver 全库缓存且免去列表拷贝
        val libraryAlbums: Collection<Album> =
            when {
                repoAlbums == null || repoAlbums.isEmpty() -> listOf(album)
                repoAlbums.any { it.uid == album.uid } -> repoAlbums
                else -> (listOf(album) + repoAlbums).distinctBy { it.uid }
            }
        val seriesIndex = SeriesResolver.resolveIndex(libraryAlbums)
        val resolvedSeries = seriesIndex.seriesOf(album)
        val albums =
            libraryAlbums
                .mapNotNull { candidate ->
                    DoujinAggregator.metaOf(candidate)?.let { candidate to it }
                }
                .distinctBy { it.second.productId }
                .sortedBy { (candidate, candidateMeta) ->
                    (seriesIndex.japaneseReleaseDateOf(candidate) ?: candidateMeta.releaseDate).ifBlank {
                        "9999"
                    }
                }
        val relations = albumWorkRelations(meta, albums.map { it.second })
        val localByProductId = albums.associateBy { it.second.productId.uppercase() }
        // 建立全身份（productId / origProductId / rjAliases / editionTargetId）到库内专辑的映射，
        // 以及同社团去语言前缀标题映射与同系列分部+序号映射，确保“买了中文版时，官方名册里的日文版自动归并到已入库作品”。
        val localByIdentity = LinkedHashMap<String, Pair<Album, DoujinMeta>>()
        val localByCanonicalTitle = LinkedHashMap<String, Pair<Album, DoujinMeta>>()
        val localBySeriesSlot = LinkedHashMap<Pair<Int, Int>, Pair<Album, DoujinMeta>>()
        val currentSeriesKey = resolvedSeries?.key
        for (pair in albums) {
            val (cand, candMeta) = pair
            for (id in seriesIndex.identitiesOf(cand)) {
                localByIdentity.putIfAbsent(id.uppercase(), pair)
            }
            if (candMeta.relationGroupKey.isNotEmpty() && candMeta.title.isNotBlank()) {
                val tk = SeriesResolver.canonicalTitleKey(candMeta.title)
                if (tk.length >= 4) {
                    localByCanonicalTitle.putIfAbsent("${candMeta.relationGroupKey}|$tk", pair)
                }
            }
            if (
                currentSeriesKey != null &&
                    seriesIndex.seriesOf(cand)?.key == currentSeriesKey &&
                    candMeta.title.isNotBlank()
            ) {
                val ord = SeriesResolver.seriesOrdinal(candMeta.title)
                if (ord != Int.MAX_VALUE) {
                    val slot = SeriesResolver.seriesPart(candMeta.title) to ord
                    localBySeriesSlot.putIfAbsent(slot, pair)
                }
            }
        }
        val currentIdentities =
            (seriesIndex.identitiesOf(album) +
                    listOfNotNull(
                        meta.productId.trim().uppercase().takeIf { it.isNotEmpty() },
                        meta.origProductId.trim().uppercase().takeIf { it.isNotEmpty() },
                    ))
                .toSet()
        val currentTitleKey = SeriesResolver.canonicalTitleKey(meta.title)
        val currentSlot =
            SeriesResolver.seriesOrdinal(meta.title)
                .takeIf { it != Int.MAX_VALUE }
                ?.let { SeriesResolver.seriesPart(meta.title) to it }

        fun workAllIds(work: DoujinSeriesWork): List<String> =
            (listOf(work.productId) + work.editionIds)
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()

        fun resolveLocalForOfficialWork(work: DoujinSeriesWork): Pair<Album, DoujinMeta>? {
            val allIds = workAllIds(work)
            // 1. 精确 RJ 号双向匹配（当前 work 的 productId/editionIds ↔ 本库专辑的 productId/origProductId/editionIds）
            for (id in allIds) {
                localByProductId[id]?.let { return it }
                localByIdentity[id]?.let { return it }
            }
            // 2. 仅当早期记录缺失 editionIds 时，才回退到标题/序号兜底匹配
            if (work.title.isNotBlank()) {
                val tk = SeriesResolver.canonicalTitleKey(work.title)
                if (meta.relationGroupKey.isNotEmpty() && tk.length >= 4) {
                    localByCanonicalTitle["${meta.relationGroupKey}|$tk"]?.let { return it }
                }
                albums
                    .firstOrNull { (_, candMeta) ->
                        candMeta.title.isNotBlank() &&
                            SeriesResolver.titlesRepresentSameWork(candMeta.title, work.title)
                    }
                    ?.let { return it }
                val ord = SeriesResolver.seriesOrdinal(work.title)
                if (ord != Int.MAX_VALUE) {
                    val slot = SeriesResolver.seriesPart(work.title) to ord
                    localBySeriesSlot[slot]?.let { return it }
                }
            }
            return null
        }

        val officialSeriesId =
            (resolvedSeries?.officialSeriesId?.ifBlank { null } ?: meta.seriesId).trim().uppercase()
        val hasFreshOfficialCache =
            officialSeriesId.isEmpty() || seriesRosterCache.hasFreshCache(officialSeriesId)
        val mergedOfficialSeriesWorks =
            if (officialSeriesId.isNotEmpty()) {
                seriesRosterCache.mergeWorks(officialSeriesId, meta.seriesWorks)
            } else {
                meta.seriesWorks
            }
        val nonCompilationCount =
            mergedOfficialSeriesWorks.count { !SeriesRosterCache.isCompilationBundleTitle(it.title) } +
                if (!SeriesRosterCache.isCompilationBundleTitle(meta.title)) 1 else 0
        val officialCandidates =
            mergedOfficialSeriesWorks.mapNotNull { work ->
                val allIds = workAllIds(work)
                val pid = allIds.firstOrNull().orEmpty()
                if (allIds.any { it in currentIdentities }) return@mapNotNull null
                val tk = SeriesResolver.canonicalTitleKey(work.title)
                if (currentTitleKey.length >= 4 && tk == currentTitleKey) return@mapNotNull null
                if (
                    meta.title.isNotBlank() &&
                        work.title.isNotBlank() &&
                        SeriesResolver.titlesRepresentSameWork(meta.title, work.title)
                ) {
                    return@mapNotNull null
                }
                val workSlot =
                    SeriesResolver.seriesOrdinal(work.title)
                        .takeIf { it != Int.MAX_VALUE }
                        ?.let { SeriesResolver.seriesPart(work.title) to it }
                if (currentSlot != null && workSlot == currentSlot) return@mapNotNull null
                val local = resolveLocalForOfficialWork(work)
                if (local != null && local.first.uid == album.uid) return@mapNotNull null
                // 未入库且显式标注为外语/中文译制版的条目不作为独立未入库卡片展示（兜底早期无 editionIds 的旧名册）
                if (local == null && SeriesResolver.isForeignEditionTitle(work.title)) {
                    return@mapNotNull null
                }
                // 系列已有 ≥2 部常规单卷时，未入库的合集/总集篇/套装包不作为杂乱未入库卡重复展示（已入库仍正常显示）
                if (
                    local == null &&
                        nonCompilationCount >= 2 &&
                        SeriesRosterCache.isCompilationBundleTitle(work.title)
                ) {
                    return@mapNotNull null
                }
                val dedupKey =
                    when {
                        local != null -> "uid:${local.first.uid}"
                        work.editionIds.isNotEmpty() -> "ed:${allIds.min()}"
                        workSlot != null -> "slot:${workSlot.first}:${workSlot.second}"
                        tk.length >= 4 -> "title:$tk"
                        else -> "pid:$pid"
                    }
                ResolvedOfficialWork(work, local, dedupKey, allIds.toSet())
            }
        val deduplicatedOfficial = LinkedHashMap<String, ResolvedOfficialWork>()
        fun mergeOfficialCollision(
            existing: ResolvedOfficialWork,
            incoming: ResolvedOfficialWork,
        ): ResolvedOfficialWork {
            val mergedIds = existing.allIds + incoming.allIds
            val mergedEditions =
                (existing.work.editionIds + incoming.work.editionIds + mergedIds).distinct()
            val winner =
                when {
                    existing.local == null && incoming.local != null -> incoming
                    existing.local != null && incoming.local == null -> existing
                    existing.local == null &&
                        incoming.local == null &&
                        SeriesRosterCache.isBetterCanonicalWork(incoming.work, existing.work) ->
                        incoming
                    else -> existing
                }
            val loser = if (winner === incoming) existing else incoming
            val mergedWork =
                winner.work.copy(
                    title = winner.work.title.ifBlank { loser.work.title },
                    releaseDate = winner.work.releaseDate.ifBlank { loser.work.releaseDate },
                    coverUrl = winner.work.coverUrl.ifBlank { loser.work.coverUrl },
                    editionIds = mergedEditions,
                )
            return winner.copy(work = mergedWork, allIds = mergedIds)
        }
        for (item in officialCandidates) {
            val prev = deduplicatedOfficial[item.dedupKey]
            if (prev != null) {
                deduplicatedOfficial[item.dedupKey] = mergeOfficialCollision(prev, item)
                continue
            }
            // 按精确 editionIds 集合重叠去重，其次才按模糊标题兜底去重（已入库优先，同为未入库时日文原版优先）
            val matchedKey =
                deduplicatedOfficial.entries
                    .firstOrNull { (_, existing) ->
                        item.allIds.any { it in existing.allIds } ||
                            SeriesResolver.titlesRepresentSameWork(existing.work.title, item.work.title)
                    }
                    ?.key
            if (matchedKey != null) {
                val existing = deduplicatedOfficial.getValue(matchedKey)
                deduplicatedOfficial[matchedKey] = mergeOfficialCollision(existing, item)
            } else {
                deduplicatedOfficial[item.dedupKey] = item
            }
        }
        val officialWorks =
            deduplicatedOfficial.values.sortedBy { item ->
                val localDate =
                    item.local
                        ?.let { (cand, _) -> seriesIndex.japaneseReleaseDateOf(cand) }
                        .orEmpty()
                seriesOrderKey(item.work.title, localDate.ifBlank { item.work.releaseDate })
            }
        val officialIds =
            buildSet {
                if (officialWorks.isNotEmpty()) {
                    add(meta.productId)
                }
                for (item in officialWorks) {
                    add(item.work.productId)
                    item.local?.second?.productId?.let { add(it) }
                }
            }
        return RelatedWorksPrepared(
            seriesIndex = seriesIndex,
            resolvedSeries = resolvedSeries,
            albums = albums,
            relations = relations,
            officialSeriesId = officialSeriesId,
            hasFreshOfficialCache = hasFreshOfficialCache,
            mergedOfficialSeriesWorks = mergedOfficialSeriesWorks,
            officialWorks = officialWorks,
            officialIds = officialIds,
        )
    }

    private fun renderRelatedWorks(
        album: Album,
        meta: DoujinMeta,
        prepared: RelatedWorksPrepared,
    ) {
        val content = albumContent ?: return
        val seriesIndex = prepared.seriesIndex
        val resolvedSeries = prepared.resolvedSeries
        val albums = prepared.albums
        val relations = prepared.relations
        val officialSeriesId = prepared.officialSeriesId
        val hasFreshOfficialCache = prepared.hasFreshOfficialCache
        val mergedOfficialSeriesWorks = prepared.mergedOfficialSeriesWorks
        val officialWorks = prepared.officialWorks
        val officialIds = prepared.officialIds

        val seriesTitle = resolvedSeries?.name?.ifBlank { null } ?: meta.effectiveSeriesName
        if (seriesTitle.isNotBlank()) {
            val formatRes =
                when (resolvedSeries?.confidence) {
                    SeriesConfidence.MANUAL_OVERRIDE -> R.string.fmt_album_series_custom
                    SeriesConfidence.INFERRED -> R.string.fmt_album_series_inferred
                    else ->
                        if (meta.seriesOverride.isNotBlank()) R.string.fmt_album_series_custom
                        else R.string.fmt_album_series
                }
            content.albumSeries.text = getString(formatRes, seriesTitle)
            content.albumSeries.isVisible = true
            content.albumSeries.isClickable = true
            content.albumSeries.isFocusable = true
            content.albumSeries.setOnClickListener {
                if (content.albumRelatedWorks.isVisible) {
                    val rect = android.graphics.Rect(0, 0, content.albumRelatedWorks.width, content.albumRelatedWorks.height)
                    content.albumRelatedWorks.requestRectangleOnScreen(rect, false)
                } else {
                    showSeriesDialog(album)
                }
            }
            content.albumSeries.setOnLongClickListener {
                showSeriesDialog(album)
                true
            }
        } else {
            content.albumSeries.isVisible = false
        }

        fun orderedPlayableSeriesAlbums(seriesAlbums: List<Album>): List<Album> {
            val deduped =
                seriesIndex.deduplicateCanonicalWorks(
                    seriesAlbums,
                    preferredUid = album.uid.toString(),
                )
            if (deduped.size < 2) return emptyList()
            return deduped.sortedBy { cand ->
                val candMeta = DoujinAggregator.metaOf(cand)
                val title = candMeta?.title?.ifBlank { null } ?: cand.name.resolve(requireContext())
                val jpDate =
                    seriesIndex.japaneseReleaseDateOf(cand).orEmpty().ifBlank {
                        candMeta?.releaseDate.orEmpty()
                    }
                seriesOrderKey(title, jpDate)
            }
        }

        val visibleInferredIds =
            (relations.seriesIds - officialIds).let { visible ->
                if (visible.isEmpty() || visible.all { it == meta.productId }) emptySet() else visible
            }
        val visibleCharacterIds = relations.otherCharacterIds - officialIds
        val nextSecondarySignature =
            buildString {
                append(visibleInferredIds.sorted().joinToString(","))
                append('|')
                append(visibleCharacterIds.sorted().joinToString(","))
            }

        val baselineIds =
            (mergedOfficialSeriesWorks.map { it.productId } + meta.productId)
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .toSet()

        val existingOfficial = officialShelfHandle
        val canUpdateInPlace =
            relatedWorksRenderedAlbumUid == album.uid &&
                secondaryShelvesSignature == nextSecondarySignature &&
                ((officialWorks.isNotEmpty() &&
                    existingOfficial != null &&
                    existingOfficial.seriesId == officialSeriesId) ||
                    (officialWorks.isEmpty() && existingOfficial == null))

        if (canUpdateInPlace) {
            if (existingOfficial != null) {
                existingOfficial.baselineIds = baselineIds
                val nextTitle = getString(R.string.fmt_album_official_series_works, officialWorks.size)
                if (existingOfficial.titleView.text?.toString() != nextTitle) {
                    existingOfficial.titleView.text = nextTitle
                }
                existingOfficial.refreshPill?.apply {
                    tag = false
                    alpha = 1f
                    val idleLabel = getString(R.string.action_series_check_update)
                    if (text?.toString() != idleLabel) {
                        text = idleLabel
                    }
                }
                val ordered =
                    orderedPlayableSeriesAlbums(
                        listOf(album) + officialWorks.mapNotNull { it.local?.first }
                    )
                existingOfficial.orderedPlayAlbums = ordered
                val showPlay = ordered.isNotEmpty()
                if (existingOfficial.playActionView.isVisible != showPlay) {
                    existingOfficial.playActionView.isVisible = showPlay
                }
                existingOfficial.adapter.submitItems(
                    officialWorks.map { RelatedCardItem.Official(it) }
                )
            }
        } else {
            content.albumRelatedWorks.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            content.albumRelatedWorks.removeAllViews()
            content.albumRelatedWorks.isVisible = false
            officialShelfHandle = null

            /** A drama series is one long listen; letting it play through beats tapping each work. */
            fun addSeriesPlayAction(shelf: LinearLayout, seriesAlbums: List<Album>) {
                val ordered = orderedPlayableSeriesAlbums(seriesAlbums)
                if (ordered.isEmpty()) return
                val context = requireContext()
                val spacing = (12 * resources.displayMetrics.density).toInt()
                shelf.addView(
                    TextView(context).apply {
                        setTextAppearance(R.style.TextAppearance_Auxio_LabelLarge_Emphasized)
                        setTextColor(context.getAttrColorCompat(AppCompatR.attr.colorPrimary))
                        text = getString(R.string.action_play_series)
                        setPadding(0, 0, 0, spacing)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { playSeriesInOrder(ordered) }
                    }
                )
            }

            fun styleSeriesActionPill(view: TextView, emphasized: Boolean) {
                val context = requireContext()
                val density = resources.displayMetrics.density
                val bgColor =
                    context
                        .getAttrColorCompat(
                            if (emphasized) com.google.android.material.R.attr.colorPrimaryContainer
                            else com.google.android.material.R.attr.colorSurfaceContainerHigh
                        )
                        .defaultColor
                val strokeColor =
                    context
                        .getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                        .defaultColor
                val fgColor =
                    context.getAttrColorCompat(
                        if (emphasized) AppCompatR.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                view.setTextColor(fgColor)
                view.background =
                    android.graphics.drawable.GradientDrawable().apply {
                        setColor(bgColor)
                        if (!emphasized) setStroke((1 * density).toInt().coerceAtLeast(1), strokeColor)
                        cornerRadius = 999f * density
                    }
            }

            fun addOfficialShelf(works: List<ResolvedOfficialWork>) {
                if (works.isEmpty()) return
                val context = requireContext()
                val density = resources.displayMetrics.density
                val spacing = (12 * density).toInt()
                val shelf = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val headerRow =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(0, spacing * 2, 0, spacing / 2)
                    }
                val titleView =
                    TextView(context).apply {
                        setTextAppearance(R.style.TextAppearance_Auxio_TitleSmall_Emphasized)
                        setTextColor(
                            context.getAttrColorCompat(
                                com.google.android.material.R.attr.colorSecondary
                            )
                        )
                        text = getString(R.string.fmt_album_official_series_works, works.size)
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                headerRow.addView(titleView)
                var refreshPillView: TextView? = null
                if (officialSeriesId.isNotEmpty()) {
                    val padH = (10 * density).toInt()
                    val padV = (4 * density).toInt()

                    val followPill =
                        TextView(context).apply {
                            setTextAppearance(R.style.TextAppearance_Auxio_LabelSmall)
                            setPadding(padH, padV, padH, padV)
                            isClickable = true
                            isFocusable = false
                            isFocusableInTouchMode = false
                            val following = newReleaseTracker.isFollowingSeries(officialSeriesId)
                            text =
                                getString(
                                    if (following) R.string.action_series_following
                                    else R.string.action_series_follow
                                )
                            styleSeriesActionPill(this, following)
                            setOnClickListener {
                                val currentBaseline = officialShelfHandle?.baselineIds ?: baselineIds
                                val nowFollowing =
                                    newReleaseTracker.toggleFollowSeries(
                                        officialSeriesId,
                                        seriesTitle.ifBlank { officialSeriesId },
                                        currentBaseline,
                                    )
                                text =
                                    getString(
                                        if (nowFollowing) R.string.action_series_following
                                        else R.string.action_series_follow
                                    )
                                styleSeriesActionPill(this, nowFollowing)
                                context.showToast(
                                    if (nowFollowing) R.string.msg_series_followed
                                    else R.string.msg_series_unfollowed
                                )
                            }
                        }
                    headerRow.addView(
                        followPill,
                        LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { marginStart = (6 * density).toInt() },
                    )

                    val refreshPill =
                        TextView(context).apply {
                            setTextAppearance(R.style.TextAppearance_Auxio_LabelSmall)
                            setPadding(padH, padV, padH, padV)
                            isClickable = true
                            isFocusable = false
                            isFocusableInTouchMode = false
                            tag = false
                            text = getString(R.string.action_series_check_update)
                            styleSeriesActionPill(this, emphasized = false)
                            setOnClickListener {
                                if (tag == true) return@setOnClickListener
                                tag = true
                                alpha = 0.6f
                                text = getString(R.string.action_series_checking)
                                val currentBaseline = officialShelfHandle?.baselineIds ?: baselineIds
                                viewLifecycleOwner.lifecycleScope.launch {
                                    val res =
                                        seriesRosterCache.refreshSeries(
                                            seriesId = officialSeriesId,
                                            existingIds = currentBaseline,
                                            force = true,
                                        )
                                    val ctx = this@AlbumDetailFragment.context ?: return@launch
                                    when (res) {
                                        is SeriesRosterCache.RefreshResult.Updated -> {
                                            ctx.showToast(
                                                getString(R.string.fmt_series_new_found, res.addedCount)
                                            )
                                            if (detailModel.currentAlbum.value?.uid == album.uid) {
                                                bindRelatedWorks(album, DoujinAggregator.metaOf(album))
                                            }
                                        }
                                        is SeriesRosterCache.RefreshResult.UpToDate -> {
                                            ctx.showToast(R.string.msg_series_up_to_date)
                                            if (detailModel.currentAlbum.value?.uid == album.uid) {
                                                bindRelatedWorks(album, DoujinAggregator.metaOf(album))
                                            } else {
                                                tag = false
                                                alpha = 1f
                                                text = getString(R.string.action_series_check_update)
                                            }
                                        }
                                        SeriesRosterCache.RefreshResult.Cooldown -> {
                                            ctx.showToast(R.string.msg_series_check_cooldown)
                                            tag = false
                                            alpha = 1f
                                            text = getString(R.string.action_series_check_update)
                                        }
                                        SeriesRosterCache.RefreshResult.Failed -> {
                                            ctx.showToast(R.string.msg_series_check_failed)
                                            tag = false
                                            alpha = 1f
                                            text = getString(R.string.action_series_check_update)
                                        }
                                    }
                                }
                            }
                        }
                    refreshPillView = refreshPill
                    headerRow.addView(
                        refreshPill,
                        LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                            .apply { marginStart = (6 * density).toInt() },
                    )
                }
                shelf.addView(headerRow)
                // 顺序连播必须包含当前正在浏览的作品本身 + 货架中所有已入库作品
                val ordered =
                    orderedPlayableSeriesAlbums(listOf(album) + works.mapNotNull { it.local?.first })
                val playActionView =
                    TextView(context).apply {
                        setTextAppearance(R.style.TextAppearance_Auxio_LabelLarge_Emphasized)
                        setTextColor(context.getAttrColorCompat(AppCompatR.attr.colorPrimary))
                        text = getString(R.string.action_play_series)
                        setPadding(0, 0, 0, spacing)
                        isClickable = true
                        isFocusable = false
                        isFocusableInTouchMode = false
                        isVisible = ordered.isNotEmpty()
                        setOnClickListener {
                            val currentOrdered = officialShelfHandle?.orderedPlayAlbums ?: ordered
                            if (currentOrdered.isNotEmpty()) {
                                playSeriesInOrder(currentOrdered)
                            }
                        }
                    }
                shelf.addView(playActionView)
                val (recycler, shelfAdapter) =
                    createRelatedShelfRecyclerView(works.map { RelatedCardItem.Official(it) })
                shelf.addView(recycler)
                content.albumRelatedWorks.addView(shelf)
                content.albumRelatedWorks.isVisible = true
                officialShelfHandle =
                    OfficialShelfHandle(
                        seriesId = officialSeriesId,
                        titleView = titleView,
                        playActionView = playActionView,
                        refreshPill = refreshPillView,
                        adapter = shelfAdapter,
                        baselineIds = baselineIds,
                        orderedPlayAlbums = ordered,
                    )
            }

            fun addShelf(
                ids: Set<String>,
                title: Int,
                skipIds: Set<String> = emptySet(),
                playSeries: Boolean = false,
            ) {
                val visible = ids - skipIds
                if (visible.isEmpty()) return
                if (playSeries && visible.all { it == meta.productId }) return
                val shown =
                    albums
                        .filter { it.second.productId in visible }
                        .let { works ->
                            if (playSeries) {
                                works.sortedBy { (cand, candMeta) ->
                                    val jpDate =
                                        seriesIndex.japaneseReleaseDateOf(cand).orEmpty().ifBlank {
                                            candMeta.releaseDate
                                        }
                                    seriesOrderKey(candMeta.title, jpDate)
                                }
                            } else works
                        }
                val context = requireContext()
                val spacing = (12 * resources.displayMetrics.density).toInt()
                val shelf = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                shelf.addView(
                    TextView(context).apply {
                        setTextAppearance(R.style.TextAppearance_Auxio_TitleSmall_Emphasized)
                        setTextColor(
                            context.getAttrColorCompat(
                                com.google.android.material.R.attr.colorSecondary
                            )
                        )
                        text = getString(title, visible.size)
                        setPadding(0, spacing * 2, 0, spacing)
                    }
                )
                if (playSeries) {
                    addSeriesPlayAction(shelf, shown.map { it.first })
                }
                val (recycler, _) =
                    createRelatedShelfRecyclerView(
                        shown.map { (related, relatedMeta) ->
                            RelatedCardItem.Local(
                                album = related,
                                meta = relatedMeta,
                                isCurrent = relatedMeta.productId == meta.productId,
                            )
                        }
                    )
                shelf.addView(recycler)
                content.albumRelatedWorks.addView(shelf)
                content.albumRelatedWorks.isVisible = true
            }
            addOfficialShelf(officialWorks)
            addShelf(
                relations.seriesIds,
                R.string.fmt_album_series_works,
                skipIds = officialIds,
                playSeries = true,
            )
            addShelf(
                relations.otherCharacterIds,
                R.string.fmt_album_character_works,
                skipIds = officialIds,
            )
            relatedWorksRenderedAlbumUid = album.uid
            secondaryShelvesSignature = nextSecondarySignature
        }

        // 14 天 TTL + 活跃系列后台限速静默刷新（受全局单并发与每日上限 8 个系列保护）
        val latestKnownDate =
            listOfNotNull(
                    resolvedSeries?.latestJapaneseReleaseDate?.takeIf { it.isNotBlank() },
                    mergedOfficialSeriesWorks.mapNotNull { it.releaseDate.takeIf { d -> d.isNotBlank() } }.maxOrNull(),
                    meta.releaseDate.takeIf { it.isNotBlank() },
                )
                .maxOrNull()
                .orEmpty()
        if (
            officialSeriesId.isNotEmpty() &&
                autoRefreshedSeriesId != officialSeriesId &&
                seriesRosterCache.shouldAutoRefresh(officialSeriesId, latestKnownDate)
        ) {
            autoRefreshedSeriesId = officialSeriesId
            val existingIds = baselineIds
            viewLifecycleOwner.lifecycleScope.launch {
                val res =
                    seriesRosterCache.refreshSeries(
                        seriesId = officialSeriesId,
                        existingIds = existingIds,
                        force = false,
                    )
                if (detailModel.currentAlbum.value?.uid != album.uid) return@launch
                val needsRebind =
                    when (res) {
                        is SeriesRosterCache.RefreshResult.Updated -> true
                        is SeriesRosterCache.RefreshResult.UpToDate -> !hasFreshOfficialCache
                        else -> false
                    }
                if (needsRebind) {
                    bindRelatedWorks(album, DoujinAggregator.metaOf(album))
                }
            }
        }
    }

    /**
     * Play the works of a series back to back, each in its own track order. The shelf is already in
     * the series' own numbering, so the queue reads as the story does.
     */
    private fun playSeriesInOrder(albums: List<Album>) {
        val songs = albums.flatMap { detailModel.albumSongSort.songs(it.songs) }
        if (songs.isEmpty()) return
        playbackModel.play(songs)
    }

    private fun showSeriesDialog(album: Album) {
        val meta = DoujinAggregator.metaOf(album) ?: return
        val repoAlbums = musicRepository.library?.albums
        val libraryAlbums: Collection<Album> =
            when {
                repoAlbums == null || repoAlbums.isEmpty() -> listOf(album)
                repoAlbums.any { it.uid == album.uid } -> repoAlbums
                else -> (listOf(album) + repoAlbums).distinctBy { it.uid }
            }
        val seriesIndex = SeriesResolver.resolveIndex(libraryAlbums)
        val currentResolved = seriesIndex.seriesOf(album)?.name.orEmpty()
        // 优先展示同社团已有系列，再补充全库其他系列
        val sameGroup = meta.relationGroupKey
        val existingSeries =
            seriesIndex.groups
                .sortedWith(
                    compareByDescending<org.oxycblt.auxio.webdav.doujin.ResolvedSeriesGroup> { grp ->
                            sameGroup.isNotEmpty() &&
                                grp.albums.any {
                                    DoujinAggregator.metaOf(it)?.relationGroupKey == sameGroup
                                }
                        }
                        .thenByDescending { it.albums.size }
                )
                .map { it.name }
        DoujinSeriesDialog.show(
            host = this,
            currentOverride = meta.seriesOverride,
            currentResolvedName = currentResolved,
            existingSeries = existingSeries,
            onCommit = { target -> doujinMetaLoader.updateSeriesOverride(album, target) },
            onCommitted = { target, result ->
                val ctx = context ?: return@show
                if (result is DoujinMetaLoader.PaidUpdate.Saved) {
                    ctx.showToast(
                        if (target.isNullOrBlank()) R.string.msg_series_cleared
                        else R.string.msg_series_saved
                    )
                    if (detailModel.currentAlbum.value?.uid == album.uid) {
                        bindDoujinCard(album)
                    }
                } else {
                    ctx.showToast(R.string.msg_series_save_failed)
                }
            },
        )
    }

    /** Open a work the library does not hold. The ID is validated before it reaches an intent. */
    private fun openDlsiteWork(productId: String) {
        if (!DLISTE_PRODUCT_ID.matches(productId)) return
        val url = "https://www.dlsite.com/girls/work/=/product_id/$productId.html"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { L.w(it, "No activity for $url") }
    }

    /** What the same circle contributes across the library, for the card's related-works line. */
    private fun circleSummary(album: Album, meta: DoujinMeta): CircleSummary? {
        val ctx = context ?: return null
        val groupKey = DoujinAggregator.effectiveCircleKeyOf(album, ctx)
        val circleName = DoujinAggregator.effectiveCircleOf(album, ctx)
        if (groupKey.isBlank() || circleName.isBlank()) {
            return null
        }
        val albums = musicRepository.library?.albums ?: return null
        var albumCount = 0
        var spend = 0
        var estimated = 0
        for (candidate in albums) {
            if (DoujinAggregator.effectiveCircleKeyOf(candidate, ctx) != groupKey) continue
            albumCount++
            val m = DoujinAggregator.metaOf(candidate) ?: continue
            val price = m.spendJpy ?: continue
            spend += price
            if (m.spendIsEstimated) estimated++
        }
        return CircleSummary(
            name = circleName,
            albumCount = albumCount,
            spendJpy = spend,
            estimated = estimated > 0,
        )
    }

    private fun formatAlbumDuration(durationMs: Long): String {
        val totalSecs = durationMs / 1000
        val hours = totalSecs / 3600
        val minutes = (totalSecs % 3600) / 60
        return if (hours > 0) {
            "${hours}h ${minutes}min"
        } else {
            "${minutes.coerceAtLeast(1)}min"
        }
    }

    private fun updateList(list: List<Item>) {
        rawAlbumItems = list
        renderAlbumSongList(detailModel.albumSongInstructions.consume())
    }

    private fun initFolderStateForAlbum(album: Album) {
        if (folderAlbumUid == album.uid) return
        folderAlbumUid = album.uid
        currentFolderPath = emptyList()
        currentFolderSongs = emptyList()
        expandedNestedZipSongs.clear()
        zipEncryptedLocked = false

        val firstZipUrl =
            album.songs
                .asSequence()
                .map { it.uri.toString() }
                .firstOrNull { ZipUrl.isZipUrl(it) }
        val archiveUrl = firstZipUrl?.let { ZipUrl.extractRootArchiveUrl(it) }
        currentZipArchiveUrl = archiveUrl
        folderModeAvailable = archiveUrl != null
        folderModeEnabled = archiveUrl != null
        updateFolderBackEnabled(false)

        if (archiveUrl != null && !zipPasswordStore.hasPassword(archiveUrl)) {
            viewLifecycleOwner.lifecycleScope.launch {
                val isEncrypted =
                    withContext(Dispatchers.IO) {
                        runCatching { remoteZipReader.loadIndex(archiveUrl).hasEncryptedEntries }
                            .getOrDefault(false)
                    }
                if (
                    isAdded &&
                        detailModel.currentAlbum.value?.uid == album.uid &&
                        isEncrypted &&
                        !zipPasswordStore.hasPassword(archiveUrl)
                ) {
                    zipEncryptedLocked = true
                    renderAlbumSongList(null)
                }
            }
        }
        // 若内层嵌套压缩包已在本地缓存或为无压缩 STORE，进详情页自动静默展开为真实文件夹视图
        val nestedPlaceholders =
            album.songs
                .distinctBy { it.uri.toString() }
                .filter { song ->
                    val u = song.uri.toString()
                    ZipUrl.isZipUrl(u) && ZipUrl.isZipFileName(ZipUrl.extractEntryPath(u).orEmpty())
                }
        if (nestedPlaceholders.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                for (placeholder in nestedPlaceholders) {
                    val innerUrl = placeholder.uri.toString()
                    val ready =
                        withContext(Dispatchers.IO) {
                            remoteZipReader.isNestedZipReadyInstantly(innerUrl)
                        }
                    if (ready && isAdded && detailModel.currentAlbum.value?.uid == album.uid) {
                        expandNestedZipInAlbum(innerUrl, placeholder, silent = true)
                    }
                }
            }
        }
        if (rawAlbumItems.isNotEmpty()) {
            renderAlbumSongList(null)
        }
        if (archiveUrl != null) {
            probeMissingZipTrackDurations(album, album.songs.toList())
        }
    }

    /**
     * 打开压缩包专辑详情页时，后台拉取缺失时长的 ZIP 音轨头部（WAV 读 64B / MP3·FLAC·M4A·OGG 读前 128KB）
     * 计算精确时长、采样率、码率与格式并实时刷新列表与总时长。
     */
    private fun probeMissingZipTrackDurations(album: Album, songs: List<Song>) {
        val targets =
            songs
                .distinctBy { it.uri.toString() }
                .filterIsInstance<org.oxycblt.auxio.webdav.WebDavSong>()
                .filter { song ->
                    val u = song.uri.toString()
                    song.durationMs <= 0L &&
                        ZipUrl.isZipUrl(u) &&
                        !ZipUrl.isZipFileName(ZipUrl.extractEntryPath(u).orEmpty())
                }
        if (targets.isEmpty()) return

        zipDurationProbeJob?.cancel()
        zipDurationProbeJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val sem = kotlinx.coroutines.sync.Semaphore(3)
                var updatedAny = false
                withContext(Dispatchers.IO) {
                    kotlinx.coroutines.coroutineScope {
                        targets
                            .map { song ->
                                launch {
                                    sem.acquire()
                                    try {
                                        val uriStr = song.uri.toString()
                                        val layerArchive =
                                            ZipUrl.extractArchiveUrl(uriStr) ?: return@launch
                                        val entryPath =
                                            ZipUrl.extractEntryPath(uriStr) ?: return@launch
                                        val index =
                                            runCatching { remoteZipReader.loadIndex(layerArchive) }
                                                .getOrNull() ?: return@launch
                                        val entry = index.findEntry(entryPath) ?: return@launch
                                        if (
                                            entry.encrypted &&
                                                remoteZipReader.resolveSavedPassword(layerArchive) ==
                                                    null
                                        ) {
                                            return@launch
                                        }
                                        val ext =
                                            entry.fileName.substringAfterLast('.', "").lowercase()
                                        val parsed =
                                            remoteZipReader.probeAudioMeta(
                                                archiveUrl = layerArchive,
                                                entry = entry,
                                                zipEntryUrl = uriStr,
                                                parser = zipMetadataParser,
                                            ) ?: return@launch
                                        if (parsed.durationMs > 0L) {
                                            song.durationMs = parsed.durationMs
                                            if (parsed.bitrateKbps > 0) {
                                                song.bitrateKbps = parsed.bitrateKbps
                                            }
                                            if (parsed.sampleRateHz > 0) {
                                                song.sampleRateHz = parsed.sampleRateHz
                                            }
                                            song.audioFormat =
                                                parsed.format?.takeIf { it.isNotBlank() }
                                                    ?: ext.uppercase()
                                            updatedAny = true
                                        } else if (song.audioFormat.isNullOrBlank() && ext.isNotEmpty()) {
                                            song.audioFormat = ext.uppercase()
                                            updatedAny = true
                                        }
                                    } finally {
                                        sem.release()
                                    }
                                }
                            }
                            .forEach { it.join() }
                    }
                }
                if (updatedAny && isAdded && detailModel.currentAlbum.value?.uid == album.uid) {
                    albumListAdapter.notifyDataSetChanged()
                    updateDetailInfoLine(album)
                    if (album is WebDavAlbum) {
                        musicRepository.persistWebDavLibrary()
                    }
                }
            }
    }

    private fun renderAlbumSongList(instructions: org.oxycblt.auxio.list.adapter.UpdateInstructions?) {
        if (!folderModeAvailable) {
            currentFolderSongs = emptyList()
            updateFolderBackEnabled(false)
            albumListAdapter.update(rawAlbumItems, instructions)
            return
        }

        val header =
            AlbumFolderPathHeader(
                segments = currentFolderPath,
                isZip = currentZipArchiveUrl != null,
                isFolderMode = folderModeEnabled,
                isEncryptedLocked = zipEncryptedLocked,
            )

        if (!folderModeEnabled) {
            currentFolderSongs = emptyList()
            updateFolderBackEnabled(false)
            albumListAdapter.update(listOf(header) + rawAlbumItems, instructions)
            return
        }

        val baseSongs = rawAlbumItems.filterIsInstance<Song>().distinctBy { it.uri.toString() }
        val allSongs =
            baseSongs
                .flatMap { song ->
                    expandedNestedZipSongs[song.uri.toString()] ?: listOf(song)
                }
                .distinctBy { it.uri.toString() }
        val songDirs =
            allSongs.map { song ->
                val raw =
                    ZipUrl.extractFullNestedPath(song.uri.toString())
                        ?.trim('/')
                        ?.split('/')
                        ?.dropLast(1)
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()
                song to raw
            }
        val commonPrefixLen = computeCommonDirPrefixLength(songDirs.map { it.second })
        val normalized =
            songDirs.map { (song, dirs) ->
                song to if (commonPrefixLen > 0) dirs.drop(commonPrefixLen) else dirs
            }

        // 若当前路径已失效则回退根目录
        val activePrefix =
            if (
                currentFolderPath.isNotEmpty() &&
                    normalized.none { (_, dirs) -> dirs.startsWithSegments(currentFolderPath) }
            ) {
                currentFolderPath = emptyList()
                emptyList()
            } else {
                currentFolderPath
            }
        updateFolderBackEnabled(activePrefix.isNotEmpty())

        val childFolderCounts = LinkedHashMap<String, Pair<MutableSet<String>, Int>>()
        val nestedArchiveRows = mutableListOf<AlbumFolderEntry>()
        val directSongs = mutableListOf<Song>()

        for ((song, dirs) in normalized) {
            if (!dirs.startsWithSegments(activePrefix)) continue
            val rest = dirs.drop(activePrefix.size)
            if (rest.isEmpty()) {
                val uriStr = song.uri.toString()
                val entryPath = ZipUrl.extractEntryPath(uriStr).orEmpty()
                if (ZipUrl.isZipUrl(uriStr) && ZipUrl.isZipFileName(entryPath)) {
                    val ctx = context
                    val sizeLabel =
                        if (ctx != null && song.size > 0L) {
                            ctx.getString(
                                R.string.msg_zip_tap_to_expand_with_size,
                                Formatter.formatFileSize(ctx, song.size),
                            )
                        } else if (ctx != null) {
                            ctx.getString(R.string.msg_zip_tap_to_expand)
                        } else {
                            ""
                        }
                    nestedArchiveRows.add(
                        AlbumFolderEntry(
                            name = entryPath.substringAfterLast('/'),
                            fullPath = activePrefix,
                            songCount = 0,
                            subFolderCount = 0,
                            customSubtitle = sizeLabel,
                            nestedZipUrl = uriStr,
                        )
                    )
                } else {
                    directSongs.add(song)
                }
            } else {
                val childName = rest.first()
                val prev = childFolderCounts.getOrPut(childName) { LinkedHashSet<String>() to 0 }
                if (rest.size > 1) {
                    prev.first.add(rest[1])
                }
                childFolderCounts[childName] = prev.first to (prev.second + 1)
            }
        }

        val folderItems =
            childFolderCounts.entries
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key })
                .map { (name, counts) ->
                    AlbumFolderEntry(
                        name = name,
                        fullPath = activePrefix + name,
                        songCount = counts.second,
                        subFolderCount = counts.first.size,
                    )
                } + nestedArchiveRows

        currentFolderSongs = directSongs
        val displayItems = ArrayList<Item>(1 + folderItems.size + directSongs.size)
        displayItems.add(header)
        displayItems.addAll(folderItems)
        displayItems.addAll(directSongs)
        albumListAdapter.update(displayItems, null)
    }

    private fun computeCommonDirPrefixLength(dirLists: List<List<String>>): Int {
        if (dirLists.isEmpty()) return 0
        val minLen = dirLists.minOf { it.size }
        if (minLen == 0) return 0
        var prefix = 0
        while (prefix < minLen) {
            val candidate = dirLists[0][prefix]
            if (dirLists.all { it[prefix] == candidate }) {
                prefix++
            } else {
                break
            }
        }
        return prefix
    }

    private fun List<String>.startsWithSegments(prefix: List<String>): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i]) return false
        }
        return true
    }

    override fun onFolderClick(folder: AlbumFolderEntry) {
        val nestedUrl = folder.nestedZipUrl
        if (nestedUrl != null) {
            val placeholder =
                rawAlbumItems.filterIsInstance<Song>().firstOrNull {
                    it.uri.toString() == nestedUrl
                } ?: return
            onRealClick(placeholder)
            return
        }
        currentFolderPath = folder.fullPath
        renderAlbumSongList(null)
    }

    override fun onFolderNavigateUp() {
        if (currentFolderPath.isEmpty()) return
        currentFolderPath = currentFolderPath.dropLast(1)
        renderAlbumSongList(null)
    }

    override fun onToggleFolderMode() {
        folderModeEnabled = !folderModeEnabled
        renderAlbumSongList(null)
    }

    override fun onUnlockEncryptedZip() {
        val archiveUrl = currentZipArchiveUrl ?: return
        showZipUnlockDialog(archiveUrl, onUnlocked = null)
    }

    private fun expandNestedZipInAlbum(
        innerZipUrl: String,
        placeholderSong: Song,
        silent: Boolean = false,
    ) {
        val album = detailModel.currentAlbum.value ?: return
        val ctx = context ?: return
        var expandJob: kotlinx.coroutines.Job? = null
        val progressDialog =
            if (silent) {
                null
            } else {
                val sizeStr =
                    if (placeholderSong.size > 0L) {
                        Formatter.formatFileSize(ctx, placeholderSong.size)
                    } else {
                        ""
                    }
                val density = resources.displayMetrics.density
                val pad = (20 * density).toInt()
                val progressBar =
                    com.google.android.material.progressindicator.LinearProgressIndicator(ctx)
                        .apply { isIndeterminate = true }
                val msgView =
                    TextView(ctx).apply {
                        text =
                            if (sizeStr.isNotEmpty()) {
                                ctx.getString(R.string.msg_zip_expanding_nested_with_size, sizeStr)
                            } else {
                                ctx.getString(R.string.msg_zip_expanding_nested)
                            }
                        setTextAppearance(R.style.TextAppearance_Auxio_BodyMedium)
                        setPadding(0, 0, 0, (12 * density).toInt())
                    }
                val container =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(pad, (12 * density).toInt(), pad, pad / 2)
                        addView(msgView)
                        addView(progressBar)
                    }
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(placeholderSong.name.resolve(ctx))
                    .setView(container)
                    .setCancelable(false)
                    .setNegativeButton(R.string.lbl_cancel) { d, _ ->
                        expandJob?.cancel()
                        d.dismiss()
                    }
                    .show()
            }

        expandJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val audioExts =
                    setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "alac")
                val imageExts = setOf("jpg", "jpeg", "png", "webp")
                val docExts = setOf("pdf", "txt")
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val index = remoteZipReader.loadIndex(innerZipUrl)
                            val naming = org.oxycblt.musikr.tag.interpret.Naming.simple()
                            val cleanEntries =
                                index.entries.filterNot {
                                    it.isDirectory || it.fileName.startsWith("._")
                                }
                            val innerExtras =
                                buildList {
                                    for (entry in cleanEntries) {
                                        val ext =
                                            entry.fileName.substringAfterLast('.', "").lowercase()
                                        val mediaType =
                                            when {
                                                ext in imageExts -> ExtraMediaItem.MediaType.IMAGE
                                                ext == "pdf" -> ExtraMediaItem.MediaType.PDF
                                                ext in docExts -> ExtraMediaItem.MediaType.TXT
                                                else -> null
                                            } ?: continue
                                        add(
                                            ExtraMediaItem(
                                                name = entry.fileName,
                                                uri = Uri.parse(ZipUrl.build(innerZipUrl, entry.path)),
                                                type = mediaType,
                                                sizeBytes = entry.uncompressedSize,
                                                parentDirName = entry.parentDir,
                                            )
                                        )
                                    }
                                }
                            val songs =
                                cleanEntries
                                    .filter { e ->
                                        val ext = e.fileName.substringAfterLast('.', "").lowercase()
                                        ext in audioExts || ext == "zip"
                                    }
                                    .mapIndexed { idx, entry ->
                                        val childUrl = ZipUrl.build(innerZipUrl, entry.path)
                                        val uri = Uri.parse(childUrl)
                                        val ext = entry.fileName.substringAfterLast('.', "").lowercase()
                                        val format =
                                            when (ext) {
                                                "mp3" -> org.oxycblt.musikr.fs.Format.MPEG3
                                                "flac" -> org.oxycblt.musikr.fs.Format.FLAC
                                                "wav" -> org.oxycblt.musikr.fs.Format.Wav
                                                "m4a", "mp4" -> org.oxycblt.musikr.fs.Format.MPEG4(null)
                                                "aac" -> org.oxycblt.musikr.fs.Format.AAC
                                                "ogg" ->
                                                    org.oxycblt.musikr.fs.Format.Ogg(
                                                        org.oxycblt.musikr.fs.Format.Vorbis
                                                    )
                                                "opus" -> org.oxycblt.musikr.fs.Format.Opus
                                                else -> org.oxycblt.musikr.fs.Format.MPEG3
                                            }
                                        val wavMeta =
                                            if (ext == "wav") {
                                                remoteZipReader.probeWavQuickMeta(innerZipUrl, entry)
                                            } else {
                                                null
                                            }
                                        org.oxycblt.auxio.webdav.WebDavSong(
                                            uid =
                                                org.oxycblt.auxio.webdav.createMusicUid(
                                                    's',
                                                    "nested_zip:$childUrl",
                                                ),
                                            name =
                                                naming.name(
                                                    if (ext == "zip") entry.fileName
                                                    else entry.fileName.substringBeforeLast('.'),
                                                    null,
                                                ),
                                            track = idx + 1,
                                            uri = uri,
                                            path =
                                                org.oxycblt.musikr.fs.Path(
                                                    org.oxycblt.musikr.fs.Volume.ThirdParty(uri),
                                                    org.oxycblt.musikr.fs.Components.parseUnix(
                                                        "/${entry.path.trimStart('/')}"
                                                    ),
                                                ),
                                            format = format,
                                            size = entry.uncompressedSize,
                                            durationMs = wavMeta?.first ?: 0L,
                                            album = album,
                                            artists = placeholderSong.artists,
                                            bitrateKbps = wavMeta?.third ?: 320,
                                            sampleRateHz = wavMeta?.second ?: 44100,
                                            cover = placeholderSong.cover,
                                            audioFormat = ext.uppercase(),
                                        )
                                    }
                            songs to innerExtras
                        }
                    }
                progressDialog?.dismiss()
                if (!isAdded) return@launch
                val (innerSongs, innerExtras) =
                    result.getOrElse { err ->
                        if (silent) return@launch
                        val isPwdErr =
                            err is org.oxycblt.auxio.webdav.zip.ZipPasswordException ||
                                err.cause is org.oxycblt.auxio.webdav.zip.ZipPasswordException
                        if (isPwdErr) {
                            val outerUrl = ZipUrl.extractArchiveUrl(innerZipUrl) ?: innerZipUrl
                            remoteZipReader.removePassword(outerUrl)
                            showZipUnlockDialog(outerUrl) {
                                expandNestedZipInAlbum(innerZipUrl, placeholderSong)
                            }
                        } else {
                            val fmtErr =
                                err as? org.oxycblt.auxio.webdav.zip.ZipFormatNotSupportedException
                                    ?: err.cause
                                        as? org.oxycblt.auxio.webdav.zip.ZipFormatNotSupportedException
                            if (fmtErr?.message != null) {
                                context?.showToast(fmtErr.message!!)
                            } else {
                                context?.showToast(R.string.err_zip_open_failed)
                            }
                        }
                        return@launch
                    }
                if (innerExtras.isNotEmpty()) {
                    val mergedExtras =
                        (currentExtraMedia.orEmpty() + innerExtras).distinctBy { it.uri.toString() }
                    currentExtraMedia = mergedExtras
                    if (album is WebDavAlbum) {
                        album.extraMedia = mergedExtras
                    }
                    binding?.detailNormalToolbar?.setMenuItemVisible(R.id.action_extra_media, true)
                    bindExtraSection(album, mergedExtras)
                    updateAlbumTabTitles(
                        innerSongs.size.coerceAtLeast(album.songs.size),
                        mergedExtras.size,
                    )
                }
                if (innerSongs.isEmpty()) {
                    if (innerExtras.isEmpty()) {
                        context?.showToast(R.string.err_zip_open_failed)
                    }
                    return@launch
                }
                expandedNestedZipSongs[innerZipUrl] = innerSongs
                renderAlbumSongList(null)
                if (album is WebDavAlbum) {
                    musicRepository.replaceZipPlaceholderSongs(
                        albumUid = album.uid,
                        placeholderUri = innerZipUrl,
                        expandedSongs = innerSongs,
                        extraMedia = innerExtras,
                    )
                    expandedNestedZipSongs.remove(innerZipUrl)
                }
                probeMissingZipTrackDurations(album, innerSongs)
            }
    }

    private fun showZipUnlockDialog(
        archiveUrl: String,
        targetEntry: org.oxycblt.auxio.webdav.zip.ZipEntryMeta? = null,
        onUnlocked: (() -> Unit)?,
    ) {
        val ctx = context ?: return
        val albumName =
            ZipUrl.extractEntryPath(archiveUrl)?.substringAfterLast('/')
                ?: detailModel.currentAlbum.value?.name?.resolve(ctx)
                ?: archiveUrl.substringAfterLast('/')
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()
        val inputLayout =
            com.google.android.material.textfield.TextInputLayout(
                    ctx,
                    null,
                    com.google.android.material.R.attr.textInputOutlinedStyle,
                )
                .apply {
                    hint = getString(R.string.hint_zip_password)
                    endIconMode =
                        com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
                    val r = 14f * density
                    setBoxCornerRadii(r, r, r, r)
                    setPadding(padH, padV, padH, 0)
                }
        val editText =
            com.google.android.material.textfield.TextInputEditText(inputLayout.context).apply {
                inputType =
                    android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
            }
        inputLayout.addView(editText)

        val dialog =
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.fmt_zip_password_title, albumName))
                .setView(inputLayout)
                .setNegativeButton(R.string.lbl_cancel, null)
                .setPositiveButton(R.string.lbl_unlock, null)
                .create()
        dialog.setOnShowListener {
            val unlockBtn = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            unlockBtn.setOnClickListener {
                val pwd = editText.text?.toString().orEmpty()
                if (pwd.isEmpty()) {
                    inputLayout.error = getString(R.string.err_zip_wrong_password)
                    return@setOnClickListener
                }
                unlockBtn.isEnabled = false
                inputLayout.error = null
                viewLifecycleOwner.lifecycleScope.launch {
                    val verifyResult =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val index = remoteZipReader.loadIndex(archiveUrl)
                                remoteZipReader.verifyPassword(
                                    index,
                                    pwd,
                                    targetEntry = targetEntry,
                                )
                            }
                        }
                    if (!isAdded) return@launch
                    val ok = verifyResult.getOrNull() == true
                    if (ok) {
                        zipPasswordStore.savePassword(archiveUrl, pwd)
                        zipEncryptedLocked = false
                        dialog.dismiss()
                        requireContext().showToast(R.string.msg_zip_unlocked)
                        renderAlbumSongList(null)
                        detailModel.currentAlbum.value?.let { curAlbum ->
                            val allCurrent =
                                (curAlbum.songs + expandedNestedZipSongs.values.flatten())
                                    .distinctBy { it.uri.toString() }
                            probeMissingZipTrackDurations(curAlbum, allCurrent)
                        }
                        onUnlocked?.invoke()
                    } else {
                        unlockBtn.isEnabled = true
                        val err = verifyResult.exceptionOrNull()
                        if (err != null) {
                            L.w(err, "ZIP 密码校验阶段读取归档失败: $archiveUrl")
                            inputLayout.error = getString(R.string.err_zip_unlock_network)
                        } else {
                            inputLayout.error = getString(R.string.err_zip_wrong_password)
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun handleShow(show: Show?) {
        val binding = requireBinding()
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showSong(show.song.uid))
            }

            // Songs should be scrolled to if the album matches, or a new detail
            // fragment should be launched otherwise.
            is Show.SongAlbumDetails -> {
                val currentAlbum = detailModel.currentAlbum.value ?: return
                if (currentAlbum == show.song.album) {
                    L.d("Navigating to a ${show.song} in this album")
                    scrollToAlbumSong(show.song)
                    detailModel.toShow.consume()
                } else {
                    L.d("Navigating to the album of ${show.song}")
                    findNavController()
                        .navigateDetailDeduplicated(
                            AlbumDetailFragmentDirections.showAlbum(show.song.album.uid),
                            R.id.album_detail_fragment,
                            "albumUid",
                            show.song.album.uid,
                        )
                }
            }

            // If the album matches, no need to do anything. Otherwise launch a new
            // detail fragment.
            is Show.AlbumDetails -> {
                val currentAlbum = detailModel.currentAlbum.value ?: return
                if (currentAlbum == show.album) {
                    L.d("Navigating to the top of this album")
                    (binding.detailRecycler.layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(0, 0)
                    binding.detailPane?.smoothScrollTo(0, 0)
                    detailModel.toShow.consume()
                } else {
                    L.d("Navigating to ${show.album}")
                    findNavController()
                        .navigateDetailDeduplicated(
                            AlbumDetailFragmentDirections.showAlbum(show.album.uid),
                            R.id.album_detail_fragment,
                            "albumUid",
                            show.album.uid,
                        )
                }
            }
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                @Suppress("DEPRECATION")
                findNavController()
                    .navigateDetailDeduplicated(
                        AlbumDetailFragmentDirections.showArtist(show.artist.uid),
                        R.id.artist_detail_fragment,
                        "artistUid",
                        show.artist.uid,
                        extraArgsMatch = { args ->
                            args?.getParcelable<Music.UID>("genreUid") == null
                        },
                    )
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showArtistChoices(show.album.uid))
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
                is Menu.ForSong -> AlbumDetailFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> AlbumDetailFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForSelection -> AlbumDetailFragmentDirections.openSelectionMenu(menu.parcel)
                is Menu.ForArtist,
                is Menu.ForGenre,
                is Menu.ForPlaylist -> error("Unexpected menu $menu")
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        albumListAdapter.setSelected(selected.toSet())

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
                    AlbumDetailFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                }
                is PlaylistDecision.New,
                is PlaylistDecision.Import,
                is PlaylistDecision.Rename,
                is PlaylistDecision.Delete,
                is PlaylistDecision.Export -> error("Unexpected playlist decision $decision")
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        albumListAdapter.setPlaying(
            song.takeIf { parent == detailModel.currentAlbum.value },
            isPlaying,
        )
        detailModel.currentAlbum.value?.let { bindAlbumProgress(it) }
    }

    /**
     * 动态驱动主播放按钮：有上次收听进度时变为「继续第 N 轨」并从断点续播，
     * 否则显示默认「播放」并从头播放，省去独立进度文字行。
     */
    private fun bindAlbumProgress(album: Album) {
        val content = albumContent ?: return
        val playButton = content.detailPlayButton
        val progress = workProgress.progressOf(album)
        val songs = detailModel.albumSongSort.songs(album.songs)
        val resumeIndex =
            progress?.songUid?.let { uid -> songs.indexOfFirst { it.uid.toString() == uid } } ?: -1
        if (progress == null || resumeIndex == -1) {
            playButton.setText(R.string.lbl_play)
            playButton.contentDescription = getString(R.string.lbl_play)
            playButton.setOnClickListener { playbackModel.play(album) }
            return
        }
        playButton.text = getString(R.string.fmt_album_continue_track, resumeIndex + 1)
        playButton.contentDescription = getString(R.string.desc_album_resume)
        playButton.setOnClickListener {
            playbackModel.resume(album, songs[resumeIndex], progress.positionMs)
        }
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaybackDecision.PlayFromArtist -> {
                    L.d("Launching play from artist dialog for $decision")
                    AlbumDetailFragmentDirections.playFromArtist(decision.song.uid)
                }
                is PlaybackDecision.PlayFromGenre -> {
                    L.d("Launching play from artist dialog for $decision")
                    AlbumDetailFragmentDirections.playFromGenre(decision.song.uid)
                }
            }
        findNavController().navigateSafe(directions)
    }

    private fun scrollToAlbumSong(song: Song) {
        // Calculate where the item for the currently played song is
        val pos = detailModel.albumSongList.value.indexOf(song)

        if (pos != -1) {
            // Only scroll if the song is within this album.
            val binding = requireBinding()
            // RecyclerView will scroll assuming it has the total height of the screen (i.e a
            // collapsed appbar), so we need to collapse the appbar if that's the case.
            binding.detailAppbar?.setExpanded(false)
            if (binding.detailPane == null && albumTab != TAB_SONGS) {
                selectAlbumTab(TAB_SONGS, scrollToTabs = false)
            }
            binding.detailRecycler.post {
                // Don't scroll if the RecyclerView goes off screen. If we go anyway, overscroll
                // kicks in and creates a weird bounce effect.
                if (!binding.detailRecycler.canScroll()) {
                    return@post
                }
                // Use a custom smooth scroller that will settle the item in the middle of
                // the screen rather than the end.
                val centerSmoothScroller =
                    object : LinearSmoothScroller(context) {
                        init {
                            targetPosition = pos + if (binding.detailPane == null) 1 else 0
                        }

                        override fun calculateDtToFit(
                            viewStart: Int,
                            viewEnd: Int,
                            boxStart: Int,
                            boxEnd: Int,
                            snapPreference: Int,
                        ) =
                            (boxStart + (boxEnd - boxStart) / 2) -
                                (viewStart + (viewEnd - viewStart) / 2)
                    }

                binding.detailRecycler.layoutManager?.startSmoothScroll(centerSmoothScroller)
            }
        }
    }

    private fun RecyclerView.canScroll() = computeVerticalScrollRange() > height

    private companion object {
        const val KEY_HEADER_COUNT = "album_detail.header_count"
        const val KEY_SCROLL_POSITION = "album_detail.scroll_position"
        const val KEY_SCROLL_OFFSET = "album_detail.scroll_offset"
        const val KEY_TAB = "album_detail.tab"
        const val KEY_INTRO_LANG = "album_detail.intro_lang"
        const val TAB_SONGS = 0
        const val TAB_INFO = 1
        val DLISTE_PRODUCT_ID = Regex("(?:RJ|BJ)\\d{6,}")
        const val NAME_MARK = "\u0000"
    }
}

internal fun albumScrollPosition(
    position: Int,
    previousHeaderCount: Int,
    currentHeaderCount: Int,
): Int = (position - previousHeaderCount + currentHeaderCount).coerceAtLeast(0)

/**
 * Series order cannot come from the store date: a translated edition ships when its translation
 * ships, so Case.2 (2024-10-18) would sort before Case.0 (2024-10-22) although the page numbers
 * them the other way. The number in the title is the order the story is told in; works that carry
 * none sort after the numbered ones and keep their release date.
 */
internal fun seriesOrdinal(title: String): Int = SeriesResolver.seriesOrdinal(title)

/** Ⅱ marks a second part whose numbering restarts, so the part wins over the number inside it. */
internal fun seriesPart(title: String): Int = SeriesResolver.seriesPart(title)

/** Sort key for a shelf that is one series: the page's own part and number, then the store date. */
internal fun seriesOrderKey(title: String, releaseDate: String): SeriesOrder =
    SeriesResolver.seriesOrderKey(title, releaseDate)

private class AlbumContentAdapter(private val content: View) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object :
            RecyclerView.ViewHolder(
                FrameLayout(parent.context).apply {
                    layoutParams =
                        RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                }
            ) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (content.parent as? ViewGroup)?.removeView(content)
        (holder.itemView as FrameLayout).addView(content)
    }
}

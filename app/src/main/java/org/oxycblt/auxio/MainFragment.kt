/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * MainFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio

import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.google.android.material.R as MR
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.transition.MaterialFadeThrough
import com.leinardi.android.speeddial.SpeedDialActionItem
import com.leinardi.android.speeddial.SpeedDialView
import dagger.hilt.android.AndroidEntryPoint
import java.lang.reflect.Method
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import org.oxycblt.auxio.databinding.FragmentMainBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.Show
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.home.Outer
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.OpenPanel
import org.oxycblt.auxio.playback.PlaybackBottomSheetBehavior
import org.oxycblt.auxio.playback.PlaybackPanelFragment
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.queue.QueueBottomSheetBehavior
import org.oxycblt.auxio.playback.queue.QueueFragment
import org.oxycblt.auxio.ui.DialogAwareNavigationListener
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.coordinatorLayoutBehavior
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimen
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.lazyReflectedMethod
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.replaceSystemBarInsetsCompat
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.util.unlikelyToBeNull
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * In-page back hook for child destinations inside [R.id.explore_nav_host]
 * (e.g. AlbumDetailFragment subfolder navigation, WebDavBrowserFragment search/folder up).
 * Guaranteed to sit strictly below Playback/Queue sheet, Playlist Edit, Selection, and
 * SpeedDial, and strictly above NavController popBackStack and Home tab return.
 */
interface ChildBackHost {
    fun setChildBackHandler(
        owner: LifecycleOwner,
        enabled: () -> Boolean,
        onBack: () -> Unit,
    )

    fun invalidateChildBack()
}

/**
 * A wrapper around the home fragment that shows the playback fragment and high-level navigation.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class MainFragment :
    ViewBindingFragment<FragmentMainBinding>(),
    ViewTreeObserver.OnPreDrawListener,
    SpeedDialView.OnActionSelectedListener,
    ChildBackHost {

    private data class ChildBackRegistration(
        val owner: LifecycleOwner,
        val enabled: () -> Boolean,
        val onBack: () -> Unit,
    )

    private val musicModel: MusicViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private var queueSheetBackCallback: QueueSheetBackPressedCallback? = null
    private var inlineLyricsBackCallback: InlineLyricsBackPressedCallback? = null
    private var playbackSheetBackCallback: PlaybackSheetBackPressedCallback? = null
    private var detailBackCallback: DetailBackPressedCallback? = null
    private var selectionBackCallback: SelectionBackPressedCallback? = null
    private var speedDialBackCallback: SpeedDialBackPressedCallback? = null
    private var childInPageBackCallback: ChildInPageBackPressedCallback? = null
    private var homeTabBackCallback: HomeTabBackPressedCallback? = null
    private var childBackRegistration: ChildBackRegistration? = null
    private var navigationListener: DialogAwareNavigationListener? = null
    private var lastInsets: WindowInsets? = null
    private var elevationNormal = 0f
    private var normalCornerSize = 0f
    private var maxScaleXDistance = 0f
    private var sheetRising: Boolean? = null
    private var lastDualPaneStretchRatio = -1f
    private var playbackPanelAttached = false
    private var queueFragmentAttached = false
    @Inject lateinit var uiSettings: UISettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentMainBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentMainBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        playbackSheetBehavior.uiSettings = uiSettings
        // 用播放条自己的 context：playback_sheet 上挂了 ThemeOverlay.Auxio.Playback，activity 的
        // context 解析到的是书库浅色，会把深色子树的第一层底刷回浅色。
        playbackSheetBehavior.makeBackgroundDrawable(binding.playbackSheet.context)
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
        queueSheetBehavior?.uiSettings = uiSettings

        val isLight = !binding.context.isNight
        val density = resources.displayMetrics.density
        elevationNormal =
            if (isLight) {
                10f * density
            } else {
                8f * density
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (isLight) {
                binding.queueSheet.elevation = 4f * density
                binding.playbackSheet.outlineAmbientShadowColor = 0x26000000
                binding.playbackSheet.outlineSpotShadowColor = 0x38000000
                binding.queueSheet.outlineAmbientShadowColor = 0x20000000
                binding.queueSheet.outlineSpotShadowColor = 0x2E000000
            } else {
                binding.playbackSheet.outlineAmbientShadowColor = 0x44000000
                binding.playbackSheet.outlineSpotShadowColor = 0x6E000000
            }
        }

        // Register all back press callbacks once per view lifecycle in strict bottom-to-top
        // Z-order (OnBackPressedDispatcher dispatches LIFO, so last registered has highest
        // priority):
        //   QueueSheet > InlineLyrics > PlaybackSheet > PlaylistEdit > Selection > SpeedDial
        //   > ChildInPage (Album subfolder / File browser) > inner NavController > HomeTab -> Tab 0
        //   > Root native Predictive Back-to-Home.
        val homeTabCallback = HomeTabBackPressedCallback().also { homeTabBackCallback = it }
        val childCallback = ChildInPageBackPressedCallback().also { childInPageBackCallback = it }
        val speedDialCallback = SpeedDialBackPressedCallback().also { speedDialBackCallback = it }
        val selectionCallback =
            SelectionBackPressedCallback(listModel).also { selectionBackCallback = it }
        val detailCallback = DetailBackPressedCallback(detailModel).also { detailBackCallback = it }
        val playbackCallback =
            PlaybackSheetBackPressedCallback(playbackSheetBehavior).also {
                playbackSheetBackCallback = it
            }
        val inlineLyricsCallback =
            InlineLyricsBackPressedCallback(playbackSheetBehavior, queueSheetBehavior).also {
                inlineLyricsBackCallback = it
            }
        val queueCallback =
            QueueSheetBackPressedCallback(playbackSheetBehavior, queueSheetBehavior).also {
                queueSheetBackCallback = it
            }
        requireActivity().onBackPressedDispatcher.apply {
            addCallback(viewLifecycleOwner, homeTabCallback)
            addCallback(viewLifecycleOwner, childCallback)
            addCallback(viewLifecycleOwner, speedDialCallback)
            addCallback(viewLifecycleOwner, selectionCallback)
            addCallback(viewLifecycleOwner, detailCallback)
            addCallback(viewLifecycleOwner, playbackCallback)
            addCallback(viewLifecycleOwner, inlineLyricsCallback)
            addCallback(viewLifecycleOwner, queueCallback)
        }

        navigationListener = DialogAwareNavigationListener(::onExploreNavigate)

        // --- UI SETUP ---
        val context = requireActivity()

        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            lastInsets = insets
            insets
        }
        binding.mainContentContainer.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.systemBarInsetsCompat
            view.updatePadding(left = bars.left, right = bars.right)
            insets.replaceSystemBarInsetsCompat(0, bars.top, 0, bars.bottom)
        }

        // Send meaningful accessibility events for bottom sheets
        ViewCompat.setAccessibilityPaneTitle(
            binding.playbackSheet,
            context.getString(R.string.lbl_playback),
        )
        ViewCompat.setAccessibilityPaneTitle(
            binding.queueSheet,
            context.getString(R.string.lbl_queue),
        )

        if (queueSheetBehavior != null) {
            // In portrait mode, set up click listeners on the stacked sheets.
            L.d("Configuring stacked bottom sheets")
            unlikelyToBeNull(binding.queueHandleWrapper).setOnClickListener {
                playbackModel.openQueue()
            }
        } else {
            // Dual-pane mode, manually style the static queue sheet using the playback theme context.
            L.d("Configuring dual-pane bottom sheet")
            val sheetCtx = binding.playbackSheet.context
            binding.queueSheet.apply {
                // Emulate the elevated bottom sheet style.
                background =
                    MaterialShapeDrawable.createWithElevationOverlay(sheetCtx).apply {
                        shapeAppearanceModel =
                            ShapeAppearanceModel.builder(
                                    sheetCtx,
                                    MR.style.ShapeAppearance_Material3_Corner_ExtraLarge,
                                    MR.style.ShapeAppearanceOverlay_Material3_Corner_Top,
                                )
                                .build()
                        fillColor = sheetCtx.getAttrColorCompat(MR.attr.colorSurfaceContainerLow)
                    }
            }
        }

        normalCornerSize = playbackSheetBehavior.sheetBackgroundDrawable.topLeftCornerResolvedSize
        maxScaleXDistance =
            context.getDimen(MR.dimen.m3_back_progress_bottom_container_max_scale_x_distance)

        binding.playbackSheet.elevation = 0f

        binding.mainScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.sheetScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.homeShuffleFab.setOnClickListener { playbackModel.shuffleAll() }
        binding.homeNewPlaylistFab.apply {
            inflate(R.menu.new_playlist_actions)
            setOnActionSelectedListener(this@MainFragment)
            setChangeListener(::updateSpeedDial)
        }

        forceHideAllFabs()
        updateSpeedDial(false)
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )

        // --- VIEWMODEL SETUP ---
        // This has to be done here instead of the playback panel to make sure that it's prioritized
        // by StateFlow over any detail fragment.
        // FIXME: This is a consequence of sharing events across several consumers. There has to be
        //  a better way of doing this.
        collect(detailModel.toShow.flow, ::handleShow)
        collectImmediately(detailModel.editedPlaylist, detailCallback::invalidateEnabled)
        collectImmediately(homeModel.showOuter.flow, ::handleShowOuter)
        collectImmediately(homeModel.currentTabType, ::updateCurrentTab)
        collectImmediately(homeModel.currentTabPosition) { homeTabCallback.invalidateEnabled() }
        collectImmediately(homeModel.songList, homeModel.isFastScrolling, ::updateFab)
        collectImmediately(musicModel.indexingState, ::updateIndexerState)
        collectImmediately(listModel.selected, selectionCallback::invalidateEnabled)
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.isInlineLyricsOpen) { invalidateSheetBackCallbacks() }
        collectImmediately(playbackModel.openPanel.flow, ::handlePanel)

        if (playbackModel.consumeReturnToPlaybackPanel() && playbackModel.song.value != null) {
            ensurePlaybackPanelAttached()
            queueSheetBehavior?.isDraggable = true
            playbackSheetBehavior.isDraggable = true
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
            invalidateSheetBackCallbacks()
        }

        // 冷启动时播放面板与队列抽屉默认处于折叠隐藏态，延迟至首帧与曲库落屏后再静默挂载，
        // 避免在 MainActivity.onStart 中同步 inflate 两套重量级 Fragment；若用户提前点开或配置变更恢复则立即挂载。
        playbackPanelAttached =
            childFragmentManager.findFragmentById(R.id.playback_panel_fragment) != null
        queueFragmentAttached =
            childFragmentManager.findFragmentById(R.id.queue_fragment) != null
        if (savedInstanceState != null) {
            ensurePlaybackPanelAttached()
            ensureQueueAttached()
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                delay(1800L)
                ensurePlaybackPanelAttached()
                delay(500L)
                ensureQueueAttached()
            }
        }
    }

    private fun ensurePlaybackPanelAttached() {
        if (playbackPanelAttached || !isAdded || childFragmentManager.isStateSaved) return
        playbackPanelAttached = true
        if (childFragmentManager.findFragmentById(R.id.playback_panel_fragment) == null) {
            childFragmentManager
                .beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.playback_panel_fragment, PlaybackPanelFragment())
                .commit()
        }
        if (binding?.queueSheet?.coordinatorLayoutBehavior == null) {
            ensureQueueAttached()
        }
    }

    private fun ensureQueueAttached() {
        if (queueFragmentAttached || !isAdded || childFragmentManager.isStateSaved) return
        queueFragmentAttached = true
        if (childFragmentManager.findFragmentById(R.id.queue_fragment) == null) {
            childFragmentManager
                .beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.queue_fragment, QueueFragment())
                .commit()
        }
    }

    override fun onStart() {
        super.onStart()
        val binding = requireBinding()
        // Once we add the destination change callback, we will receive another initialization call,
        // so handle that by resetting the flag.
        requireNotNull(navigationListener) { "NavigationListener was not available" }
            .attach(binding.exploreNavHost.findNavController())
        // Listener could still reasonably fire even if we clear the binding, attach/detach
        // our pre-draw listener our listener in onStart/onStop respectively.
        binding.playbackSheet.viewTreeObserver.addOnPreDrawListener(this@MainFragment)
    }

    override fun onStop() {
        super.onStop()
        val binding = requireBinding()
        requireNotNull(navigationListener) { "NavigationListener was not available" }
            .release(binding.exploreNavHost.findNavController())
        binding.playbackSheet.viewTreeObserver.removeOnPreDrawListener(this)
    }

    override fun onDestroyBinding(binding: FragmentMainBinding) {
        super.onDestroyBinding(binding)
        childBackRegistration = null
        homeTabBackCallback = null
        childInPageBackCallback = null
        speedDialBackCallback = null
        queueSheetBackCallback = null
        inlineLyricsBackCallback = null
        playbackSheetBackCallback = null
        detailBackCallback = null
        selectionBackCallback = null
        navigationListener = null
        binding.homeNewPlaylistFab.setChangeListener(null)
        binding.homeNewPlaylistFab.setOnActionSelectedListener(null)
    }

    override fun setChildBackHandler(
        owner: LifecycleOwner,
        enabled: () -> Boolean,
        onBack: () -> Unit,
    ) {
        val reg = ChildBackRegistration(owner, enabled, onBack)
        childBackRegistration = reg
        owner.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (childBackRegistration?.owner === owner) {
                        childBackRegistration = null
                        invalidateChildBack()
                    }
                }
            }
        )
        invalidateChildBack()
    }

    override fun invalidateChildBack() {
        childInPageBackCallback?.invalidateEnabled()
    }

    private fun invalidateSheetBackCallbacks() {
        queueSheetBackCallback?.invalidateEnabled()
        inlineLyricsBackCallback?.invalidateEnabled()
        playbackSheetBackCallback?.invalidateEnabled()
    }

    override fun onPreDraw(): Boolean {
        // This is where I shove literally all the UI logic that won't behave any callback
        // or "normal" method I've tried. Surely running this on every frame will actually cause
        // it to work properly!

        // We overload CoordinatorLayout far too much to rely on any of it's typical
        // listener functionality. Just update all transitions before every draw. Should
        // probably be cheap enough.
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?

        val playbackRatio = max(playbackSheetBehavior.calculateSlideOffset(), 0f)
        // Stupid hack to prevent you from sliding the sheet up without closing the speed
        // dial. Filtering out ACTION_MOVE events will cause back gestures to close the
        // speed dial, which is super finicky behavior.
        val rising = playbackRatio > 0f
        if (rising != sheetRising) {
            sheetRising = rising
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }

        val playbackOutRatio = 1 - min(playbackRatio * 2, 1f)
        val playbackInRatio = max(playbackRatio - 0.5f, 0f) * 2

        val playbackWidth = binding.playbackSheet.width
        val playbackMaxXScaleDelta =
            if (playbackWidth > 0) maxScaleXDistance / playbackWidth else 1f
        val playbackEdgeRatio = max(playbackRatio - 0.9f, 0f) / 0.1f
        val playbackBackRatio =
            max(1 - ((1 - binding.playbackSheet.scaleX) / playbackMaxXScaleDelta), 0f)
        val playbackLastStretchRatio = min(playbackEdgeRatio * playbackBackRatio, 1f)
        binding.mainSheetScrim.alpha = playbackLastStretchRatio

        playbackSheetBehavior.sheetBackgroundDrawable.setCornerSize(
            normalCornerSize * (1 - playbackLastStretchRatio)
        )
        // 迷你条随面板升起从浮起卡片回到通栏（方向 B 细化稿）
        playbackSheetBehavior.setCardRatio(playbackOutRatio)
        binding.exploreNavHost.isInvisible = playbackLastStretchRatio == 1f
        binding.playbackSheet.translationZ = (1 - playbackLastStretchRatio) * elevationNormal

        if (queueSheetBehavior != null) {
            val queueRatio = max(queueSheetBehavior.calculateSlideOffset(), 0f)
            val queueInRatio = max(queueRatio - 0.5f, 0f) * 2

            val queueWidth = binding.queueSheet.width
            val queueMaxXScaleDelta =
                if (queueWidth > 0) maxScaleXDistance / queueWidth else 1f
            val queueBackRatio =
                max(1 - ((1 - binding.queueSheet.scaleX) / queueMaxXScaleDelta), 0f)

            val queueEdgeRatio = max(queueRatio - 0.9f, 0f) / 0.1f

            val queueBarEdgeRatio = max(queueEdgeRatio - 0.5f, 0f) * 2
            val queueBarBackRatio = max(queueBackRatio - 0.5f, 0f) * 2
            val queueBarRatio = min(queueBarEdgeRatio * queueBarBackRatio, 1f)

            val queuePanelEdgeRatio = min(queueEdgeRatio * 2, 1f)
            val queuePanelBackRatio = min(queueBackRatio * 2, 1f)
            val queuePanelRatio = 1 - min(queuePanelEdgeRatio * queuePanelBackRatio, 1f)

            binding.playbackBarFragment.alpha = max(playbackOutRatio, queueBarRatio)
            binding.playbackPanelFragment.alpha = min(playbackInRatio, queuePanelRatio)
            binding.queueFragment.alpha = queueInRatio
            if (playbackInRatio > 0f && !playbackPanelAttached) {
                ensurePlaybackPanelAttached()
            }
            if (queueInRatio > 0f && !queueFragmentAttached) {
                ensureQueueAttached()
            }

            if (playbackModel.song.value != null) {
                // Playback sheet intercepts queue sheet touch events, prevent that from
                // occurring by disabling dragging whenever the queue sheet is expanded.
                playbackSheetBehavior.isDraggable =
                    queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED
            }
        } else {
            // No queue sheet, fade normally based on the playback sheet
            binding.playbackBarFragment.alpha = playbackOutRatio
            binding.playbackPanelFragment.alpha = playbackInRatio
            binding.queueSheet.alpha = playbackInRatio
            binding.playbackQueueDivider?.let { divider ->
                divider.alpha = playbackInRatio
                divider.isInvisible = playbackInRatio <= 0.01f
            }
            if (playbackInRatio > 0f && !playbackPanelAttached) {
                ensurePlaybackPanelAttached()
            }
            if (lastDualPaneStretchRatio != playbackLastStretchRatio) {
                lastDualPaneStretchRatio = playbackLastStretchRatio
                (binding.queueSheet.background as MaterialShapeDrawable).shapeAppearanceModel =
                    ShapeAppearanceModel.builder()
                        .setTopLeftCornerSize(normalCornerSize)
                        .setTopRightCornerSize(normalCornerSize * (1 - playbackLastStretchRatio))
                        .build()
            }
        }
        // Fade out the playback bar as the panel expands.
        binding.playbackBarFragment.apply {
            // Prevent interactions when the playback bar fully fades out.
            isInvisible = alpha == 0f
        }

        // Prevent interactions when the playback panel fully fades out.
        binding.playbackPanelFragment.isInvisible = binding.playbackPanelFragment.alpha == 0f

        binding.queueSheet.apply {
            // Queue sheet (not queue content) should fade out with the playback panel.
            alpha = playbackInRatio
            // Prevent interactions when the queue sheet fully fades out.
            binding.queueSheet.isInvisible = alpha == 0f
        }

        // Prevent interactions when the queue content fully fades out.
        binding.queueFragment.isInvisible = binding.queueFragment.alpha == 0f

        if (playbackModel.song.value == null) {
            // Sometimes lingering drags can un-hide the playback sheet even when we intend to
            // hide it, make sure we keep it hidden.
            tryHideAllSheets()
        }

        // Since the navigation listener is also reliant on the bottom sheets, we must also update
        // it every frame.
        invalidateSheetBackCallbacks()

        // Stop the FrameLayout containing the fabs from eating touch events elsewhere
        binding.mainFabContainer.isVisible =
            binding.homeNewPlaylistFab.mainFab.isVisible || binding.homeShuffleFab.isVisible

        return true
    }

    override fun onActionSelected(actionItem: SpeedDialActionItem): Boolean {
        when (actionItem.id) {
            R.id.action_new_playlist -> {
                L.d("Creating playlist")
                musicModel.createPlaylist()
            }
            R.id.action_import_playlist -> {
                L.d("Importing playlist")
                musicModel.importPlaylist()
            }
            else -> {}
        }
        // Returning false to close the speed dial results in no animation, manually close instead.
        // Adapted from Material Files: https://github.com/zhanghai/MaterialFiles
        requireBinding().homeNewPlaylistFab.close()
        return true
    }

    private fun onExploreNavigate() {
        listModel.dropSelection()
        homeTabBackCallback?.invalidateEnabled()
        childInPageBackCallback?.invalidateEnabled()
        updateFabVisibility(
            requireBinding(),
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )
    }

    private fun updateCurrentTab(tabType: MusicType) {
        val binding = requireBinding()
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            tabType,
        )
    }

    private fun updateIndexerState(state: IndexingState?) {
        if (state is IndexingState.Completed && state.error == null) {
            L.d("Received ok response")
            val binding = requireBinding()
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }
    }

    private fun updateFab(songs: List<Song>, isFastScrolling: Boolean) {
        val binding = requireBinding()
        updateFabVisibility(binding, songs, isFastScrolling, homeModel.currentTabType.value)
    }

    private fun updateFabVisibility(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
        tabType: MusicType,
    ) {
        // If there are no songs, it's likely that the library has not been loaded, so
        // displaying the shuffle FAB makes no sense. We also don't want the fast scroll
        // popup to overlap with the FAB, so we hide the FAB when fast scrolling too.
        if (shouldHideAllFabs(binding, songs, isFastScrolling, tabType)) {
            L.d("Hiding fab: [empty: ${songs.isEmpty()} scrolling: $isFastScrolling tab: $tabType]")
            forceHideAllFabs()
        } else {
            if (tabType != MusicType.PLAYLISTS) {
                if (binding.homeShuffleFab.isOrWillBeShown) {
                    return
                }

                if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                    L.d("Animating transition")
                    binding.homeNewPlaylistFab.hide(
                        object : FloatingActionButton.OnVisibilityChangedListener() {
                            override fun onHidden(fab: FloatingActionButton) {
                                super.onHidden(fab)
                                if (
                                    shouldHideAllFabs(
                                        binding,
                                        homeModel.songList.value,
                                        homeModel.isFastScrolling.value,
                                        homeModel.currentTabType.value,
                                    )
                                ) {
                                    return
                                }
                                binding.homeShuffleFab.show()
                            }
                        }
                    )
                } else {
                    L.d("Showing immediately")
                    binding.homeShuffleFab.show()
                }
            } else {
                L.d("Showing playlist button")
                if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                    return
                }

                if (binding.homeShuffleFab.isOrWillBeShown) {
                    L.d("Animating transition")
                    binding.homeShuffleFab.hide(
                        object : FloatingActionButton.OnVisibilityChangedListener() {
                            override fun onHidden(fab: FloatingActionButton) {
                                super.onHidden(fab)
                                if (
                                    shouldHideAllFabs(
                                        binding,
                                        homeModel.songList.value,
                                        homeModel.isFastScrolling.value,
                                        homeModel.currentTabType.value,
                                    )
                                ) {
                                    return
                                }
                                binding.homeNewPlaylistFab.show()
                            }
                        }
                    )
                } else {
                    L.d("Showing immediately")
                    binding.homeNewPlaylistFab.show()
                }
            }
        }
    }

    private fun shouldHideAllFabs(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
        tabType: MusicType = homeModel.currentTabType.value,
    ) =
        binding.exploreNavHost.findNavController().currentDestination?.id != R.id.home_fragment ||
            tabType == MusicType.DISCOVER ||
            sheetRising == true ||
            songs.isEmpty() ||
            isFastScrolling

    private fun forceHideAllFabs() {
        val binding = requireBinding()
        if (binding.homeShuffleFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeShuffleFab, null, false)
        }
        if (binding.homeNewPlaylistFab.isOpen) {
            binding.homeNewPlaylistFab.close()
        }
        if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeNewPlaylistFab.mainFab, null, false)
        }
    }

    private fun updateSpeedDial(open: Boolean) {
        requireNotNull(speedDialBackCallback) { "SpeedDialBackPressedCallback was not available" }
            .invalidateEnabled(open)
        val binding = requireBinding()
        org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.mainScrim, if (open) 1f else 0f)
        org.oxycblt.auxio.ui.Effect.FAST.alpha(binding.sheetScrim, if (open) 1f else 0f)
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongAlbumDetails,
            is Show.ArtistDetails,
            is Show.AlbumDetails -> playbackModel.openMain()
            is Show.SongDetails,
            is Show.SongArtistDecision,
            is Show.AlbumArtistDecision,
            is Show.GenreDetails,
            is Show.PlaylistDetails,
            null -> {}
        }
    }

    private fun handleShowOuter(outer: Outer?) {
        val directions =
            when (outer) {
                is Outer.Settings -> MainFragmentDirections.preferences()
                is Outer.Stats -> MainFragmentDirections.stats()
                is Outer.About -> MainFragmentDirections.about()
                null -> return
            }
        findNavController().navigateSafe(directions)
        homeModel.showOuter.consume()
    }

    private fun updateSong(song: Song?) {
        if (song != null) {
            tryShowSheets()
        } else {
            tryHideAllSheets()
        }
    }

    private fun handlePanel(panel: OpenPanel?) {
        if (panel == null) return
        L.d("Trying to update panel to $panel")
        when (panel) {
            OpenPanel.MAIN -> tryClosePlaybackPanel()
            OpenPanel.PLAYBACK -> tryOpenPlaybackPanel()
            OpenPanel.QUEUE -> tryOpenQueuePanel()
        }
        playbackModel.openPanel.consume()
    }

    private fun tryOpenPlaybackPanel() {
        ensurePlaybackPanelAttached()
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior

        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED) {
            // Playback sheet is not expanded and not hidden, we can expand it.
            L.d("Expanding playback sheet")
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
            return
        }

        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED
        ) {
            // Queue sheet and playback sheet is expanded, close the queue sheet so the
            // playback panel can shown.
            L.d("Collapsing queue sheet")
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
        }
    }

    private fun tryClosePlaybackPanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED) {
            // Playback sheet (and possibly queue) needs to be collapsed.
            L.d("Collapsing playback and queue sheets")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
            queueSheetBehavior?.state = BackportBottomSheetBehavior.STATE_COLLAPSED
        }
    }

    private fun tryOpenQueuePanel() {
        ensureQueueAttached()
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED
        ) {
            // Playback sheet is expanded and queue sheet is collapsed, we can expand it.
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun tryShowSheets() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_HIDDEN) {
            L.d("Unhiding and enabling playback sheet")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            // Queue sheet behavior is either collapsed or expanded, no hiding needed
            queueSheetBehavior?.isDraggable = true
            playbackSheetBehavior.apply {
                // Make sure the view is draggable, at least until the draw checks kick in.
                isDraggable = true
                state = BackportBottomSheetBehavior.STATE_COLLAPSED
            }
        }
    }

    private fun tryHideAllSheets() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN) {
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?

            L.d("Hiding and disabling playback and queue sheets")

            // Make both bottom sheets non-draggable so the user can't halt the hiding event.
            queueSheetBehavior?.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_COLLAPSED
            }

            playbackSheetBehavior.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_HIDDEN
            }
        }
    }

    private class QueueSheetBackPressedCallback(
        private val playbackSheetBehavior: PlaybackBottomSheetBehavior<*>,
        private val queueSheetBehavior: QueueBottomSheetBehavior<*>?,
    ) : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).startBackProgress(backEvent)
            }
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).updateBackProgress(backEvent)
            }
        }

        override fun handleOnBackPressed() {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).handleBackInvoked()
            }
        }

        override fun handleOnBackCancelled() {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).cancelBackProgress()
            }
        }

        fun invalidateEnabled() {
            isEnabled = queueSheetShown()
        }

        private fun queueSheetShown() =
            queueSheetBehavior != null &&
                playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED
    }

    private inner class InlineLyricsBackPressedCallback(
        private val playbackSheetBehavior: PlaybackBottomSheetBehavior<*>,
        private val queueSheetBehavior: QueueBottomSheetBehavior<*>?,
    ) : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            playbackModel.closeInlineLyrics()
        }

        fun invalidateEnabled() {
            val playbackShown =
                playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED &&
                    playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN
            val queueShown =
                queueSheetBehavior != null &&
                    playbackSheetBehavior.targetState ==
                        BackportBottomSheetBehavior.STATE_EXPANDED &&
                    queueSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED
            isEnabled = playbackShown && !queueShown && playbackModel.isInlineLyricsOpen.value
        }
    }

    private class PlaybackSheetBackPressedCallback(
        private val playbackSheetBehavior: PlaybackBottomSheetBehavior<*>
    ) : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            if (playbackSheetShown()) {
                playbackSheetBehavior.startBackProgress(backEvent)
            }
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (playbackSheetShown()) {
                playbackSheetBehavior.updateBackProgress(backEvent)
            }
        }

        override fun handleOnBackPressed() {
            if (playbackSheetShown()) {
                playbackSheetBehavior.handleBackInvoked()
            }
        }

        override fun handleOnBackCancelled() {
            if (playbackSheetShown()) {
                playbackSheetBehavior.cancelBackProgress()
            }
        }

        fun invalidateEnabled() {
            isEnabled = playbackSheetShown()
        }

        private fun playbackSheetShown() =
            playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED &&
                playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN
    }

    private inner class ChildInPageBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            childBackRegistration?.let { reg ->
                if (reg.enabled()) {
                    reg.onBack()
                }
            }
            invalidateEnabled()
        }

        fun invalidateEnabled() {
            val reg = childBackRegistration
            isEnabled = reg != null && reg.enabled()
        }
    }

    private inner class HomeTabBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            homeModel.returnToStartTab()
        }

        fun invalidateEnabled() {
            val b = binding
            val atHome =
                b != null &&
                    runCatching { b.exploreNavHost.findNavController().currentDestination?.id }
                        .getOrNull() == R.id.home_fragment
            isEnabled = atHome && homeModel.currentTabPosition.value > 0
        }
    }

    private class DetailBackPressedCallback(private val detailModel: DetailViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (detailModel.requestDropPlaylistEdit()) {
                L.d("Handled playlist edit back")
            }
        }

        fun invalidateEnabled(playlistEdit: List<Song>?) {
            isEnabled = playlistEdit != null
        }
    }

    private inner class SelectionBackPressedCallback(private val listModel: ListViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (listModel.dropSelection()) {
                L.d("Dropped selection")
            }
        }

        fun invalidateEnabled(selection: List<Music>) {
            isEnabled = selection.isNotEmpty()
        }
    }

    private inner class SpeedDialBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val binding = requireBinding()
            if (binding.homeNewPlaylistFab.isOpen) {
                binding.homeNewPlaylistFab.close()
            }
        }

        fun invalidateEnabled(open: Boolean) {
            isEnabled = open
        }
    }

    private companion object {
        val FAB_HIDE_FROM_USER_FIELD: Method by
            lazyReflectedMethod(
                FloatingActionButton::class,
                "hide",
                FloatingActionButton.OnVisibilityChangedListener::class,
                Boolean::class,
            )
    }
}

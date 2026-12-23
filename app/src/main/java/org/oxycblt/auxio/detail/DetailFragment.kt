/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * DetailFragment.kt is part of Auxio.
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
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.navigation.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.transition.MaterialSharedAxis
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDetailBinding
import org.oxycblt.auxio.detail.list.DetailListAdapter
import org.oxycblt.auxio.list.ListFragment
import org.oxycblt.auxio.list.ListViewModel
import timber.log.Timber as L
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.util.enableLongClickToHome
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent

abstract class DetailFragment<P : MusicParent, C : Music> :
    ListFragment<C, FragmentDetailBinding>(),
    DetailListAdapter.Listener<C>,
    AppBarLayout.OnOffsetChangedListener {
    protected val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()

    private var spacingSmall = 0
    private var lastHadDualPane = false
    private var lastWasScrolled = false

    /**
     * 平板（sw600dp）是否沿用「左资料 + 右内容」双栏。
     * 艺术家保持 true；流派与播放列表覆写为 false，改用顶部宽屏横幅 + 全宽内容区。
     */
    protected open val useDualPaneOnTablet: Boolean = true

    /** 只在平板双栏布局且子类未关闭该模式时为 true。 */
    protected val isTabletDualPane: Boolean
        get() = binding?.detailPane != null && useDualPaneOnTablet

    /** 横幅排版里把 dp 数值换算成像素，避免硬编码尺寸。 */
    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastHadDualPane = savedInstanceState?.getBoolean(KEY_DUAL_PANE) ?: false
        lastWasScrolled = savedInstanceState?.getBoolean(KEY_SCROLLED) ?: false
        // Detail transitions are always on the X axis. Shared element transitions are more
        // semantically correct, but are also too buggy to be sensible.
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentDetailBinding.inflate(inflater)

    abstract fun getDetailListAdapter(): DetailListAdapter

    abstract fun getToolbarParent(): P?

    override fun getSelectionToolbar(binding: FragmentDetailBinding) =
        binding.detailSelectionToolbar

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        // The straightforward "lets save the instance state from the view state"
        // method won't work due to android lifecycle restrictions. Populate in-memory
        // state as a backup for the saved instance state bundle.
        saveStateInMemory(binding)

        // --- UI SETUP ---
        binding.detailAppbar?.addOnOffsetChangedListener(this)

        // 工具栏是 AppBar 的锚定兄弟节点（不是 CollapsingToolbarLayout 的子节点），
        // 无论单栏还是分栏都不会自动避让状态栏，必须显式加状态栏高度的上 padding，
        // 否则返回键/「更多」键会与状态栏图标画在同一行。
        binding.detailToolbar.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(top = insets.systemBarInsetsCompat.top)
            insets
        }
        ViewCompat.requestApplyInsets(binding.detailToolbar)

        val pane = binding.detailPane
        if (pane != null) {
            // 平板布局里页头始终固定在顶部，工具栏标题保持隐藏，避免标题重复。
            binding.detailNormalToolbar.titleContainer.alpha = 0f
            if (useDualPaneOnTablet) {
                // 双栏：re-adjust pane to insets but not recycler, it applies its own insets.
                // not needed for buttons since they are not in the dual-pane layout
                pane.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                    val trigger = (binding.detailName.bottom * 0.72f).coerceAtLeast(1f)
                    val inRatio =
                        ((scrollY - trigger) / (trigger * 0.35f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    animateToolbarView(binding.detailNormalToolbar.titleContainer, inRatio)
                }
                pane.setOnApplyWindowInsetsListener { view, insets ->
                    // todo: rtl awareness
                    view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
                    insets
                }
            } else {
                // 方案 A：顶部宽屏横幅 + 全宽内容区，页头不再留 88dp 播放条占位。
                applyTabletBannerLayout(binding, pane)
            }
        }
        val appbar = binding.detailAppbar
        if (appbar != null && savedInstanceState != null) {
            // single-pane, we need to make sure restore the lost collapsing toolbar state
            val panes = savedInstanceState.getBoolean(KEY_DUAL_PANE)
            val scrolled = savedInstanceState.getBoolean(KEY_SCROLLED)
            if (panes && scrolled) {
                appbar.setExpanded(false)
            }
        }

        binding.detailNormalToolbar.apply {
            setNavigationOnClickListener { findNavController().navigateUp() }
            enableLongClickToHome { findNavController() }
            setOnMenuItemClickListener(this@DetailFragment)
            setOnOverflowMenuClick { onOpenParentMenu() }
        }

        binding.detailRecycler.apply { adapter = getDetailListAdapter() }

        spacingSmall = requireContext().getDimenPixels(R.dimen.spacing_small)
    }

    /**
     * 流派 / 播放列表在平板上的排版：把左侧资料栏提升为全宽横幅，右栏从横幅下方铺满剩余空间。
     * 所有改动都基于现有 ConstraintSet，逐条补齐 anchor，避免出现 0 宽或成环。
     */
    private fun applyTabletBannerLayout(binding: FragmentDetailBinding, pane: View) {
        binding.detailPaneDivider?.isVisible = false
        binding.detailBannerDivider?.isVisible = true
        // 横幅常驻可见，不需要为底部播放条留 88dp，也不挂底部系统栏 inset。
        pane.updatePadding(bottom = 0)

        val constraints = ConstraintSet().apply { clone(binding.detailConstraint) }
        constraints.apply {
            // 左栏 → 全宽、高度自适应的顶部横幅
            connect(
                R.id.detail_pane,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                0,
            )
            connect(
                R.id.detail_pane,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                0,
            )
            connect(
                R.id.detail_pane,
                ConstraintSet.TOP,
                R.id.detail_toolbar_divider,
                ConstraintSet.BOTTOM,
                0,
            )
            clear(R.id.detail_pane, ConstraintSet.BOTTOM)
            constrainWidth(R.id.detail_pane, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.detail_pane, ConstraintSet.WRAP_CONTENT)

            // 右栏 → 从横幅分隔线下方一路铺满到父容器底部
            connect(
                R.id.detail_right_pane,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                0,
            )
            connect(
                R.id.detail_right_pane,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                0,
            )
            connect(
                R.id.detail_right_pane,
                ConstraintSet.TOP,
                R.id.detail_banner_divider,
                ConstraintSet.BOTTOM,
                0,
            )
            connect(
                R.id.detail_right_pane,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
                0,
            )
            constrainWidth(R.id.detail_right_pane, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.detail_right_pane, ConstraintSet.MATCH_CONSTRAINT)
        }
        constraints.applyTo(binding.detailConstraint)

        val header = ConstraintSet().apply { clone(binding.detailHeader) }
        header.apply {
            // 身份区与三键同处一行：左文字弹性占位，右三键紧凑靠边
            connect(
                R.id.detail_header_row,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                0,
            )
            connect(
                R.id.detail_header_row,
                ConstraintSet.END,
                R.id.detail_actions,
                ConstraintSet.START,
                16.dp,
            )
            connect(
                R.id.detail_header_row,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                0,
            )
            connect(
                R.id.detail_header_row,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
                0,
            )
            constrainWidth(R.id.detail_header_row, ConstraintSet.MATCH_CONSTRAINT)
            constrainHeight(R.id.detail_header_row, ConstraintSet.WRAP_CONTENT)

            connect(
                R.id.detail_actions,
                ConstraintSet.END,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                0,
            )
            connect(
                R.id.detail_actions,
                ConstraintSet.TOP,
                ConstraintSet.PARENT_ID,
                ConstraintSet.TOP,
                0,
            )
            connect(
                R.id.detail_actions,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
                0,
            )
            clear(R.id.detail_actions, ConstraintSet.START)
            constrainWidth(R.id.detail_actions, ConstraintSet.WRAP_CONTENT)
            constrainHeight(R.id.detail_actions, ConstraintSet.WRAP_CONTENT)
        }
        header.applyTo(binding.detailHeader)

        binding.detailPlayButton.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                params.width = LinearLayout.LayoutParams.WRAP_CONTENT
                params.weight = 0f
                layoutParams = params
            }
            minWidth = 104.dp
            updatePadding(left = 18.dp, right = 18.dp)
        }
        binding.detailHeader.updatePadding(top = 12.dp, bottom = 12.dp)
    }

    /** 标签页把专辑与艺术家卡片按列铺开，标题、分隔和整行的曲目仍然各占一行。 只有网格布局的详情页需要它：专辑页与分栏的曲目栏是线性布局，直接跳过。 */
    protected fun setupDetailGrid() {
        val recycler = requireBinding().detailRecycler
        val layoutManager = recycler.layoutManager as? GridLayoutManager ?: return
        val adapter = recycler.adapter as? DetailListAdapter ?: return
        val effectiveWidthDp =
            if (isTabletDualPane) {
                (resources.configuration.screenWidthDp * 0.68f).toInt()
            } else {
                resources.configuration.screenWidthDp
            }
        val span =
            when {
                effectiveWidthDp >= 1040 -> 6
                effectiveWidthDp >= 820 -> 5
                effectiveWidthDp >= 560 -> 4
                else -> 3
            }
        layoutManager.spanCount = span
        layoutManager.spanSizeLookup =
            object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) =
                    if (position < adapter.itemCount && adapter.occupiesOneColumn(position)) 1
                    else span
            }
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        // see onBindingCreated
        saveStateInMemory(binding)
        super.onDestroyBinding(binding)
        binding.detailAppbar?.removeOnOffsetChangedListener(this)
        binding.detailNormalToolbar.setOnMenuItemClickListener(null)
        binding.detailRecycler.adapter = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Update in-memory saved state if we can (binding may be null) and then
        // save the instance state from that
        binding?.let(::saveStateInMemory)
        outState.putBoolean(KEY_DUAL_PANE, lastHadDualPane)
        outState.putBoolean(KEY_SCROLLED, lastWasScrolled)
    }

    override fun onOffsetChanged(appBarLayout: AppBarLayout, verticalOffset: Int) {
        val binding = requireBinding()
        val range = appBarLayout.totalScrollRange
        if (range <= 0) return
        val ratio = (abs(verticalOffset.toFloat()) / range.toFloat()).coerceIn(0f, 1f)

        val outRatio = min(ratio * 2, 1f)
        val detailHeader = binding.detailHeader
        if (detailHeader != null) {
            detailHeader.scaleX = 1 - 0.2f * outRatio / (5f / 3f)
            detailHeader.scaleY = 1 - 0.2f * outRatio / (5f / 3f)
            detailHeader.alpha = 1 - outRatio
        }

        val inRatio = ((ratio - 0.72f) / 0.28f).coerceIn(0f, 1f)
        animateToolbarView(binding.detailNormalToolbar.titleContainer, inRatio)
        animateToolbarActionButton(
            binding.detailNormalToolbar.getMenuButton(R.id.action_play),
            inRatio,
        )
        animateToolbarActionButton(
            binding.detailNormalToolbar.getMenuButton(R.id.action_shuffle),
            inRatio,
        )

        // Enable fast scrolling once fully collapsed
        binding.detailRecycler.fastScrollingEnabled = ratio == 1f
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (super.onMenuItemClick(item)) {
            return true
        }

        val parent = getToolbarParent() ?: return false
        return when (item.itemId) {
            R.id.action_sort -> {
                (this as? org.oxycblt.auxio.detail.list.DetailListAdapter.Listener<*>)
                    ?.onOpenSortMenu()
                true
            }
            R.id.action_play -> {
                onPlayParent(parent)
                true
            }
            R.id.action_shuffle -> {
                onShuffleParent(parent)
                true
            }
            else -> false
        }
    }

    protected fun setToolbarPlaybackButtonsEnabled(
        playEnabled: Boolean,
        shuffleEnabled: Boolean = playEnabled,
    ) {
        binding?.detailNormalToolbar?.apply {
            setMenuItemEnabled(R.id.action_play, playEnabled)
            setMenuItemEnabled(R.id.action_shuffle, shuffleEnabled)
        }
    }

    private fun animateToolbarView(view: View?, ratio: Float) {
        if (view == null) {
            return
        }
        view.alpha = ratio
        view.translationY = spacingSmall * (1 - ratio)
    }

    private fun animateToolbarActionButton(view: View?, ratio: Float) {
        if (view == null) {
            return
        }

        if (ratio <= 0f) {
            view.alpha = 0f
            view.translationY = spacingSmall.toFloat()
            view.visibility = View.GONE
            return
        }

        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }
        view.alpha = ratio
        view.translationY = spacingSmall * (1 - ratio)
    }

    private fun saveStateInMemory(binding: FragmentDetailBinding) {
        lastHadDualPane = binding.detailPane != null
        lastWasScrolled = binding.detailRecycler.computeVerticalScrollOffset() > 0f
    }

    protected abstract fun onPlayParent(parent: P)

    protected abstract fun onShuffleParent(parent: P)

    abstract fun onOpenParentMenu()

    private companion object {
        const val KEY_DUAL_PANE = BuildConfig.APPLICATION_ID + ".detail.DUAL_PANE"
        const val KEY_SCROLLED = BuildConfig.APPLICATION_ID + ".detail.SCROLLED"
    }
}

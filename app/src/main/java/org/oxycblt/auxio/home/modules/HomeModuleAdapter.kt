/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleAdapter.kt is part of Auxio.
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

import android.graphics.Rect
import android.os.Build
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemHomeModuleBinding
import org.oxycblt.auxio.home.discover.DiscoverAlbumCardAdapter
import org.oxycblt.auxio.list.ListSettings
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.util.defaultGridSpan
import org.oxycblt.musikr.Album

/**
 * The single outer adapter for the Discover page. Each row owns one inner RecyclerView; the module
 * id is the stable identity used both by DiffUtil and for saving the inner scroll position.
 */
class HomeModuleAdapter(
    private val reviewStore: ReviewStore,
    gridSpan: Int,
    private val onAlbumClick: (Album) -> Unit,
    private val onMore: (HomeModuleMoreAction) -> Unit,
    private val onRetry: () -> Unit,
    private val interactive: Boolean = true,
) : ListAdapter<HomeModuleUiModel, HomeModuleAdapter.ViewHolder>(DIFF) {
    private val innerScrollStates = HashMap<String, Parcelable>()
    // 跨模块共享 ViewHolder 回收池，避免发现页首屏多行横向模块重复 inflate 卡片导致掉帧
    private val carouselPool =
        RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24) }
    private val gridPool =
        RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24) }
    // Keep the raw request: 1 means "list" in the album library, but Discover grid modules should
    // fall back to the screen-size default rather than degrade to a hard-coded 2 columns.
    private var requestedGridSpan = gridSpan.coerceIn(1, MAX_GRID_SPAN)

    fun setGridSpan(span: Int) {
        val coerced = span.coerceIn(1, MAX_GRID_SPAN)
        if (requestedGridSpan != coerced) {
            requestedGridSpan = coerced
            notifyItemRangeChanged(0, itemCount)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            ItemHomeModuleBinding.inflate(LayoutInflater.from(parent.context), parent, false),
            reviewStore,
            onAlbumClick,
            onMore,
            onRetry,
            interactive,
            innerScrollStates,
            carouselPool,
            gridPool,
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val effectiveSpan =
            if (requestedGridSpan <= 1) {
                holder.itemView.context.defaultGridSpan(ListSettings.DEFAULT_ALBUM_GRID_SPAN)
            } else {
                requestedGridSpan
            }.coerceIn(MIN_GRID_SPAN, MAX_GRID_SPAN)
        holder.bind(getItem(position), effectiveSpan)
    }

    class ViewHolder(
        private val binding: ItemHomeModuleBinding,
        private val reviewStore: ReviewStore,
        private val onAlbumClick: (Album) -> Unit,
        private val onMore: (HomeModuleMoreAction) -> Unit,
        private val onRetry: () -> Unit,
        private val interactive: Boolean,
        private val innerScrollStates: MutableMap<String, Parcelable>,
        private val carouselPool: RecyclerView.RecycledViewPool,
        private val gridPool: RecyclerView.RecycledViewPool,
    ) : RecyclerView.ViewHolder(binding.root) {
        private var currentId: String? = null
        private var currentPresentation: ModulePresentation? = null
        private var currentGridSpan = 0
        private var gestureExclusionAttached = false
        private val carouselPadding =
            (CAROUSEL_PADDING_DP * binding.root.resources.displayMetrics.density).toInt()
        private val exclusionWidthPx =
            (GESTURE_EXCLUSION_DP * binding.root.resources.displayMetrics.density).toInt()

        private fun updateHorizontalGestureExclusion() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            val recycler = binding.moduleRecycler
            val shouldExclude =
                currentPresentation != ModulePresentation.GRID &&
                    recycler.isVisible &&
                    recycler.height > 0 &&
                    recycler.canScrollHorizontally(-1)
            ViewCompat.setSystemGestureExclusionRects(
                recycler,
                if (shouldExclude) listOf(Rect(0, 0, exclusionWidthPx, recycler.height))
                else emptyList(),
            )
        }

        private val horizontalScrollListener =
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    updateHorizontalGestureExclusion()
                }
            }

        private val horizontalLayoutListener =
            View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateHorizontalGestureExclusion()
            }

        fun bind(module: HomeModuleUiModel, gridSpan: Int) {
            currentId = module.id
            binding.moduleTitle.text = module.title
            val hasContent = module.state == HomeModuleState.CONTENT
            binding.moduleMore.isVisible =
                interactive && hasContent && module.moreAction != HomeModuleMoreAction.None
            binding.moduleMore.setOnClickListener {
                if (interactive && currentId != null) {
                    onMore(module.moreAction)
                }
            }

            binding.moduleRecycler.isVisible = hasContent
            binding.modulePlaceholder.isVisible =
                !hasContent && module.state != HomeModuleState.ERROR
            binding.moduleRetry.isVisible = interactive && module.state == HomeModuleState.ERROR

            when (module.state) {
                HomeModuleState.CONTENT -> {
                    val grid = module.presentation == ModulePresentation.GRID
                    val spanChanged = grid && currentGridSpan != gridSpan
                    val layoutChanged = currentPresentation != module.presentation || spanChanged
                    // Preserve the inner position across a content-only rebind as well.
                    if (binding.moduleRecycler.isVisible && !layoutChanged) {
                        binding.moduleRecycler.layoutManager?.onSaveInstanceState()?.let {
                            innerScrollStates[module.id] = it
                        }
                    }
                    if (layoutChanged) {
                        innerScrollStates.remove(module.id)
                    }
                    val horizontalPadding = carouselPadding
                    binding.moduleRecycler.setPaddingRelative(
                        horizontalPadding,
                        binding.moduleRecycler.paddingTop,
                        horizontalPadding,
                        binding.moduleRecycler.paddingBottom,
                    )
                    // Recreate only when presentation or span changes, preserving rating-only
                    // state and reusing ViewHolders from the shared pool.
                    if (layoutChanged) {
                        binding.moduleRecycler.setRecycledViewPool(if (grid) gridPool else carouselPool)
                        binding.moduleRecycler.layoutManager =
                            if (grid) {
                                GridLayoutManager(binding.moduleRecycler.context, gridSpan).apply {
                                    initialPrefetchItemCount = gridSpan * 2
                                }
                            } else {
                                LinearLayoutManager(
                                    binding.moduleRecycler.context,
                                    RecyclerView.HORIZONTAL,
                                    false,
                                ).apply {
                                    initialPrefetchItemCount = 6
                                }
                            }
                        currentPresentation = module.presentation
                        currentGridSpan = if (grid) gridSpan else 0
                    }
                    if (!gestureExclusionAttached) {
                        gestureExclusionAttached = true
                        binding.moduleRecycler.addOnScrollListener(horizontalScrollListener)
                        binding.moduleRecycler.addOnLayoutChangeListener(horizontalLayoutListener)
                    }
                    // 复用已有 Adapter（仅更新评分快照与列表 diff），避免每次刷新整排销毁重绘 ViewHolder
                    val existingAdapter = binding.moduleRecycler.adapter
                    if (grid) {
                        val gridAdapter =
                            if (!layoutChanged && existingAdapter is HomeModuleGridAdapter) {
                                existingAdapter.also { it.updateRatings(module.ratings) }
                            } else {
                                HomeModuleGridAdapter(
                                    module.ratings,
                                    gridSpan,
                                    interactive,
                                    onAlbumClick,
                                ).also { binding.moduleRecycler.adapter = it }
                            }
                        gridAdapter.submitList(module.albums)
                    } else {
                        val carouselAdapter =
                            if (!layoutChanged && existingAdapter is DiscoverAlbumCardAdapter) {
                                existingAdapter.also { it.updateRatings(module.ratings) }
                            } else {
                                DiscoverAlbumCardAdapter(
                                    reviewStore,
                                    ratings = module.ratings,
                                    interactive = interactive,
                                    onClick = onAlbumClick,
                                ).also { binding.moduleRecycler.adapter = it }
                            }
                        carouselAdapter.submitList(module.albums)
                    }
                    binding.moduleRecycler.layoutManager?.let { layout ->
                        val saved = innerScrollStates[module.id]
                        if (saved != null) {
                            layout.onRestoreInstanceState(saved)
                        } else {
                            binding.moduleRecycler.scrollToPosition(0)
                        }
                    }
                    updateHorizontalGestureExclusion()
                }
                HomeModuleState.LOADING ->
                    binding.modulePlaceholder.setText(R.string.lbl_module_loading)
                HomeModuleState.EMPTY ->
                    binding.modulePlaceholder.setText(R.string.lbl_module_empty)
                HomeModuleState.ERROR -> {
                    val errorText = module.error
                    if (errorText != null) {
                        binding.modulePlaceholder.text = errorText
                    } else {
                        binding.modulePlaceholder.setText(R.string.lbl_module_error)
                    }
                }
            }
            binding.moduleRetry.setOnClickListener { if (interactive) onRetry() }
        }

        fun recycle() {
            val id = currentId
            if (id != null && binding.moduleRecycler.isVisible) {
                binding.moduleRecycler.layoutManager?.onSaveInstanceState()?.let {
                    innerScrollStates[id] = it
                }
            }
            // Do not let a recycled row hold on to an adapter (and its click lambda).
            if (gestureExclusionAttached) {
                gestureExclusionAttached = false
                binding.moduleRecycler.removeOnScrollListener(horizontalScrollListener)
                binding.moduleRecycler.removeOnLayoutChangeListener(horizontalLayoutListener)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ViewCompat.setSystemGestureExclusionRects(binding.moduleRecycler, emptyList())
                }
            }
            binding.moduleRecycler.adapter = null
            binding.moduleMore.setOnClickListener(null)
            binding.moduleRetry.setOnClickListener(null)
            currentId = null
            currentPresentation = null
            currentGridSpan = 0
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    companion object {
        private const val CAROUSEL_PADDING_DP = 12
        private const val GESTURE_EXCLUSION_DP = 28
        private const val MIN_GRID_SPAN = 2
        private const val MAX_GRID_SPAN = 6

        private val DIFF =
            object : DiffUtil.ItemCallback<HomeModuleUiModel>() {
                override fun areItemsTheSame(
                    oldItem: HomeModuleUiModel,
                    newItem: HomeModuleUiModel,
                ) = oldItem.id == newItem.id

                override fun areContentsTheSame(
                    oldItem: HomeModuleUiModel,
                    newItem: HomeModuleUiModel,
                ) = oldItem == newItem
            }
    }
}

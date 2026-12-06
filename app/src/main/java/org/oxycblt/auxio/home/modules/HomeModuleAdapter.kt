/*
 * Copyright (c) 2026 Auxio Project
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

import android.os.Parcelable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemHomeModuleBinding
import org.oxycblt.auxio.home.discover.DiscoverAlbumCardAdapter
import org.oxycblt.auxio.review.ReviewStore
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
    // Grid modules remain card grids even when the album library itself uses list mode.
    private var gridSpan = gridSpan.coerceIn(MIN_GRID_SPAN, MAX_GRID_SPAN)

    fun setGridSpan(span: Int) {
        val coerced = span.coerceIn(MIN_GRID_SPAN, MAX_GRID_SPAN)
        if (gridSpan != coerced) {
            gridSpan = coerced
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
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(
            getItem(position),
            holder.itemView.context.let { ctx ->
                val widthDp = ctx.resources.configuration.screenWidthDp
                if (widthDp >= 600) {
                    maxOf(gridSpan, ((gridSpan * (widthDp / 380f)).toInt()).coerceIn(gridSpan, 7))
                } else {
                    gridSpan
                }
            },
        )

    class ViewHolder(
        private val binding: ItemHomeModuleBinding,
        private val reviewStore: ReviewStore,
        private val onAlbumClick: (Album) -> Unit,
        private val onMore: (HomeModuleMoreAction) -> Unit,
        private val onRetry: () -> Unit,
        private val interactive: Boolean,
        private val innerScrollStates: MutableMap<String, Parcelable>,
    ) : RecyclerView.ViewHolder(binding.root) {
        private var currentId: String? = null
        private var currentPresentation: ModulePresentation? = null
        private var currentGridSpan = 0
        private val carouselPadding =
            (CAROUSEL_PADDING_DP * binding.root.resources.displayMetrics.density).toInt()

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
                    val horizontalPadding = if (grid) 0 else carouselPadding
                    binding.moduleRecycler.setPaddingRelative(
                        horizontalPadding,
                        binding.moduleRecycler.paddingTop,
                        horizontalPadding,
                        binding.moduleRecycler.paddingBottom,
                    )
                    // Recreate only when presentation or span changes, preserving rating-only
                    // state.
                    if (layoutChanged) {
                        binding.moduleRecycler.layoutManager =
                            if (grid) {
                                GridLayoutManager(binding.moduleRecycler.context, gridSpan)
                            } else {
                                LinearLayoutManager(
                                    binding.moduleRecycler.context,
                                    RecyclerView.HORIZONTAL,
                                    false,
                                )
                            }
                        currentPresentation = module.presentation
                        currentGridSpan = if (grid) gridSpan else 0
                    }
                    // A fresh adapter binds the rating snapshot carried by the UiModel, so a score
                    // change is reflected even when the album list itself did not change.
                    binding.moduleRecycler.adapter =
                        if (grid) {
                            HomeModuleGridAdapter(
                                module.ratings,
                                gridSpan,
                                interactive,
                                onAlbumClick,
                            )
                        } else {
                            DiscoverAlbumCardAdapter(
                                reviewStore,
                                ratings = module.ratings,
                                interactive = interactive,
                                onClick = onAlbumClick,
                            )
                        }
                    when (val adapter = binding.moduleRecycler.adapter) {
                        is HomeModuleGridAdapter -> adapter.submitList(module.albums)
                        is DiscoverAlbumCardAdapter -> adapter.submitList(module.albums)
                    }
                    binding.moduleRecycler.layoutManager?.let { layout ->
                        val saved = innerScrollStates[module.id]
                        if (saved != null) {
                            layout.onRestoreInstanceState(saved)
                        } else {
                            binding.moduleRecycler.scrollToPosition(0)
                        }
                    }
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
        private const val CAROUSEL_PADDING_DP = 10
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

/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * SortModeAdapter.kt is part of Auxio.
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

package org.oxycblt.auxio.list.sort

import android.graphics.Color
import android.graphics.Typeface
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import org.oxycblt.auxio.databinding.ItemSortModeBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.list.adapter.FlexibleListAdapter
import org.oxycblt.auxio.list.recycler.DialogRecyclerView
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.inflater

/**
 * A [FlexibleListAdapter] that displays a list of [Sort.Mode]s.
 *
 * @param listener A [ClickableListListener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class SortModeAdapter(private val listener: ClickableListListener<Sort.Mode>) :
    FlexibleListAdapter<Sort.Mode, SortModeViewHolder>(SortModeViewHolder.DIFF_CALLBACK) {
    /** The currently selected [Sort.Mode] item in this adapter. */
    var currentMode: Sort.Mode? = null
        private set

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        SortModeViewHolder.from(parent)

    override fun onBindViewHolder(holder: SortModeViewHolder, position: Int) {
        throw NotImplementedError()
    }

    override fun onBindViewHolder(holder: SortModeViewHolder, position: Int, payload: List<Any>) {
        val mode = getItem(position)
        if (payload.isEmpty()) {
            holder.bind(mode, listener)
        }
        holder.setSelected(mode == currentMode)
    }

    /**
     * Select a new [Sort.Mode] option, unselecting the prior one. Does nothing if [mode] equals
     * [currentMode].
     *
     * @param mode The new [Sort.Mode] to select. Should be in the adapter data.
     */
    fun setSelected(mode: Sort.Mode) {
        if (mode == currentMode) return
        val oldMode = currentList.indexOf(currentMode)
        val newMode = currentList.indexOf(mode)
        currentMode = mode
        if (oldMode > -1) {
            notifyItemChanged(oldMode, PAYLOAD_SELECTION_CHANGED)
        }
        if (newMode > -1) {
            notifyItemChanged(newMode, PAYLOAD_SELECTION_CHANGED)
        }
    }

    private companion object {
        val PAYLOAD_SELECTION_CHANGED = Any()
    }
}

/**
 * A [DialogRecyclerView.ViewHolder] that displays a [Sort.Mode].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class SortModeViewHolder private constructor(private val binding: ItemSortModeBinding) :
    DialogRecyclerView.ViewHolder(binding.root) {
    fun bind(mode: Sort.Mode, listener: ClickableListListener<Sort.Mode>) {
        listener.bind(mode, this)
        binding.sortLabel.text = binding.context.getString(mode.stringRes)
    }

    fun setSelected(selected: Boolean) {
        val ctx = binding.context
        val primary =
            ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val onSurface =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurface).defaultColor
        val density = ctx.resources.displayMetrics.density

        binding.sortRadio.isChecked = selected
        binding.sortCurrentBadge.isVisible = selected
        binding.sortLabel.setTextColor(if (selected) primary else onSurface)
        binding.sortLabel.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)

        if (selected) {
            binding.sortOptionCard.setCardBackgroundColor(
                ColorUtils.setAlphaComponent(primary, 26)
            )
            binding.sortOptionCard.strokeColor = ColorUtils.setAlphaComponent(primary, 64)
            binding.sortOptionCard.strokeWidth = (1f * density).toInt().coerceAtLeast(1)
        } else {
            binding.sortOptionCard.setCardBackgroundColor(Color.TRANSPARENT)
            binding.sortOptionCard.strokeWidth = 0
        }
    }

    companion object {
        fun from(parent: ViewGroup) =
            SortModeViewHolder(
                ItemSortModeBinding.inflate(parent.context.inflater, parent, false)
            )

        val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<Sort.Mode>() {
                override fun areItemsTheSame(oldItem: Sort.Mode, newItem: Sort.Mode) =
                    oldItem == newItem

                override fun areContentsTheSame(oldItem: Sort.Mode, newItem: Sort.Mode) =
                    oldItem == newItem
            }
    }
}

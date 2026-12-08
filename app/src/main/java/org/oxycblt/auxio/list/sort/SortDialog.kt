/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * SortDialog.kt is part of Auxio.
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

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogSortBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * Editorial MD3 bottom-sheet sort picker.
 *
 * 点选排序依据立即更新高亮并应用排序，可在弹窗内直接翻转升序/降序，点底部「完成」关闭。
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class SortDialog :
    ViewBindingBottomSheetDialogFragment<DialogSortBinding>(), ClickableListListener<Sort.Mode> {
    private val modeAdapter = SortModeAdapter(@Suppress("LeakingThis") this)

    private var currentDirection = Sort.Direction.ASCENDING

    abstract fun getInitialSort(): Sort?

    abstract fun applyChosenSort(sort: Sort)

    abstract fun getModeChoices(): List<Sort.Mode>

    override fun onCreateBinding(inflater: LayoutInflater) = DialogSortBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogSortBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.sortModeRecycler.adapter = modeAdapter
        binding.sortModeRecycler.itemAnimator = null
        binding.sortDirectionToggle.setOnClickListener { toggleDirection() }
        binding.sortDoneBtn.setOnClickListener { dismiss() }

        // --- STATE SETUP ---
        modeAdapter.update(getModeChoices(), UpdateInstructions.Diff)

        val initial = getInitialSort()
        if (initial != null) {
            currentDirection = initial.direction
            modeAdapter.setSelected(initial.mode)
        }
        updateDirectionButton()
    }

    override fun onClick(item: Sort.Mode, viewHolder: RecyclerView.ViewHolder) {
        val direction =
            if (item == Sort.Mode.ByDuration && modeAdapter.currentMode != item) {
                Sort.Direction.DESCENDING
            } else {
                currentDirection
            }
        currentDirection = direction
        modeAdapter.setSelected(item)
        updateDirectionButton()
        applyChosenSort(Sort(item, direction))
    }

    private fun toggleDirection() {
        currentDirection =
            if (currentDirection == Sort.Direction.ASCENDING) {
                Sort.Direction.DESCENDING
            } else {
                Sort.Direction.ASCENDING
            }
        updateDirectionButton()
        modeAdapter.currentMode?.let { applyChosenSort(Sort(it, currentDirection)) }
    }

    private fun updateDirectionButton() {
        val binding = requireBinding()
        val isAsc = currentDirection == Sort.Direction.ASCENDING
        binding.sortDirectionToggle.text =
            binding.context.getString(
                if (isAsc) R.string.lbl_sort_asc else R.string.lbl_sort_dsc
            )
        binding.sortDirectionToggle.setIconResource(
            if (isAsc) R.drawable.ic_arrow_upward_24 else R.drawable.ic_arrow_downward_24
        )
    }
}

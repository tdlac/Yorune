/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AccentGridLayoutManager.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * A [GridLayoutManager] that arranges Editorial Mini-UI palette cards in 2 columns (or 3 columns
 * on wider containers).
 */
class AccentGridLayoutManager(
    context: Context,
    attrs: AttributeSet,
    defStyleAttr: Int,
    defStyleRes: Int,
) : GridLayoutManager(context, attrs, defStyleAttr, defStyleRes) {
    private val wideThresholdPx = (520f * context.resources.displayMetrics.density).toInt()
    private var lastWidth = -1

    override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
        if (width > 0 && lastWidth != width) {
            spanCount = if (width >= wideThresholdPx) 3 else 2
            lastWidth = width
        }
        super.onLayoutChildren(recycler, state)
    }
}

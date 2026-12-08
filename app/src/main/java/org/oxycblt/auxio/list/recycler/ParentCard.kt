/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ParentCard.kt is part of Auxio.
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

package org.oxycblt.auxio.list.recycler

import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemParentBinding
import org.oxycblt.auxio.list.AlbumViewDensity
import org.oxycblt.auxio.list.ParentMetaSnapshot
import org.oxycblt.auxio.list.ParentViewConfig
import org.oxycblt.auxio.list.sort.Sort
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.util.effectiveCardDensitySpan
import org.oxycblt.musikr.MusicParent

internal object ParentCard {
    fun bindGrid(
        root: View,
        title: TextView,
        subtitle: TextView,
        primaryBadge: TextView,
        secondaryBadge: TextView,
        parent: MusicParent,
        type: MusicType,
        config: ParentViewConfig,
        snapshot: ParentMetaSnapshot,
        sortMode: Sort.Mode?,
        spanCount: Int,
    ) {
        val display =
            LibraryCardFormatters.parent(
                root.context,
                parent,
                type,
                config,
                snapshot,
                sortMode ?: Sort.Mode.ByName,
            )
        val compact = config.density == AlbumViewDensity.COMPACT
        val density = root.resources.displayMetrics.density
        val densitySpan = root.context.effectiveCardDensitySpan(spanCount)
        val padding = ((if (compact) 4 else 6) * density).toInt()
        root.setPadding(
            padding,
            padding,
            padding,
            ((if (compact) 4 else 8) * density).toInt(),
        )
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        subtitle.maxLines = 1
        subtitle.ellipsize = TextUtils.TruncateAt.END
        subtitle.text = display.subtitle
        subtitle.isVisible = display.subtitle != null

        if (compact) {
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        } else {
            when (densitySpan) {
                2 -> {
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                }
                3 -> {
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                }
                4 -> {
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                }
                else -> {
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                }
            }
        }

        val badges = if (densitySpan >= 5) emptyList() else display.badges
        listOf(primaryBadge, secondaryBadge).forEachIndexed { index, view ->
            view.text = badges.getOrNull(index)
            view.isVisible = badges.getOrNull(index) != null
        }
    }

    fun bindList(
        binding: ItemParentBinding,
        parent: MusicParent,
        type: MusicType,
        config: ParentViewConfig,
        snapshot: ParentMetaSnapshot,
        sortMode: Sort.Mode?,
        defaultNameTextSize: Float,
        defaultInfoTextSize: Float,
    ) {
        val display =
            LibraryCardFormatters.parent(
                binding.root.context,
                parent,
                type,
                config,
                snapshot,
                sortMode ?: Sort.Mode.ByName,
            )
        val compact = config.density == AlbumViewDensity.COMPACT
        val verticalPadding =
            binding.root.context.resources.getDimensionPixelSize(
                if (compact) R.dimen.spacing_tiny else R.dimen.spacing_mid_medium
            )
        binding.root.setPadding(
            binding.root.paddingLeft,
            verticalPadding,
            binding.root.paddingRight,
            verticalPadding,
        )
        binding.parentName.setTextSize(
            if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
            if (compact) 12f else defaultNameTextSize,
        )
        binding.parentInfo.setTextSize(
            if (compact) TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX,
            if (compact) 10.5f else defaultInfoTextSize,
        )
        binding.parentInfo.text =
            (listOfNotNull(display.subtitle) + display.badges).joinToString(" · ")
        binding.parentInfo.maxLines = 1
        binding.parentInfo.ellipsize = TextUtils.TruncateAt.END
        binding.parentInfo.isVisible = binding.parentInfo.text.isNotBlank()
    }
}

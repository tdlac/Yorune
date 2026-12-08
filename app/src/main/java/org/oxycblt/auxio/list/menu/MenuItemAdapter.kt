/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * MenuItemAdapter.kt is part of Auxio.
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

package org.oxycblt.auxio.list.menu

import android.graphics.Typeface
import android.view.MenuItem
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import org.oxycblt.auxio.databinding.ItemMenuOptionBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.list.adapter.FlexibleListAdapter
import org.oxycblt.auxio.list.recycler.DialogRecyclerView
import org.oxycblt.auxio.util.inflater

/** Optional trailing metadata rendered on the right side of a menu option row. */
data class MenuTrailing(
    val trailingText: String? = null,
    val badgeText: String? = null,
    val showChevron: Boolean = false,
    val monospaceTrailing: Boolean = false,
) {
    companion object {
        val NONE = MenuTrailing()
    }
}

/** A menu item paired with optional trailing status/navigation hints. */
data class MenuOptionItem(
    val menuItem: MenuItem,
    val trailing: MenuTrailing = MenuTrailing.NONE,
)

/**
 * Displays a list of [MenuOptionItem]s as editorial MD3 bottom-sheet rows.
 *
 * @param listener A [ClickableListListener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class MenuItemAdapter(private val listener: ClickableListListener<MenuItem>) :
    FlexibleListAdapter<MenuOptionItem, MenuItemViewHolder>(MenuItemViewHolder.DIFF_CALLBACK) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        MenuItemViewHolder.from(parent)

    override fun onBindViewHolder(holder: MenuItemViewHolder, position: Int) {
        holder.bind(getItem(position), listener)
    }
}

/**
 * A [DialogRecyclerView.ViewHolder] that displays a [MenuOptionItem].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class MenuItemViewHolder private constructor(private val binding: ItemMenuOptionBinding) :
    DialogRecyclerView.ViewHolder(binding.root) {
    fun bind(option: MenuOptionItem, listener: ClickableListListener<MenuItem>) {
        val item = option.menuItem
        val trailing = option.trailing
        listener.bind(item, this)
        binding.root.isEnabled = item.isEnabled
        binding.root.alpha = if (item.isEnabled) 1f else 0.45f
        binding.menuIcon.setImageDrawable(item.icon)
        binding.title.text = item.title
        binding.title.isEnabled = item.isEnabled

        val hasBadge = !trailing.badgeText.isNullOrBlank()
        binding.menuBadgeCard.isVisible = hasBadge
        binding.menuBadge.text = trailing.badgeText.orEmpty()

        val hasTrailing = !trailing.trailingText.isNullOrBlank()
        binding.menuTrailing.isVisible = hasTrailing
        binding.menuTrailing.text = trailing.trailingText.orEmpty()
        binding.menuTrailing.typeface =
            if (trailing.monospaceTrailing) Typeface.MONOSPACE else Typeface.DEFAULT

        binding.menuChevron.isVisible = trailing.showChevron
    }

    companion object {
        fun from(parent: ViewGroup) =
            MenuItemViewHolder(
                ItemMenuOptionBinding.inflate(parent.context.inflater, parent, false)
            )

        val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<MenuOptionItem>() {
                override fun areItemsTheSame(oldItem: MenuOptionItem, newItem: MenuOptionItem) =
                    oldItem.menuItem.itemId == newItem.menuItem.itemId

                override fun areContentsTheSame(oldItem: MenuOptionItem, newItem: MenuOptionItem) =
                    oldItem.menuItem.title.toString() == newItem.menuItem.title.toString() &&
                        oldItem.menuItem.isEnabled == newItem.menuItem.isEnabled &&
                        oldItem.trailing == newItem.trailing
            }
    }
}

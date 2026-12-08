/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
 * MenuDialogFragment.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.appcompat.view.SupportMenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.databinding.DialogMenuBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.ui.ViewBindingBottomSheetDialogFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.systemBarInsetsCompat
import timber.log.Timber as L

/**
 * A [ViewBindingBottomSheetDialogFragment] that displays basic music information and a series of
 * options.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class MenuDialogFragment<M : Menu> :
    ViewBindingBottomSheetDialogFragment<DialogMenuBinding>(), ClickableListListener<MenuItem> {
    protected abstract val menuModel: MenuViewModel
    protected abstract val listModel: ListViewModel
    private val menuAdapter = MenuItemAdapter(@Suppress("LeakingThis") this)

    abstract val parcel: Menu.Parcel

    abstract fun getDisabledItemIds(menu: M): Set<Int>

    open fun getInvisibleItemIds(menu: M): Set<Int> = emptySet()

    open fun onCustomizeMenuItem(item: MenuItem, menu: M) {}

    /** Optional trailing metadata (badge, status text, chevron) for each menu row. */
    open fun getMenuItemTrailing(item: MenuItem, menu: M): MenuTrailing = MenuTrailing.NONE

    abstract fun updateMenu(binding: DialogMenuBinding, menu: M)

    abstract fun onClick(item: MenuItem, menu: M)

    override fun onCreateBinding(inflater: LayoutInflater) = DialogMenuBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        val baseBottomPad = (16 * resources.displayMetrics.density).toInt()
        binding.menuOptionRecycler.updatePadding(bottom = baseBottomPad)
        binding.menuName.isSelected = true
        binding.menuInfo.isSelected = true
        binding.menuOptionRecycler.apply {
            adapter = menuAdapter
            itemAnimator = null
        }

        // --- VIEWMODEL SETUP ---
        listModel.menu.consume()
        menuModel.setMenu(parcel)
        collectImmediately(menuModel.currentMenu, this::updateMenu)
    }

    override fun onDestroyBinding(binding: DialogMenuBinding) {
        super.onDestroyBinding(binding)
        binding.menuName.isSelected = false
        binding.menuInfo.isSelected = false
        binding.menuOptionRecycler.adapter = null
    }

    private fun updateMenu(menu: Menu?) {
        if (menu == null) {
            L.d("No menu to show, navigating away")
            findNavController().navigateUp()
            return
        }

        @Suppress("UNCHECKED_CAST") val casted = menu as? M
        check(casted != null) { "Unexpected menu instance ${menu::class.simpleName}" }

        @SuppressLint("RestrictedApi") val builder = MenuBuilder(requireContext())
        SupportMenuInflater(requireContext()).inflate(casted.res, builder)

        val disabledIds = getDisabledItemIds(casted)
        val invisibleIds = getInvisibleItemIds(casted)
        val visible =
            builder.children
                .filter { !invisibleIds.contains(it.itemId) }
                .mapTo(mutableListOf()) { item ->
                    item.isEnabled = !disabledIds.contains(item.itemId)
                    onCustomizeMenuItem(item, casted)
                    MenuOptionItem(item, getMenuItemTrailing(item, casted))
                }
        menuAdapter.update(visible, UpdateInstructions.Diff)

        updateMenu(requireBinding(), casted)
    }

    final override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
        findNavController().navigateUp()
        @Suppress("UNCHECKED_CAST") onClick(item, menuModel.currentMenu.value as M)
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CompactMetaDialog.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.graphics.Canvas
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import java.util.Collections
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogCompactMetaBinding
import org.oxycblt.auxio.databinding.ItemPlaybackActionBinding
import org.oxycblt.auxio.list.EditClickListListener
import org.oxycblt.auxio.list.recycler.DialogRecyclerView
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import timber.log.Timber as L

/** Material editor for selecting and ordering doujin metadata rows in compact playback layout. */
@AndroidEntryPoint
class CompactMetaDialog :
    ViewBindingMaterialDialogFragment<DialogCompactMetaBinding>(),
    EditClickListListener<CompactMetaRow> {
    @Inject lateinit var playbackSettings: PlaybackSettings

    private val adapter = CompactMetaAdapter(this)
    private var touchHelper: ItemTouchHelper? = null
    private var saveButton: Button? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogCompactMetaBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(R.string.set_compact_meta_fields)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                val fields = adapter.selectedFields
                L.d("Committing compact metadata field changes: $fields")
                playbackSettings.compactMetaFields = fields
            }
            .setNegativeButton(R.string.lbl_cancel, null)
    }

    override fun onBindingCreated(
        binding: DialogCompactMetaBinding,
        savedInstanceState: Bundle?,
    ) {
        adapter.submit(restoreRows(savedInstanceState))
        binding.compactMetaRecycler.adapter = adapter
        touchHelper =
            ItemTouchHelper(CompactMetaDragCallback(adapter)).also {
                it.attachToRecyclerView(binding.compactMetaRecycler)
            }
        updateSaveButton()
    }

    override fun onStart() {
        super.onStart()
        saveButton = (requireDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE)
        updateSaveButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putIntArray(KEY_ORDER, adapter.rows.map { it.field.intCode }.toIntArray())
        outState.putBooleanArray(KEY_SELECTED, adapter.rows.map { it.selected }.toBooleanArray())
    }

    override fun onDestroyBinding(binding: DialogCompactMetaBinding) {
        binding.compactMetaRecycler.adapter = null
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        saveButton = null
    }

    override fun onClick(item: CompactMetaRow, viewHolder: RecyclerView.ViewHolder) {
        adapter.toggle(item.field)
        updateSaveButton()
    }

    override fun onPickUp(viewHolder: RecyclerView.ViewHolder) {
        requireNotNull(touchHelper) { "ItemTouchHelper was not available" }.startDrag(viewHolder)
    }

    private fun updateSaveButton() {
        saveButton?.isEnabled = adapter.selectedFields.isNotEmpty()
    }

    private fun restoreRows(savedInstanceState: Bundle?): List<CompactMetaRow> {
        val saved = playbackSettings.compactMetaFields
        if (savedInstanceState == null) {
            return CompactMetaField.withRemaining(saved).map {
                CompactMetaRow(it, it in saved)
            }
        }

        val restoredOrder =
            savedInstanceState
                .getIntArray(KEY_ORDER)
                ?.toList()
                .orEmpty()
                .mapNotNull(CompactMetaField::fromIntCode)
        val order = CompactMetaField.withRemaining(restoredOrder)
        val selected = savedInstanceState.getBooleanArray(KEY_SELECTED)
        val selectedFields =
            if (selected != null && selected.size == restoredOrder.size) {
                restoredOrder.filterIndexed { index, _ -> selected[index] }.toSet()
            } else {
                saved.toSet()
            }
        return order.map { CompactMetaRow(it, it in selectedFields) }
    }

    companion object {
        const val TAG = "compact_meta"
        private const val KEY_ORDER = "auxio.compact_meta.order"
        private const val KEY_SELECTED = "auxio.compact_meta.selected"
    }
}

data class CompactMetaRow(val field: CompactMetaField, val selected: Boolean)

internal class CompactMetaAdapter(
    private val listener: EditClickListListener<CompactMetaRow>
) : RecyclerView.Adapter<CompactMetaAdapter.ViewHolder>() {
    var rows: List<CompactMetaRow> = emptyList()
        private set

    val selectedFields: List<CompactMetaField>
        get() = rows.filter { it.selected }.map { it.field }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(
            ItemPlaybackActionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(rows[position], listener)
    }

    fun submit(newRows: List<CompactMetaRow>) {
        rows = newRows.toList()
        @Suppress("NotifyDataSetChanged") notifyDataSetChanged()
    }

    fun toggle(field: CompactMetaField) {
        val index = rows.indexOfFirst { it.field == field }
        if (index !in rows.indices) return
        rows =
            rows.toMutableList().also { it[index] = it[index].copy(selected = !it[index].selected) }
        notifyItemChanged(index)
    }

    fun move(from: Int, to: Int) {
        if (from !in rows.indices || to !in rows.indices) return
        rows = rows.toMutableList().also { Collections.swap(it, from, to) }
        notifyItemMoved(from, to)
    }

    class ViewHolder(private val binding: ItemPlaybackActionBinding) :
        DialogRecyclerView.ViewHolder(binding.root) {
        fun bind(row: CompactMetaRow, listener: EditClickListListener<CompactMetaRow>) {
            listener.bind(row, this, dragHandle = binding.playbackActionDragHandle)
            binding.playbackActionCheckBox.setText(row.field.labelRes)
            binding.playbackActionCheckBox.isChecked = row.selected
        }
    }
}

private class CompactMetaDragCallback(private val adapter: CompactMetaAdapter) :
    ItemTouchHelper.Callback() {
    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) =
        makeFlag(ItemTouchHelper.ACTION_STATE_DRAG, ItemTouchHelper.UP or ItemTouchHelper.DOWN)

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        viewHolder.itemView.translationX = dX
        viewHolder.itemView.translationY = dY
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        viewHolder.itemView.translationX = 0f
        viewHolder.itemView.translationY = 0f
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean {
        adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
        return true
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

    override fun isLongPressDragEnabled() = false
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackActionsDialog.kt is part of Auxio.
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
import org.oxycblt.auxio.databinding.DialogPlaybackActionsBinding
import org.oxycblt.auxio.databinding.ItemPlaybackActionBinding
import org.oxycblt.auxio.list.EditClickListListener
import org.oxycblt.auxio.list.recycler.DialogRecyclerView
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import timber.log.Timber as L

/** Material editor for the actions shared by playback, fullscreen lyrics, and queue. */
@AndroidEntryPoint
class PlaybackActionsDialog :
    ViewBindingMaterialDialogFragment<DialogPlaybackActionsBinding>(),
    EditClickListListener<PlaybackActionRow> {
    @Inject lateinit var playbackSettings: PlaybackSettings

    private val adapter = PlaybackActionsAdapter(this)
    private var touchHelper: ItemTouchHelper? = null
    private var saveButton: Button? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogPlaybackActionsBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(R.string.set_playback_bottom_actions)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                val actions = adapter.selectedActions
                L.d("Committing playback action changes: $actions")
                playbackSettings.bottomActions = actions
            }
            .setNegativeButton(R.string.lbl_cancel, null)
    }

    override fun onBindingCreated(
        binding: DialogPlaybackActionsBinding,
        savedInstanceState: Bundle?,
    ) {
        adapter.submit(restoreRows(savedInstanceState))
        binding.playbackActionsRecycler.adapter = adapter
        touchHelper =
            ItemTouchHelper(PlaybackActionDragCallback(adapter)).also {
                it.attachToRecyclerView(binding.playbackActionsRecycler)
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
        outState.putIntArray(KEY_ORDER, adapter.rows.map { it.action.intCode }.toIntArray())
        outState.putBooleanArray(KEY_SELECTED, adapter.rows.map { it.selected }.toBooleanArray())
    }

    override fun onDestroyBinding(binding: DialogPlaybackActionsBinding) {
        binding.playbackActionsRecycler.adapter = null
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        saveButton = null
    }

    override fun onClick(item: PlaybackActionRow, viewHolder: RecyclerView.ViewHolder) {
        adapter.toggle(item.action)
        updateSaveButton()
    }

    override fun onPickUp(viewHolder: RecyclerView.ViewHolder) {
        requireNotNull(touchHelper) { "ItemTouchHelper was not available" }.startDrag(viewHolder)
    }

    private fun updateSaveButton() {
        saveButton?.isEnabled = adapter.selectedActions.isNotEmpty()
    }

    private fun restoreRows(savedInstanceState: Bundle?): List<PlaybackActionRow> {
        val saved = playbackSettings.bottomActions
        if (savedInstanceState == null) {
            return PlaybackBottomAction.withRemaining(saved).map {
                PlaybackActionRow(it, it in saved)
            }
        }

        val restoredOrder =
            savedInstanceState
                .getIntArray(KEY_ORDER)
                ?.toList()
                .orEmpty()
                .mapNotNull(PlaybackBottomAction::fromIntCode)
        val order = PlaybackBottomAction.withRemaining(restoredOrder)
        val selected = savedInstanceState.getBooleanArray(KEY_SELECTED)
        val selectedActions =
            if (selected != null && selected.size == restoredOrder.size) {
                restoredOrder.filterIndexed { index, _ -> selected[index] }.toSet()
            } else {
                saved.toSet()
            }
        return order.map { PlaybackActionRow(it, it in selectedActions) }
    }

    companion object {
        const val TAG = "playback_actions"
        private const val KEY_ORDER = "auxio.playback_actions.order"
        private const val KEY_SELECTED = "auxio.playback_actions.selected"
    }
}

data class PlaybackActionRow(val action: PlaybackBottomAction, val selected: Boolean)

internal class PlaybackActionsAdapter(
    private val listener: EditClickListListener<PlaybackActionRow>
) : RecyclerView.Adapter<PlaybackActionsAdapter.ViewHolder>() {
    var rows: List<PlaybackActionRow> = emptyList()
        private set

    val selectedActions: List<PlaybackBottomAction>
        get() = rows.filter { it.selected }.map { it.action }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(
            ItemPlaybackActionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(rows[position], listener)
    }

    fun submit(newRows: List<PlaybackActionRow>) {
        rows = newRows.toList()
        @Suppress("NotifyDataSetChanged") notifyDataSetChanged()
    }

    fun toggle(action: PlaybackBottomAction) {
        val index = rows.indexOfFirst { it.action == action }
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
        fun bind(row: PlaybackActionRow, listener: EditClickListListener<PlaybackActionRow>) {
            listener.bind(row, this, dragHandle = binding.playbackActionDragHandle)
            binding.playbackActionCheckBox.setText(row.action.labelRes)
            binding.playbackActionCheckBox.isChecked = row.selected
        }
    }
}

private class PlaybackActionDragCallback(private val adapter: PlaybackActionsAdapter) :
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

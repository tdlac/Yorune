/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModulesDialog.kt is part of Auxio.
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

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.util.Collections
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogHomeModulesBinding
import org.oxycblt.auxio.databinding.ItemHomeModuleAddBinding
import org.oxycblt.auxio.databinding.ItemHomeModuleEditBinding
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.list.recycler.DialogRecyclerView
import org.oxycblt.auxio.review.ReviewStore
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately

/** Material dialog for the Discover page modules, styled like the library tab editor. */
@AndroidEntryPoint
class HomeModulesDialog : ViewBindingMaterialDialogFragment<DialogHomeModulesBinding>() {
    private val viewModel: HomeModulesViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()

    @Inject lateinit var reviewStore: ReviewStore

    private lateinit var editAdapter: HomeModuleEditAdapter
    private lateinit var previewAdapter: HomeModuleAdapter
    private var touchHelper: ItemTouchHelper? = null
    private var previewing = false
    private var saveButton: Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A fresh open starts from the saved configuration; rotation keeps the draft.
        if (savedInstanceState == null) {
            viewModel.resetDraft()
        }
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogHomeModulesBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered 28dp Editorial MD3 modal card provides its own header and footer actions.
    }

    override fun onBindingCreated(binding: DialogHomeModulesBinding, savedInstanceState: Bundle?) {
        binding.homeModulesCloseBtn.setOnClickListener { dismiss() }
        binding.homeModulesCancelBtn.setOnClickListener { dismiss() }
        binding.homeModulesSaveBtn.setOnClickListener {
            viewModel.commit()
            dismiss()
        }
        binding.homeModulesPreviewBtn.setOnClickListener {
            togglePreview(binding.homeModulesPreviewBtn)
        }
        saveButton = binding.homeModulesSaveBtn

        editAdapter =
            HomeModuleEditAdapter(
                onChange = { viewModel.update(it) },
                onToggle = { at, visible ->
                    viewModel.updateDraftModules(at) { it.copy(visible = visible) }
                },
                onEdit = { at -> openEditor(at) },
                onRemove = { at -> viewModel.removeModule(at) },
                onPickUp = { touchHelper?.startDrag(it) },
                onAdd = { showAddDialog() },
            )
        previewAdapter =
            HomeModuleAdapter(
                reviewStore,
                homeModel.albumGridSpan.value,
                onAlbumClick = {},
                onMore = {},
                onRetry = {},
                interactive = false,
            )

        binding.moduleRecycler.adapter = editAdapter
        touchHelper =
            ItemTouchHelper(EditDragCallback(editAdapter)).also {
                it.attachToRecyclerView(binding.moduleRecycler)
            }

        collectImmediately(viewModel.draft) { draft ->
            editAdapter.submit(draft.modules, draft.modules.size < HomeLayout.MAX_MODULES)
            saveButton?.isEnabled = draft.modules.any { it.visible }
        }
        collect(viewModel.preview) { previewAdapter.submitList(it) }
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.90f)
        saveButton?.isEnabled = viewModel.draft.value.modules.any { it.visible }
    }

    private fun togglePreview(button: Button) {
        previewing = !previewing
        button.setText(if (previewing) R.string.lbl_module_edit else R.string.lbl_module_preview)
        binding?.moduleRecycler?.adapter = if (previewing) previewAdapter else editAdapter
        touchHelper?.attachToRecyclerView(if (previewing) null else binding?.moduleRecycler)
    }

    private fun openEditor(at: Int) {
        val module = viewModel.draft.value.modules.getOrNull(at) ?: return
        val label =
            module.titleOverride?.takeIf { it.isNotBlank() } ?: getString(defaultTitle(module.type))
        HomeModuleEditDialog.newInstance(
                at,
                module.type,
                label,
                module.titleOverride,
                module.maxItems,
                module.params.value,
                module.presentation,
            )
            .show(parentFragmentManager, "home_module_edit")
    }

    private fun showAddDialog() {
        val types = HomeModuleType.entries
        val labels = types.map { getString(defaultTitle(it)) }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.lbl_add_module)
            .setSingleChoiceItems(labels, -1) { dialog, which ->
                val type = types[which]
                dialog.dismiss()
                HomeModuleEditDialog.newAddInstance(type, labels[which])
                    .show(parentFragmentManager, "home_module_edit")
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    override fun onDestroyBinding(binding: DialogHomeModulesBinding) {
        binding.moduleRecycler.adapter = null
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        saveButton = null
    }

    internal companion object {
        fun defaultTitle(type: HomeModuleType) =
            when (type) {
                HomeModuleType.DAILY -> R.string.lbl_daily_recommend
                HomeModuleType.RECENT_ADDED -> R.string.lbl_recently_added
                HomeModuleType.RECENT_LISTENED -> R.string.lbl_recently_played
                HomeModuleType.TOP_RATED -> R.string.lbl_top_rated
                HomeModuleType.UNPLAYED -> R.string.lbl_unplayed
                HomeModuleType.CIRCLE -> R.string.lbl_circle_module
                HomeModuleType.CV -> R.string.lbl_cv_module
                HomeModuleType.SERIES -> R.string.lbl_series_module
                HomeModuleType.GENRE -> R.string.lbl_genre_module
                HomeModuleType.LISTEN_LATER -> R.string.lbl_listen_later
                HomeModuleType.COLLECTION -> R.string.lbl_work_collections
            }
    }
}

private const val MODULE_ROW = 1
private const val ADD_ROW = 2

/** One module row, styled after [item_tab.xml]. */
internal class HomeModuleEditAdapter(
    private val onChange: (HomeLayout) -> Unit,
    private val onToggle: (Int, Boolean) -> Unit,
    private val onEdit: (Int) -> Unit,
    private val onRemove: (Int) -> Unit,
    private val onPickUp: (RecyclerView.ViewHolder) -> Unit,
    private val onAdd: () -> Unit,
    private var canAdd: Boolean = true,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var modules: MutableList<HomeModuleConfig> = mutableListOf()

    fun submit(items: List<HomeModuleConfig>, canAdd: Boolean) {
        if (items == modules.toList() && this.canAdd == canAdd) return
        modules = items.toMutableList()
        this.canAdd = canAdd
        notifyDataSetChanged()
    }

    override fun getItemCount() = modules.size + if (canAdd) 1 else 0

    override fun getItemViewType(position: Int) =
        if (position == modules.size) ADD_ROW else MODULE_ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == ADD_ROW) {
            AddViewHolder(
                ItemHomeModuleAddBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
        } else {
            ViewHolder(
                ItemHomeModuleEditBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                )
            )
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is ViewHolder) holder.bind(modules[position])
    }

    inner class AddViewHolder(private val binding: ItemHomeModuleAddBinding) :
        DialogRecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onAdd() }
        }
    }

    fun move(from: Int, to: Int) {
        if (from !in modules.indices || to !in modules.indices) return
        Collections.swap(modules, from, to)
        notifyItemMoved(from, to)
        onChange(HomeLayout(modules = modules.toList()))
    }

    inner class ViewHolder(private val binding: ItemHomeModuleEditBinding) :
        DialogRecyclerView.ViewHolder(binding.root) {

        init {
            binding.moduleEditHandle.setOnTouchListener { v, event ->
                v.performClick()
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    onPickUp(this)
                    true
                } else {
                    false
                }
            }
            binding.moduleEditEdit.setOnClickListener { onEdit(bindingAdapterPosition) }
            binding.moduleEditDelete.setOnClickListener { onRemove(bindingAdapterPosition) }
            binding.root.setOnClickListener {
                val at = bindingAdapterPosition
                if (at in modules.indices) {
                    onToggle(at, !modules[at].visible)
                }
            }
        }

        fun bind(config: HomeModuleConfig) {
            val context = binding.root.context
            val label =
                config.titleOverride?.takeIf { it.isNotBlank() }
                    ?: context.getString(HomeModulesDialog.defaultTitle(config.type))
            binding.moduleEditVisible.text = label
            binding.moduleEditVisible.isChecked = config.visible
        }
    }
}

/** Drag only; horizontal swipes are not meaningful for module order. */
internal class EditDragCallback(private val adapter: HomeModuleEditAdapter) :
    ItemTouchHelper.Callback() {
    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) =
        if (viewHolder is HomeModuleEditAdapter.ViewHolder) {
            makeFlag(ItemTouchHelper.ACTION_STATE_DRAG, ItemTouchHelper.UP or ItemTouchHelper.DOWN)
        } else {
            0
        }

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

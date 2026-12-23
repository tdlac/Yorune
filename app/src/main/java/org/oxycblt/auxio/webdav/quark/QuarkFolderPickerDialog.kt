/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkFolderPickerDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogCloud139FolderPickerBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow
import timber.log.Timber as L

/** 纯 Kotlin 目录栈导航器，供 [QuarkFolderPickerDialog] 与单元测试复用。 */
internal class QuarkFolderNavigator {
    data class FolderNode(
        val folderId: String,
        val name: String,
        val path: String,
    )

    private val stack = ArrayDeque<FolderNode>().apply { addLast(ROOT) }

    val current: FolderNode
        get() = stack.last()

    val currentPath: String
        get() = current.path

    val canNavigateUp: Boolean
        get() = stack.size > 1

    fun enter(item: QuarkItem): FolderNode {
        val next =
            FolderNode(
                folderId = item.fid,
                name = item.name,
                path = joinPath(current.path, item.name),
            )
        stack.addLast(next)
        return next
    }

    fun navigateUp(): FolderNode? {
        if (stack.size <= 1) return null
        stack.removeLast()
        return current
    }

    fun resetToRoot(): FolderNode {
        stack.clear()
        stack.addLast(ROOT)
        return ROOT
    }

    fun setPathNodes(nodes: List<FolderNode>) {
        stack.clear()
        if (nodes.isEmpty()) {
            stack.addLast(ROOT)
        } else {
            nodes.forEach { stack.addLast(it) }
        }
    }

    companion object {
        val ROOT = FolderNode(folderId = QuarkClient.ROOT_FID, name = "/", path = "/")

        fun normalizePath(raw: String): String = QuarkUrl.normalizeRootPath(raw)

        fun joinPath(parentPath: String, childName: String): String {
            val cleanParent = normalizePath(parentPath)
            val cleanChild = childName.trim().trim('/')
            if (cleanChild.isEmpty()) return cleanParent
            return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
        }

        fun filterAndSortFolders(entries: List<QuarkItem>): List<QuarkItem> =
            entries
                .asSequence()
                .filter { it.isFolder && it.name.isNotBlank() && it.fid.isNotBlank() }
                .sortedWith(compareBy<QuarkItem> { it.name.lowercase(Locale.ROOT) }.thenBy { it.name })
                .toList()
    }
}

/** 交互式夸克网盘目录选择器。 */
object QuarkFolderPickerDialog {

    private sealed interface PickerRow {
        data object ParentUp : PickerRow

        data class Folder(val item: QuarkItem) : PickerRow
    }

    fun show(
        context: Context,
        scope: CoroutineScope,
        quarkClient: QuarkClient,
        initialPath: String,
        onSelected: (String) -> Unit,
    ) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogCloud139FolderPickerBinding.inflate(inflater)
        val navigator = QuarkFolderNavigator()
        var loadJob: Job? = null

        lateinit var loadCurrentFolder: () -> Unit
        val adapter =
            FolderRowAdapter(
                parentLabel = context.getString(R.string.lbl_quark_picker_parent),
                onRowClick = { row ->
                    when (row) {
                        PickerRow.ParentUp -> {
                            if (navigator.navigateUp() != null) {
                                loadCurrentFolder()
                            }
                        }
                        is PickerRow.Folder -> {
                            navigator.enter(row.item)
                            loadCurrentFolder()
                        }
                    }
                },
            )

        binding.cloud139PickerList.layoutManager = LinearLayoutManager(context)
        binding.cloud139PickerList.adapter = adapter
        val dm = context.resources.displayMetrics
        binding.cloud139PickerList.layoutParams?.let { lp ->
            lp.height = minOf((280f * dm.density).toInt(), (dm.heightPixels * 0.42f).toInt())
            binding.cloud139PickerList.layoutParams = lp
        }

        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (navigator.navigateUp() != null) {
                        loadCurrentFolder()
                    } else {
                        dialog.dismiss()
                    }
                }
            },
        )

        binding.cloud139PickerCloseBtn.setOnClickListener { dialog.dismiss() }
        binding.cloud139PickerCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.cloud139PickerManualBtn.setOnClickListener {
            dialog.dismiss()
            showManualInputDialog(context, navigator.currentPath, onSelected)
        }
        binding.cloud139PickerSelectBtn.setOnClickListener {
            onSelected(navigator.currentPath)
            dialog.dismiss()
        }

        fun renderEntries(entries: List<QuarkItem>) {
            binding.cloud139PickerPath.text = navigator.currentPath
            val folders = QuarkFolderNavigator.filterAndSortFolders(entries)
            val rows = buildList {
                if (navigator.canNavigateUp) add(PickerRow.ParentUp)
                folders.forEach { add(PickerRow.Folder(it)) }
            }
            adapter.submit(rows)
            binding.cloud139PickerProgress.visibility = View.GONE
            if (folders.isEmpty()) {
                binding.cloud139PickerStatusContainer.visibility = View.VISIBLE
                binding.cloud139PickerStatusText.text =
                    context.getString(R.string.msg_quark_picker_no_subfolders)
                binding.cloud139PickerRetryBtn.visibility = View.GONE
            } else {
                binding.cloud139PickerStatusContainer.visibility = View.GONE
            }
        }

        fun renderLoading() {
            binding.cloud139PickerPath.text = navigator.currentPath
            binding.cloud139PickerProgress.visibility = View.VISIBLE
            binding.cloud139PickerStatusContainer.visibility = View.GONE
            val rows = if (navigator.canNavigateUp) listOf(PickerRow.ParentUp) else emptyList()
            adapter.submit(rows)
        }

        fun renderError(error: Throwable) {
            binding.cloud139PickerPath.text = navigator.currentPath
            binding.cloud139PickerProgress.visibility = View.GONE
            binding.cloud139PickerStatusContainer.visibility = View.VISIBLE
            binding.cloud139PickerStatusText.text =
                context.getString(
                    R.string.msg_quark_picker_load_failed,
                    error.localizedMessage ?: error.message ?: "Unknown error",
                )
            binding.cloud139PickerRetryBtn.visibility = View.VISIBLE
        }

        loadCurrentFolder = {
            loadJob?.cancel()
            renderLoading()
            val targetId = navigator.current.folderId
            loadJob =
                scope.launch {
                    try {
                        val entries = quarkClient.listAllEntries(targetId)
                        if (!dialog.isShowing) return@launch
                        renderEntries(entries)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        L.w(e, "Failed to list Quark folder: $targetId")
                        if (!dialog.isShowing) return@launch
                        renderError(e)
                    }
                }
        }

        binding.cloud139PickerRetryBtn.setOnClickListener { loadCurrentFolder() }
        dialog.setOnDismissListener { loadJob?.cancel() }
        dialog.show()
        applyCenteredModalWindow(
            dialog = dialog,
            root = binding.root,
            maxWidthDp = 440,
            widthFraction = 0.92f,
            maxHeightFraction = 0.84f,
            isAlive = { dialog.isShowing },
        )

        val normalizedInitial = QuarkFolderNavigator.normalizePath(initialPath)
        if (normalizedInitial == "/") {
            loadCurrentFolder()
        } else {
            renderLoading()
            loadJob =
                scope.launch {
                    try {
                        val nodes = mutableListOf(QuarkFolderNavigator.ROOT)
                        var currentId = QuarkClient.ROOT_FID
                        val built = StringBuilder()
                        for (seg in normalizedInitial.split('/').filter { it.isNotEmpty() }) {
                            val entries = quarkClient.listAllEntries(currentId)
                            val matched =
                                entries.firstOrNull { it.isFolder && it.name == seg }
                                    ?: entries.firstOrNull {
                                        it.isFolder && it.name.equals(seg, ignoreCase = true)
                                    }
                            if (matched == null) break
                            built.append('/').append(matched.name)
                            currentId = matched.fid
                            nodes.add(
                                QuarkFolderNavigator.FolderNode(
                                    folderId = matched.fid,
                                    name = matched.name,
                                    path = built.toString(),
                                )
                            )
                            quarkClient.rememberFolderPath(built.toString(), matched.fid)
                        }
                        navigator.setPathNodes(nodes)
                        val entries = quarkClient.listAllEntries(navigator.current.folderId)
                        if (!dialog.isShowing) return@launch
                        renderEntries(entries)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        L.w(e, "Failed to resolve initial Quark path $normalizedInitial")
                        if (!dialog.isShowing) return@launch
                        navigator.resetToRoot()
                        renderError(e)
                    }
                }
        }
    }

    private fun showManualInputDialog(
        context: Context,
        currentPath: String,
        onSelected: (String) -> Unit,
    ) {
        val dp = context.resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val radiusPx = 14f * dp
        val inputLayout =
            TextInputLayout(
                    context,
                    null,
                    com.google.android.material.R.style.Widget_Material3_TextInputLayout_OutlinedBox,
                )
                .apply {
                    hint = context.getString(R.string.hint_quark_picker_manual_path)
                    setBoxCornerRadii(radiusPx, radiusPx, radiusPx, radiusPx)
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                }
        val editText =
            TextInputEditText(inputLayout.context).apply {
                setText(currentPath)
                setSelection(text?.length ?: 0)
            }
        inputLayout.addView(editText)
        val container =
            android.widget.FrameLayout(context).apply {
                setPadding(pad, (12 * dp).toInt(), pad, 0)
                addView(inputLayout)
            }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_quark_picker_manual_title)
            .setView(container)
            .setPositiveButton(R.string.lbl_ok) { _, _ ->
                onSelected(QuarkFolderNavigator.normalizePath(editText.text?.toString().orEmpty()))
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private class FolderRowAdapter(
        private val parentLabel: String,
        private val onRowClick: (PickerRow) -> Unit,
    ) : RecyclerView.Adapter<FolderRowAdapter.ViewHolder>() {

        private val items = mutableListOf<PickerRow>()

        fun submit(rows: List<PickerRow>) {
            items.clear()
            items.addAll(rows)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view =
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_cloud139_folder, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val row = items[position]
            when (row) {
                PickerRow.ParentUp -> {
                    holder.icon.setImageResource(R.drawable.ic_folder_special_24)
                    holder.name.text = parentLabel
                }
                is PickerRow.Folder -> {
                    holder.icon.setImageResource(R.drawable.ic_folder_special_24)
                    holder.name.text = row.item.name
                }
            }
            holder.itemView.setOnClickListener { onRowClick(row) }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.cloud139_folder_icon)
            val name: TextView = view.findViewById(R.id.cloud139_folder_name)
        }
    }
}

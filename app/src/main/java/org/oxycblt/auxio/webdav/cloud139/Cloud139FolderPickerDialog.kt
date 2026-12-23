/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139FolderPickerDialog.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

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

/**
 * 纯 Kotlin 目录栈导航器，供 [Cloud139FolderPickerDialog] 与单元测试复用。
 */
internal class Cloud139FolderNavigator {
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

    fun enter(item: Cloud139Item): FolderNode {
        val next =
            FolderNode(
                folderId = item.fileId,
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
        val ROOT = FolderNode(folderId = "/", name = "/", path = "/")

        fun normalizePath(raw: String): String {
            val segments = raw.trim().split('/').map { it.trim() }.filter { it.isNotEmpty() }
            return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
        }

        fun joinPath(parentPath: String, childName: String): String {
            val cleanParent = normalizePath(parentPath)
            val cleanChild = childName.trim().trim('/')
            if (cleanChild.isEmpty()) return cleanParent
            return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
        }

        fun filterAndSortFolders(entries: List<Cloud139Item>): List<Cloud139Item> =
            entries
                .asSequence()
                .filter { it.isFolder && it.name.isNotBlank() && it.fileId.isNotBlank() }
                .sortedWith(compareBy<Cloud139Item> { it.name.lowercase(Locale.ROOT) }.thenBy { it.name })
                .toList()
    }
}

/**
 * 交互式中国移动云盘目录选择器（类似 AList 目录浏览选择）。
 *
 * 仅在用户完成移动云盘登录授权后触发，支持逐级进入子目录、返回上级、刷新重试与按需手动输入兜底。
 */
object Cloud139FolderPickerDialog {

    private sealed interface PickerRow {
        data object ParentUp : PickerRow

        data class Folder(val item: Cloud139Item) : PickerRow
    }

    fun show(
        context: Context,
        scope: CoroutineScope,
        cloud139Client: Cloud139Client,
        initialPath: String,
        onSelected: (String) -> Unit,
    ) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogCloud139FolderPickerBinding.inflate(inflater)
        val navigator = Cloud139FolderNavigator()
        var loadJob: Job? = null

        lateinit var loadCurrentFolder: () -> Unit
        val adapter =
            FolderRowAdapter(
                parentLabel = context.getString(R.string.lbl_cloud139_parent_folder),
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

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setView(binding.root)
                .create()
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

        fun renderEntries(entries: List<Cloud139Item>) {
            binding.cloud139PickerPath.text = navigator.currentPath
            val folders = Cloud139FolderNavigator.filterAndSortFolders(entries)
            val rows = buildList {
                if (navigator.canNavigateUp) add(PickerRow.ParentUp)
                folders.forEach { add(PickerRow.Folder(it)) }
            }
            adapter.submit(rows)
            binding.cloud139PickerProgress.visibility = View.GONE
            if (folders.isEmpty()) {
                binding.cloud139PickerStatusContainer.visibility = View.VISIBLE
                binding.cloud139PickerStatusText.text =
                    context.getString(R.string.msg_cloud139_picker_no_subfolders)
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
                    R.string.msg_cloud139_picker_load_failed,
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
                        val entries = cloud139Client.listAllEntries(targetId)
                        if (!dialog.isShowing) return@launch
                        renderEntries(entries)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        L.w(e, "Failed to list Cloud139 folder: $targetId")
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

        // 首次打开时尽量定位到已配置的 initialPath；若目录不存在则平滑回退到最近有效上级或根目录
        val normalizedInitial = Cloud139FolderNavigator.normalizePath(initialPath)
        val initialSegments = normalizedInitial.split('/').filter { it.isNotBlank() }
        if (initialSegments.isEmpty()) {
            loadCurrentFolder()
        } else {
            renderLoading()
            binding.cloud139PickerPath.text = normalizedInitial
            loadJob =
                scope.launch {
                    try {
                        val nodes = mutableListOf(Cloud139FolderNavigator.ROOT)
                        var currentEntries = cloud139Client.listAllEntries("/")
                        for (seg in initialSegments) {
                            val match =
                                currentEntries.firstOrNull { it.isFolder && it.name == seg }
                                    ?: currentEntries.firstOrNull {
                                        it.isFolder && it.name.equals(seg, ignoreCase = true)
                                    }
                            if (match == null) {
                                break
                            }
                            val nextPath =
                                Cloud139FolderNavigator.joinPath(nodes.last().path, match.name)
                            nodes.add(
                                Cloud139FolderNavigator.FolderNode(
                                    folderId = match.fileId,
                                    name = match.name,
                                    path = nextPath,
                                )
                            )
                            currentEntries = cloud139Client.listAllEntries(match.fileId)
                        }
                        if (!dialog.isShowing) return@launch
                        navigator.setPathNodes(nodes)
                        renderEntries(currentEntries)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        L.w(e, "Failed to open initial Cloud139 folder: $normalizedInitial")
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
        val paddingPx = (24 * context.resources.displayMetrics.density).toInt()
        val cornerPx = 14f * context.resources.displayMetrics.density
        val inputLayout =
            TextInputLayout(context).apply {
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                setBoxCornerRadii(cornerPx, cornerPx, cornerPx, cornerPx)
                hint = context.getString(R.string.lbl_cloud139_root_path)
                setPadding(paddingPx, paddingPx / 2, paddingPx, 0)
            }
        val editText =
            TextInputEditText(inputLayout.context).apply {
                setText(currentPath)
                setSingleLine(true)
                setSelection(text?.length ?: 0)
            }
        inputLayout.addView(editText)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_cloud139_manual_input)
            .setView(inputLayout)
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val normalized =
                    Cloud139FolderNavigator.normalizePath(editText.text?.toString().orEmpty())
                onSelected(normalized)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private class FolderRowAdapter(
        private val parentLabel: String,
        private val onRowClick: (PickerRow) -> Unit,
    ) : RecyclerView.Adapter<FolderRowAdapter.ViewHolder>() {

        private var rows: List<PickerRow> = emptyList()

        fun submit(newRows: List<PickerRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view =
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_cloud139_folder, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val row = rows[position]
            when (row) {
                PickerRow.ParentUp -> {
                    holder.icon.setImageResource(R.drawable.ic_back_24)
                    holder.name.text = parentLabel
                }
                is PickerRow.Folder -> {
                    holder.icon.setImageResource(R.drawable.ic_folder_24)
                    holder.name.text = row.item.name
                }
            }
            holder.itemView.setOnClickListener { onRowClick(row) }
        }

        override fun getItemCount(): Int = rows.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.cloud139_folder_icon)
            val name: TextView = view.findViewById(R.id.cloud139_folder_name)
        }
    }
}

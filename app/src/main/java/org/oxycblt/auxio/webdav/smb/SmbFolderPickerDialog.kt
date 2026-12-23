/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbFolderPickerDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.smb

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogCloud139FolderPickerBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow
import timber.log.Timber as L

/** 交互式局域网 SMB 共享目录选择器，复用 `dialog_cloud139_folder_picker` 居中模态骨架。 */
object SmbFolderPickerDialog {

    private sealed interface PickerRow {
        data object ParentUp : PickerRow

        data class Folder(val entry: SmbEntry) : PickerRow
    }

    fun show(
        context: Context,
        scope: CoroutineScope,
        client: SmbClient,
        connConfig: SmbConnConfig,
        initialPath: String,
        onSelected: (String) -> Unit,
    ) {
        val inflater = LayoutInflater.from(context)
        val binding = DialogCloud139FolderPickerBinding.inflate(inflater)
        var currentPath = SmbUrl.normalizeRootPath(initialPath)
        var loadJob: Job? = null

        var loadCurrentFolder: (() -> Unit)? = null

        val dialog =
            MaterialAlertDialogBuilder(context)
                .setView(binding.root)
                .setCancelable(true)
                .create()
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (currentPath != "/") {
                        currentPath =
                            currentPath.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
                        loadCurrentFolder?.invoke()
                    } else {
                        dialog.dismiss()
                    }
                }
            },
        )

        val adapter =
            PickerAdapter(
                parentLabel = context.getString(R.string.lbl_cloud139_parent_folder),
                onRowClick = { row ->
                    when (row) {
                        PickerRow.ParentUp -> {
                            currentPath =
                                currentPath.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
                            loadCurrentFolder?.invoke()
                        }
                        is PickerRow.Folder -> {
                            currentPath =
                                if (currentPath == "/") "/${row.entry.name}"
                                else "$currentPath/${row.entry.name}"
                            loadCurrentFolder?.invoke()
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
        binding.cloud139PickerPath.text = currentPath

        val triggerLoad = {
            loadJob?.cancel()
            binding.cloud139PickerPath.text = currentPath
            binding.cloud139PickerProgress.visibility = View.VISIBLE
            binding.cloud139PickerStatusContainer.visibility = View.GONE
            adapter.submit(if (currentPath != "/") listOf(PickerRow.ParentUp) else emptyList())

            loadJob =
                scope.launch {
                    try {
                        val entries =
                            withContext(Dispatchers.IO) {
                                client.listDirectory(currentPath, connConfig)
                            }
                        if (!dialog.isShowing) return@launch
                        val folders =
                            entries
                                .asSequence()
                                .filter { it.isFolder && it.name.isNotBlank() }
                                .sortedWith(
                                    compareBy<SmbEntry> { it.name.lowercase(Locale.ROOT) }
                                        .thenBy { it.name }
                                )
                                .toList()
                        val rows = buildList {
                            if (currentPath != "/") add(PickerRow.ParentUp)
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
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        L.w(e, "Failed to browse SMB folder $currentPath")
                        if (!dialog.isShowing) return@launch
                        binding.cloud139PickerProgress.visibility = View.GONE
                        binding.cloud139PickerStatusContainer.visibility = View.VISIBLE
                        binding.cloud139PickerStatusText.text =
                            context.getString(
                                R.string.msg_smb_error_format,
                                e.localizedMessage ?: e.message ?: e.javaClass.simpleName,
                            )
                        binding.cloud139PickerRetryBtn.visibility = View.VISIBLE
                    }
                }
        }
        loadCurrentFolder = triggerLoad

        binding.cloud139PickerCloseBtn.setOnClickListener { dialog.dismiss() }
        binding.cloud139PickerCancelBtn.setOnClickListener { dialog.dismiss() }
        binding.cloud139PickerRetryBtn.setOnClickListener { triggerLoad() }
        binding.cloud139PickerManualBtn.setOnClickListener {
            dialog.dismiss()
            showManualInputDialog(context, currentPath) { manualPath ->
                onSelected(SmbUrl.normalizeRootPath(manualPath))
            }
        }
        binding.cloud139PickerSelectBtn.setOnClickListener {
            onSelected(currentPath)
            dialog.dismiss()
        }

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
        triggerLoad()
    }

    private fun showManualInputDialog(
        context: Context,
        initialPath: String,
        onConfirm: (String) -> Unit,
    ) {
        val paddingPx = (24 * context.resources.displayMetrics.density).toInt()
        val cornerPx = 14f * context.resources.displayMetrics.density
        val inputLayout =
            TextInputLayout(context).apply {
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                setBoxCornerRadii(cornerPx, cornerPx, cornerPx, cornerPx)
                hint = context.getString(R.string.lbl_smb_root_path)
                setPadding(paddingPx, paddingPx / 2, paddingPx, 0)
            }
        val editText =
            TextInputEditText(inputLayout.context).apply {
                setText(initialPath)
                setSingleLine(true)
                setSelection(text?.length ?: 0)
            }
        inputLayout.addView(editText)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_cloud139_manual_input)
            .setView(inputLayout)
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                onConfirm(editText.text?.toString().orEmpty())
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private class PickerAdapter(
        private val parentLabel: String,
        private val onRowClick: (PickerRow) -> Unit,
    ) : RecyclerView.Adapter<PickerAdapter.VH>() {

        private val items = mutableListOf<PickerRow>()

        fun submit(rows: List<PickerRow>) {
            items.clear()
            items.addAll(rows)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view =
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_cloud139_folder, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], parentLabel, onRowClick)
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val icon: ImageView = itemView.findViewById(R.id.cloud139_folder_icon)
            private val title: TextView = itemView.findViewById(R.id.cloud139_folder_name)

            fun bind(row: PickerRow, parentLabel: String, onRowClick: (PickerRow) -> Unit) {
                when (row) {
                    PickerRow.ParentUp -> {
                        icon.setImageResource(R.drawable.ic_back_24)
                        title.text = parentLabel
                    }
                    is PickerRow.Folder -> {
                        icon.setImageResource(R.drawable.ic_folder_24)
                        title.text = row.entry.name
                    }
                }
                itemView.setOnClickListener { onRowClick(row) }
            }
        }
    }
}

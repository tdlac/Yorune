/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DoujinSeriesDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.oxycblt.auxio.databinding.DialogDoujinSeriesBinding
import org.oxycblt.auxio.ui.applyCenteredModalWindow

/**
 * 手动设置所属系列弹窗：居中 28dp Editorial Audio MD3 三段式模态卡片，
 * 支持自定义输入、本库已有系列快捷胶囊点选与清除手动覆盖。
 */
object DoujinSeriesDialog {

    fun show(
        host: Fragment,
        currentOverride: String,
        currentResolvedName: String,
        existingSeries: List<String>,
        onCommit: suspend (seriesOverride: String?) -> DoujinMetaLoader.PaidUpdate,
        onCommitted: (seriesOverride: String?, result: DoujinMetaLoader.PaidUpdate) -> Unit,
    ) {
        val context = host.context ?: return
        val binding = DialogDoujinSeriesBinding.inflate(LayoutInflater.from(context))
        val initialText = currentOverride.ifBlank { currentResolvedName }
        binding.doujinSeriesInput.setText(initialText)
        binding.doujinSeriesInput.setSelection(initialText.length)
        binding.doujinSeriesClear.isVisible = currentOverride.isNotBlank()

        val suggestions = existingSeries.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(24)
        if (suggestions.isNotEmpty()) {
            binding.doujinSeriesSuggestionsLabel.isVisible = true
            binding.doujinSeriesChips.isVisible = true
            val pillRadius = 999f * context.resources.displayMetrics.density
            for (name in suggestions) {
                val chip =
                    Chip(context).apply {
                        text = name
                        isCheckable = false
                        isClickable = true
                        shapeAppearanceModel =
                            shapeAppearanceModel.toBuilder().setAllCornerSizes(pillRadius).build()
                        setOnClickListener {
                            binding.doujinSeriesInput.setText(name)
                            binding.doujinSeriesInput.setSelection(name.length)
                        }
                    }
                binding.doujinSeriesChips.addView(chip)
            }
        }

        val dialog = MaterialAlertDialogBuilder(context).setView(binding.root).create()
        dialog.show()
        applyCenteredModalWindow(
            dialog = dialog,
            root = binding.root,
            maxWidthDp = 420,
            widthFraction = 0.90f,
            maxHeightFraction = 0.84f,
        )

        binding.doujinSeriesClose.setOnClickListener { dialog.dismiss() }
        binding.doujinSeriesCancel.setOnClickListener { dialog.dismiss() }

        val submit: (String?) -> Unit = { target ->
            binding.doujinSeriesSave.isEnabled = false
            binding.doujinSeriesClear.isEnabled = false
            host.viewLifecycleOwner.lifecycleScope.launch {
                val result = onCommit(target)
                if (result is DoujinMetaLoader.PaidUpdate.Saved) {
                    dialog.dismiss()
                } else {
                    binding.doujinSeriesSave.isEnabled = true
                    binding.doujinSeriesClear.isEnabled = true
                }
                onCommitted(target, result)
            }
        }

        binding.doujinSeriesSave.setOnClickListener {
            val value = binding.doujinSeriesInput.text?.toString()?.trim().orEmpty()
            submit(value.ifEmpty { null })
        }
        binding.doujinSeriesClear.setOnClickListener { submit(null) }
        binding.doujinSeriesInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                val value = binding.doujinSeriesInput.text?.toString()?.trim().orEmpty()
                submit(value.ifEmpty { null })
                true
            } else {
                false
            }
        }
    }
}

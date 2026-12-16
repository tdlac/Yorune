/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CustomTagEditor.kt is part of Auxio.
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

package org.oxycblt.auxio.detail

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast

/**
 * 曲目属性与专辑属性共用的流派/自定义标签编辑器。
 *
 * 负责标签胶囊的渲染、内联添加、单标签编辑/删除与整体编辑/重置，持久化统一走
 * [CustomTagStore]。调用方只需提供持久化键（曲目 UID 或专辑 UID）与默认标签来源。
 */
class CustomTagEditor(
    private val fragment: Fragment,
    private val store: CustomTagStore,
    private val key: String,
    private val defaultTags: () -> List<String>,
) {
    /** 用户覆盖存在时以覆盖为准，否则展示调用方提供的默认标签。 */
    fun effectiveTags(): List<String> = store.peekOverride(key) ?: defaultTags()

    /**
     * 把当前标签渲染到 [chipGroup]，并接上编辑入口。
     * [label] 显示标签数量，[editButton] 为「编辑」按钮，可为空。
     */
    fun bind(label: TextView, editButton: View?, chipGroup: ViewGroup) {
        val context = fragment.requireContext()
        val tags = effectiveTags()

        label.text =
            if (tags.isNotEmpty()) {
                fragment.getString(R.string.fmt_props_genres_tags_count, tags.size)
            } else {
                fragment.getString(R.string.lbl_props_genres_tags)
            }
        editButton?.setOnClickListener { showEditAllTagsDialog() }

        chipGroup.removeAllViews()
        val density = context.resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (5 * density).toInt()

        for ((index, tag) in tags.withIndex()) {
            chipGroup.addView(
                TextView(context).apply {
                    text = tag
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(
                        context.getAttrColorCompat(
                            com.google.android.material.R.attr.colorOnSurfaceVariant
                        )
                    )
                    setBackgroundResource(R.drawable.bg_props_tag_chip)
                    setPadding(padH, padV, padH, padV)
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showEditSingleTagDialog(index, tag) }
                }
            )
        }

        // 末尾内联「+ 添加标签」胶囊，点一下即可快速新增
        chipGroup.addView(
            TextView(context).apply {
                text = "+ ${fragment.getString(R.string.lbl_props_add_tag)}"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary))
                setBackgroundResource(R.drawable.bg_props_add_tag_chip)
                setPadding(padH, padV, padH, padV)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setOnClickListener { showAddTagDialog() }
            }
        )
    }

    private fun showAddTagDialog() {
        val context = fragment.requireContext()
        val inputLayout = createTagInputLayout(fragment.getString(R.string.hint_props_edit_tags), "")
        val edit = inputLayout.editText!!
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_props_add_tag)
            .setView(wrapDialogInput(inputLayout))
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val added = CustomTagStore.parseInput(edit.text?.toString().orEmpty())
                if (added.isEmpty()) return@setPositiveButton
                save(CustomTagStore.normalizeTags(effectiveTags() + added))
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showEditSingleTagDialog(index: Int, oldTag: String) {
        val context = fragment.requireContext()
        val inputLayout =
            createTagInputLayout(fragment.getString(R.string.lbl_props_edit_single_tag), oldTag)
        val edit = inputLayout.editText!!
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_props_edit_single_tag)
            .setView(wrapDialogInput(inputLayout))
            .setPositiveButton(R.string.lbl_save) { _, _ ->
                val updatedText = edit.text?.toString()?.trim().orEmpty()
                val nextList = effectiveTags().toMutableList()
                if (index in nextList.indices) {
                    if (updatedText.isEmpty()) {
                        nextList.removeAt(index)
                    } else {
                        nextList[index] = updatedText
                    }
                }
                save(nextList)
            }
            .setNeutralButton(R.string.lbl_delete) { _, _ ->
                val nextList = effectiveTags().toMutableList()
                if (index in nextList.indices) {
                    nextList.removeAt(index)
                }
                save(nextList)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showEditAllTagsDialog() {
        val context = fragment.requireContext()
        val hasOverride = store.peekOverride(key) != null
        val initial = effectiveTags().joinToString("、")
        val inputLayout =
            createTagInputLayout(
                fragment.getString(R.string.hint_props_edit_tags),
                initial,
                multiline = true,
            )
        val edit = inputLayout.editText!!

        val builder =
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.lbl_props_edit_tags_title)
                .setView(wrapDialogInput(inputLayout))
                .setPositiveButton(R.string.lbl_save) { _, _ ->
                    save(CustomTagStore.parseInput(edit.text?.toString().orEmpty()))
                }
                .setNegativeButton(R.string.lbl_cancel, null)

        if (hasOverride) {
            builder.setNeutralButton(R.string.lbl_props_reset_tags) { _, _ ->
                fragment.lifecycleScope.launch {
                    store.clearOverride(key)
                    context.showToast(R.string.msg_props_tags_reset)
                }
            }
        }
        builder.show()
    }

    private fun save(tags: List<String>) {
        val context = fragment.requireContext()
        fragment.lifecycleScope.launch {
            store.setTags(key, tags)
            context.showToast(R.string.msg_props_tags_saved)
        }
    }

    private fun createTagInputLayout(
        hint: String,
        initial: String,
        multiline: Boolean = false,
    ): TextInputLayout {
        val context = fragment.requireContext()
        val edit =
            TextInputEditText(context).apply {
                setText(initial)
                setSelection(initial.length)
                if (multiline) {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 2
                    maxLines = 5
                } else {
                    inputType = InputType.TYPE_CLASS_TEXT
                    maxLines = 2
                }
            }
        return TextInputLayout(context).apply {
            this.hint = hint
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            addView(
                edit,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun wrapDialogInput(inputLayout: TextInputLayout): View {
        val density = fragment.resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padTop = (12 * density).toInt()
        return LinearLayout(fragment.requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padTop, padH, 0)
            addView(
                inputLayout,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatusBarLyricsStyleDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.content.DialogInterface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogStatusbarLyricsStyleBinding
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * 状态栏歌词位置与样式实时预览配置弹窗（居中 28dp 模态卡）。
 *
 * 拖动滑杆或切换位置时实时在系统状态栏移动预览，关闭或取消自动恢复原保存样式。
 */
@AndroidEntryPoint
class StatusBarLyricsStyleDialog :
    ViewBindingMaterialDialogFragment<DialogStatusbarLyricsStyleBinding>() {

    @Inject lateinit var settings: StatusBarLyricsSettings
    @Inject lateinit var manager: StatusBarLyricsManager

    private var draft = StatusBarLyricsStyle.DEFAULT
    private var suppressCallbacks = false

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogStatusbarLyricsStyleBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxHeightFraction = 0.84f)
    }

    override fun onBindingCreated(
        binding: DialogStatusbarLyricsStyleBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        draft = settings.style
        bindUiFromDraft(binding)
        setupListeners(binding)
        emitPreview()
    }

    override fun onDismiss(dialog: DialogInterface) {
        manager.clearStylePreview()
        super.onDismiss(dialog)
    }

    private fun bindUiFromDraft(binding: DialogStatusbarLyricsStyleBinding) {
        suppressCallbacks = true
        val posId =
            when (draft.position) {
                StatusBarLyricPosition.LEFT -> R.id.chip_pos_left
                StatusBarLyricPosition.CENTER -> R.id.chip_pos_center
                StatusBarLyricPosition.RIGHT -> R.id.chip_pos_right
            }
        binding.statusbarPosGroup.check(posId)
        binding.sliderOffsetX.value = draft.offsetXdp.toFloat().coerceIn(-80f, 220f)
        binding.sliderOffsetY.value = draft.offsetYdp.toFloat().coerceIn(-10f, 40f)
        binding.sliderWidth.value = draft.widthDp.toFloat().coerceIn(60f, 260f)
        binding.sliderFontSize.value = draft.fontSizeSp.toFloat().coerceIn(9f, 18f)
        binding.switchStatusbarBg.isChecked = draft.showBackground
        updateValueLabels(binding)
        renderColorSwatches(binding)
        suppressCallbacks = false
    }

    private fun setupListeners(binding: DialogStatusbarLyricsStyleBinding) {
        binding.btnCloseStatusbarStyle.setOnClickListener { dismiss() }
        binding.btnCancelStatusbarStyle.setOnClickListener { dismiss() }

        binding.btnResetStatusbarStyle.setOnClickListener {
            draft = StatusBarLyricsStyle.DEFAULT
            bindUiFromDraft(binding)
            emitPreview()
        }

        binding.btnSaveStatusbarStyle.setOnClickListener {
            settings.style = draft
            manager.clearStylePreview()
            manager.syncVisibilityAndStyle()
            dismiss()
        }

        binding.statusbarPosGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressCallbacks) return@setOnCheckedStateChangeListener
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextPos =
                when (id) {
                    R.id.chip_pos_center -> StatusBarLyricPosition.CENTER
                    R.id.chip_pos_right -> StatusBarLyricPosition.RIGHT
                    else -> StatusBarLyricPosition.LEFT
                }
            val suggestedX =
                when (nextPos) {
                    StatusBarLyricPosition.LEFT -> 68
                    StatusBarLyricPosition.CENTER -> 0
                    StatusBarLyricPosition.RIGHT -> 88
                }
            draft = draft.copy(position = nextPos, offsetXdp = suggestedX)
            suppressCallbacks = true
            binding.sliderOffsetX.value = suggestedX.toFloat()
            updateValueLabels(binding)
            suppressCallbacks = false
            emitPreview()
        }

        binding.sliderOffsetX.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(offsetXdp = value.toInt())
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderOffsetY.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(offsetYdp = value.toInt())
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderWidth.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(widthDp = value.toInt())
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderFontSize.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(fontSizeSp = value.toInt())
            updateValueLabels(binding)
            emitPreview()
        }

        binding.switchStatusbarBg.setOnCheckedChangeListener { _, isChecked ->
            if (suppressCallbacks) return@setOnCheckedChangeListener
            draft = draft.copy(showBackground = isChecked)
            emitPreview()
        }
    }

    private fun renderColorSwatches(binding: DialogStatusbarLyricsStyleBinding) {
        val ctx = requireContext()
        val row = binding.statusbarColorRow
        row.removeAllViews()
        val density = resources.displayMetrics.density
        val sizePx = (30 * density).toInt()
        val marginEndPx = (10 * density).toInt()
        val primary = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val outline =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                .defaultColor

        for (color in StatusBarLyricsStyle.PRESET_COLORS) {
            val selected = color == draft.textColor
            val swatch =
                View(ctx).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(sizePx, sizePx).apply {
                            marginEnd = marginEndPx
                        }
                    background =
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(color)
                            setStroke(
                                ((if (selected) 3f else 1.2f) * density).toInt(),
                                if (selected) primary else outline,
                            )
                        }
                    contentDescription = String.format("#%06X", 0xFFFFFF and color)
                    setOnClickListener {
                        draft = draft.copy(textColor = color)
                        renderColorSwatches(binding)
                        emitPreview()
                    }
                }
            row.addView(swatch)
        }
    }

    private fun updateValueLabels(binding: DialogStatusbarLyricsStyleBinding) {
        binding.valOffsetX.text = "${draft.offsetXdp} dp"
        binding.valOffsetY.text = "${draft.offsetYdp} dp"
        binding.valWidth.text = "${draft.widthDp} dp"
        binding.valFontSize.text = "${draft.fontSizeSp} sp"
    }

    private fun emitPreview() {
        if (manager.canDrawOverlays()) {
            manager.previewStyle(draft)
        }
    }

    companion object {
        const val TAG = "StatusBarLyricsStyleDialog"

        fun newInstance() = StatusBarLyricsStyleDialog()
    }
}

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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
 * 支持横竖屏分别记忆位置/偏移/宽度（弹窗自动编辑当前屏幕方向对应的那套位置参数），
 * 拖动滑杆或切换配色时实时在顶部状态栏预览，取消自动恢复原保存样式。
 */
@AndroidEntryPoint
class StatusBarLyricsStyleDialog :
    ViewBindingMaterialDialogFragment<DialogStatusbarLyricsStyleBinding>() {

    @Inject lateinit var settings: StatusBarLyricsSettings
    @Inject lateinit var manager: StatusBarLyricsManager

    private var draft = StatusBarLyricsStyle.DEFAULT
    private var suppressCallbacks = false
    private var editingLandscape = false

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
        // 横竖屏分别记忆独立位置，禁止系统 View 状态恢复把竖屏滑杆/Chip 值倒灌覆盖到横屏参数上
        binding.statusbarPosGroup.isSaveEnabled = false
        binding.chipPosLeft.isSaveEnabled = false
        binding.chipPosCenter.isSaveEnabled = false
        binding.chipPosRight.isSaveEnabled = false
        binding.sliderOffsetX.isSaveEnabled = false
        binding.sliderOffsetY.isSaveEnabled = false
        binding.sliderWidth.isSaveEnabled = false
        editingLandscape = StatusBarLyricsStyle.isLandscape(requireContext())
        draft = settings.style
        bindUiFromDraft(binding)
        setupListeners(binding)
        emitPreview()
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val binding = binding ?: return
        editingLandscape = StatusBarLyricsStyle.isLandscape(requireContext())
        bindUiFromDraft(binding)
        emitPreview()
    }

    override fun onDismiss(dialog: DialogInterface) {
        manager.clearStylePreview()
        super.onDismiss(dialog)
    }

    private fun activeLayout(): StatusBarOrientationLayout = draft.layoutFor(editingLandscape)

    private fun updateActiveLayout(
        transform: (StatusBarOrientationLayout) -> StatusBarOrientationLayout,
    ) {
        draft = draft.withLayoutFor(editingLandscape, transform(activeLayout()))
    }

    private fun bindUiFromDraft(binding: DialogStatusbarLyricsStyleBinding) {
        suppressCallbacks = true
        val layout = activeLayout()
        binding.txtStatusbarPreviewHint.setText(
            if (editingLandscape) {
                R.string.desc_statusbar_style_preview_hint_land
            } else {
                R.string.desc_statusbar_style_preview_hint_port
            }
        )
        val posId =
            when (layout.position) {
                StatusBarLyricPosition.LEFT -> R.id.chip_pos_left
                StatusBarLyricPosition.CENTER -> R.id.chip_pos_center
                StatusBarLyricPosition.RIGHT -> R.id.chip_pos_right
            }
        binding.statusbarPosGroup.check(posId)
        val maxWidth = if (editingLandscape) 320f else 260f
        binding.sliderWidth.valueTo = maxWidth
        binding.sliderOffsetX.value = layout.offsetXdp.toFloat().coerceIn(-80f, 220f)
        binding.sliderOffsetY.value = layout.offsetYdp.toFloat().coerceIn(-10f, 40f)
        binding.sliderWidth.value = layout.widthDp.toFloat().coerceIn(60f, maxWidth)
        binding.sliderFontSize.value = draft.fontSizeSp.toFloat().coerceIn(9f, 18f)
        binding.switchStatusbarAdaptiveSpeed.isChecked = draft.adaptiveSpeed
        binding.sliderScrollSpeed.value =
            ((draft.scrollSpeedPercent.coerceIn(50, 200) / 10) * 10).toFloat()
        binding.switchStatusbarBg.isChecked = draft.showBackground
        updateValueLabels(binding)
        renderColorSwatches(binding)
        suppressCallbacks = false
    }

    private fun setupListeners(binding: DialogStatusbarLyricsStyleBinding) {
        binding.btnCloseStatusbarStyle.setOnClickListener { dismiss() }
        binding.btnCancelStatusbarStyle.setOnClickListener { dismiss() }

        binding.btnResetStatusbarStyle.setOnClickListener {
            val defaultLayout =
                if (editingLandscape) {
                    StatusBarOrientationLayout.DEFAULT_LANDSCAPE
                } else {
                    StatusBarOrientationLayout.DEFAULT_PORTRAIT
                }
            // 重置当前方向的位置参数及通用外观，保留另一屏幕方向已调好的位置
            draft =
                StatusBarLyricsStyle.DEFAULT
                    .withLayoutFor(!editingLandscape, draft.layoutFor(!editingLandscape))
                    .withLayoutFor(editingLandscape, defaultLayout)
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
            val suggestedX = StatusBarLyricsStyle.suggestedOffsetX(nextPos, editingLandscape)
            updateActiveLayout { it.copy(position = nextPos, offsetXdp = suggestedX) }
            suppressCallbacks = true
            binding.sliderOffsetX.value = suggestedX.toFloat().coerceIn(-80f, 220f)
            updateValueLabels(binding)
            suppressCallbacks = false
            emitPreview()
        }

        binding.sliderOffsetX.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            updateActiveLayout { it.copy(offsetXdp = value.toInt()) }
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderOffsetY.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            updateActiveLayout { it.copy(offsetYdp = value.toInt()) }
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderWidth.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            updateActiveLayout { it.copy(widthDp = value.toInt()) }
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderFontSize.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(fontSizeSp = value.toInt())
            updateValueLabels(binding)
            emitPreview()
        }

        binding.switchStatusbarAdaptiveSpeed.setOnCheckedChangeListener { _, isChecked ->
            if (suppressCallbacks) return@setOnCheckedChangeListener
            draft = draft.copy(adaptiveSpeed = isChecked)
            updateValueLabels(binding)
            emitPreview()
        }

        binding.sliderScrollSpeed.addOnChangeListener { _, value, _ ->
            if (suppressCallbacks) return@addOnChangeListener
            draft = draft.copy(scrollSpeedPercent = value.toInt())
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
            val swatch: View =
                if (color == StatusBarLyricsStyle.COLOR_AUTO) {
                    AutoThemeSwatchView(
                        ctx,
                        selected = selected,
                        strokeColor = if (selected) primary else outline,
                        strokeWidthPx = (if (selected) 3f else 1.2f) * density,
                    ).apply {
                        contentDescription = getString(R.string.lbl_statusbar_color_auto)
                    }
                } else {
                    View(ctx).apply {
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
                    }
                }
            swatch.layoutParams =
                LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    marginEnd = marginEndPx
                }
            swatch.setOnClickListener {
                draft = draft.copy(textColor = color)
                updateValueLabels(binding)
                renderColorSwatches(binding)
                emitPreview()
            }
            row.addView(swatch)
        }
    }

    private fun updateValueLabels(binding: DialogStatusbarLyricsStyleBinding) {
        val layout = activeLayout()
        binding.valOffsetX.text = "${layout.offsetXdp} dp"
        binding.valOffsetY.text = "${layout.offsetYdp} dp"
        binding.valWidth.text = "${layout.widthDp} dp"
        binding.valFontSize.text = "${draft.fontSizeSp} sp"
        val multiplier = draft.scrollSpeedPercent / 100f
        binding.valScrollSpeed.text = String.format(java.util.Locale.US, "%.1fx", multiplier)
        binding.valTextColorMode.text =
            if (draft.textColor == StatusBarLyricsStyle.COLOR_AUTO) {
                getString(R.string.lbl_statusbar_color_auto)
            } else {
                String.format("#%06X", 0xFFFFFF and draft.textColor)
            }
        binding.descStatusbarAdaptiveSpeed.setText(
            if (draft.adaptiveSpeed) {
                R.string.desc_statusbar_adaptive_speed_on
            } else {
                R.string.desc_statusbar_adaptive_speed_off
            }
        )
    }

    private fun emitPreview() {
        if (manager.canDrawOverlays()) {
            manager.previewStyle(draft)
        }
    }

    /** 左白右深灰对半圆色块，直观表示「文字颜色自动跟随系统深浅色」。 */
    private class AutoThemeSwatchView(
        context: android.content.Context,
        private val selected: Boolean,
        strokeColor: Int,
        private val strokeWidthPx: Float,
    ) : View(context) {
        private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val darkPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = StatusBarLyricsStyle.AUTO_LIGHT_TEXT_COLOR
            }
        private val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = strokeColor
                strokeWidth = strokeWidthPx
            }
        private val oval = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val inset = strokeWidthPx * 0.5f + 0.5f
            oval.set(inset, inset, width - inset, height - inset)
            canvas.drawArc(oval, 90f, 180f, true, lightPaint)
            canvas.drawArc(oval, -90f, 180f, true, darkPaint)
            canvas.drawOval(oval, strokePaint)
        }
    }

    companion object {
        const val TAG = "StatusBarLyricsStyleDialog"

        fun newInstance() = StatusBarLyricsStyleDialog()
    }
}

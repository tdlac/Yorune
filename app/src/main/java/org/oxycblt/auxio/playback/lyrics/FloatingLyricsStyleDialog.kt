/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * FloatingLyricsStyleDialog.kt is part of Auxio.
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

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.R as MR
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogFloatingLyricsStyleBinding
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.ui.ColorPickerView
import org.oxycblt.auxio.ui.ColorSwatchView
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getColorCompat
import timber.log.Timber as L

/**
 * A [ViewBindingMaterialDialogFragment] that lets the user shape the appearance of the floating
 * lyrics overlay.
 *
 * 预览钉顶、设置区按「文字 / 背景 / 行为」三段分组。文字与背景各有独立的颜色与不透明度， 每组末尾的加号圈就地展开取色面板（HEX 可直接输入 + HSV 手调）。Edits are
 * previewed twice: on the sample strip at the top of the dialog and, live, on the overlay itself
 * via [FloatingLyricsManager.previewStyle]. Nothing is written to [PlaybackSettings] until
 * confirmed, so cancelling leaves the stored style untouched — the one exception is locking, which
 * is immediately effective.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class FloatingLyricsStyleDialog :
    ViewBindingMaterialDialogFragment<DialogFloatingLyricsStyleBinding>() {
    @Inject lateinit var playbackSettings: PlaybackSettings
    @Inject lateinit var floatingLyricsManager: FloatingLyricsManager

    /** 本次编辑会话里选定的文字颜色（不含透明度），跨重建恢复。 */
    private var textColor = floatingLyricRgb(FloatingLyricsStyle.DEFAULT.textColorArgb)

    /** 本次编辑会话里选定的背景颜色（不含透明度），跨重建恢复。 */
    private var backgroundColor = floatingLyricRgb(FloatingLyricsStyle.DEFAULT.backgroundColorArgb)

    /** 文字取色面板是否展开。两组各自独立。 */
    private var textPickerVisible = false

    /** 背景取色面板是否展开。 */
    private var bgPickerVisible = false

    /** 示例区当前衬在浅底还是深底上。 */
    private var lightBackdrop = false

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogFloatingLyricsStyleBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered 28dp Editorial MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f)
    }

    override fun onBindingCreated(
        binding: DialogFloatingLyricsStyleBinding,
        savedInstanceState: Bundle?,
    ) {
        binding.floatingStyleCloseBtn.setOnClickListener { dismiss() }
        binding.floatingStyleCancelBtn.setOnClickListener { dismiss() }
        binding.floatingStyleSaveBtn.setOnClickListener {
            L.d("Applying floating lyrics style")
            playbackSettings.floatingLyricsStyle = currentStyle(binding)
            dismiss()
        }
        textColor =
            savedInstanceState?.getInt(KEY_PENDING_TEXT_COLOR)
                ?: floatingLyricRgb(playbackSettings.floatingLyricsStyle.textColorArgb)
        backgroundColor =
            savedInstanceState?.getInt(KEY_PENDING_BACKGROUND_COLOR)
                ?: floatingLyricRgb(playbackSettings.floatingLyricsStyle.backgroundColorArgb)
        textPickerVisible = savedInstanceState?.getBoolean(KEY_PENDING_TEXT_PICKER) ?: false
        bgPickerVisible = savedInstanceState?.getBoolean(KEY_PENDING_BG_PICKER) ?: false
        lightBackdrop = savedInstanceState?.getBoolean(KEY_PENDING_LIGHT_BACKDROP) ?: false

        if (savedInstanceState == null) {
            // First initialization, the widgets need to be seeded from settings. Afterwards they
            // restore their own state, so we do not need to do any restore behavior.
            seed(playbackSettings.floatingLyricsStyle, binding)
            binding.floatingSampleEdit.setText(sampleLines().joinToString(SAMPLE_SEPARATOR))
        }

        bindColorChips(binding)
        bindPickers(binding)
        applyBackdrop(binding)

        binding.floatingPreviewBackdropToggle.setOnClickListener {
            lightBackdrop = !lightBackdrop
            applyBackdrop(binding)
        }

        binding.floatingResetPosition.setOnClickListener {
            L.d("Resetting floating lyrics position")
            floatingLyricsManager.resetPosition()
        }

        // 锁定不属于样式草稿：浮窗一旦锁定就收起了控制栏也不再响应点击，弹窗是唯一还能反悔的地方，
        // 所以它即时生效，不跟着「取消」回滚。
        binding.floatingLocked.setOnCheckedChangeListener { _, checked ->
            L.d("Floating lyrics lock changed: $checked")
            floatingLyricsManager.setLocked(checked)
        }
        binding.floatingLocked.isChecked = floatingLyricsManager.isLocked

        binding.floatingResetStyle.setOnClickListener {
            L.d("Resetting floating lyrics style")
            val defaults = FloatingLyricsStyle.DEFAULT
            seed(defaults, binding)
            textColor = floatingLyricRgb(defaults.textColorArgb)
            backgroundColor = floatingLyricRgb(defaults.backgroundColorArgb)
            binding.floatingSampleEdit.setText(sampleLines().joinToString(SAMPLE_SEPARATOR))
            binding.floatingTextColorPicker.setColor(textColor)
            binding.floatingTextHex.setText(hexOf(textColor))
            binding.floatingBgColorPicker.setColor(backgroundColor)
            binding.floatingBgHex.setText(hexOf(backgroundColor))
            refresh(binding)
        }

        allSliders(binding).forEach { slider ->
            slider.addOnChangeListener { _, _, _ -> refresh(binding) }
        }
        binding.floatingDualLine.setOnCheckedChangeListener { _, _ -> refresh(binding) }
        binding.floatingSampleEdit.doAfterTextChanged { refresh(binding) }

        // The sliders only fire their listeners when their state is restored to a non-default
        // value, so push the first update ourselves to make sure the tickers and the preview match.
        refresh(binding)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Sliders and switches restore themselves, but the colors and the pickers live here.
        outState.putInt(KEY_PENDING_TEXT_COLOR, textColor)
        outState.putInt(KEY_PENDING_BACKGROUND_COLOR, backgroundColor)
        outState.putBoolean(KEY_PENDING_TEXT_PICKER, textPickerVisible)
        outState.putBoolean(KEY_PENDING_BG_PICKER, bgPickerVisible)
        outState.putBoolean(KEY_PENDING_LIGHT_BACKDROP, lightBackdrop)
    }

    override fun onDestroyBinding(binding: DialogFloatingLyricsStyleBinding) {
        // Covers cancel, back navigation, and the dialog swiped away without a button press.
        floatingLyricsManager.clearStylePreview()
    }

    private fun refresh(binding: DialogFloatingLyricsStyleBinding) {
        val style = currentStyle(binding)

        binding.floatingFontSizeTicker.text =
            getString(R.string.fmt_floating_lyrics_font_size, style.fontSizeSp)
        binding.floatingTextOpacityTicker.text = percent(style.textOpacityPercent)
        binding.floatingShadowTicker.text = percent(style.shadowStrengthPercent)
        binding.floatingBgOpacityTicker.text = percent(style.backgroundOpacityPercent)

        bindSelection(binding)
        bindPreview(binding, style)

        floatingLyricsManager.previewStyle(style)
    }

    /** 弹窗顶部的「文字示例」：把当前样式原样施在两个 TextView 上，改哪条都能立刻在这一格里看到。 */
    private fun bindPreview(binding: DialogFloatingLyricsStyleBinding, style: FloatingLyricsStyle) {
        val lines = sampleLinesFrom(binding.floatingSampleEdit.text?.toString())
        binding.floatingPreviewPrimary.text = lines[0]
        binding.floatingPreviewSecondary.text = lines[1]
        binding.floatingPreviewSecondary.visibility =
            if (style.dualLine) View.VISIBLE else View.GONE

        binding.floatingPreviewPrimary.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSizeSp)
        binding.floatingPreviewSecondary.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            style.secondaryFontSizeSp,
        )
        binding.floatingPreviewPrimary.setTextColor(style.textColor)
        binding.floatingPreviewSecondary.setTextColor(style.secondaryTextColor)
        binding.floatingPreviewPrimary.setShadowLayer(
            style.shadowRadius,
            1.2f,
            1.2f,
            style.shadowColor,
        )
        binding.floatingPreviewSecondary.setShadowLayer(
            style.secondaryShadowRadius,
            1.0f,
            1.0f,
            style.secondaryShadowColor,
        )

        val density = resources.displayMetrics.density
        val fill = style.backgroundColor
        binding.floatingPreviewPill.background =
            if (fill == FloatingLyricsStyle.NO_BACKGROUND) {
                null
            } else {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(fill)
                    cornerRadius = 14f * density
                    setStroke(
                        (0.8f * density).toInt().coerceAtLeast(1),
                        style.backgroundStrokeColor,
                    )
                }
            }
    }

    private fun applyBackdrop(binding: DialogFloatingLyricsStyleBinding) {
        binding.floatingPreviewBackdropToggle.setText(
            if (lightBackdrop) {
                R.string.set_floating_lyrics_backdrop_light
            } else {
                R.string.set_floating_lyrics_backdrop_dark
            }
        )
        val color =
            requireContext()
                .getColorCompat(
                    if (lightBackdrop) {
                        R.color.floating_lyrics_preview_light
                    } else {
                        R.color.floating_lyrics_preview_dark
                    }
                )
        binding.floatingPreviewRoot.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(color)
                cornerRadius = BACKDROP_CORNER_DP * resources.displayMetrics.density
            }
    }

    /** 预设色板只负责点击；画法与选中态统一在 [bindSelection] 里走 [ColorSwatchView]。 */
    private fun bindColorChips(binding: DialogFloatingLyricsStyleBinding) {
        textChips(binding).forEachIndexed { index, chip ->
            val color = floatingLyricRgb(FloatingLyricsStyle.TEXT_COLORS[index])
            chip.setOnClickListener {
                textColor = color
                refresh(binding)
            }
        }

        backgroundChips(binding).forEachIndexed { index, chip ->
            // 最后一格是「无背景」，它不给色块，只把背景不透明度归零。
            if (index > BACKGROUND_COLORS_LAST_WITH_COLOR) {
                chip.setOnClickListener {
                    binding.floatingBgOpacitySlider.value = 0f
                    refresh(binding)
                }
                return@forEachIndexed
            }
            val color = floatingLyricRgb(FloatingLyricsStyle.BACKGROUND_COLORS[index])
            chip.setOnClickListener {
                backgroundColor = color
                restoreBackgroundOpacity(binding)
                refresh(binding)
            }
        }
    }

    private fun bindSelection(binding: DialogFloatingLyricsStyleBinding) {
        val textNames =
            requireContext().resources.getStringArray(R.array.entries_floating_lyrics_colors)
        val backgroundNames =
            requireContext().resources.getStringArray(R.array.entries_floating_lyrics_backgrounds)
        val neutral = requireContext().getAttrColorCompat(MR.attr.colorSurfaceVariant).defaultColor

        textChips(binding).forEachIndexed { index, chip ->
            val color = FloatingLyricsStyle.TEXT_COLORS[index]
            chip.setColor(color, floatingLyricRgb(color) == textColor, label = textNames[index])
        }
        bindAddChip(binding.floatingTextAdd, textColor, FloatingLyricsStyle.TEXT_COLORS, neutral)

        val backgroundVisible = binding.floatingBgOpacitySlider.value > 0f
        backgroundChips(binding).forEachIndexed { index, chip ->
            if (index > BACKGROUND_COLORS_LAST_WITH_COLOR) {
                chip.setColor(
                    neutral,
                    !backgroundVisible,
                    overlayIconRes = R.drawable.ic_close_24,
                    label = backgroundNames[index],
                )
            } else {
                val color = FloatingLyricsStyle.BACKGROUND_COLORS[index]
                val selected = backgroundVisible && floatingLyricRgb(color) == backgroundColor
                chip.setColor(color, selected, label = backgroundNames[index])
            }
        }
        bindAddChip(
            binding.floatingBgAdd,
            backgroundColor,
            FloatingLyricsStyle.BACKGROUND_COLORS,
            neutral,
        )
    }

    /** 加号圈：当前色不在预设色板里（即自定义色）时变实心并叠一个加号，提示"正在用自定义色"。 */
    private fun bindAddChip(chip: ColorSwatchView, color: Int, presets: IntArray, neutral: Int) {
        val isCustom = presets.none { floatingLyricRgb(it) == color }
        chip.setColor(
            neutral,
            isCustom,
            overlayIconRes = R.drawable.ic_add_24,
            label = requireContext().getString(R.string.set_floating_lyrics_custom),
        )
    }

    /** 绑定两组就地取色面板：加号圈展开/收起、HEX 输入、HSV 手调、自动配背景。 两组的展开状态彼此独立，面板顶部写明正在改哪一组。 */
    private fun bindPickers(binding: DialogFloatingLyricsStyleBinding) {
        bindPicker(
            group = PickerGroup.TEXT,
            title = binding.floatingTextPickerTitle,
            hexLayout = binding.floatingTextHexLayout,
            hex = binding.floatingTextHex,
            colorPicker = binding.floatingTextColorPicker,
            hide = binding.floatingTextPickerHide,
            addChip = binding.floatingTextAdd,
            binding = binding,
        )
        bindPicker(
            group = PickerGroup.BACKGROUND,
            title = binding.floatingBgPickerTitle,
            hexLayout = binding.floatingBgHexLayout,
            hex = binding.floatingBgHex,
            colorPicker = binding.floatingBgColorPicker,
            hide = binding.floatingBgPickerHide,
            addChip = binding.floatingBgAdd,
            binding = binding,
        )

        binding.floatingPickerAuto.setOnClickListener {
            // 深色文字配浅胶囊、浅色文字配深胶囊，避免「黑字压在深灰胶囊上」这种自相矛盾的组合。
            val lightText = ColorUtils.calculateLuminance(textColor) >= 0.5f
            backgroundColor = if (lightText) BACKGROUND_LIGHT else BACKGROUND_DARK
            restoreBackgroundOpacity(binding)
            bgPickerVisible = true
            syncPickerVisibility(binding)
            refresh(binding)
        }

        // 从保存状态恢复展开态。
        syncPickerVisibility(binding)
    }

    private fun bindPicker(
        group: PickerGroup,
        title: TextView,
        hexLayout: TextInputLayout,
        hex: TextInputEditText,
        colorPicker: ColorPickerView,
        hide: View,
        addChip: ColorSwatchView,
        binding: DialogFloatingLyricsStyleBinding,
    ) {
        val isText = group == PickerGroup.TEXT
        title.text =
            getString(
                R.string.fmt_floating_lyrics_editing,
                getString(
                    if (isText) R.string.set_floating_lyrics_color
                    else R.string.set_floating_lyrics_background
                ),
            )

        addChip.setOnClickListener {
            if (isText) {
                textPickerVisible = !textPickerVisible
            } else {
                bgPickerVisible = !bgPickerVisible
            }
            syncPickerVisibility(binding)
        }
        hide.setOnClickListener {
            if (isText) textPickerVisible = false else bgPickerVisible = false
            syncPickerVisibility(binding)
        }

        colorPicker.onPick = { picked ->
            if (isText) {
                textColor = floatingLyricRgb(picked)
            } else {
                backgroundColor = floatingLyricRgb(picked)
                restoreBackgroundOpacity(binding)
            }
            hex.setText(hexOf(picked))
            hexLayout.error = null
            refresh(binding)
        }

        // HEX 直接输入：非法值在原位给错误提示，不改颜色；合法值即时联动预览与色板。
        hex.doAfterTextChanged { raw ->
            val parsed = parseHex(raw?.toString())
            if (parsed == null) {
                hexLayout.error = getString(R.string.set_floating_lyrics_hex_invalid)
            } else {
                hexLayout.error = null
                if (isText) {
                    textColor = parsed
                } else {
                    backgroundColor = parsed
                    restoreBackgroundOpacity(binding)
                }
                colorPicker.setColor(parsed)
                refresh(binding)
            }
        }

        // 播种色盘与 HEX（setColor 不触发 onPick）。
        val initial = if (isText) textColor else backgroundColor
        colorPicker.setColor(initial)
        hex.setText(hexOf(initial))
    }

    /** 按两组展开状态显示/隐藏面板。 */
    private fun syncPickerVisibility(binding: DialogFloatingLyricsStyleBinding) {
        binding.floatingTextPicker.visibility = if (textPickerVisible) View.VISIBLE else View.GONE
        binding.floatingBgPicker.visibility = if (bgPickerVisible) View.VISIBLE else View.GONE
    }

    /** 解析 #RRGGBB / RRGGBB；不带 alpha，失败返回 null。 */
    private fun parseHex(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val hex = raw.trim().removePrefix("#")
        if (hex.length != 6) return null
        return try {
            Color.parseColor("#$hex") and 0x00FFFFFF
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun restoreBackgroundOpacity(binding: DialogFloatingLyricsStyleBinding) {
        // 选中背景色就意味着背景要可见，从「无背景」切回来时补一个默认浓度。
        if (binding.floatingBgOpacitySlider.value <= 0f) {
            binding.floatingBgOpacitySlider.value =
                FloatingLyricsStyle.DEFAULT.backgroundOpacityPercent.toFloat()
        }
    }

    private fun seed(style: FloatingLyricsStyle, binding: DialogFloatingLyricsStyleBinding) {
        binding.floatingFontSizeSlider.value =
            style.fontSizeSp.coerceIn(
                binding.floatingFontSizeSlider.valueFrom,
                binding.floatingFontSizeSlider.valueTo,
            )
        binding.floatingTextOpacitySlider.value =
            style.textOpacityPercent
                .toFloat()
                .coerceIn(
                    binding.floatingTextOpacitySlider.valueFrom,
                    binding.floatingTextOpacitySlider.valueTo,
                )
        binding.floatingShadowSlider.value =
            style.shadowStrengthPercent
                .toFloat()
                .coerceIn(
                    binding.floatingShadowSlider.valueFrom,
                    binding.floatingShadowSlider.valueTo,
                )
        binding.floatingBgOpacitySlider.value =
            style.backgroundOpacityPercent
                .toFloat()
                .coerceIn(
                    binding.floatingBgOpacitySlider.valueFrom,
                    binding.floatingBgOpacitySlider.valueTo,
                )
        binding.floatingDualLine.isChecked = style.dualLine
    }

    private fun currentStyle(binding: DialogFloatingLyricsStyleBinding) =
        FloatingLyricsStyle(
            fontSizeSp = binding.floatingFontSizeSlider.value,
            textColorArgb = textColor,
            textOpacityPercent = binding.floatingTextOpacitySlider.value.roundToInt(),
            shadowStrengthPercent = binding.floatingShadowSlider.value.roundToInt(),
            backgroundColorArgb = backgroundColor,
            backgroundOpacityPercent = binding.floatingBgOpacitySlider.value.roundToInt(),
            dualLine = binding.floatingDualLine.isChecked,
        )

    private fun sampleLines(): List<String> =
        listOf(
            getString(R.string.floating_lyrics_sample_primary),
            getString(R.string.floating_lyrics_sample_secondary),
        )

    private fun sampleLinesFrom(raw: String?): List<String> {
        val parts = raw?.split(SAMPLE_SEPARATOR)
        val fallback = sampleLines()
        return listOf(
            parts?.getOrNull(0)?.trim()?.ifEmpty { null } ?: fallback[0],
            parts?.getOrNull(1)?.trim()?.ifEmpty { null } ?: fallback[1],
        )
    }

    private fun percent(value: Int): CharSequence =
        getString(R.string.fmt_floating_lyrics_percent, value)

    private fun hexOf(color: Int): String = String.format(HEX_FORMAT, color and 0xFFFFFF)

    private fun allSliders(binding: DialogFloatingLyricsStyleBinding) =
        listOf(
            binding.floatingFontSizeSlider,
            binding.floatingTextOpacitySlider,
            binding.floatingShadowSlider,
            binding.floatingBgOpacitySlider,
        )

    private fun textChips(binding: DialogFloatingLyricsStyleBinding): List<ColorSwatchView> =
        listOf(
            binding.floatingTextColor0,
            binding.floatingTextColor1,
            binding.floatingTextColor2,
            binding.floatingTextColor3,
            binding.floatingTextColor4,
        )

    private fun backgroundChips(binding: DialogFloatingLyricsStyleBinding): List<ColorSwatchView> =
        listOf(
            binding.floatingBgColor0,
            binding.floatingBgColor1,
            binding.floatingBgColor2,
            binding.floatingBgColor3,
            binding.floatingBgColor4,
        )

    /** 取色面板作用的那一组颜色。 */
    private enum class PickerGroup {
        TEXT,
        BACKGROUND,
    }

    private companion object {
        const val KEY_PENDING_TEXT_COLOR =
            BuildConfig.APPLICATION_ID + ".key.PENDING_FLOATING_LYRICS_TEXT_COLOR"
        const val KEY_PENDING_BACKGROUND_COLOR =
            BuildConfig.APPLICATION_ID + ".key.PENDING_FLOATING_LYRICS_BACKGROUND_COLOR"
        const val KEY_PENDING_TEXT_PICKER =
            BuildConfig.APPLICATION_ID + ".key.PENDING_FLOATING_LYRICS_TEXT_PICKER"
        const val KEY_PENDING_BG_PICKER =
            BuildConfig.APPLICATION_ID + ".key.PENDING_FLOATING_LYRICS_BG_PICKER"
        const val KEY_PENDING_LIGHT_BACKDROP =
            BuildConfig.APPLICATION_ID + ".key.PENDING_FLOATING_LYRICS_LIGHT_BACKDROP"

        const val BACKDROP_CORNER_DP = 12f
        const val SAMPLE_SEPARATOR = "|"
        const val HEX_FORMAT = "#%06X"

        /** [FloatingLyricsStyle.BACKGROUND_COLORS] 里最后一个带颜色的格子，其后是「无背景」。 */
        const val BACKGROUND_COLORS_LAST_WITH_COLOR = 3

        const val BACKGROUND_DARK = 0x141414
        const val BACKGROUND_LIGHT = 0xF2F2F2
    }
}

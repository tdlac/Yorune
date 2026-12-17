/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * CustomColorDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.navigation.fragment.findNavController
import com.google.android.material.R as MR
import com.google.android.material.color.ColorResourcesOverride
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogCustomColorBinding
import org.oxycblt.auxio.ui.ColorSwatchView
import org.oxycblt.auxio.ui.RoundModeMaterialCardView
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.isNight

/**
 * 4-layer custom color scheme editor supporting independent Light & Dark mode editing,
 * quick style synthesis (Tonal / Vibrant / Expressive), preset template import,
 * continuous HSV [org.oxycblt.auxio.ui.ColorPickerView], layer-specific quick swatches,
 * HEX input, and live 4-layer scene preview.
 *
 * @author tdlac
 */
@AndroidEntryPoint
class CustomColorDialog : ViewBindingMaterialDialogFragment<DialogCustomColorBinding>() {
    @Inject lateinit var uiSettings: UISettings

    private var editingDark = false
    private var selectedLayer = LAYER_PRIMARY
    private var draftStyle = AccentPalette.AccentStyle.TONAL

    private var lightPrimary = AccentThemer.FALLBACK_SEED
    private var lightCanvasOverride: Int = AccentThemer.UNSET_SEED
    private var lightContainerOverride: Int = AccentThemer.UNSET_SEED
    private var lightSecondaryOverride: Int = AccentThemer.UNSET_SEED

    private var darkPrimary = AccentThemer.FALLBACK_SEED
    private var darkCanvasOverride: Int = AccentThemer.UNSET_SEED
    private var darkContainerOverride: Int = AccentThemer.UNSET_SEED
    private var darkSecondaryOverride: Int = AccentThemer.UNSET_SEED

    private var suppressHexCallback = false
    private var quickSwatches: List<ColorSwatchView> = emptyList()
    private var currentQuickColors: IntArray = intArrayOf()

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogCustomColorBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered 28dp Editorial MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f, maxHeightFraction = 0.84f)
    }

    override fun onBindingCreated(binding: DialogCustomColorBinding, savedInstanceState: Bundle?) {
        initDraftState(savedInstanceState)

        binding.customColorCloseBtn.setOnClickListener { dismiss() }
        binding.customColorCancelBtn.setOnClickListener { dismiss() }
        binding.customColorApplyBtn.setOnClickListener {
            val parsed = AccentPalette.parseHexSeed(binding.layerHexInput.text?.toString())
            if (parsed == null) {
                binding.layerHexLayout.error = getString(R.string.set_custom_color_invalid)
                return@setOnClickListener
            }
            applyColorToCurrentLayer(parsed or 0xFF000000.toInt())
            persistDraftAndRecreate()
        }

        binding.dynamicUnsupported.visibility =
            if (ColorResourcesOverride.getInstance() != null) View.GONE else View.VISIBLE

        // Mode switcher (Light / Dark)
        binding.modeToggleGroup.check(if (editingDark) R.id.mode_dark_btn else R.id.mode_light_btn)
        binding.modeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val nextDark = checkedId == R.id.mode_dark_btn
            if (nextDark != editingDark) {
                editingDark = nextDark
                syncEditorToActiveLayer(binding, rebuildSwatches = true)
            }
        }

        // Style switcher
        binding.styleToggleGroup.check(styleButtonId(draftStyle))
        binding.styleToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val nextStyle =
                when (checkedId) {
                    R.id.style_tonal_btn -> AccentPalette.AccentStyle.TONAL
                    R.id.style_expressive_btn -> AccentPalette.AccentStyle.EXPRESSIVE
                    else -> AccentPalette.AccentStyle.VIBRANT
                }
            if (nextStyle != draftStyle) {
                draftStyle = nextStyle
                syncEditorToActiveLayer(binding, rebuildSwatches = false)
            }
        }

        binding.generateFromPrimaryBtn.setOnClickListener {
            resetCurrentModeLayersToAuto()
            syncEditorToActiveLayer(binding, rebuildSwatches = false)
        }

        // Layer selector cards
        binding.layerCanvasCard.setOnClickListener { selectLayer(binding, LAYER_CANVAS) }
        binding.layerContainerCard.setOnClickListener { selectLayer(binding, LAYER_CONTAINER) }
        binding.layerPrimaryCard.setOnClickListener { selectLayer(binding, LAYER_PRIMARY) }
        binding.layerSecondaryCard.setOnClickListener { selectLayer(binding, LAYER_SECONDARY) }

        // Continuous HSV color picker
        binding.layerColorPicker.onPick = { rgb ->
            val opaque = rgb or 0xFF000000.toInt()
            applyColorToCurrentLayer(opaque)
            updateHexFieldGuarded(binding, opaque)
            refreshPreviewAndChrome(binding)
        }

        // HEX input
        binding.layerHexInput.doAfterTextChanged { text ->
            if (suppressHexCallback) return@doAfterTextChanged
            val parsed = AccentPalette.parseHexSeed(text?.toString())
            if (parsed == null) {
                binding.layerHexLayout.error = getString(R.string.set_custom_color_invalid)
            } else {
                binding.layerHexLayout.error = null
                val opaque = parsed or 0xFF000000.toInt()
                applyColorToCurrentLayer(opaque)
                binding.layerColorPicker.setColor(opaque)
                refreshPreviewAndChrome(binding)
            }
        }

        // Reset current layer to auto-linked
        binding.layerResetAutoBtn.setOnClickListener {
            clearCurrentLayerOverride()
            syncEditorToActiveLayer(binding, rebuildSwatches = false)
        }

        syncEditorToActiveLayer(binding, rebuildSwatches = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_EDITING_DARK, editingDark)
        outState.putInt(KEY_SELECTED_LAYER, selectedLayer)
        outState.putInt(KEY_STYLE, draftStyle.code)
        outState.putInt(KEY_LIGHT_PRIMARY, lightPrimary)
        outState.putInt(KEY_LIGHT_CANVAS, lightCanvasOverride)
        outState.putInt(KEY_LIGHT_CONTAINER, lightContainerOverride)
        outState.putInt(KEY_LIGHT_SECONDARY, lightSecondaryOverride)
        outState.putInt(KEY_DARK_PRIMARY, darkPrimary)
        outState.putInt(KEY_DARK_CANVAS, darkCanvasOverride)
        outState.putInt(KEY_DARK_CONTAINER, darkContainerOverride)
        outState.putInt(KEY_DARK_SECONDARY, darkSecondaryOverride)
    }

    override fun onDestroyBinding(binding: DialogCustomColorBinding) {
        quickSwatches = emptyList()
        binding.layerQuickSwatches.removeAllViews()
        binding.templateSwatches.removeAllViews()
        binding.layerColorPicker.onPick = null
    }

    private fun initDraftState(savedInstanceState: Bundle?) {
        if (savedInstanceState != null) {
            editingDark = savedInstanceState.getBoolean(KEY_EDITING_DARK)
            selectedLayer = savedInstanceState.getInt(KEY_SELECTED_LAYER, LAYER_PRIMARY)
            draftStyle =
                AccentPalette.AccentStyle.fromCode(
                    savedInstanceState.getInt(KEY_STYLE, uiSettings.customStyle)
                )
            lightPrimary = savedInstanceState.getInt(KEY_LIGHT_PRIMARY, AccentThemer.FALLBACK_SEED)
            lightCanvasOverride =
                savedInstanceState.getInt(KEY_LIGHT_CANVAS, AccentThemer.UNSET_SEED)
            lightContainerOverride =
                savedInstanceState.getInt(KEY_LIGHT_CONTAINER, AccentThemer.UNSET_SEED)
            lightSecondaryOverride =
                savedInstanceState.getInt(KEY_LIGHT_SECONDARY, AccentThemer.UNSET_SEED)
            darkPrimary = savedInstanceState.getInt(KEY_DARK_PRIMARY, AccentThemer.FALLBACK_SEED)
            darkCanvasOverride = savedInstanceState.getInt(KEY_DARK_CANVAS, AccentThemer.UNSET_SEED)
            darkContainerOverride =
                savedInstanceState.getInt(KEY_DARK_CONTAINER, AccentThemer.UNSET_SEED)
            darkSecondaryOverride =
                savedInstanceState.getInt(KEY_DARK_SECONDARY, AccentThemer.UNSET_SEED)
            return
        }

        editingDark = requireContext().isNight
        selectedLayer = LAYER_PRIMARY
        draftStyle = AccentPalette.AccentStyle.fromCode(uiSettings.customStyle)
        lightPrimary = AccentThemer.normalizeStoredSeed(uiSettings.customSeedLight)
        lightCanvasOverride = normalizeOverride(uiSettings.customCanvasLight)
        lightContainerOverride = normalizeOverride(uiSettings.customContainerLight)
        lightSecondaryOverride = normalizeOverride(uiSettings.customSecondaryLight)

        darkPrimary = AccentThemer.normalizeStoredSeed(uiSettings.customSeedDark)
        darkCanvasOverride = normalizeOverride(uiSettings.customCanvasDark)
        darkContainerOverride = normalizeOverride(uiSettings.customContainerDark)
        darkSecondaryOverride = normalizeOverride(uiSettings.customSecondaryDark)
    }

    private fun normalizeOverride(raw: Int): Int =
        if (raw == AccentThemer.UNSET_SEED) AccentThemer.UNSET_SEED else (raw or 0xFF000000.toInt())

    private fun selectLayer(binding: DialogCustomColorBinding, layer: Int) {
        if (selectedLayer == layer) return
        selectedLayer = layer
        syncEditorToActiveLayer(binding, rebuildSwatches = true)
    }

    private fun currentModeLayers(): AccentPalette.AccentLayerSeeds {
        val primary = if (editingDark) darkPrimary else lightPrimary
        val auto = AccentPalette.deriveLayersFromPrimary(primary, draftStyle, dark = editingDark)
        val canvasOv = if (editingDark) darkCanvasOverride else lightCanvasOverride
        val containerOv = if (editingDark) darkContainerOverride else lightContainerOverride
        val secondaryOv = if (editingDark) darkSecondaryOverride else lightSecondaryOverride
        return AccentPalette.AccentLayerSeeds(
            canvas = if (canvasOv == AccentThemer.UNSET_SEED) auto.canvas else canvasOv,
            container = if (containerOv == AccentThemer.UNSET_SEED) auto.container else containerOv,
            primary = primary,
            secondary = if (secondaryOv == AccentThemer.UNSET_SEED) auto.secondary else secondaryOv,
        )
    }

    private fun currentLayerColor(layers: AccentPalette.AccentLayerSeeds = currentModeLayers()): Int =
        when (selectedLayer) {
            LAYER_CANVAS -> layers.canvas
            LAYER_CONTAINER -> layers.container
            LAYER_PRIMARY -> layers.primary
            else -> layers.secondary
        }

    private fun applyColorToCurrentLayer(opaqueColor: Int) {
        if (editingDark) {
            when (selectedLayer) {
                LAYER_CANVAS -> darkCanvasOverride = opaqueColor
                LAYER_CONTAINER -> darkContainerOverride = opaqueColor
                LAYER_PRIMARY -> darkPrimary = opaqueColor
                else -> darkSecondaryOverride = opaqueColor
            }
        } else {
            when (selectedLayer) {
                LAYER_CANVAS -> lightCanvasOverride = opaqueColor
                LAYER_CONTAINER -> lightContainerOverride = opaqueColor
                LAYER_PRIMARY -> lightPrimary = opaqueColor
                else -> lightSecondaryOverride = opaqueColor
            }
        }
    }

    private fun clearCurrentLayerOverride() {
        if (editingDark) {
            when (selectedLayer) {
                LAYER_CANVAS -> darkCanvasOverride = AccentThemer.UNSET_SEED
                LAYER_CONTAINER -> darkContainerOverride = AccentThemer.UNSET_SEED
                LAYER_SECONDARY -> darkSecondaryOverride = AccentThemer.UNSET_SEED
            }
        } else {
            when (selectedLayer) {
                LAYER_CANVAS -> lightCanvasOverride = AccentThemer.UNSET_SEED
                LAYER_CONTAINER -> lightContainerOverride = AccentThemer.UNSET_SEED
                LAYER_SECONDARY -> lightSecondaryOverride = AccentThemer.UNSET_SEED
            }
        }
    }

    private fun resetCurrentModeLayersToAuto() {
        if (editingDark) {
            darkCanvasOverride = AccentThemer.UNSET_SEED
            darkContainerOverride = AccentThemer.UNSET_SEED
            darkSecondaryOverride = AccentThemer.UNSET_SEED
        } else {
            lightCanvasOverride = AccentThemer.UNSET_SEED
            lightContainerOverride = AccentThemer.UNSET_SEED
            lightSecondaryOverride = AccentThemer.UNSET_SEED
        }
    }

    private fun setCurrentModeLayers(layers: AccentPalette.AccentLayerSeeds) {
        if (editingDark) {
            darkCanvasOverride = layers.canvas
            darkContainerOverride = layers.container
            darkPrimary = layers.primary
            darkSecondaryOverride = layers.secondary
        } else {
            lightCanvasOverride = layers.canvas
            lightContainerOverride = layers.container
            lightPrimary = layers.primary
            lightSecondaryOverride = layers.secondary
        }
    }

    private fun syncEditorToActiveLayer(binding: DialogCustomColorBinding, rebuildSwatches: Boolean) {
        val layers = currentModeLayers()
        val color = currentLayerColor(layers)

        binding.layerDescText.text =
            getString(
                when (selectedLayer) {
                    LAYER_CANVAS -> R.string.custom_layer_desc_canvas
                    LAYER_CONTAINER -> R.string.custom_layer_desc_container
                    LAYER_PRIMARY -> R.string.custom_layer_desc_primary
                    else -> R.string.custom_layer_desc_secondary
                }
            )

        binding.layerResetAutoBtn.isVisible = selectedLayer != LAYER_PRIMARY

        if (rebuildSwatches) {
            rebuildQuickSwatches(binding.layerQuickSwatches, binding)
            buildTemplateSwatches(binding.templateSwatches) { presetLayers ->
                setCurrentModeLayers(presetLayers)
                syncEditorToActiveLayer(binding, rebuildSwatches = false)
            }
        }
        binding.layerColorPicker.setColor(color)
        updateHexFieldGuarded(binding, color)
        binding.layerHexLayout.error = null
        refreshPreviewAndChrome(binding)
    }

    private fun updateHexFieldGuarded(binding: DialogCustomColorBinding, color: Int) {
        suppressHexCallback = true
        binding.layerHexInput.setText(AccentPalette.formatHexSeed(color))
        binding.layerHexLayout.error = null
        suppressHexCallback = false
    }

    private fun refreshPreviewAndChrome(binding: DialogCustomColorBinding) {
        val layers = currentModeLayers()
        val activeColor = currentLayerColor(layers)

        FourLayerPreviewBinder.bindLayers(
            binding = binding.customPreview,
            layers = layers,
            dark = editingDark,
            black = editingDark && uiSettings.useBlackTheme,
            subtitleOverride =
                getString(if (editingDark) R.string.custom_mode_dark else R.string.custom_mode_light),
        )

        styleLayerCard(
            binding.layerCanvasCard,
            binding.layerCanvasDot,
            binding.layerCanvasLabel,
            layers.canvas,
            selectedLayer == LAYER_CANVAS,
        )
        styleLayerCard(
            binding.layerContainerCard,
            binding.layerContainerDot,
            binding.layerContainerLabel,
            layers.container,
            selectedLayer == LAYER_CONTAINER,
        )
        styleLayerCard(
            binding.layerPrimaryCard,
            binding.layerPrimaryDot,
            binding.layerPrimaryLabel,
            layers.primary,
            selectedLayer == LAYER_PRIMARY,
        )
        styleLayerCard(
            binding.layerSecondaryCard,
            binding.layerSecondaryDot,
            binding.layerSecondaryLabel,
            layers.secondary,
            selectedLayer == LAYER_SECONDARY,
        )

        quickSwatches.forEachIndexed { index, swatch ->
            if (index < currentQuickColors.size) {
                val c = currentQuickColors[index]
                swatch.setColor(c, selected = (c and 0x00FFFFFF) == (activeColor and 0x00FFFFFF))
            }
        }
    }

    private fun styleLayerCard(
        card: RoundModeMaterialCardView,
        dot: View,
        label: TextView,
        dotColor: Int,
        selected: Boolean,
    ) {
        val ctx = card.context
        val density = ctx.resources.displayMetrics.density
        val surface = ctx.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        val primaryContainer = ctx.getAttrColorCompat(MR.attr.colorPrimaryContainer).defaultColor
        val primary = ctx.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val outlineVariant = ctx.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor

        card.setCardBackgroundColor(
            if (selected) ColorUtils.blendARGB(surface, primaryContainer, 0.42f) else surface
        )
        card.strokeColor = if (selected) primary else outlineVariant
        card.strokeWidth =
            ((if (selected) 1.5f else 1f) * density).roundToInt().coerceAtLeast(1)

        label.setTextColor(
            ctx.getAttrColorCompat(
                if (selected) AppCompatR.attr.colorPrimary else MR.attr.colorOnSurfaceVariant
            )
        )
        label.paint.isFakeBoldText = selected

        val isLightDot = ColorUtils.calculateLuminance(dotColor) > 0.55
        val dotStroke =
            if (isLightDot) ColorUtils.blendARGB(dotColor, Color.BLACK, 0.22f)
            else ColorUtils.blendARGB(dotColor, Color.WHITE, 0.22f)
        dot.background =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
                setStroke((1f * density).roundToInt().coerceAtLeast(1), dotStroke)
            }
    }

    private fun rebuildQuickSwatches(container: LinearLayout, binding: DialogCustomColorBinding) {
        container.removeAllViews()
        currentQuickColors =
            when (selectedLayer) {
                LAYER_CANVAS,
                LAYER_CONTAINER ->
                    if (editingDark) AccentPalette.CANVAS_QUICK_SWATCHES_DARK
                    else AccentPalette.CANVAS_QUICK_SWATCHES_LIGHT
                LAYER_PRIMARY -> AccentPalette.PRIMARY_QUICK_SWATCHES
                else -> AccentPalette.SECONDARY_QUICK_SWATCHES
            }
        quickSwatches =
            currentQuickColors.map { color ->
                ColorSwatchView.attach(container, color).apply {
                    setOnClickListener {
                        applyColorToCurrentLayer(color)
                        binding.layerColorPicker.setColor(color)
                        updateHexFieldGuarded(binding, color)
                        refreshPreviewAndChrome(binding)
                    }
                }
            }
    }

    private fun buildTemplateSwatches(
        container: LinearLayout,
        onPick: (AccentPalette.AccentLayerSeeds) -> Unit,
    ) {
        container.removeAllViews()
        val templateIds =
            intArrayOf(
                Accent.WARM_PAPER,
                Accent.FROST_SLATE,
                Accent.TWILIGHT_SAKURA,
                Accent.MIDNIGHT_VINYL,
                Accent.FLEXOKI_INK,
                Accent.FLEXOKI_CLAY,
                0,
                5,
                9,
                15,
            )
        val ctx = container.context
        val density = resources.displayMetrics.density
        val cardWidthPx = (76f * density).roundToInt()
        val marginPx = (8f * density).roundToInt()
        val padPx = (5f * density).roundToInt()
        val swatchHeightPx = (36f * density).roundToInt()
        val surface = ctx.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        val outline = ctx.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor
        val onSurfaceVariant = ctx.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor

        for (id in templateIds) {
            val accent = Accent.from(id)
            val preset = accent.preset ?: continue
            val labelText = getString(accent.name)
            val layers = if (editingDark) preset.dark else preset.light

            val card =
                RoundModeMaterialCardView(ctx).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(cardWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
                            .apply { marginEnd = marginPx }
                    radius = 12f * density
                    cardElevation = 0f
                    setCardBackgroundColor(surface)
                    strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
                    strokeColor = outline
                    isClickable = true
                    isFocusable = true
                    contentDescription = labelText
                    setOnClickListener {
                        val activeLayers = if (editingDark) preset.dark else preset.light
                        onPick(activeLayers)
                    }
                }

            val inner =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padPx, padPx, padPx, padPx)
                }

            val swatch =
                FourLayerSwatchView(ctx).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            swatchHeightPx,
                        )
                    bindFourLayer(layers, selected = false, label = labelText)
                }

            val title =
                TextView(ctx).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = (4f * density).roundToInt() }
                    text = labelText
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setTextColor(onSurfaceVariant)
                }

            inner.addView(swatch)
            inner.addView(title)
            card.addView(inner)
            container.addView(card)
        }
    }

    private fun persistDraftAndRecreate() {
        binding?.customColorApplyBtn?.isEnabled = false
        uiSettings.customStyle = draftStyle.code
        uiSettings.customSeedLight = lightPrimary and 0x00FFFFFF
        uiSettings.customCanvasLight = encodeOverride(lightCanvasOverride)
        uiSettings.customContainerLight = encodeOverride(lightContainerOverride)
        uiSettings.customSecondaryLight = encodeOverride(lightSecondaryOverride)

        uiSettings.customSeedDark = darkPrimary and 0x00FFFFFF
        uiSettings.customCanvasDark = encodeOverride(darkCanvasOverride)
        uiSettings.customContainerDark = encodeOverride(darkContainerOverride)
        uiSettings.customSecondaryDark = encodeOverride(darkSecondaryOverride)

        uiSettings.accent = Accent.from(Accent.CUSTOM)
        val activity = requireActivity()
        val navController = findNavController()
        val popped = navController.popBackStack(R.id.accent_dialog, inclusive = true)
        if (!popped) {
            navController.popBackStack(R.id.custom_color_dialog, inclusive = true)
        }
        activity.window?.decorView?.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.recreate()
            }
        }
    }

    private fun encodeOverride(value: Int): Int =
        if (value == AccentThemer.UNSET_SEED) AccentThemer.UNSET_SEED else (value and 0x00FFFFFF)

    private fun styleButtonId(style: AccentPalette.AccentStyle): Int =
        when (style) {
            AccentPalette.AccentStyle.TONAL -> R.id.style_tonal_btn
            AccentPalette.AccentStyle.VIBRANT -> R.id.style_vibrant_btn
            AccentPalette.AccentStyle.EXPRESSIVE -> R.id.style_expressive_btn
        }

    companion object {
        const val TAG = "CustomColorDialog"

        private const val LAYER_CANVAS = 0
        private const val LAYER_CONTAINER = 1
        private const val LAYER_PRIMARY = 2
        private const val LAYER_SECONDARY = 3

        private const val KEY_EDITING_DARK = BuildConfig.APPLICATION_ID + ".key.EDITING_DARK"
        private const val KEY_SELECTED_LAYER = BuildConfig.APPLICATION_ID + ".key.SELECTED_LAYER"
        private const val KEY_STYLE = BuildConfig.APPLICATION_ID + ".key.STYLE"
        private const val KEY_LIGHT_PRIMARY = BuildConfig.APPLICATION_ID + ".key.LIGHT_PRIMARY"
        private const val KEY_LIGHT_CANVAS = BuildConfig.APPLICATION_ID + ".key.LIGHT_CANVAS"
        private const val KEY_LIGHT_CONTAINER = BuildConfig.APPLICATION_ID + ".key.LIGHT_CONTAINER"
        private const val KEY_LIGHT_SECONDARY = BuildConfig.APPLICATION_ID + ".key.LIGHT_SECONDARY"
        private const val KEY_DARK_PRIMARY = BuildConfig.APPLICATION_ID + ".key.DARK_PRIMARY"
        private const val KEY_DARK_CANVAS = BuildConfig.APPLICATION_ID + ".key.DARK_CANVAS"
        private const val KEY_DARK_CONTAINER = BuildConfig.APPLICATION_ID + ".key.DARK_CONTAINER"
        private const val KEY_DARK_SECONDARY = BuildConfig.APPLICATION_ID + ".key.DARK_SECONDARY"
    }
}

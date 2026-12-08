/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * SeparatorsDialog.kt is part of Auxio.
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

package org.oxycblt.auxio.music.interpret

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.R as MaterialR
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.databinding.DialogSeparatorsBinding
import org.oxycblt.auxio.music.MusicSettings
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.musikr.tag.interpret.Separators

/**
 * A [ViewBindingMaterialDialogFragment] that allows the user to configure both preset and custom
 * separator characters used to split multi-value tags.
 */
@AndroidEntryPoint
class SeparatorsDialog : ViewBindingMaterialDialogFragment<DialogSeparatorsBinding>() {
    @Inject lateinit var musicSettings: MusicSettings

    private val customSeparators = mutableListOf<Char>()

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogSeparatorsBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 420, widthFraction = 0.90f)
    }

    override fun onBindingCreated(binding: DialogSeparatorsBinding, savedInstanceState: Bundle?) {
        binding.separatorsCloseBtn.setOnClickListener { dismiss() }
        binding.separatorsCancelBtn.setOnClickListener { dismiss() }
        binding.separatorsSaveBtn.setOnClickListener {
            addFromInput()
            musicSettings.separators = getCurrentSeparators()
            dismiss()
        }
        binding.separatorAddBtn.setOnClickListener { addFromInput() }
        binding.separatorCustomInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addFromInput()
                true
            } else {
                false
            }
        }

        for (child in binding.separatorGroup.children) {
            if (child is MaterialCheckBox) {
                child.isChecked = false
            }
        }

        customSeparators.clear()
        (savedInstanceState?.getString(KEY_PENDING_SEPARATORS) ?: musicSettings.separators)
            .forEach { ch -> applySeparatorChar(binding, ch) }
        renderCustomChips(binding)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PENDING_SEPARATORS, getCurrentSeparators())
    }

    private fun addFromInput() {
        val binding = binding ?: return
        val raw = binding.separatorCustomInput.text?.toString().orEmpty()
        if (raw.isBlank()) {
            return
        }
        raw.forEach { ch -> applySeparatorChar(binding, ch) }
        binding.separatorCustomInput.text?.clear()
        renderCustomChips(binding)
    }

    private fun applySeparatorChar(binding: DialogSeparatorsBinding, ch: Char) {
        when (ch) {
            Separators.COMMA -> binding.separatorComma.isChecked = true
            Separators.SEMICOLON -> binding.separatorSemicolon.isChecked = true
            Separators.SLASH -> binding.separatorSlash.isChecked = true
            Separators.PLUS -> binding.separatorPlus.isChecked = true
            Separators.AND -> binding.separatorAnd.isChecked = true
            else -> if (!ch.isWhitespace() && ch !in customSeparators) customSeparators.add(ch)
        }
    }

    private fun renderCustomChips(binding: DialogSeparatorsBinding) {
        val group = binding.separatorCustomChips
        group.removeAllViews()
        group.isVisible = customSeparators.isNotEmpty()
        if (customSeparators.isEmpty()) {
            return
        }
        val context = requireContext()
        val density = resources.displayMetrics.density
        val pillShape =
            ShapeAppearanceModel.builder().setAllCornerSizes(999f * density).build()
        val bgColor =
            ColorStateList.valueOf(
                context.getAttrColorCompat(MaterialR.attr.colorSecondaryContainer).defaultColor
            )
        val textColor =
            context.getAttrColorCompat(MaterialR.attr.colorOnSecondaryContainer)
        for (ch in customSeparators.toList()) {
            val chip =
                Chip(context).apply {
                    id = View.generateViewId()
                    text = ch.toString()
                    isCloseIconVisible = true
                    isCheckable = false
                    shapeAppearanceModel = pillShape
                    chipBackgroundColor = bgColor
                    setTextColor(textColor)
                    closeIconTint = textColor
                    chipStrokeWidth = 0f
                    setEnsureMinTouchTargetSize(false)
                    chipMinHeight = 32f * density
                    setOnCloseIconClickListener {
                        customSeparators.remove(ch)
                        renderCustomChips(binding)
                    }
                }
            group.addView(chip)
        }
    }

    private fun getCurrentSeparators(): String {
        val result = LinkedHashSet<Char>()
        val binding = requireBinding()
        if (binding.separatorComma.isChecked) result.add(Separators.COMMA)
        if (binding.separatorSemicolon.isChecked) result.add(Separators.SEMICOLON)
        if (binding.separatorSlash.isChecked) result.add(Separators.SLASH)
        if (binding.separatorPlus.isChecked) result.add(Separators.PLUS)
        if (binding.separatorAnd.isChecked) result.add(Separators.AND)
        customSeparators.forEach { result.add(it) }
        binding.separatorCustomInput.text?.toString().orEmpty().forEach { ch ->
            if (!ch.isWhitespace()) result.add(ch)
        }
        return result.joinToString(separator = "")
    }

    private companion object {
        const val KEY_PENDING_SEPARATORS = BuildConfig.APPLICATION_ID + ".key.PENDING_SEPARATORS"
    }
}

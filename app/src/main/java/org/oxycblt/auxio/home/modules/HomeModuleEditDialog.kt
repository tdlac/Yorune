/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HomeModuleEditDialog.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home.modules

import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogHomeModuleEditBinding
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment

/** Adds or edits one module in a single Material form. */
@AndroidEntryPoint
class HomeModuleEditDialog : ViewBindingMaterialDialogFragment<DialogHomeModuleEditBinding>() {
    private val viewModel: HomeModulesViewModel by activityViewModels()
    private var pendingMax = HomeModuleConfig.DEFAULT_MAX_ITEMS
    private var pendingValue = ""
    private var pendingPresentation = ModulePresentation.CAROUSEL
    private var availableValues: List<String> = emptyList()

    private val adding
        get() = requireArguments().getInt(ARG_POSITION) == POSITION_NEW

    private val type
        get() =
            HomeModuleType.from(requireArguments().getString(ARG_TYPE_KEY)) ?: HomeModuleType.DAILY

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogHomeModuleEditBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(requireArguments().getString(ARG_TYPE) ?: getString(R.string.lbl_module_edit))
            .setPositiveButton(R.string.lbl_ok) { _, _ -> commit() }
            .setNegativeButton(R.string.lbl_cancel, null)
    }

    override fun onBindingCreated(
        binding: DialogHomeModuleEditBinding,
        savedInstanceState: Bundle?,
    ) {
        val type = type
        pendingMax = savedInstanceState?.getInt(ARG_MAX) ?: requireArguments().getInt(ARG_MAX)
        pendingValue =
            savedInstanceState?.getString(ARG_VALUE)
                ?: requireArguments().getString(ARG_VALUE).orEmpty()
        pendingPresentation =
            ModulePresentation.from(savedInstanceState?.getString(ARG_PRESENTATION))
                ?: ModulePresentation.from(requireArguments().getString(ARG_PRESENTATION))
                ?: if (adding) viewModel.defaultPresentation(type) else ModulePresentation.CAROUSEL
        binding.moduleConfigTitle.setText(
            savedInstanceState?.getString(ARG_TITLE) ?: requireArguments().getString(ARG_TITLE)
        )

        binding.moduleConfigMax.setSimpleItems(
            (HomeModuleConfig.MIN_MAX_ITEMS..HomeModuleConfig.MAX_MAX_ITEMS)
                .map { it.toString() }
                .toTypedArray()
        )
        binding.moduleConfigMax.setText(pendingMax.toString(), false)
        binding.moduleConfigMax.setOnItemClickListener { _, _, position, _ ->
            val selected = binding.moduleConfigMax.adapter.getItem(position) as? String
            selected?.toIntOrNull()?.let { pendingMax = it }
        }

        val presentations = ModulePresentation.entries
        val presentationLabels =
            presentations.map { getString(presentationLabel(it)) }.toTypedArray()
        binding.moduleConfigPresentation.setSimpleItems(presentationLabels)
        binding.moduleConfigPresentation.setText(
            presentationLabels[presentations.indexOf(pendingPresentation)],
            false,
        )
        binding.moduleConfigPresentation.setOnItemClickListener { _, _, position, _ ->
            val selected = binding.moduleConfigPresentation.adapter.getItem(position) as? String
            val index = presentationLabels.indexOf(selected)
            if (index in presentations.indices) {
                pendingPresentation = presentations[index]
            }
        }

        binding.moduleConfigValueLayout.isVisible = type.isParameterized
        if (type.isParameterized) {
            binding.moduleConfigValue.setText(pendingValue, false)
            binding.moduleConfigValue.isEnabled = false
            binding.moduleConfigValue.setOnItemClickListener { _, _, position, _ ->
                val selected = binding.moduleConfigValue.adapter.getItem(position) as? String
                if (selected != null) {
                    pendingValue = selected
                    binding.moduleConfigValueLayout.error = null
                    updateSaveButton()
                }
            }
            viewLifecycleOwner.lifecycleScope.launch {
                availableValues = viewModel.availableValues(type)
                val choices =
                    if (pendingValue.isNotBlank() && pendingValue !in availableValues) {
                        availableValues + pendingValue
                    } else {
                        availableValues
                    }
                val currentBinding = this@HomeModuleEditDialog.binding ?: return@launch
                if (choices.isEmpty()) {
                    currentBinding.moduleConfigValueLayout.isErrorEnabled = true
                    currentBinding.moduleConfigValueLayout.error =
                        getString(R.string.lbl_module_no_values)
                } else {
                    currentBinding.moduleConfigValueLayout.error = null
                    currentBinding.moduleConfigValue.setSimpleItems(choices.toTypedArray())
                    currentBinding.moduleConfigValue.setText(pendingValue, false)
                    currentBinding.moduleConfigValue.isEnabled = true
                }
                updateSaveButton()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        updateSaveButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(ARG_MAX, pendingMax)
        outState.putString(ARG_TITLE, binding?.moduleConfigTitle?.text?.toString())
        outState.putString(ARG_VALUE, pendingValue)
        outState.putString(ARG_PRESENTATION, pendingPresentation.key)
    }

    private fun updateSaveButton() {
        val canSave = !adding || !type.isParameterized || pendingValue.isNotBlank()
        (requireDialog() as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled =
            canSave
    }

    private fun commit() {
        val title = binding?.moduleConfigTitle?.text?.toString()?.trim().orEmpty().ifEmpty { null }
        val value = if (type.isParameterized) pendingValue else ""
        if (adding) {
            if (type.isParameterized && value.isBlank()) return
            viewModel.addModule(type, value, title, pendingMax, pendingPresentation)
            return
        }
        val at = requireArguments().getInt(ARG_POSITION)
        val modules = viewModel.draft.value.modules.toMutableList()
        if (at !in modules.indices) return
        modules[at] =
            modules[at].copy(
                titleOverride = title,
                maxItems = pendingMax,
                presentation = pendingPresentation,
                params = HomeModuleParams(value),
            )
        viewModel.update(HomeLayout(modules = modules))
    }

    private fun presentationLabel(presentation: ModulePresentation) =
        when (presentation) {
            ModulePresentation.CAROUSEL -> R.string.lbl_module_presentation_carousel
            ModulePresentation.GRID -> R.string.lbl_module_presentation_grid
        }

    companion object {
        private const val ARG_POSITION = "position"
        private const val ARG_TYPE = "type"
        private const val ARG_TYPE_KEY = "type_key"
        private const val ARG_TITLE = "title"
        private const val ARG_MAX = "max"
        private const val ARG_VALUE = "value"
        private const val ARG_PRESENTATION = "presentation"
        private const val POSITION_NEW = -1

        fun newInstance(
            position: Int,
            type: HomeModuleType,
            label: String,
            title: String?,
            maxItems: Int,
            value: String,
            presentation: ModulePresentation,
        ) =
            HomeModuleEditDialog().apply {
                arguments =
                    Bundle().apply {
                        putInt(ARG_POSITION, position)
                        putString(ARG_TYPE, label)
                        putString(ARG_TYPE_KEY, type.key)
                        putString(ARG_TITLE, title)
                        putInt(ARG_MAX, maxItems)
                        putString(ARG_VALUE, value)
                        putString(ARG_PRESENTATION, presentation.key)
                    }
            }

        fun newAddInstance(type: HomeModuleType, label: String) =
            HomeModuleEditDialog().apply {
                arguments =
                    Bundle().apply {
                        putInt(ARG_POSITION, POSITION_NEW)
                        putString(ARG_TYPE, label)
                        putString(ARG_TYPE_KEY, type.key)
                        putInt(ARG_MAX, HomeModuleConfig.DEFAULT_MAX_ITEMS)
                    }
            }
    }
}

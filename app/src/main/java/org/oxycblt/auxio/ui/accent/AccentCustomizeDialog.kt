/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AccentCustomizeDialog.kt is part of Auxio.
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

import android.graphics.Rect
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogAccentBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.isNight
import org.oxycblt.auxio.util.unlikelyToBeNull
import timber.log.Timber as L

/**
 * A [ViewBindingMaterialDialogFragment] that allows the user to configure the current 4-layer
 * [Accent] preset or jump into [CustomColorDialog].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AccentCustomizeDialog :
    ViewBindingMaterialDialogFragment<DialogAccentBinding>(), ClickableListListener<Accent> {
    @Inject lateinit var uiSettings: UISettings
    private var accentAdapter: AccentAdapter? = null

    override fun onCreateBinding(inflater: LayoutInflater) = DialogAccentBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        // Custom centered 28dp Editorial MD3 modal card provides its own header and footer actions.
    }

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f, maxHeightFraction = 0.84f)
    }

    override fun onBindingCreated(binding: DialogAccentBinding, savedInstanceState: Bundle?) {
        val isNight = requireContext().isNight
        val adapter =
            AccentAdapter(
                listener = this,
                isNight = isNight,
                customLayers = { AccentThemer.resolveCustomLayers(uiSettings, isNight) },
            )
        accentAdapter = adapter

        binding.accentCloseBtn.setOnClickListener { dismiss() }
        binding.accentCancelBtn.setOnClickListener { dismiss() }
        binding.accentSaveBtn.setOnClickListener {
            val selected = unlikelyToBeNull(adapter.selectedAccent)
            if (selected == uiSettings.accent) {
                dismiss()
                return@setOnClickListener
            }
            binding.accentSaveBtn.isEnabled = false
            L.d("Applying new accent: ${selected.index}")
            uiSettings.accent = selected
            val activity = requireActivity()
            val navController = findNavController()
            if (!navController.popBackStack(R.id.accent_dialog, inclusive = true)) {
                dismiss()
            }
            activity.window?.decorView?.post {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.recreate()
                }
            }
        }

        binding.accentPreview.previewLegendRow.isVisible = false
        binding.accentPreview.root.isVisible = resources.configuration.screenHeightDp >= 480

        val layoutManager = binding.accentRecycler.layoutManager as? GridLayoutManager
        layoutManager?.spanSizeLookup =
            object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isHeader(position)) layoutManager.spanCount else 1
            }

        val spacingPx = (8f * resources.displayMetrics.density).toInt()
        binding.accentRecycler.addItemDecoration(
            object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State,
                ) {
                    val pos = parent.getChildAdapterPosition(view)
                    if (pos == RecyclerView.NO_POSITION || adapter.isHeader(pos)) {
                        outRect.set(0, 0, 0, 0)
                        return
                    }
                    val lp = view.layoutParams as? GridLayoutManager.LayoutParams ?: return
                    val spanCount = (parent.layoutManager as? GridLayoutManager)?.spanCount ?: 2
                    val col = lp.spanIndex
                    outRect.left = col * spacingPx / spanCount
                    outRect.right = spacingPx - (col + 1) * spacingPx / spanCount
                    outRect.bottom = spacingPx
                }
            }
        )

        binding.accentRecycler.adapter = adapter
        val pending =
            if (savedInstanceState != null) {
                Accent.from(savedInstanceState.getInt(KEY_PENDING_ACCENT))
            } else {
                uiSettings.accent
            }
        adapter.setSelectedAccent(pending)
        updatePreview(binding, pending, isNight)
        val selectedPos = adapter.positionOf(pending)
        if (selectedPos > 6) {
            binding.accentRecycler.post {
                if (this.binding != null) {
                    binding.accentRecycler.scrollToPosition(selectedPos)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        accentAdapter?.selectedAccent?.let { outState.putInt(KEY_PENDING_ACCENT, it.index) }
    }

    override fun onDestroyBinding(binding: DialogAccentBinding) {
        binding.accentRecycler.adapter = null
        accentAdapter = null
    }

    override fun onClick(item: Accent, viewHolder: RecyclerView.ViewHolder) {
        if (item.isCustom) {
            L.d("Opening custom 4-layer color picker")
            findNavController().navigate(R.id.custom_color_dialog)
            return
        }
        accentAdapter?.setSelectedAccent(item)
        binding?.let { updatePreview(it, item, requireContext().isNight) }
    }

    private fun updatePreview(binding: DialogAccentBinding, accent: Accent, isNight: Boolean) {
        val layers =
            when {
                accent.isDynamic -> {
                    FourLayerPreviewBinder.bindDynamic(binding.accentPreview)
                    return
                }
                accent.isCustom -> AccentThemer.resolveCustomLayers(uiSettings, isNight)
                else -> {
                    val preset = accent.preset ?: return
                    if (isNight) preset.dark else preset.light
                }
            }
        FourLayerPreviewBinder.bindLayers(
            binding = binding.accentPreview,
            layers = layers,
            dark = isNight,
            black = isNight && uiSettings.useBlackTheme,
            subtitleOverride = getString(accent.name),
            showLegend = false,
        )
    }

    private companion object {
        const val KEY_PENDING_ACCENT = BuildConfig.APPLICATION_ID + ".key.PENDING_ACCENT"
    }
}

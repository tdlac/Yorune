/*
 * Copyright (c) 2021 Auxio Project
 * Modified by tdlac, 2026
 * AccentAdapter.kt is part of Auxio.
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

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.R as AppCompatR
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import kotlin.math.roundToInt
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemAccentBinding
import org.oxycblt.auxio.databinding.ItemAccentHeaderBinding
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.inflater

/**
 * A [RecyclerView.Adapter] that displays grouped 4-layer [Accent] palette cards in
 * [Accent.DISPLAY_ORDER].
 */
class AccentAdapter(
    private val listener: ClickableListListener<Accent>,
    private val isNight: Boolean,
    private val customLayers: () -> AccentPalette.AccentLayerSeeds,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    /** The currently selected [Accent]. */
    var selectedAccent: Accent? = null
        private set

    private sealed interface Entry {
        data class Header(@StringRes val titleRes: Int) : Entry

        data class Item(val accent: Accent) : Entry
    }

    private val entries: List<Entry> = buildList {
        val order = Accent.DISPLAY_ORDER
        add(Entry.Header(R.string.accent_section_curated))
        order.take(Accent.CURATED_SECTION_COUNT).forEach { add(Entry.Item(Accent.from(it))) }
        add(Entry.Header(R.string.accent_section_classic))
        order.drop(Accent.CURATED_SECTION_COUNT).forEach { add(Entry.Item(Accent.from(it))) }
    }

    fun isHeader(position: Int): Boolean = entries.getOrNull(position) is Entry.Header

    fun positionOf(accent: Accent): Int =
        entries.indexOfFirst { it is Entry.Item && it.accent == accent }

    override fun getItemCount() = entries.size

    override fun getItemViewType(position: Int): Int =
        when (entries[position]) {
            is Entry.Header -> TYPE_HEADER
            is Entry.Item -> TYPE_ACCENT
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            TYPE_HEADER -> AccentHeaderViewHolder.from(parent)
            else -> AccentViewHolder.from(parent)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) =
        throw NotImplementedError()

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        when (val entry = entries[position]) {
            is Entry.Header -> (holder as AccentHeaderViewHolder).bind(entry.titleRes)
            is Entry.Item -> {
                val accentHolder = holder as AccentViewHolder
                val isSelected = entry.accent == selectedAccent
                if (payloads.isEmpty()) {
                    accentHolder.bind(entry.accent, listener, isNight, isSelected, customLayers)
                } else {
                    accentHolder.setSelected(entry.accent, isNight, isSelected, customLayers)
                }
            }
        }
    }

    /**
     * Update the currently selected [Accent].
     *
     * @param accent The new [Accent] to select.
     */
    fun setSelectedAccent(accent: Accent) {
        if (accent == selectedAccent) {
            return
        }

        val oldPos = selectedAccent?.let { positionOf(it) } ?: -1
        selectedAccent = accent
        val newPos = positionOf(accent)
        if (oldPos >= 0) notifyItemChanged(oldPos, PAYLOAD_SELECTION_CHANGED)
        if (newPos >= 0) notifyItemChanged(newPos, PAYLOAD_SELECTION_CHANGED)
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ACCENT = 1
        val PAYLOAD_SELECTION_CHANGED = Any()
    }
}

private class AccentHeaderViewHolder private constructor(
    private val binding: ItemAccentHeaderBinding
) : RecyclerView.ViewHolder(binding.root) {
    fun bind(@StringRes titleRes: Int) {
        binding.accentSectionTitle.setText(titleRes)
    }

    companion object {
        fun from(parent: View) =
            AccentHeaderViewHolder(ItemAccentHeaderBinding.inflate(parent.context.inflater, parent as ViewGroup, false))
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays an Editorial Mini-UI [Accent] palette card.
 */
class AccentViewHolder private constructor(private val binding: ItemAccentBinding) :
    RecyclerView.ViewHolder(binding.root) {

    fun bind(
        accent: Accent,
        listener: ClickableListListener<Accent>,
        isNight: Boolean,
        isSelected: Boolean,
        customLayers: () -> AccentPalette.AccentLayerSeeds,
    ) {
        listener.bind(accent, this, binding.root)
        binding.accentLabel.text = binding.root.context.getString(accent.name)
        setSelected(accent, isNight, isSelected, customLayers)
    }

    fun setSelected(
        accent: Accent,
        isNight: Boolean,
        isSelected: Boolean,
        customLayers: () -> AccentPalette.AccentLayerSeeds,
    ) {
        val context = binding.root.context
        val density = context.resources.displayMetrics.density
        val label = context.getString(accent.name)
        when {
            accent.isDynamic -> binding.accent.bindDynamic(isSelected, label)
            accent.isCustom ->
                binding.accent.bindFourLayer(
                    customLayers(),
                    selected = isSelected,
                    isCustom = true,
                    label = label,
                )
            else -> {
                val preset = accent.preset
                if (preset != null) {
                    val layers = if (isNight) preset.dark else preset.light
                    binding.accent.bindFourLayer(
                        layers,
                        selected = isSelected,
                        isCustom = false,
                        label = label,
                    )
                }
            }
        }

        val surfaceLow = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
        val primaryContainer = context.getAttrColorCompat(MR.attr.colorPrimaryContainer).defaultColor
        val primary = context.getAttrColorCompat(AppCompatR.attr.colorPrimary).defaultColor
        val outlineVariant = context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor

        binding.accentCard.apply {
            if (isSelected) {
                setCardBackgroundColor(ColorUtils.blendARGB(surfaceLow, primaryContainer, 0.28f))
                strokeWidth = (2f * density).roundToInt().coerceAtLeast(2)
                strokeColor = primary
            } else {
                setCardBackgroundColor(surfaceLow)
                strokeWidth = (1f * density).roundToInt().coerceAtLeast(1)
                strokeColor = outlineVariant
            }
        }

        binding.accentLabel.apply {
            setTextColor(
                context.getAttrColorCompat(
                    if (isSelected) AppCompatR.attr.colorPrimary else MR.attr.colorOnSurface
                )
            )
            paint.isFakeBoldText = isSelected
        }

        val badgePad = (2.5f * density).roundToInt()
        binding.accentBadge.apply {
            when {
                isSelected -> {
                    isVisible = true
                    setPadding(badgePad, badgePad, badgePad, badgePad)
                    background =
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(primary)
                        }
                    setImageResource(R.drawable.ic_check_20)
                    imageTintList = context.getAttrColorCompat(MR.attr.colorOnPrimary)
                }
                accent.isCustom -> {
                    isVisible = true
                    setPadding(0, 0, 0, 0)
                    background = null
                    setImageResource(R.drawable.ic_edit_24)
                    imageTintList = context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant)
                }
                accent.isDynamic -> {
                    isVisible = true
                    setPadding(0, 0, 0, 0)
                    background = null
                    setImageResource(R.drawable.ic_accent_dynamic_24)
                    imageTintList = context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant)
                }
                else -> {
                    isVisible = false
                    background = null
                    setImageDrawable(null)
                }
            }
        }
    }

    companion object {
        fun from(parent: View) =
            AccentViewHolder(
                ItemAccentBinding.inflate(parent.context.inflater, parent as ViewGroup, false)
            )
    }
}

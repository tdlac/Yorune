/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricAdapter.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.lyrics.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemLyricLineBinding
import org.oxycblt.auxio.playback.lyrics.LyricLine
import org.oxycblt.auxio.util.getAttrColorCompat

class LyricAdapter(private val onLyricClicked: (LyricLine) -> Unit) :
    ListAdapter<LyricLine, LyricAdapter.LyricViewHolder>(DIFF_CALLBACK) {

    private var highlightedIndex: Int = -1

    fun setHighlightedIndex(index: Int): Boolean {
        if (highlightedIndex == index) return false
        val oldIndex = highlightedIndex
        highlightedIndex = index
        if (oldIndex in 0 until itemCount) {
            notifyItemChanged(oldIndex, PAYLOAD_HIGHLIGHT)
        }
        if (highlightedIndex in 0 until itemCount) {
            notifyItemChanged(highlightedIndex, PAYLOAD_HIGHLIGHT)
        }
        return true
    }

    fun getHighlightedIndex(): Int = highlightedIndex

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LyricViewHolder {
        val binding =
            ItemLyricLineBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return LyricViewHolder(binding, onLyricClicked)
    }

    override fun onBindViewHolder(holder: LyricViewHolder, position: Int) {
        holder.bind(getItem(position), position == highlightedIndex)
    }

    override fun onBindViewHolder(
        holder: LyricViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.contains(PAYLOAD_HIGHLIGHT)) {
            holder.updateHighlight(position == highlightedIndex)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    class LyricViewHolder(
        private val binding: ItemLyricLineBinding,
        private val onLyricClicked: (LyricLine) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        private val primaryColor =
            itemView.context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        private val onSurfaceVariantColor =
            itemView.context
                .getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
                .defaultColor

        fun bind(line: LyricLine, isHighlighted: Boolean) {
            binding.root.setOnClickListener { onLyricClicked(line) }

            binding.lyricLineText.text = line.text
            val translation = line.translation?.takeIf { it.isNotBlank() }
            if (translation != null) {
                binding.lyricLineTranslation.visibility = View.VISIBLE
                binding.lyricLineTranslation.text = translation
            } else {
                binding.lyricLineTranslation.visibility = View.GONE
            }

            updateHighlight(isHighlighted)
        }

        fun updateHighlight(isHighlighted: Boolean) {
            // 只换颜色；字号和字重都恒定，行高不会因为高亮切换而重算，纵深渐变由
            // LyricScrollController 统一负责。
            val color = if (isHighlighted) primaryColor else onSurfaceVariantColor
            binding.lyricLineText.setTextColor(color)
            binding.lyricLineTranslation.setTextColor(color)
        }
    }

    companion object {
        private const val PAYLOAD_HIGHLIGHT = "payload_highlight"

        private val DIFF_CALLBACK =
            object : DiffUtil.ItemCallback<LyricLine>() {
                override fun areItemsTheSame(oldItem: LyricLine, newItem: LyricLine): Boolean {
                    return oldItem.timeMs == newItem.timeMs && oldItem.text == newItem.text
                }

                override fun areContentsTheSame(oldItem: LyricLine, newItem: LyricLine): Boolean {
                    return oldItem == newItem
                }
            }
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PreferenceCardItemDecoration.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat

/**
 * A [RecyclerView.ItemDecoration] that presents each [PreferenceCategory] as a labelled card: the
 * category itself becomes the label floating above a tonal rectangle, and the rectangle wraps every
 * row until the next label. Dividers then separate rows *within* a card instead of between cards.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class PreferenceCardItemDecoration(context: Context) : RecyclerView.ItemDecoration() {
    private val cardInset = context.resources.getDimensionPixelSize(R.dimen.settings_card_inset)
    private val cardRadius = context.resources.getDimensionPixelSize(R.dimen.settings_card_radius)
    private val groupGap = context.resources.getDimensionPixelSize(R.dimen.settings_group_gap)
    private val headerGap = context.resources.getDimensionPixelSize(R.dimen.settings_header_gap)
    private val topGap = context.resources.getDimensionPixelSize(R.dimen.spacing_small)
    private val dividerInset =
        context.resources.getDimensionPixelSize(R.dimen.settings_row_padding_horizontal)
    private val dividerHeight = context.resources.getDimensionPixelSize(R.dimen.outline_small)

    private val cardPaint =
        Paint().apply {
            isAntiAlias = true
            color = context.getAttrColorCompat(MR.attr.colorSurfaceContainer).defaultColor
        }

    private val dividerPaint =
        Paint().apply {
            isAntiAlias = true
            color = context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor
        }

    private val rect = RectF()

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return

        when {
            adapter.isLabel(position) -> outRect.top = if (position == 0) topGap else headerGap
            adapter.isSelfCarded(position) ->
                // The row brings its own background and margins; only the separation from
                // whatever came before it is decided here.
                outRect.top = if (position == 0) topGap else headerGap
            else -> {
                outRect.left = cardInset
                outRect.right = cardInset
                outRect.top =
                    when {
                        position == 0 -> topGap
                        position == adapter.cardStart(position) -> groupGap
                        else -> 0
                    }
            }
        }
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return

        var runTop = -1
        var runBottom = 0
        var runLeft = 0
        var runRight = 0

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || !adapter.isCardRow(position)) {
                if (runTop >= 0) {
                    drawCard(c, runLeft, runTop, runRight, runBottom)
                    runTop = -1
                }
                continue
            }

            if (runTop < 0) {
                runTop = child.top
                runLeft = child.left
                runRight = child.right
            }
            runBottom = child.bottom
        }

        if (runTop >= 0) {
            drawCard(c, runLeft, runTop, runRight, runBottom)
        }
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || !adapter.isCardRow(position)) continue
            if (
                !adapter.isCardRow(position + 1) ||
                    adapter.cardStart(position + 1) != adapter.cardStart(position)
            ) {
                continue
            }

            val lineTop = child.bottom.toFloat()
            c.drawRect(
                (child.left + dividerInset).toFloat(),
                lineTop,
                child.right.toFloat(),
                lineTop + dividerHeight,
                dividerPaint,
            )
        }
    }

    private fun drawCard(c: Canvas, left: Int, top: Int, right: Int, bottom: Int) {
        rect.set(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        c.drawRoundRect(rect, cardRadius.toFloat(), cardRadius.toFloat(), cardPaint)
    }
}

/**
 * Marks a preference that draws its own card, so the surrounding rows are split into separate cards
 * instead of being merged with it.
 */
interface SelfCardedPreference

@SuppressLint("RestrictedApi")
private fun PreferenceGroupAdapter.itemAt(position: Int) =
    takeIf { position in 0 until itemCount }?.getItem(position)

private fun PreferenceGroupAdapter.isLabel(position: Int) = itemAt(position) is PreferenceCategory

private fun PreferenceGroupAdapter.isSelfCarded(position: Int) =
    itemAt(position) is SelfCardedPreference

/** Whether [position] holds a row that belongs inside a card. */
private fun PreferenceGroupAdapter.isCardRow(position: Int) =
    itemAt(position) != null && !isLabel(position) && !isSelfCarded(position)

/** The first row of the card that [position] belongs to. */
private fun PreferenceGroupAdapter.cardStart(position: Int): Int {
    var start = position
    while (start > 0 && isCardRow(start - 1)) {
        start -= 1
    }
    return start
}

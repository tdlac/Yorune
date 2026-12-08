/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StarRatingBar.kt is part of Auxio.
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
 
package org.oxycblt.auxio.review

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.AttrRes
import com.google.android.material.R as MR
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getDrawableCompat

/**
 * A five star rating display with half star precision. Tapping the left half of a star selects that
 * star at half value, the right half selects it whole, and tapping the current value again clears
 * the rating. Set [editable] to false for a read-only indicator.
 */
class StarRatingBar
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, @AttrRes defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {
    private val starSize: Int
    private val starGap: Int

    init {
        val defaultSize = context.getDimenPixels(R.dimen.size_review_star)
        val defaultGap = context.getDimenPixels(R.dimen.review_star_gap)
        val ta = context.obtainStyledAttributes(attrs, R.styleable.StarRatingBar, defStyleAttr, 0)
        try {
            starSize = ta.getDimensionPixelSize(R.styleable.StarRatingBar_starSize, defaultSize)
            starGap = ta.getDimensionPixelSize(R.styleable.StarRatingBar_starGap, defaultGap)
        } finally {
            ta.recycle()
        }
    }

    private val filled: Drawable =
        context.getDrawableCompat(R.drawable.ic_star_24).apply {
            setTintList(context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary))
        }
    private val empty: Drawable =
        context.getDrawableCompat(R.drawable.ic_star_border_24).apply {
            setTintList(context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant))
        }

    /** The current rating in the range 0.0..5.0, in half star steps. Zero means unrated. */
    var rating: Float = 0f
        set(value) {
            field = value.coerceIn(0f, MAX_RATING)
            contentDescription =
                if (field > 0f) {
                    ratingBadgeText(field)
                } else {
                    context.getString(R.string.lbl_review_score_none)
                }
            invalidate()
        }

    /**
     * Whether a tap changes [rating]. A non-editable bar must stay unclickable so taps fall through
     * to whatever hosts it, such as the review card that opens the editor.
     */
    var editable: Boolean = false
        set(value) {
            field = value
            isClickable = value
        }

    /** Called after a tap updates [rating]. */
    var onRatingSet: ((Float) -> Unit)? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = paddingLeft + paddingRight + STAR_COUNT * starSize + (STAR_COUNT - 1) * starGap
        val height = paddingTop + paddingBottom + starSize
        setMeasuredDimension(
            View.resolveSizeAndState(width, widthMeasureSpec, 0),
            View.resolveSizeAndState(height, heightMeasureSpec, 0),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val top = paddingTop + ((height - paddingTop - paddingBottom - starSize).coerceAtLeast(0) / 2f)
        for (index in 0 until STAR_COUNT) {
            val left = paddingLeft + index * (starSize + starGap)
            empty.setBounds(left, top.toInt(), left + starSize, top.toInt() + starSize)
            empty.draw(canvas)
            val fraction = (rating - index).coerceIn(0f, 1f)
            if (fraction > 0f) {
                val save = canvas.save()
                canvas.clipRect(
                    left.toFloat(),
                    top,
                    left + starSize * fraction,
                    top + starSize.toFloat(),
                )
                filled.setBounds(left, top.toInt(), left + starSize, top.toInt() + starSize)
                filled.draw(canvas)
                canvas.restoreToCount(save)
            }
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        onRatingSet?.invoke(rating)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editable || !isEnabled) {
            return super.onTouchEvent(event)
        }
        if (event.action == MotionEvent.ACTION_UP) {
            val slot = (starSize + starGap).toFloat()
            val x = event.x - paddingLeft
            val index =
                if (x < 0f) 0
                else if (x >= slot * STAR_COUNT) STAR_COUNT - 1 else (x / slot).toInt()
            val withinStar = x - index * slot
            val value = index + if (withinStar < starSize / 2f) 0.5f else 1f
            rating = if (value == rating) 0f else value
            performClick()
        }
        return true
    }

    private companion object {
        const val STAR_COUNT = 5
        const val MAX_RATING = 5f
    }
}

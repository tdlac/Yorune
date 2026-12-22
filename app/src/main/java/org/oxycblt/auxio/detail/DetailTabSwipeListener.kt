/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailTabSwipeListener.kt is part of Auxio.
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
 
package org.oxycblt.auxio.detail

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import androidx.recyclerview.widget.RecyclerView

/**
 * 详情页标签之间的左右滑动换页，挂在列表上。判定本体在 [HorizontalFlingTracker]， 资料页那种不是列表的宿主共用同一份；这里只多做一件事：把落在页内横向作品架上的
 * 那一划让给架子自己。
 */
class DetailTabSwipeListener(
    context: Context,
    isSwipeEnabled: () -> Boolean,
    onSwap: (Int) -> Unit,
) : RecyclerView.OnItemTouchListener {
    private val tracker = HorizontalFlingTracker(context, isSwipeEnabled, onSwap)

    override fun onInterceptTouchEvent(recyclerView: RecyclerView, event: MotionEvent) =
        tracker.onEvent(recyclerView, event) { x, y -> overShelf(recyclerView, x, y) }

    override fun onTouchEvent(recyclerView: RecyclerView, event: MotionEvent) {
        tracker.onEvent(recyclerView, event)
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowInterception: Boolean) {
        if (disallowInterception) {
            tracker.stop()
        }
    }

    private fun overShelf(recyclerView: RecyclerView, x: Float, y: Float): Boolean {
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            if (
                x >= child.left &&
                    x < child.right &&
                    y >= child.top &&
                    y < child.bottom &&
                    overShelfWithin(
                        child,
                        x - child.left + child.scrollX,
                        y - child.top + child.scrollY,
                    )
            ) {
                return true
            }
        }
        return false
    }

    private fun overShelfWithin(view: View, x: Float, y: Float): Boolean {
        if (view.visibility != View.VISIBLE) {
            return false
        }
        if (view is HorizontalScrollView) {
            return true
        }
        if (view is RecyclerView && view.layoutManager?.canScrollHorizontally() == true) {
            return true
        }
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                val localX = x - child.left + view.scrollX
                val localY = y - child.top + view.scrollY
                if (
                    localX >= 0 &&
                        localY >= 0 &&
                        localX < child.width &&
                        localY < child.height &&
                        overShelfWithin(child, localX, localY)
                ) {
                    return true
                }
            }
        }
        return false
    }
}

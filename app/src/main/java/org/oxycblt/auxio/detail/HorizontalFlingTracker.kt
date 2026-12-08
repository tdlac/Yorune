/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * HorizontalFlingTracker.kt is part of Auxio.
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
import android.view.ViewConfiguration
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.isRtl

/**
 * 换页手势的判定本体，谁收到触摸事件谁就把它转进来：[DetailTabSwipeListener] 用在列表上， [DetailProfileScrollView]
 * 用在资料页上。只接管意图明确的横划——竖划、点击、屏幕边缘 （系统返回手势落点）与 [overShelf] 认出的横向架子都原样放行。
 *
 * @param isEnabled 此刻是否接受换页，多选进行中和页面还没装好时都应当关掉
 * @param onSwap 换页方向，+1 往阅读顺序的下一页，-1 往上一页
 */
class HorizontalFlingTracker(
    context: Context,
    private val isEnabled: () -> Boolean,
    private val onSwap: (Int) -> Unit,
) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val edgeSlop = context.getDimenPixels(R.dimen.spacing_large).toFloat()
    private val minSwipeDistance = context.getDimenPixels(R.dimen.size_touchable_medium).toFloat()

    private var tracking = false
    private var claimed = false
    private var swapped = false
    private var downX = 0f
    private var downY = 0f
    private var dx = 0f
    private var dy = 0f

    /**
     * 把一次触摸交给判定。
     *
     * @param overShelf 落点是否属于页内的横向架子，只有列表宿主需要给。
     * @return 这一划是否已被换页接管。
     */
    fun onEvent(
        view: View,
        event: MotionEvent,
        overShelf: (Float, Float) -> Boolean = NO_SHELF,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()
                tracking =
                    isEnabled() &&
                        event.x > edgeSlop &&
                        event.x < view.width - edgeSlop &&
                        !overShelf(event.x, event.y)
                if (tracking) {
                    downX = event.x
                    downY = event.y
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking || swapped) return claimed
                dx = event.x - downX
                dy = event.y - downY
                if (!claimed) {
                    if (abs(dx) <= touchSlop || abs(dx) <= abs(dy) * HORIZONTAL_DOMINANCE) {
                        return claimed
                    }
                    claimed = true
                    stopScroll(view)
                }
                if (abs(dx) >= swipeDistance(view)) {
                    swap(view)
                }
            }

            MotionEvent.ACTION_UP -> {
                if (tracking && claimed && !swapped) {
                    dx = event.x - downX
                    dy = event.y - downY
                    // 半途松手的短划也认，但收尾必须仍是横划，否则竖滚途中拐弯也会跳页
                    if (
                        abs(dx) >= swipeDistance(view) / 2f &&
                            abs(dx) > abs(dy) * HORIZONTAL_DOMINANCE
                    ) {
                        swap(view)
                    }
                }
                stop()
            }

            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_CANCEL -> stop()
        }
        return claimed
    }

    /** 多指落下或子视图要求独占手势时放弃这一划。 */
    fun stop() {
        tracking = false
        claimed = false
        swapped = false
    }

    /** 列表能立刻停住惯性；资料页的滚动容器在 min 24 上没有同一个方法，靠换页后藏掉视图收尾。 */
    private fun stopScroll(view: View) {
        when (view) {
            is RecyclerView -> view.stopScroll()
            is NestedScrollView -> view.stopNestedScroll()
        }
    }

    private fun swap(view: View) {
        swapped = true
        // 页签条在 RTL 下左右镜像，向阅读顺序的页尾方向划才是下一个标签
        onSwap(if ((dx < 0) != view.isRtl) 1 else -1)
    }

    private fun swipeDistance(view: View) =
        (view.width * SWIPE_WIDTH_RATIO).coerceAtLeast(minSwipeDistance)

    companion object {
        private val NO_SHELF: (Float, Float) -> Boolean = { _, _ -> false }
        private const val HORIZONTAL_DOMINANCE = 1.5f
        private const val SWIPE_WIDTH_RATIO = 0.26f
    }
}

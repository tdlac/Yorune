/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DetailProfileScrollView.kt is part of Auxio.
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
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.WindowInsets
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import org.oxycblt.auxio.util.systemBarInsetsCompat

/**
 * 资料页的滚动容器。换页判定原本只挂在列表上，而资料标签会把列表隐藏，那一划就没有视图去收， 于是从资料页既滑不出去也滑不回来；这里挂上 [HorizontalFlingTracker]
 * 的同一份判定。
 */
class DetailProfileScrollView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    NestedScrollView(context, attrs, defStyleAttr) {
    private val initialPaddingBottom = paddingBottom
    private var tracker: HorizontalFlingTracker? = null

    init {
        // 页面容器整块铺在播放条底下，只有读回这个被 BottomSheetContentBehavior 换成播放条
        // 高度的底部 inset，最后一块内容才不会被压住；列表侧的 AuxioRecyclerView 就是这么做的。
        clipToPadding = false
    }

    /** 由 [DetailTabBar] 装卸；没接上标签条时就是一个普通滚动视图。 */
    fun attachSwipe(isEnabled: () -> Boolean, onSwap: (Int) -> Unit) {
        tracker = HorizontalFlingTracker(context, isEnabled, onSwap)
    }

    fun detachSwipe() {
        tracker = null
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        updatePadding(bottom = initialPaddingBottom + insets.systemBarInsetsCompat.bottom)
        return insets
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        val tracker = tracker ?: return super.onInterceptTouchEvent(event)
        return tracker.onEvent(this, event) || super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tracker = tracker ?: return super.onTouchEvent(event)
        // 横划一旦被认领就不再交给父类，否则同一次手势会一边换页一边竖滚
        return tracker.onEvent(this, event) || super.onTouchEvent(event)
    }
}

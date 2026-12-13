/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricScrollController.kt is part of Auxio.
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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * 歌词列表的跟读滚动与纵深淡化，播放面板与全屏歌词共用。
 *
 * 之前两处都用 LinearSmoothScroller，并且在高亮时改字号：字号变会重算行高，scroller 用旧几何
 * 算出的位移当场失效，观感就是「跳一下再纠正」。这里行高恒定，位移由带缓动的 ValueAnimator 自己驱动，透明度按每个可见行到锚点的距离连续计算——当前行不再靠大小、而靠亮度和位置站立。
 */
class LyricScrollController(
    private val recyclerView: RecyclerView,
    private val layoutManager: LinearLayoutManager,
    /** 锚点在视口高度上的比例，0.5 为居中；阅读场景可抬到 0.42 给下一句留出空间。 */
    anchorFraction: Float = 0.5f,
    /** 非当前行贴近锚点时的透明度。可按样式在运行时调整。 */
    otherLineAlpha: Float = 0.55f,
    /** 视口上下边缘的透明度下限。可按样式在运行时调整。 */
    edgeAlpha: Float = 0.18f,
    /** 当前句恒为不透明、不吃纵深衰减，让它在整页里绝对跳出（全屏歌词页用）。 */
    private val highlightAlwaysOpaque: Boolean = false,
) {

    /**
     * 锚点在视口高度上的比例，可在运行时更新（例如切到「上下」样式后按歌词区自身高度重算）。
     * setter 立即重算逐行纵深，保证高亮行与锚线不错位；同一帧内重复赋值直接跳过。
     * 初值来自构造参数；setter 不在属性初始化时触发，故 init 阶段不会提前访问 recyclerView。
     */
    var anchorFraction: Float = anchorFraction.coerceIn(0f, 1f)
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            invalidateDepth()
        }

    /**
     * 非当前行贴近锚点时的透明度，可在运行时按样式调整（上下样式在浅色氛围底上需要更实的字）。
     * setter 立即重算逐行纵深；同一帧内重复赋值直接跳过。初值来自构造参数。
     */
    var otherLineAlpha: Float = otherLineAlpha.coerceIn(0f, 1f)
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            invalidateDepth()
        }

    /**
     * 视口上下边缘的透明度下限，可在运行时按样式调整。初值来自构造参数。
     */
    var edgeAlpha: Float = edgeAlpha.coerceIn(0f, 1f)
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field == next) return
            field = next
            invalidateDepth()
        }

    private var highlightedIndex = -1
    private var glideAnimator: ValueAnimator? = null
    private var travelAnimator: ValueAnimator? = null

    private val emphasizedEaseOut = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val scrollListener =
        object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                invalidateDepth()
            }
        }

    private val childAttachListener =
        object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                invalidateDepth()
            }

            override fun onChildViewDetachedFromWindow(view: View) {}
        }

    init {
        recyclerView.addOnScrollListener(scrollListener)
        recyclerView.addOnChildAttachStateChangeListener(childAttachListener)
    }

    /** 释放滚动监听；调用方在销毁视图时负责一次。 */
    fun release() {
        stop()
        recyclerView.removeOnScrollListener(scrollListener)
        recyclerView.removeOnChildAttachStateChangeListener(childAttachListener)
    }

    fun setHighlightedIndex(index: Int) {
        highlightedIndex = index
        invalidateDepth()
    }

    /**
     * 锚点所在的 Y（含 padding，clipToPadding=false 时内容仍会经过这里）。 取视口比例而不是「去掉 padding
     * 的内容框」比例：调用方为了把首行/末行抬到锚点会撑开 上下 padding，两侧撑得不对称时（42% 阅读锚线），内容框里的比例就不再等于视口里的比例。
     */
    private fun anchorY(): Float = recyclerView.height * anchorFraction

    /**
     * 纵深衰减的跨度。上下内边距撑到近半屏高是为了让首行/末行也能落到锚点（clipToPadding=false）， 所以不能用「去掉 padding
     * 的内容框」来算衰减，否则所有行都被判定成已经贴边；用锚点到 视口较远那一侧的距离。
     */
    private fun viewportHalf(): Float {
        val anchor = anchorY()
        return maxOf(anchor, (recyclerView.height - anchor).toFloat()).coerceAtLeast(1f)
    }

    /** 逐行算纵深：先按「是不是当前行」定上限，再按到锚点的距离衰减。 用 smoothstep 而不是线性，行在接近边缘时先慢后快地退场，不会在最后一刻突然消失。 */
    fun invalidateDepth() {
        if (recyclerView.height == 0) {
            return
        }
        val anchor = anchorY()
        val half = viewportHalf()
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            val position = recyclerView.getChildViewHolder(child).bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) {
                continue
            }
            val center = child.top + child.height / 2f
            val distance = (abs(center - anchor) / half).coerceIn(0f, 1f)
            val isHighlighted = position == highlightedIndex
            val falloff = distance * distance * (3f - 2f * distance)
            val depth = 1f + (edgeAlpha - 1f) * falloff
            val ceiling = if (isHighlighted) 1f else otherLineAlpha
            // 当前句恒亮：不吃纵深衰减，无论滚到哪都是实心焦点；其余行照常渐淡。
            child.alpha =
                if (isHighlighted && highlightAlwaysOpaque) 1f
                else (depth * ceiling).coerceIn(0f, 1f)
        }
    }

    /** 把 [position] 行的中心移到锚点。目标行还没布局时（拖进度条跨了很多行）先瞬时下滚再校正， 避免一次几万像素的滑动动画；那种情况下动画本身就会被读成卡顿。 */
    fun moveTo(position: Int) {
        if (position < 0) {
            return
        }
        stop()
        val child = layoutManager.findViewByPosition(position)
        if (child != null) {
            glideToCenter(child)
            return
        }
        layoutManager.scrollToPosition(position)
        recyclerView.post {
            val laidOut = layoutManager.findViewByPosition(position) ?: return@post
            snapToCenter(laidOut)
        }
    }

    /**
     * 这行是否远到必须走 [travelTo] 而不是「点亮+滑过去」。
     *
     * 不能只看「是否布局」：RecyclerView 会缓存视口外一两屏的行，用户把歌词滚到下面后， 正在播放的行虽然已远离锚线、却仍在缓存里（findViewByPosition !=
     * null）， 于是被当作近距离——先点亮 plate、再从远处滑过来，正是「框先出现在别处再瞬移」的来源。 因此只要中心离锚线超过 [TRAVEL_DISTANCE_ROWS]
     * 行，即便还在缓存里也算远距离。
     */
    fun needsTravel(position: Int): Boolean {
        if (position < 0) {
            return false
        }
        val child = layoutManager.findViewByPosition(position) ?: return true
        val rowHeight = child.height.coerceAtLeast(1)
        return abs(offsetToCenter(child)) > rowHeight * TRAVEL_DISTANCE_ROWS
    }

    /** 跟读换句的统一入口。近距离保持「先点亮再滑」：plate 与位移同向，读起来是同一件事； 远距离走 [travelTo]，把点亮推迟到视口落地之后。 */
    fun followTo(position: Int, paint: () -> Unit) {
        if (position < 0) {
            return
        }
        if (needsTravel(position)) {
            travelTo(position, paint)
        } else {
            paint()
            moveTo(position)
        }
    }

    /**
     * 远距离跟读：整页淡出 → 瞬时定位 → 校正到锚点 → [onLanded] → 淡回。
     *
     * 点亮必须放在 [onLanded] 里而不是调用方：plate 与新句字色若先画在原位置，用户看到的 就是「框亮在别处 → 整页瞬移过来」，断点会被读成卡顿。淡出正是用来盖住那次瞬移的。
     */
    fun travelTo(position: Int, onLanded: (() -> Unit)? = null) {
        if (position < 0) {
            return
        }
        stop()
        var jumped = false
        var landed = false
        var cancelled = false
        val animator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = TRAVEL_DURATION_MS
                interpolator = LinearInterpolator()
                addUpdateListener { animation ->
                    val fraction = animation.animatedFraction
                    if (!jumped && fraction >= TRAVEL_DIP_FRACTION) {
                        jumped = true
                        layoutManager.scrollToPosition(position)
                    }
                    if (jumped && !landed) {
                        // 布局在下一帧才来；此时仍在暗场里，校正位移用户看不见。
                        val child = layoutManager.findViewByPosition(position)
                        if (child != null) {
                            landed = true
                            snapToCenter(child)
                            onLanded?.invoke()
                        }
                    }
                    recyclerView.alpha = travelAlpha(fraction)
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            travelAnimator = null
                            recyclerView.alpha = 1f
                            // 被拖动打断、或布局一直没来，也要补上点亮：否则高亮索引停在旧行，
                            // 暂停播放时就再也没有纠正的机会。
                            if (!landed && !cancelled) {
                                onLanded?.invoke()
                            }
                        }
                    }
                )
            }
        travelAnimator = animator
        animator.start()
    }

    /** 停在当前行（例如刚进入界面、或点了歌词行之后），不动画。 */
    fun snapTo(position: Int) {
        if (position < 0) {
            return
        }
        stop()
        val child = layoutManager.findViewByPosition(position)
        if (child != null) {
            snapToCenter(child)
            return
        }
        layoutManager.scrollToPosition(position)
        recyclerView.post {
            val laidOut = layoutManager.findViewByPosition(position) ?: return@post
            snapToCenter(laidOut)
        }
    }

    fun stop() {
        glideAnimator?.cancel()
        glideAnimator = null
        travelAnimator?.cancel()
        travelAnimator = null
        // 淡场中途被拖动打断时列表不能留在全黑
        if (recyclerView.alpha != 1f) {
            recyclerView.alpha = 1f
        }
    }

    /** 当前行中心是否已经离开锚点附近（用于决定「回到当前歌词」要不要出现）。 */
    fun isHighlightedOffAnchor(tolerance: Float = 0.35f): Boolean {
        if (highlightedIndex < 0) {
            return false
        }
        val child = layoutManager.findViewByPosition(highlightedIndex) ?: return true
        val center = child.top + child.height / 2f
        return abs(center - anchorY()) > viewportHalf() * tolerance
    }

    private fun offsetToCenter(child: View): Float {
        return child.top + child.height / 2f - anchorY()
    }

    private fun snapToCenter(child: View) {
        val offset = offsetToCenter(child)
        if (abs(offset) >= 1f) {
            recyclerView.scrollBy(0, offset.toInt())
        }
        invalidateDepth()
    }

    private fun glideToCenter(child: View) {
        val offset = offsetToCenter(child)
        if (abs(offset) < 1f) {
            invalidateDepth()
            return
        }
        // 位移越大走得越久，但封顶：短距一行约 300ms，跨十几行也不会拖成数秒。
        val duration = (240 + abs(offset) * 0.55f).toInt().coerceIn(240, 520)
        val animator =
            ValueAnimator.ofFloat(0f, offset).apply {
                interpolator = emphasizedEaseOut
                this.duration = duration.toLong()
                var applied = 0f
                addUpdateListener { animation ->
                    val value = animation.animatedValue as Float
                    val delta = value - applied
                    val consumed = delta.toInt()
                    if (consumed != 0) {
                        recyclerView.scrollBy(0, consumed)
                        applied += consumed
                    }
                    invalidateDepth()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        private var cancelled = false

                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            glideAnimator = null
                            if (cancelled) {
                                return
                            }
                            // 逐帧取整会留下 1-2px 残差，收尾时按实际位置再校一次。
                            val target = layoutManager.findViewByPosition(positionOf(child))
                            if (target != null) {
                                val residual = offsetToCenter(target)
                                if (abs(residual) >= 1f) {
                                    recyclerView.scrollBy(0, residual.toInt())
                                }
                            }
                            invalidateDepth()
                        }
                    }
                )
            }
        glideAnimator = animator
        animator.start()
    }

    private fun positionOf(child: View): Int {
        return recyclerView.getChildViewHolder(child).bindingAdapterPosition
    }

    /** 淡出用加速、淡回用减速，最暗帧刚好盖住瞬时定位。 最暗只压到 [TRAVEL_MIN_ALPHA] 而不是全黑：透出一点内容，瞬移依旧看不见， 但少了「整页闪黑一下」的突兀感。 */
    private fun travelAlpha(fraction: Float): Float {
        val floor = TRAVEL_MIN_ALPHA
        if (fraction < TRAVEL_DIP_FRACTION) {
            return floor + (1f - floor) * (1f - fraction / TRAVEL_DIP_FRACTION)
        }
        val rising =
            ((fraction - TRAVEL_DIP_FRACTION) / (1f - TRAVEL_DIP_FRACTION)).coerceIn(0f, 1f)
        return floor + (1f - floor) * (1f - (1f - rising) * (1f - rising))
    }

    private companion object {
        /** 远距离跟读整段时长与淡出占比（约 100ms 压暗、200ms 淡回）。 */
        const val TRAVEL_DURATION_MS = 300L
        const val TRAVEL_DIP_FRACTION = 0.34f
        /** 暗场最低不透明度：盖得住瞬移，又不闪黑。 */
        const val TRAVEL_MIN_ALPHA = 0.12f
        /** 目标行离锚线超过几行就算「远」，需走淡出路径而非点亮+滑。 */
        const val TRAVEL_DISTANCE_ROWS = 1.5f
    }
}

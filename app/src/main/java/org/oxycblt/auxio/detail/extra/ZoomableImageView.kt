/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ZoomableImageView.kt is part of Auxio.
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

package org.oxycblt.auxio.detail.extra

import android.animation.TypeEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import kotlin.math.min

/**
 * 大图查看页的手势图片：双指缩放、放大后平移、双击定倍、松手回弹与边界收拢。
 *
 * 旧版本只让拖拽无条件生效，缩放既和拖拽抢同一帧事件，又没有任何边界约束，实际体感就是「只能移动图片」。现在把三条链路拆开：缩放期间由
 * ScaleGestureDetector 独占事件；只有真正放大后才允许平移；未放大时把事件交回 ViewPager2 翻页。
 */
class ZoomableImageView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    AppCompatImageView(context, attrs, defStyleAttr) {

    private val matrix = Matrix()
    private val fitMatrix = Matrix()
    private val values = FloatArray(9)
    private val otherValues = FloatArray(9)

    private var scaleFactor = MIN_SCALE
    private var animator: ValueAnimator? = null

    private var activePointerId = INVALID_POINTER
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    /** 是否已放大；父级据此决定是否让出事件，未放大时横向拖动仍用于翻页 */
    val isZoomed: Boolean
        get() = scaleFactor > MIN_SCALE + ZOOM_EPSILON

    var onSingleTapListener: (() -> Unit)? = null

    private val scaleDetector: ScaleGestureDetector
    private val gestureDetector: GestureDetector

    init {
        scaleType = ScaleType.MATRIX

        scaleDetector =
            ScaleGestureDetector(
                context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = true

                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        cancelAnimation()
                        val target =
                            (scaleFactor * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                        // 顶到上下限时 applied 退化为 1，缩放就地停住，不会再出现越界后突然跳位
                        val applied = target / scaleFactor
                        scaleFactor = target
                        matrix.postScale(applied, applied, detector.focusX, detector.focusY)
                        clampIntoView(matrix)
                        imageMatrix = matrix
                        return true
                    }
                },
            )

        gestureDetector =
            GestureDetector(
                context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        onSingleTapListener?.invoke()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        cancelAnimation()
                        if (isZoomed) {
                            animateTo(fitMatrix, MIN_SCALE)
                        } else {
                            val target = Matrix(imageMatrix)
                            target.postScale(
                                DOUBLE_TAP_SCALE / scaleFactor,
                                DOUBLE_TAP_SCALE / scaleFactor,
                                e.x,
                                e.y,
                            )
                            clampIntoView(target)
                            animateTo(target, DOUBLE_TAP_SCALE)
                        }
                        return true
                    }
                },
            )
    }

    fun resetZoom() {
        cancelAnimation()
        scaleFactor = MIN_SCALE
        fitImageToView()
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fitImageToView()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!isZoomed) {
            fitImageToView()
        } else {
            clampIntoView(matrix)
            imageMatrix = matrix
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isZoomed) fitImageToView()
    }

    override fun onDetachedFromWindow() {
        cancelAnimation()
        super.onDetachedFromWindow()
    }

    /** 以「整图居中可见」为 1 倍基准重算矩阵，并把该基准存下来供回弹与边界计算复用 */
    private fun fitImageToView() {
        val d = drawable ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return

        val drawableWidth = d.intrinsicWidth.toFloat()
        val drawableHeight = d.intrinsicHeight.toFloat()
        if (drawableWidth <= 0f || drawableHeight <= 0f) return

        val scale = min(viewWidth / drawableWidth, viewHeight / drawableHeight)
        matrix.reset()
        matrix.postScale(scale, scale)
        matrix.postTranslate(
            (viewWidth - drawableWidth * scale) / 2f,
            (viewHeight - drawableHeight * scale) / 2f,
        )
        fitMatrix.set(matrix)
        imageMatrix = matrix
    }

    /**
     * 把矩阵收进有效范围：放大后图片比视口大则限制平移越界，某一维比视口窄则该维回到居中（长图缩放后不会出现大片可拖的空白）。
     */
    private fun clampIntoView(target: Matrix) {
        val d = drawable ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return

        target.getValues(values)
        val scale = max(values[Matrix.MSCALE_X], values[Matrix.MSCALE_Y])
        if (scale <= 0f) return
        val contentWidth = d.intrinsicWidth * scale
        val contentHeight = d.intrinsicHeight * scale

        val translateX =
            if (contentWidth <= viewWidth) (viewWidth - contentWidth) / 2f
            else values[Matrix.MTRANS_X].coerceIn(viewWidth - contentWidth, 0f)
        val translateY =
            if (contentHeight <= viewHeight) (viewHeight - contentHeight) / 2f
            else values[Matrix.MTRANS_Y].coerceIn(viewHeight - contentHeight, 0f)

        target.postTranslate(
            translateX - values[Matrix.MTRANS_X],
            translateY - values[Matrix.MTRANS_Y],
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        // 缩放进行期间整段序列交给 ScaleGestureDetector：同帧再平移会让焦点抖动、图片突然跳位
        if (scaleDetector.isInProgress) {
            activePointerId = INVALID_POINTER
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimation()
                lastTouchX = event.x
                lastTouchY = event.y
                activePointerId = event.getPointerId(0)
                parent?.requestDisallowInterceptTouchEvent(isZoomed)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 第二指落下即锁定父级，否则 ViewPager2 内部的 RecyclerView 会在横向位移时抢走事件，
                // ScaleGestureDetector 收不到后续序列，双指缩放直接失效
                if (event.pointerCount > 1) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    activePointerId = INVALID_POINTER
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isZoomed) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                if (activePointerId == INVALID_POINTER) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                val x = event.getX(index)
                val y = event.getY(index)
                cancelAnimation()
                matrix.postTranslate(x - lastTouchX, y - lastTouchY)
                clampIntoView(matrix)
                imageMatrix = matrix
                lastTouchX = x
                lastTouchY = y
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val released = event.getPointerId(event.actionIndex)
                if (released != activePointerId) return true
                val remaining = event.pointerCount - 1
                if (remaining == 1) {
                    // 还剩一根手指：把平移锚点换成它当前位置，避免抬起瞬间图片跳一下
                    val keep = if (event.actionIndex == 0) 1 else 0
                    activePointerId = event.getPointerId(keep)
                    lastTouchX = event.getX(keep)
                    lastTouchY = event.getY(keep)
                } else {
                    activePointerId = INVALID_POINTER
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                activePointerId = INVALID_POINTER
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) settleAfterGesture()
            }
        }
        return true
    }

    /** 松手收口：缩回接近 1 倍就整图回弹居中，否则把越界的位移拉回最近的有效边界 */
    private fun settleAfterGesture() {
        if (scaleFactor <= MIN_SCALE + ZOOM_EPSILON) {
            scaleFactor = MIN_SCALE
            if (!sameAs(fitMatrix)) animateTo(fitMatrix, MIN_SCALE)
            return
        }
        val target = Matrix(imageMatrix)
        clampIntoView(target)
        if (!sameAs(target)) animateTo(target, scaleFactor)
    }

    private fun sameAs(other: Matrix): Boolean {
        imageMatrix.getValues(values)
        other.getValues(otherValues)
        return values.contentEquals(otherValues)
    }

    private fun animateTo(target: Matrix, targetScale: Float) {
        cancelAnimation()
        scaleFactor = targetScale
        animator =
            ValueAnimator.ofObject(MatrixEvaluator(), Matrix(imageMatrix), Matrix(target)).apply {
                duration = ANIMATION_DURATION
                interpolator = DecelerateInterpolator()
                addUpdateListener { imageMatrix = it.animatedValue as Matrix }
                start()
            }
    }

    private fun cancelAnimation() {
        animator?.cancel()
        animator = null
        // 打断动画常发生在布局测量阶段，重新排一次，避免初始居中帧覆盖当前矩阵
        requestLayout()
    }

    /** 这里只有缩放与平移，没有旋转与错切，逐分量线性插值即可 */
    private class MatrixEvaluator : TypeEvaluator<Matrix> {
        private val startValues = FloatArray(9)
        private val endValues = FloatArray(9)
        private val resultValues = FloatArray(9)

        override fun evaluate(fraction: Float, startValue: Matrix, endValue: Matrix): Matrix {
            startValue.getValues(startValues)
            endValue.getValues(endValues)
            for (i in startValues.indices) {
                resultValues[i] = startValues[i] + (endValues[i] - startValues[i]) * fraction
            }
            return Matrix().apply { setValues(resultValues) }
        }
    }

    private companion object {
        const val INVALID_POINTER = -1
        const val MIN_SCALE = 1.0f
        const val MAX_SCALE = 5.0f
        const val DOUBLE_TAP_SCALE = 2.5f
        const val ZOOM_EPSILON = 0.02f
        const val ANIMATION_DURATION = 200L
    }
}

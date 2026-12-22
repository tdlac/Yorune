/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatusBarMarqueeTextView.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.roundToLong

/**
 * 单次状态栏歌词横向滚动计划（纯计算结果，供 [StatusBarMarqueeTextView] 消费与 JVM 单元测试校验）。
 */
internal data class StatusBarScrollPlan(
    val shouldScroll: Boolean,
    val overflowPx: Float,
    val headHoldMs: Long,
    val scrollDurationMs: Long,
    val tailHoldMs: Long,
    val speedPxPerSec: Float,
)

/**
 * 结合「按当前句歌词时长自适应」与「手动速度倍率」规划状态栏单行歌词的横向滚动参数。
 *
 * - 短文本（[textWidthPx] <= [availableWidthPx]）直接静止对齐，不启动动画；
 * - 开启 [adaptiveSpeed] 且提供有效 [lineDurationMs] 时，在扣除舒适起止停留后计算恰好能在切下一句前
 *   滚完的理想速度，再乘以用户倍率 `scrollSpeedPercent / 100f`，并钳位在舒适阅读区间内；
 * - 关闭 [adaptiveSpeed] 或无有效句长（如尾句/静态预览）时，使用 `BASE_MANUAL_DP_PER_SEC * 倍率` 匀速滚动。
 */
internal fun computeStatusBarScrollPlan(
    textWidthPx: Float,
    availableWidthPx: Float,
    density: Float,
    lineDurationMs: Long?,
    adaptiveSpeed: Boolean,
    scrollSpeedPercent: Int,
): StatusBarScrollPlan {
    val safeDensity = density.coerceAtLeast(1f)
    val overflowPx = textWidthPx - availableWidthPx
    if (availableWidthPx <= 0f || overflowPx <= safeDensity * 1.5f) {
        return StatusBarScrollPlan(
            shouldScroll = false,
            overflowPx = 0f,
            headHoldMs = 0L,
            scrollDurationMs = 0L,
            tailHoldMs = 0L,
            speedPxPerSec = 0f,
        )
    }

    val multiplier = (scrollSpeedPercent.coerceIn(50, 200)) / 100f
    val minSpeedPxPerSec = MIN_SPEED_DP_PER_SEC * safeDensity * multiplier.coerceAtLeast(0.75f)
    val maxSpeedPxPerSec = MAX_SPEED_DP_PER_SEC * safeDensity * multiplier.coerceAtMost(1.35f)
    val manualSpeedPxPerSec = BASE_MANUAL_DP_PER_SEC * safeDensity * multiplier

    val hasValidDuration = adaptiveSpeed && lineDurationMs != null && lineDurationMs >= MIN_LINE_DURATION_MS
    val headHoldMs: Long
    val tailHoldMs: Long
    val targetSpeedPxPerSec: Float

    if (hasValidDuration && lineDurationMs != null) {
        val effectiveDurationMs = lineDurationMs.coerceIn(MIN_LINE_DURATION_MS, MAX_ADAPTIVE_LINE_MS)
        headHoldMs = (effectiveDurationMs * 0.16f).roundToLong().coerceIn(320L, 900L)
        tailHoldMs = (effectiveDurationMs * 0.16f).roundToLong().coerceIn(350L, 900L)
        val scrollBudgetMs = (effectiveDurationMs - headHoldMs - tailHoldMs).coerceAtLeast(500L)
        val idealSpeedPxPerSec = overflowPx / (scrollBudgetMs / 1000f)
        targetSpeedPxPerSec = (idealSpeedPxPerSec * multiplier).coerceIn(minSpeedPxPerSec, maxSpeedPxPerSec)
    } else {
        headHoldMs = (MANUAL_HEAD_HOLD_MS / multiplier.coerceIn(0.75f, 1.5f)).roundToLong().coerceIn(280L, 700L)
        tailHoldMs = (MANUAL_TAIL_HOLD_MS / multiplier.coerceIn(0.75f, 1.5f)).roundToLong().coerceIn(450L, 1100L)
        targetSpeedPxPerSec = manualSpeedPxPerSec.coerceIn(minSpeedPxPerSec, maxSpeedPxPerSec)
    }

    val scrollDurationMs =
        ((overflowPx / targetSpeedPxPerSec) * 1000f).roundToLong().coerceIn(350L, 45_000L)
    return StatusBarScrollPlan(
        shouldScroll = true,
        overflowPx = overflowPx,
        headHoldMs = headHoldMs,
        scrollDurationMs = scrollDurationMs,
        tailHoldMs = tailHoldMs,
        speedPxPerSec = targetSpeedPxPerSec,
    )
}

private const val BASE_MANUAL_DP_PER_SEC = 48f
private const val MIN_SPEED_DP_PER_SEC = 14f
private const val MAX_SPEED_DP_PER_SEC = 138f
private const val MIN_LINE_DURATION_MS = 900L
private const val MAX_ADAPTIVE_LINE_MS = 18_000L
private const val MANUAL_HEAD_HOLD_MS = 450L
private const val MANUAL_TAIL_HOLD_MS = 850L

/**
 * 专为状态栏悬浮歌词设计的平滑横向滚动视图，取代系统固定 30dp/s + 1.2s 硬停顿的原生 `MARQUEE`。
 */
class StatusBarMarqueeTextView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var horizontalPaddingPx = (4f * density).toInt()
    private val fadeEdgeWidthPx = 10f * density

    private val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = Color.WHITE
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        }

    private val fadePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        }
    private var leftFadeShader: LinearGradient? = null
    private var rightFadeShader: LinearGradient? = null
    private var shaderWidth = 0

    private var text: String = ""
    private var textWidthPx: Float = 0f
    private var textGravity: Int = Gravity.CENTER_VERTICAL or Gravity.START
    private var lineDurationMs: Long? = null
    private var adaptiveSpeed: Boolean = true
    private var scrollSpeedPercent: Int = 100
    private var loopOnEnd: Boolean = false
    private var initialProgressFraction: Float = 0f

    private var scrollOffsetPx: Float = 0f
    private var scrollTextAlpha: Float = 1f
    private var scrollPlan: StatusBarScrollPlan? = null
    private var scrollAnimator: AnimatorSet? = null
    private var attachedToWindowFlag = false

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun setTextSizeSp(sp: Float) {
        val nextPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        if (textPaint.textSize != nextPx) {
            textPaint.textSize = nextPx
            remeasureAndRestart()
        }
    }

    fun setTextColor(color: Int) {
        if (textPaint.color != color) {
            textPaint.color = color
            invalidate()
        }
    }

    fun setShadow(radius: Float, dx: Float, dy: Float, color: Int) {
        textPaint.setShadowLayer(radius, dx, dy, color)
        invalidate()
    }

    fun setAlignmentGravity(gravity: Int) {
        if (textGravity != gravity) {
            textGravity = gravity
            invalidate()
        }
    }

    fun setHorizontalInsetDp(dp: Float) {
        val nextPx = (dp * density).toInt().coerceAtLeast(0)
        if (horizontalPaddingPx != nextPx) {
            horizontalPaddingPx = nextPx
            restartScrollIfNeeded()
        }
    }

    fun updateSpeedConfig(adaptive: Boolean, speedPercent: Int) {
        val clamped = speedPercent.coerceIn(50, 200)
        if (adaptiveSpeed != adaptive || scrollSpeedPercent != clamped) {
            adaptiveSpeed = adaptive
            scrollSpeedPercent = clamped
            restartScrollIfNeeded()
        }
    }

    fun setLyricContent(
        newText: String,
        durationMs: Long?,
        adaptive: Boolean,
        speedPercent: Int,
        loopOnEnd: Boolean = false,
        initialProgress: Float = 0f,
        forceRestart: Boolean = false,
    ) {
        val clamped = speedPercent.coerceIn(50, 200)
        val clampedProgress = initialProgress.coerceIn(0f, 0.95f)
        val changed =
            forceRestart ||
                newText != text ||
                durationMs != lineDurationMs ||
                adaptive != adaptiveSpeed ||
                clamped != scrollSpeedPercent ||
                loopOnEnd != this.loopOnEnd
        text = newText
        lineDurationMs = durationMs
        adaptiveSpeed = adaptive
        scrollSpeedPercent = clamped
        this.loopOnEnd = loopOnEnd
        initialProgressFraction = clampedProgress
        if (changed) {
            remeasureAndRestart()
        }
    }

    fun stopScrolling() {
        cancelScrollAnimator()
        scrollOffsetPx = 0f
        scrollTextAlpha = 1f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachedToWindowFlag = true
        restartScrollIfNeeded()
    }

    override fun onDetachedFromWindow() {
        attachedToWindowFlag = false
        cancelScrollAnimator()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            cancelScrollAnimator()
        } else if (attachedToWindowFlag) {
            restartScrollIfNeeded()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && w > 0) {
            rebuildEdgeShaders(w)
            restartScrollIfNeeded()
        }
    }

    private fun rebuildEdgeShaders(viewWidth: Int) {
        shaderWidth = viewWidth
        val edge = fadeEdgeWidthPx.coerceAtMost(viewWidth * 0.25f)
        leftFadeShader =
            LinearGradient(
                0f,
                0f,
                edge,
                0f,
                Color.BLACK,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        rightFadeShader =
            LinearGradient(
                viewWidth - edge,
                0f,
                viewWidth.toFloat(),
                0f,
                Color.TRANSPARENT,
                Color.BLACK,
                Shader.TileMode.CLAMP,
            )
    }

    private fun remeasureAndRestart() {
        textWidthPx = if (text.isEmpty()) 0f else textPaint.measureText(text)
        restartScrollIfNeeded()
    }

    private fun restartScrollIfNeeded() {
        cancelScrollAnimator()
        scrollOffsetPx = 0f
        scrollTextAlpha = 1f
        val availableWidth = (width - horizontalPaddingPx * 2).toFloat()
        if (!attachedToWindowFlag || visibility != VISIBLE || text.isEmpty() || availableWidth <= 0f) {
            scrollPlan = null
            invalidate()
            return
        }

        val plan =
            computeStatusBarScrollPlan(
                textWidthPx = textWidthPx,
                availableWidthPx = availableWidth,
                density = density,
                lineDurationMs = lineDurationMs,
                adaptiveSpeed = adaptiveSpeed,
                scrollSpeedPercent = scrollSpeedPercent,
            )
        scrollPlan = plan
        val startProgress = if (loopOnEnd) 0f else initialProgressFraction
        scrollOffsetPx = if (plan.shouldScroll) plan.overflowPx * startProgress else 0f
        invalidate()
        if (plan.shouldScroll) {
            startScrollCycle(plan, startProgress = startProgress)
        }
    }

    private fun startScrollCycle(plan: StatusBarScrollPlan, startProgress: Float = 0f) {
        cancelScrollAnimator()
        val startOffsetPx = (plan.overflowPx * startProgress.coerceIn(0f, 0.95f)).coerceIn(0f, plan.overflowPx)
        val remainingPx = (plan.overflowPx - startOffsetPx).coerceAtLeast(0f)
        scrollOffsetPx = startOffsetPx
        if (!loopOnEnd && remainingPx <= density) {
            scrollOffsetPx = plan.overflowPx
            invalidate()
            return
        }
        val effectiveStartDelay = if (startProgress > 0.05f) 120L else plan.headHoldMs
        val effectiveDuration =
            if (startProgress > 0.05f && plan.overflowPx > 0f) {
                (plan.scrollDurationMs * (remainingPx / plan.overflowPx)).roundToLong().coerceAtLeast(250L)
            } else {
                plan.scrollDurationMs
            }
        val scrollAnim =
            ValueAnimator.ofFloat(startOffsetPx, plan.overflowPx).apply {
                startDelay = effectiveStartDelay
                duration = effectiveDuration
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    scrollOffsetPx = anim.animatedValue as Float
                    invalidate()
                }
            }

        if (!loopOnEnd) {
            // 真实播放歌词：单次平滑滚动至句尾后稳停等待切句，避免淡出回跳重播造成视觉干扰
            val singlePass =
                AnimatorSet().apply {
                    play(scrollAnim)
                }
            scrollAnimator = singlePass
            singlePass.start()
            return
        }

        val fadeOutReset =
            ValueAnimator.ofFloat(1f, 0.15f).apply {
                startDelay = plan.tailHoldMs
                duration = 180L
                addUpdateListener { anim ->
                    scrollTextAlpha = anim.animatedValue as Float
                    invalidate()
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            scrollOffsetPx = 0f
                            invalidate()
                        }
                    }
                )
            }

        val fadeInReset =
            ValueAnimator.ofFloat(0.15f, 1f).apply {
                duration = 180L
                addUpdateListener { anim ->
                    scrollTextAlpha = anim.animatedValue as Float
                    invalidate()
                }
            }

        val set =
            AnimatorSet().apply {
                playSequentially(scrollAnim, fadeOutReset, fadeInReset)
                addListener(
                    object : AnimatorListenerAdapter() {
                        private var cancelled = false

                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            if (!cancelled && loopOnEnd && attachedToWindowFlag && visibility == VISIBLE && scrollAnimator === this@apply) {
                                // 仅静态样式预览文案允许循环滚播，方便连续观察调速效果
                                startScrollCycle(plan)
                            }
                        }
                    }
                )
            }
        scrollAnimator = set
        set.start()
    }

    private fun cancelScrollAnimator() {
        val current = scrollAnimator
        scrollAnimator = null
        current?.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (text.isEmpty() || width <= 0 || height <= 0) return

        val availableWidth = (width - horizontalPaddingPx * 2).toFloat()
        val fm = textPaint.fontMetrics
        val baselineY = (height - fm.ascent - fm.descent) * 0.5f

        val plan = scrollPlan
        val isScrolling = plan?.shouldScroll == true
        val drawX =
            if (isScrolling) {
                horizontalPaddingPx - scrollOffsetPx
            } else {
                val hGravity = textGravity and Gravity.HORIZONTAL_GRAVITY_MASK
                when (hGravity) {
                    Gravity.CENTER_HORIZONTAL -> (width - textWidthPx) * 0.5f
                    Gravity.RIGHT, Gravity.END -> width - horizontalPaddingPx - textWidthPx
                    else -> horizontalPaddingPx.toFloat()
                }
            }

        val prevAlpha = textPaint.alpha
        textPaint.alpha = (prevAlpha * scrollTextAlpha).toInt().coerceIn(0, 255)

        if (!isScrolling) {
            canvas.drawText(text, drawX, baselineY, textPaint)
            textPaint.alpha = prevAlpha
            return
        }

        if (shaderWidth != width) {
            rebuildEdgeShaders(width)
        }
        val saveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.drawText(text, drawX, baselineY, textPaint)

        val edge = fadeEdgeWidthPx.coerceAtMost(width * 0.25f)
        if (scrollOffsetPx > 1f) {
            fadePaint.shader = leftFadeShader
            canvas.drawRect(0f, 0f, edge, height.toFloat(), fadePaint)
        }
        val remaining = (textWidthPx - availableWidth) - scrollOffsetPx
        if (remaining > 1f) {
            fadePaint.shader = rightFadeShader
            canvas.drawRect(width - edge, 0f, width.toFloat(), height.toFloat(), fadePaint)
        }
        fadePaint.shader = null
        canvas.restoreToCount(saveCount)
        textPaint.alpha = prevAlpha
    }
}

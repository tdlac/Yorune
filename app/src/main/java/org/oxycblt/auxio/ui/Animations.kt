/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * Animations.kt is part of Auxio.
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
 
package org.oxycblt.auxio.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import com.google.android.material.R as MR
import com.google.android.material.motion.MotionUtils
import com.google.android.material.shape.MaterialShapeDrawable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.util.scale

private const val MIN_VISIBLE_CHANGE_DRAWABLE_ALPHA = 1f

class Spatial private constructor(@AttrRes val attr: Int, val defaultStyle: Int) {
    private fun resolve(context: Context) =
        MotionUtils.resolveThemeSpringForce(context, attr, defaultStyle)

    fun scale(view: View, to: Float, jumpOnCancellation: Boolean = false): SpringAnimation {
        (view.getTag(R.id.tag_scale_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_scale_spring, null)
            view.scale = to
            return SpringAnimation(FloatValueHolder(to))
        }
        val from = view.scale
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE)
                addUpdateListener { _, value, _ -> view.scale = value }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_scale_spring) === anim) {
                        view.setTag(R.id.tag_scale_spring, null)
                    }
                    view.scale = if (!canceled || jumpOnCancellation) to else value
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_scale_spring, it) }
    }

    fun translateX(view: View, to: Float, jumpOnCancellation: Boolean = false): SpringAnimation {
        (view.getTag(R.id.tag_translate_x_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_translate_x_spring, null)
            view.translationX = to
            return SpringAnimation(FloatValueHolder(to))
        }
        val from = view.translationX
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
                addUpdateListener { _, value, _ -> view.translationX = value }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_translate_x_spring) === anim) {
                        view.setTag(R.id.tag_translate_x_spring, null)
                    }
                    view.translationX = if (!canceled || jumpOnCancellation) to else value
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_translate_x_spring, it) }
    }

    fun translateZ(view: View, to: Float, jumpOnCancellation: Boolean = false): SpringAnimation {
        (view.getTag(R.id.tag_translate_z_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_translate_z_spring, null)
            view.translationZ = to
            return SpringAnimation(FloatValueHolder(to))
        }
        val from = view.translationZ
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
                addUpdateListener { _, value, _ -> view.translationZ = value }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_translate_z_spring) === anim) {
                        view.setTag(R.id.tag_translate_z_spring, null)
                    }
                    view.translationZ = if (!canceled || jumpOnCancellation) to else value
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_translate_z_spring, it) }
    }

    fun translateY(view: View, to: Float, jumpOnCancellation: Boolean = false): SpringAnimation {
        (view.getTag(R.id.tag_translate_y_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_translate_y_spring, null)
            view.translationY = to
            return SpringAnimation(FloatValueHolder(to))
        }
        val from = view.translationY
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
                addUpdateListener { _, value, _ -> view.translationY = value }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_translate_y_spring) === anim) {
                        view.setTag(R.id.tag_translate_y_spring, null)
                    }
                    view.translationY = if (!canceled || jumpOnCancellation) to else value
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_translate_y_spring, it) }
    }

    fun elevation(
        context: Context,
        drawable: MaterialShapeDrawable,
        to: Float,
        jumpOnCancellation: Boolean = false,
    ): SpringAnimation {
        val from = drawable.elevation
        val springForce = resolve(context)
        return SpringAnimation(FloatValueHolder(from)).apply {
            spring = springForce
            setStartValue(from)
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
            addUpdateListener { _, value, _ -> drawable.elevation = value }
            addEndListener { _, canceled, value, _ ->
                drawable.elevation = if (!canceled || jumpOnCancellation) to else value
            }
            animateToFinalPosition(to)
        }
    }

    fun corners(
        context: Context,
        drawable: MaterialShapeDrawable,
        to: Float,
        jumpOnCancellation: Boolean = false,
    ): SpringAnimation {
        val from = drawable.topRightCornerResolvedSize
        val springForce = resolve(context)
        return SpringAnimation(FloatValueHolder(from)).apply {
            spring = springForce
            setStartValue(from)
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
            addUpdateListener { _, value, _ -> drawable.setCornerSize(value) }
            addEndListener { _, canceled, value, _ ->
                drawable.setCornerSize(if (!canceled || jumpOnCancellation) to else value)
            }
            animateToFinalPosition(to)
        }
    }

    companion object {
        val FAST =
            Spatial(
                MR.attr.motionSpringFastSpatial,
                MR.style.Motion_Material3_Spring_Standard_Fast_Spatial,
            )
        val DEFAULT =
            Spatial(
                MR.attr.motionSpringDefaultSpatial,
                MR.style.Motion_Material3_Spring_Standard_Default_Spatial,
            )
        val SLOW =
            Spatial(
                MR.attr.motionSpringSlowSpatial,
                MR.style.Motion_Material3_Spring_Standard_Slow_Spatial,
            )
    }
}

class Effect private constructor(@AttrRes val attr: Int, @StyleRes val defaultStyle: Int) {
    fun resolve(context: Context) = MotionUtils.resolveThemeSpringForce(context, attr, defaultStyle)

    fun alpha(view: View, to: Float, jumpOnCancellation: Boolean = false): SpringAnimation {
        (view.getTag(R.id.tag_alpha_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_alpha_spring, null)
            view.alpha = to
            view.isInvisible = to == 0f
            return SpringAnimation(FloatValueHolder(to))
        }
        val from = view.alpha
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA)
                addUpdateListener { _, value, _ ->
                    view.alpha = value
                    view.isInvisible = view.alpha == 0f
                }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_alpha_spring) === anim) {
                        view.setTag(R.id.tag_alpha_spring, null)
                    }
                    view.alpha = if (!canceled || jumpOnCancellation) to else value
                    view.isInvisible = view.alpha == 0f
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_alpha_spring, it) }
    }

    /** Animate [view] alpha while managing [View.VISIBLE] on reveal and [hideMode] on exit. */
    fun alphaVisibility(
        view: View,
        to: Float,
        hideMode: Int = View.GONE,
        onEnd: ((canceled: Boolean) -> Unit)? = null,
    ): SpringAnimation {
        (view.getTag(R.id.tag_alpha_spring) as? SpringAnimation)?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setTag(R.id.tag_alpha_spring, null)
            view.alpha = to.coerceIn(0f, 1f)
            view.visibility = if (to <= 0f) hideMode else View.VISIBLE
            onEnd?.invoke(false)
            return SpringAnimation(FloatValueHolder(to))
        }
        if (to > 0f && !view.isVisible) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
        }
        val from = view.alpha
        val springForce = resolve(view.context)
        return SpringAnimation(FloatValueHolder(from))
            .apply {
                spring = springForce
                setStartValue(from)
                setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA)
                addUpdateListener { _, value, _ -> view.alpha = value.coerceIn(0f, 1f) }
                addEndListener { anim, canceled, value, _ ->
                    if (view.getTag(R.id.tag_alpha_spring) === anim) {
                        view.setTag(R.id.tag_alpha_spring, null)
                    }
                    if (!canceled) {
                        view.alpha = to
                        if (to <= 0f) {
                            view.visibility = hideMode
                        }
                    } else {
                        view.alpha = value.coerceIn(0f, 1f)
                    }
                    onEnd?.invoke(canceled)
                }
                animateToFinalPosition(to)
            }
            .also { view.setTag(R.id.tag_alpha_spring, it) }
    }

    fun alpha(
        context: Context,
        drawable: Drawable,
        to: Int,
        jumpOnCancellation: Boolean = false,
    ): SpringAnimation {
        val from = drawable.alpha
        val springForce = resolve(context)
        return SpringAnimation(FloatValueHolder(from.toFloat())).apply {
            spring = springForce
            setStartValue(from.toFloat())
            setMinimumVisibleChange(MIN_VISIBLE_CHANGE_DRAWABLE_ALPHA)
            addUpdateListener { _, value, _ -> drawable.alpha = value.toInt() }
            addEndListener { _, canceled, value, _ ->
                drawable.alpha = (if (!canceled || jumpOnCancellation) to else value).toInt()
            }
            animateToFinalPosition(to.toFloat())
        }
    }

    companion object {
        fun cancel(view: View?) {
            if (view == null) return
            (view.getTag(R.id.tag_alpha_spring) as? SpringAnimation)?.cancel()
            view.setTag(R.id.tag_alpha_spring, null)
            (view.getTag(R.id.tag_scale_spring) as? SpringAnimation)?.cancel()
            view.setTag(R.id.tag_scale_spring, null)
            (view.getTag(R.id.tag_translate_x_spring) as? SpringAnimation)?.cancel()
            view.setTag(R.id.tag_translate_x_spring, null)
            (view.getTag(R.id.tag_translate_y_spring) as? SpringAnimation)?.cancel()
            view.setTag(R.id.tag_translate_y_spring, null)
            (view.getTag(R.id.tag_translate_z_spring) as? SpringAnimation)?.cancel()
            view.setTag(R.id.tag_translate_z_spring, null)
        }

        val DEFAULT =
            Effect(
                MR.attr.motionSpringDefaultEffects,
                MR.style.Motion_Material3_Spring_Standard_Default_Effects,
            )
        val SLOW =
            Effect(
                MR.attr.motionSpringSlowEffects,
                MR.style.Motion_Material3_Spring_Standard_Slow_Effects,
            )
        val FAST =
            Effect(
                MR.attr.motionSpringFastEffects,
                MR.style.Motion_Material3_Spring_Standard_Fast_Effects,
            )
    }
}

/**
 * Emil Kowalski pointer-down tactile feedback: responds immediately on [MotionEvent.ACTION_DOWN]
 * with a subtle interruptible spring press (`0.94–0.97`) and settles back to `1.0` on release or
 * scroll cancel, without intercepting clicks, long-clicks, or RecyclerView gestures.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.attachPressScale(pressedScale: Float = 0.97f) {
    setOnTouchListener { v, event ->
        if (!v.isEnabled) return@setOnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Spatial.FAST.scale(v, pressedScale)
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> Spatial.FAST.scale(v, 1f)
        }
        false
    }
}

/**
 * Subtle causal haptic feedback for meaningful state transitions (play/pause, favorite toggle,
 * queue reorder, sleep timer commit). No-op if the user disabled system haptics.
 */
fun View.performCausalHaptic(strong: Boolean = false) {
    val constant =
        if (strong) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
    performHapticFeedback(constant)
}

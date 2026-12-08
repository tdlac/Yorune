/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * ViewBindingBottomSheetDialogFragment.kt is part of Auxio.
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

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StyleRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.viewbinding.ViewBinding
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.bottomsheet.BackportBottomSheetDialog
import com.google.android.material.bottomsheet.BackportBottomSheetDialogFragment
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import javax.inject.Inject
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.unlikelyToBeNull
import timber.log.Timber as L

/**
 * A lifecycle-aware [DialogFragment] that automatically manages the [ViewBinding] lifecycle as a
 * [BottomSheetDialogFragment].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class ViewBindingBottomSheetDialogFragment<VB : ViewBinding> :
    BackportBottomSheetDialogFragment() {
    private var _binding: VB? = null
    @Inject lateinit var uiSettings: UISettings

    override fun onCreateDialog(savedInstanceState: Bundle?): BackportBottomSheetDialog =
        TweakedBottomSheetDialog(requireContext(), theme)

    /**
     * Inflate the [ViewBinding] during [onCreateView].
     *
     * @param inflater The [LayoutInflater] to inflate the [ViewBinding] with.
     * @return A new [ViewBinding] instance.
     * @see onCreateView
     */
    protected abstract fun onCreateBinding(inflater: LayoutInflater): VB

    /**
     * Configure the newly-inflated [ViewBinding] during [onViewCreated].
     *
     * @param binding The [ViewBinding] to configure.
     * @param savedInstanceState The previously saved state of the UI.
     * @see onViewCreated
     */
    protected open fun onBindingCreated(binding: VB, savedInstanceState: Bundle?) {}

    /**
     * Free memory held by the [ViewBinding] during [onDestroyView]
     *
     * @param binding The [ViewBinding] to release.
     * @see onDestroyView
     */
    protected open fun onDestroyBinding(binding: VB) {}

    /** The [ViewBinding], or null if it has not been inflated yet. */
    protected val binding: VB?
        get() = _binding

    /**
     * Get the [ViewBinding] under the assumption that it has been inflated.
     *
     * @return The currently-inflated [ViewBinding].
     * @throws IllegalStateException if the [ViewBinding] is not inflated.
     */
    protected fun requireBinding() =
        requireNotNull(_binding) {
            "ViewBinding was available. Fragment should be a valid state " +
                "right now, but instead it was ${lifecycle.currentState}"
        }

    final override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ) = onCreateBinding(inflater).also { _binding = it }.root

    final override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val cornerScale = uiSettings.cornerScale
        val behavior = (dialog as BackportBottomSheetDialog).behavior
        val dm = resources.displayMetrics
        val maxTabletSheetW = (560f * dm.density).toInt()
        val tabletMarginPx = (32f * dm.density).toInt()
        behavior.maxWidth =
            if (resources.configuration.screenWidthDp >= 600) {
                minOf(maxTabletSheetW, dm.widthPixels - tabletMarginPx)
            } else {
                (640f * dm.density).toInt()
            }
        when (cornerScale) {
            CornerScale.NONE -> behavior.killCorners()
            CornerScale.DEFAULT -> Unit
            else -> behavior.scaleTopCorners(cornerScale.multiplier)
        }
        applyCornerScaleToBackground(view, cornerScale)
        val initialLeftPadding = view.paddingLeft
        val initialRightPadding = view.paddingRight
        val initialBottomPadding = view.paddingBottom
        val applySafeInsets: (WindowInsetsCompat) -> Unit = { insets ->
            val safe =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val topGap = (24f * resources.displayMetrics.density).toInt()
            val minSheetH = (240f * resources.displayMetrics.density).toInt()
            val totalHeight =
                dialog?.window?.decorView?.height?.takeIf { it > 0 }
                    ?: resources.displayMetrics.heightPixels
            behavior.maxHeight =
                (totalHeight - safe.top - safe.bottom - topGap).coerceAtLeast(minSheetH)
            view.updatePadding(
                left = initialLeftPadding + safe.left,
                right = initialRightPadding + safe.right,
                bottom = initialBottomPadding + maxOf(safe.bottom, imeBottom),
            )
        }
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    ViewCompat.getRootWindowInsets(v)?.let(applySafeInsets)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            }
        )
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            applySafeInsets(insets)
            insets
        }
        onBindingCreated(requireBinding(), savedInstanceState)
        L.d("Fragment created")
    }

    private fun applyCornerScaleToBackground(view: View, cornerScale: CornerScale) {
        if (cornerScale == CornerScale.DEFAULT) {
            return
        }
        val bg = view.background as? GradientDrawable ?: return
        val mutated = bg.mutate() as GradientDrawable
        val radii = mutated.cornerRadii
        if (radii != null) {
            mutated.cornerRadii = FloatArray(radii.size) { i -> cornerScale.scaleRadius(radii[i]) }
        } else if (mutated.cornerRadius > 0f) {
            mutated.cornerRadius = cornerScale.scaleRadius(mutated.cornerRadius)
        }
        view.background = mutated
    }

    final override fun onDestroyView() {
        super.onDestroyView()
        onDestroyBinding(unlikelyToBeNull(_binding))
        // Clear binding
        _binding = null
        L.d("Fragment destroyed")
    }

    private inner class TweakedBottomSheetDialog
    @JvmOverloads
    constructor(context: Context, @StyleRes theme: Int = 0) :
        BackportBottomSheetDialog(context, theme) {
        private var avoidUnusableCollapsedState = false

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Always open modal bottom sheets directly to their full content height so footer
            // actions (e.g. SortDialog "完成") and navigation-bar safe padding are never clipped
            // off-screen in a half-collapsed state.
            behavior.skipCollapsed = true
        }

        override fun onStart() {
            super.onStart()
            behavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
            val decor = window?.decorView ?: return
            decor.post {
                val rootInsets = ViewCompat.getRootWindowInsets(decor) ?: return@post
                val safe =
                    rootInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() or
                            WindowInsetsCompat.Type.displayCutout()
                    )
                val topGap = (24f * resources.displayMetrics.density).toInt()
                val minSheetH = (240f * resources.displayMetrics.density).toInt()
                val totalHeight =
                    decor.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                behavior.maxHeight =
                    (totalHeight - safe.top - safe.bottom - topGap)
                        .coerceAtLeast(minSheetH)
            }
        }
    }
}

/*
 * Copyright (c) 2022 Auxio Project
 * Modified by tdlac, 2026
 * ViewBindingMaterialDialogFragment.kt is part of Auxio.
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

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.oxycblt.auxio.util.fixDoubleRipple
import org.oxycblt.auxio.util.unlikelyToBeNull
import timber.log.Timber as L

/**
 * A lifecycle-aware [DialogFragment] that automatically manages the [ViewBinding] lifecycle as a
 * material dialog.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class ViewBindingMaterialDialogFragment<VB : ViewBinding> : DialogFragment() {
    private var _binding: VB? = null

    /**
     * Configure the [AlertDialog.Builder] during [onCreateDialog].
     *
     * @param builder The [AlertDialog.Builder] to configure.
     * @see onCreateDialog
     */
    protected open fun onConfigDialog(builder: AlertDialog.Builder) {}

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

    final override fun onCreateDialog(savedInstanceState: Bundle?) =
        // Use a material-styled dialog for all implementations.
        MaterialAlertDialogBuilder(requireActivity(), theme).run {
            onConfigDialog(this)
            create()
        }

    final override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Configure binding
        onBindingCreated(requireBinding(), savedInstanceState)
        // Apply the newly-configured view to the dialog.
        (requireDialog() as AlertDialog).setView(view)
        L.d("Fragment created")
    }

    override fun onStart() {
        super.onStart()

        (requireDialog() as AlertDialog).apply {
            (getButton(AlertDialog.BUTTON_NEUTRAL) as AppCompatButton).fixDoubleRipple()
            (getButton(AlertDialog.BUTTON_POSITIVE) as AppCompatButton).fixDoubleRipple()
            (getButton(AlertDialog.BUTTON_NEGATIVE) as AppCompatButton).fixDoubleRipple()
        }
    }

    protected fun configureCenteredModalWindow(
        maxWidthDp: Int = 420,
        widthFraction: Float = 0.90f,
        maxHeightFraction: Float = 0.84f,
    ) {
        val root = binding?.root ?: return
        applyCenteredModalWindow(
            dialog = dialog,
            root = root,
            maxWidthDp = maxWidthDp,
            widthFraction = widthFraction,
            maxHeightFraction = maxHeightFraction,
            isAlive = { _binding != null },
        )
    }

    final override fun onDestroyView() {
        super.onDestroyView()
        onDestroyBinding(unlikelyToBeNull(_binding))
        // Clear binding
        _binding = null
        L.d("Fragment destroyed")
    }
}

/**
 * Configure a centered 28dp modal dialog window with transparent background, safe width/height
 * constraints (excluding system bars and display cutout), and ScrollView/RecyclerView weight
 * promotion when the content exceeds [maxHeightFraction] of the usable viewport height.
 */
internal fun applyCenteredModalWindow(
    dialog: Dialog?,
    root: View,
    maxWidthDp: Int = 420,
    widthFraction: Float = 0.90f,
    maxHeightFraction: Float = 0.84f,
    isAlive: () -> Boolean = { true },
) {
    val window = dialog?.window ?: return
    val dm = root.resources.displayMetrics
    val maxWidthPx = (maxWidthDp * dm.density).toInt()
    val widthPx = (dm.widthPixels * widthFraction).toInt().coerceAtMost(maxWidthPx)

    val computeMaxHeightPx: () -> Int = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = window.windowManager.currentWindowMetrics
            val safe =
                metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
            val usableHeight = (metrics.bounds.height() - safe.top - safe.bottom).coerceAtLeast(1)
            (usableHeight * maxHeightFraction).toInt()
        } else {
            val safe =
                ViewCompat.getRootWindowInsets(window.decorView)
                    ?.getInsets(
                        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                    )
            val usableHeight =
                (dm.heightPixels - (safe?.top ?: 0) - (safe?.bottom ?: 0)).coerceAtLeast(1)
            (usableHeight * maxHeightFraction).toInt()
        }
    }

    window.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.CENTER)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    root.post {
        if (!isAlive()) return@post
        val maxHeightPx = computeMaxHeightPx()
        if (root.height > maxHeightPx) {
            window.setLayout(widthPx, maxHeightPx)
            val container =
                (root as? ViewGroup)?.let { group ->
                    (0 until group.childCount)
                        .map { group.getChildAt(it) }
                        .filterIsInstance<LinearLayout>()
                        .firstOrNull { it.orientation == LinearLayout.VERTICAL }
                }
            if (container != null) {
                container.layoutParams?.height = ViewGroup.LayoutParams.MATCH_PARENT
                val scrollChild =
                    (0 until container.childCount)
                        .map { container.getChildAt(it) }
                        .firstOrNull { it is NestedScrollView || it is RecyclerView }
                val lp = scrollChild?.layoutParams as? LinearLayout.LayoutParams
                if (lp != null && (lp.height != 0 || lp.weight == 0f)) {
                    lp.height = 0
                    lp.weight = 1f
                    scrollChild.layoutParams = lp
                }
                container.requestLayout()
            }
        }
    }
}

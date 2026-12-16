/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * NewReleaseCenterDialogFragment.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.doujin

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogNewReleasesBinding
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.showToast

/** Centered MD3 modal managing followed CVs/Circles and discovered DLsite new releases. */
@AndroidEntryPoint
class NewReleaseCenterDialogFragment :
    ViewBindingMaterialDialogFragment<DialogNewReleasesBinding>() {
    @Inject lateinit var tracker: NewReleaseTracker

    private var checking = false

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogNewReleasesBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {}

    override fun onStart() {
        super.onStart()
        configureCenteredModalWindow(maxWidthDp = 440, widthFraction = 0.92f)
    }

    override fun onBindingCreated(
        binding: DialogNewReleasesBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.releaseCloseBtn.setOnClickListener { dismiss() }
        binding.releaseCloseFooterBtn.setOnClickListener { dismiss() }
        binding.releaseLateNightSwitch.setOnCheckedChangeListener { _, isChecked ->
            tracker.setAllowLateNight(isChecked)
        }
        binding.releaseCheckNowBtn.setOnClickListener { checkNow() }
        tracker.markAllRead()
        collectImmediately(tracker.state, ::render)
    }

    private fun render(state: NewReleaseState) {
        val b = binding ?: return
        val ctx = requireContext()

        if (b.releaseLateNightSwitch.isChecked != state.allowLateNight) {
            b.releaseLateNightSwitch.isChecked = state.allowLateNight
        }

        b.releaseCreatorsEmpty.isVisible = state.creators.isEmpty()
        b.releaseCreatorsChips.removeAllViews()
        for (creator in state.creators) {
            val prefix =
                when (creator.kind) {
                    CreatorKind.CIRCLE -> getString(R.string.lbl_album_artists)
                    CreatorKind.SERIES -> getString(R.string.lbl_profile_badge_series)
                    CreatorKind.CV -> getString(R.string.lbl_artists)
                }
            val chip =
                Chip(ctx).apply {
                    text = "$prefix · ${creator.name}"
                    isCloseIconVisible = true
                    setOnCloseIconClickListener {
                        tracker.removeTrackedById(creator.id)
                    }
                }
            b.releaseCreatorsChips.addView(chip)
        }

        b.releaseItemsEmpty.isVisible = state.releases.isEmpty()
        b.releaseItemsContainer.removeAllViews()
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (10 * resources.displayMetrics.density).toInt()
        val textColor = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurface)
        val subColor =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
        for (item in state.releases.take(20)) {
            val row =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                    val outVal = android.util.TypedValue()
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, outVal, true)
                    setBackgroundResource(outVal.resourceId)
                    setOnClickListener {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                        }
                    }
                }
            row.addView(
                TextView(ctx).apply {
                    text = "${item.productId}  ${item.title}"
                    setTextColor(textColor)
                    textSize = 14f
                    maxLines = 2
                }
            )
            row.addView(
                TextView(ctx).apply {
                    text = item.creatorName
                    setTextColor(subColor)
                    textSize = 12f
                }
            )
            b.releaseItemsContainer.addView(row)
        }
        b.releaseCheckNowBtn.isEnabled = !checking && state.creators.isNotEmpty()
    }

    private fun checkNow() {
        if (checking) return
        checking = true
        binding?.releaseCheckNowBtn?.isEnabled = false
        binding?.releaseCheckNowBtn?.setText(R.string.lbl_checking_new_releases)
        viewLifecycleOwner.lifecycleScope.launch {
            val foundCount = tracker.checkForNewReleases(notify = false)
            checking = false
            binding?.releaseCheckNowBtn?.setText(R.string.lbl_check_new_releases_now)
            binding?.releaseCheckNowBtn?.isEnabled = tracker.state.value.creators.isNotEmpty()
            requireContext()
                .showToast(
                    if (foundCount > 0) {
                        getString(R.string.fmt_new_releases_found, foundCount)
                    } else {
                        getString(R.string.msg_no_new_releases_found)
                    }
                )
        }
    }

    companion object {
        const val TAG = "new_release_center_dialog"
    }
}

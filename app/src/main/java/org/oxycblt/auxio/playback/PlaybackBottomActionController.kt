/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackBottomActionController.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.Navigation
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemPlaybackBottomActionBinding
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.timer.SleepTimerDialogFragment
import org.oxycblt.auxio.util.showToast
import timber.log.Timber as L

/** Shared behavior for the configurable actions shown on playback surfaces. */
internal class PlaybackBottomActionController(
    private val fragment: Fragment,
    private val playbackModel: PlaybackViewModel,
    private val container: LinearLayout? = null,
    private val lyricsAction: () -> Unit = { playbackModel.showInlineLyrics() },
    private val queueAction: () -> Unit = { playbackModel.openQueue() },
    private val onBeforeOpenOverlay: () -> Unit = {},
) {
    private val context = fragment.requireContext()
    private val buttons = linkedMapOf<PlaybackBottomAction, MaterialButton>()

    init {
        container?.let { render(it, playbackModel.bottomActions.value) }
        if (container != null) {
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                fragment.viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch { playbackModel.bottomActions.collect { render(container, it) } }
                    launch { playbackModel.repeatMode.collect(::updateRepeat) }
                    launch { playbackModel.isShuffled.collect(::updateShuffled) }
                    launch { playbackModel.playbackSpeed.collect(::updateSpeed) }
                    launch { playbackModel.sleepTimerConfig.collect(::updateSleepTimer) }
                }
            }
        }
    }

    fun bind(action: PlaybackBottomAction, button: MaterialButton): MaterialButton {
        buttons[action] = button
        button.setOnClickListener { perform(action) }
        when (action) {
            PlaybackBottomAction.REPEAT -> {
                button.isCheckable = true
                button.setIconTint(
                    ContextCompat.getColorStateList(context, R.color.sel_checkable_icon)
                )
                button.contentDescription = context.getString(R.string.desc_change_repeat)
            }
            PlaybackBottomAction.EQUALIZER -> {
                button.setIconResource(R.drawable.ic_equalizer_24)
                button.contentDescription = context.getString(R.string.lbl_equalizer)
            }
            PlaybackBottomAction.LYRICS -> {
                button.setIconResource(R.drawable.ic_lyrics_24)
                button.contentDescription = context.getString(R.string.desc_toggle_lyrics)
            }
            PlaybackBottomAction.QUEUE -> {
                button.setIconResource(R.drawable.ic_playlist_24)
                button.contentDescription = context.getString(R.string.lbl_queue)
            }
            PlaybackBottomAction.SHUFFLE -> {
                button.isCheckable = true
                button.setIconResource(R.drawable.sel_shuffle_state_24)
                button.setIconTint(
                    ContextCompat.getColorStateList(context, R.color.sel_checkable_icon)
                )
                button.contentDescription = context.getString(R.string.lbl_shuffle)
            }
            PlaybackBottomAction.SLEEP_TIMER -> {
                button.isCheckable = true
                button.setIconResource(R.drawable.ic_timer_24)
                button.setIconTint(
                    ContextCompat.getColorStateList(context, R.color.sel_checkable_icon)
                )
                button.contentDescription = context.getString(R.string.lbl_sleep_timer)
                button.setOnLongClickListener {
                    openSleepTimerDialog()
                    true
                }
            }
            PlaybackBottomAction.BOOKMARK -> {
                button.setIconResource(R.drawable.ic_bookmark_24)
                button.contentDescription = context.getString(R.string.lbl_scene_bookmarks)
            }
            PlaybackBottomAction.SPEED -> {
                button.isCheckable = true
                button.setIconResource(R.drawable.ic_speed_24)
                button.setIconTint(
                    ContextCompat.getColorStateList(context, R.color.sel_checkable_icon)
                )
                button.contentDescription = context.getString(R.string.lbl_playback_speed)
            }
        }
        updateRepeat(playbackModel.repeatMode.value)
        updateShuffled(playbackModel.isShuffled.value)
        updateSpeed(playbackModel.playbackSpeed.value)
        updateSleepTimer(playbackModel.sleepTimerConfig.value)
        return button
    }

    fun perform(action: PlaybackBottomAction) {
        when (action) {
            PlaybackBottomAction.REPEAT -> playbackModel.toggleRepeatMode()
            PlaybackBottomAction.EQUALIZER -> openEqualizer()
            PlaybackBottomAction.LYRICS -> lyricsAction()
            PlaybackBottomAction.QUEUE -> queueAction()
            PlaybackBottomAction.SHUFFLE -> playbackModel.toggleShuffled()
            PlaybackBottomAction.SLEEP_TIMER -> handleSleepTimerClick()
            PlaybackBottomAction.BOOKMARK -> openBookmarks()
            PlaybackBottomAction.SPEED -> openPlaybackSpeed()
        }
    }

    fun updateRepeat(repeatMode: RepeatMode) {
        buttons[PlaybackBottomAction.REPEAT]?.apply {
            isChecked = repeatMode != RepeatMode.NONE
            setIconResource(repeatMode.icon)
        }
    }

    fun updateShuffled(isShuffled: Boolean) {
        buttons[PlaybackBottomAction.SHUFFLE]?.apply { isChecked = isShuffled }
    }

    fun updateSpeed(speed: Float) {
        buttons[PlaybackBottomAction.SPEED]?.apply {
            isChecked = kotlin.math.abs(speed - 1.0f) > 0.001f
        }
    }

    fun updateSleepTimer(config: org.oxycblt.auxio.playback.timer.SleepTimerConfig) {
        buttons[PlaybackBottomAction.SLEEP_TIMER]?.apply { isChecked = config.isActive }
    }

    /** Detach currently bound buttons before live-swapping the playback panel layout. */
    fun clearBindings() {
        buttons.values.forEach { it.setOnClickListener(null) }
        buttons.clear()
    }

    fun release() {
        clearBindings()
    }

    fun renderSlot(slot: ViewGroup, action: PlaybackBottomAction?): MaterialButton? {
        buttons.entries
            .filter { it.value.parent === slot }
            .forEach {
                it.value.setOnClickListener(null)
                it.value.setOnLongClickListener(null)
                buttons.remove(it.key)
            }
        slot.removeAllViews()
        if (action == null) return null
        val button =
            ItemPlaybackBottomActionBinding.inflate(LayoutInflater.from(context), slot, false).root
        button.id = View.generateViewId()
        if (slot is FrameLayout) {
            button.layoutParams =
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                )
        }
        slot.addView(bind(action, button))
        updateRepeat(playbackModel.repeatMode.value)
        updateShuffled(playbackModel.isShuffled.value)
        return button
    }

    private fun render(container: LinearLayout, actions: List<PlaybackBottomAction>) {
        clearBindings()
        container.removeAllViews()
        actions.forEach { action ->
            val button =
                ItemPlaybackBottomActionBinding.inflate(
                        LayoutInflater.from(context),
                        container,
                        false,
                    )
                    .root
            button.id = View.generateViewId()
            container.addView(bind(action, button))
        }
        updateRepeat(playbackModel.repeatMode.value)
        updateShuffled(playbackModel.isShuffled.value)
    }

    private fun openEqualizer() {
        L.d("Navigating to built-in equalizer")
        val activity = fragment.activity ?: return
        onBeforeOpenOverlay()
        val navController =
            runCatching { Navigation.findNavController(activity, R.id.nav_host) }.getOrNull()
                ?: return
        if (navController.currentDestination?.id != R.id.equalizer_fragment) {
            playbackModel.markReturnToPlaybackPanel()
            runCatching { navController.navigate(R.id.equalizer_fragment) }
                .onFailure {
                    playbackModel.consumeReturnToPlaybackPanel()
                    L.w(it, "Unable to navigate to built-in equalizer")
                }
        }
    }

    private fun handleSleepTimerClick() {
        val quick = playbackModel.quickStartLastSleepTimer()
        if (quick != null) {
            val desc =
                when {
                    quick.enableAfterMins && quick.sleepAfterMin > 0 ->
                        context.resources.getQuantityString(
                            R.plurals.fmt_sleep_timer_set_mins,
                            quick.sleepAfterMin,
                            quick.sleepAfterMin,
                        )
                    quick.enableAfterItems && quick.sleepAfterItems > 0 ->
                        context.resources.getQuantityString(
                            R.plurals.fmt_sleep_timer_set_items,
                            quick.sleepAfterItems,
                            quick.sleepAfterItems,
                        )
                    else -> null
                }
            if (desc != null) {
                context.showToast(context.getString(R.string.fmt_sleep_timer_quick_started, desc))
                return
            }
        }
        openSleepTimerDialog()
    }

    private fun openSleepTimerDialog() {
        val fm = fragment.parentFragmentManager
        if (fm.isStateSaved) return
        onBeforeOpenOverlay()
        if (fm.findFragmentByTag(SleepTimerDialogFragment.TAG) == null) {
            SleepTimerDialogFragment().show(fm, SleepTimerDialogFragment.TAG)
        }
    }

    private fun openPlaybackSpeed() {
        val fm = fragment.parentFragmentManager
        if (fm.isStateSaved) return
        onBeforeOpenOverlay()
        if (fm.findFragmentByTag(PlaybackSpeedDialogFragment.TAG) == null) {
            PlaybackSpeedDialogFragment().show(fm, PlaybackSpeedDialogFragment.TAG)
        }
    }

    private fun openBookmarks() {
        val song = playbackModel.song.value ?: return
        val fm = fragment.parentFragmentManager
        if (fm.isStateSaved) return
        onBeforeOpenOverlay()
        if (fm.findFragmentByTag(BookmarkListDialogFragment.TAG) == null) {
            BookmarkListDialogFragment.newInstance(song.album.uid.toString())
                .show(fm, BookmarkListDialogFragment.TAG)
        }
    }
}

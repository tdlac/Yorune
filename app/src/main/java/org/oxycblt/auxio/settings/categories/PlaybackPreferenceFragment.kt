/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackPreferenceFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings.categories

import android.os.Bundle
import android.view.View
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.timer.SleepTimerState
import org.oxycblt.auxio.settings.BasePreferenceFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Playback behavior settings interface.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class PlaybackPreferenceFragment : BasePreferenceFragment(R.xml.preferences_playback) {
    @Inject lateinit var sleepTimerState: SleepTimerState
    @Inject lateinit var resumeReminderManager: org.oxycblt.auxio.playback.reminder.ResumeReminderManager
    @Inject lateinit var newReleaseTracker: org.oxycblt.auxio.webdav.doujin.NewReleaseTracker

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        findPreference<androidx.preference.SwitchPreferenceCompat>("yorune_resume_reminder")?.apply {
            isChecked = resumeReminderManager.isEnabled(requireContext())
            onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    resumeReminderManager.setEnabled(requireContext(), newValue as Boolean)
                    true
                }
        }
        findPreference<Preference>("yorune_new_release_notifications")?.apply {
            setOnPreferenceClickListener {
                if (
                    parentFragmentManager.findFragmentByTag(
                        org.oxycblt.auxio.webdav.doujin.NewReleaseCenterDialogFragment.TAG
                    ) == null
                ) {
                    org.oxycblt.auxio.webdav.doujin
                        .NewReleaseCenterDialogFragment()
                        .show(
                            parentFragmentManager,
                            org.oxycblt.auxio.webdav.doujin.NewReleaseCenterDialogFragment.TAG,
                        )
                }
                true
            }
        }
        collectImmediately(newReleaseTracker.state) { st ->
            findPreference<Preference>("yorune_new_release_notifications")?.summary =
                if (st.creators.isEmpty()) {
                    getString(R.string.set_new_release_notifications_desc)
                } else {
                    getString(R.string.fmt_new_release_tracking_summary, st.creators.size)
                }
        }

        val timerPreference = findPreference<Preference>(getString(R.string.set_key_sleep_timer))
        timerPreference?.setOnPreferenceClickListener {
            L.d("Navigating to sleep timer dialog")
            findNavController()
                .navigateSafe(PlaybackPreferenceFragmentDirections.sleepTimerSettings())
            true
        }

        collectImmediately(sleepTimerState.config, sleepTimerState.remainingSeconds) {
            config,
            remainingSeconds ->
            val preference =
                findPreference<Preference>(getString(R.string.set_key_sleep_timer))
                    ?: return@collectImmediately
            // An inactive timer shows the row's own description instead of an empty summary.
            preference.summary =
                when {
                    config.enableAfterMins && config.sleepAfterMin > 0 -> {
                        val minutes =
                            if (remainingSeconds > 0) (remainingSeconds + 59) / 60
                            else config.sleepAfterMin
                        resources.getQuantityString(
                            R.plurals.fmt_minutes_remaining,
                            minutes,
                            minutes,
                        )
                    }
                    config.enableAfterItems && config.sleepAfterItems > 0 -> {
                        resources.getQuantityString(
                            R.plurals.fmt_songs_remaining,
                            config.sleepAfterItems,
                            config.sleepAfterItems,
                        )
                    }
                    else -> getString(R.string.set_sleep_timer_desc)
                }
        }
    }
}

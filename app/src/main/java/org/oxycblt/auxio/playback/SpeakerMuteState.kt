/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SpeakerMuteState.kt is part of Auxio.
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

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Decide whether playback should be silenced for the current audio route.
 *
 * @param enabled Whether [PlaybackSettings.muteOnSpeaker] is on.
 * @param hasPrivateOutput Whether a wired, bluetooth, or usb output is reachable.
 * @param speakerAllowed Whether the user chose to play out loud anyway for this route.
 */
fun shouldMuteOnSpeaker(
    enabled: Boolean,
    hasPrivateOutput: Boolean,
    speakerAllowed: Boolean,
): Boolean = enabled && !hasPrivateOutput && !speakerAllowed

/**
 * Process-level singleton that carries the speaker-mute state from the playback service to the
 * playback UI, following the same arrangement as
 * [org.oxycblt.auxio.playback.timer.SleepTimerState].
 */
@Singleton
class SpeakerMuteState @Inject constructor() {
    private val _muted = MutableStateFlow(false)
    /** Playback is silenced right now because audio would come out of the built-in speaker. */
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    private val _speakerAllowed = MutableStateFlow(false)
    /** Exception granted for the current route, so the speaker is allowed to play out loud. */
    val speakerAllowed: StateFlow<Boolean> = _speakerAllowed.asStateFlow()

    /** Play out loud until the audio route changes again. */
    fun allowSpeaker() {
        _speakerAllowed.value = true
    }

    /** Drop the out-loud exception once a private output is reachable again. */
    fun revokeSpeakerAllowance() {
        _speakerAllowed.value = false
    }

    /** Publish the effective mute state. Called by the playback service. */
    internal fun publishMuted(muted: Boolean) {
        _muted.value = muted
    }
}

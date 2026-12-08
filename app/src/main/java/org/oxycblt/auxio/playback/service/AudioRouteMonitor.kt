/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioRouteMonitor.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioManager.GET_DEVICES_OUTPUTS
import org.oxycblt.auxio.util.getSystemServiceCompat
import timber.log.Timber as L

/**
 * Whether an output device of the given [AudioDeviceInfo.getType] carries playback somewhere other
 * than the phone's own speaker.
 *
 * Docks are deliberately left out: a dock can be a speaker.
 */
fun isPrivateAudioOutput(type: Int): Boolean =
    when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> true
        else -> false
    }

/**
 * Tracks whether playback can reach a private audio output, so that the player can be silenced
 * before audio lands on the built-in speaker.
 *
 * @param context The [Context] to retrieve [AudioManager] from.
 * @param onRouteChanged Called whenever the set of reachable outputs may have changed. Invoked on
 *   the main thread.
 */
class AudioRouteMonitor(context: Context, private val onRouteChanged: () -> Unit) {
    private val audioManager = context.getSystemServiceCompat(AudioManager::class)

    private val callback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                L.d("Audio output added, re-evaluating route")
                onRouteChanged()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                L.d("Audio output removed, re-evaluating route")
                onRouteChanged()
            }
        }

    fun attach() {
        audioManager.registerAudioDeviceCallback(callback, null)
        // The callback above only fires on changes, settle the initial state ourselves.
        onRouteChanged()
    }

    fun release() {
        audioManager.unregisterAudioDeviceCallback(callback)
    }

    /** Whether a wired, bluetooth, or usb output is currently reachable. */
    fun hasPrivateOutput(): Boolean =
        audioManager.getDevices(GET_DEVICES_OUTPUTS).any { isPrivateAudioOutput(it.type) }
}

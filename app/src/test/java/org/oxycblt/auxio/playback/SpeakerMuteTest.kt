/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SpeakerMuteTest.kt is part of Auxio.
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

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.playback.service.isPrivateAudioOutput

class SpeakerMuteTest {

    @Test
    fun testMuteRequiresTheSetting() {
        assertFalse(
            shouldMuteOnSpeaker(enabled = false, hasPrivateOutput = false, speakerAllowed = false)
        )
    }

    @Test
    fun testMuteOnlyWhenNoPrivateOutputIsReachable() {
        assertTrue(
            shouldMuteOnSpeaker(enabled = true, hasPrivateOutput = false, speakerAllowed = false)
        )
        assertFalse(
            shouldMuteOnSpeaker(enabled = true, hasPrivateOutput = true, speakerAllowed = false)
        )
    }

    @Test
    fun testOutLoudExceptionSuppressesMute() {
        assertFalse(
            shouldMuteOnSpeaker(enabled = true, hasPrivateOutput = false, speakerAllowed = true)
        )
    }

    @Test
    fun testSpeakerAndEarpieceAreNotPrivate() {
        assertFalse(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        // A dock may be a speaker of its own, do not treat it as private.
        assertFalse(isPrivateAudioOutput(AudioDeviceInfo.TYPE_DOCK))
        assertFalse(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BUILTIN_MIC))
    }

    @Test
    fun testWiredBluetoothAndUsbArePrivate() {
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_HEARING_AID))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertTrue(isPrivateAudioOutput(AudioDeviceInfo.TYPE_BLE_SPEAKER))
    }
}

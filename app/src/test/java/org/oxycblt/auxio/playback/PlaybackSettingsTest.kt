/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackSettingsTest.kt is part of Auxio.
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

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.R

class PlaybackSettingsTest {
    private class FakePrefs : SharedPreferences by mockk(relaxed = true) {
        val values = linkedMapOf<String, Any?>()

        init {
            every { all } answers { values.toMap() }
            every { getString(any(), any()) } answers
                {
                    values[arg(0)] as? String ?: arg<String?>(1)
                }
            every { getInt(any(), any()) } answers { values[arg(0)] as? Int ?: arg(1) }
            every { edit() } answers
                {
                    val self = this@FakePrefs
                    mockk<SharedPreferences.Editor>(relaxed = true).also { editor ->
                        every { editor.putString(any(), any()) } answers
                            {
                                self.values[arg(0)] = arg<String?>(1)
                                editor
                            }
                        every { editor.putInt(any(), any()) } answers
                            {
                                self.values[arg(0)] = arg<Int>(1)
                                editor
                            }
                        every { editor.apply() } answers { Unit }
                    }
                }
        }
    }

    private val prefs = FakePrefs()
    private val context = mockk<Context>()
    private lateinit var settings: PlaybackSettingsImpl

    @Before
    fun setUp() {
        mockkStatic(PreferenceManager::class)
        every { context.applicationContext } returns context
        every { context.getString(any()) } answers
            {
                when (arg<Int>(0)) {
                    R.string.set_key_playback_bottom_actions -> "auxio_playback_bottom_actions"
                    else -> "unused_${arg<Int>(0)}"
                }
            }
        every { PreferenceManager.getDefaultSharedPreferences(context) } returns prefs
        settings = PlaybackSettingsImpl(context)
    }

    @After
    fun tearDown() {
        unmockkStatic(PreferenceManager::class)
    }

    @Test
    fun `new playback preferences use all default actions`() {
        assertEquals(PlaybackBottomAction.DEFAULT, settings.bottomActions)
    }

    @Test
    fun `saved action order is normalized and persisted`() {
        val actions =
            listOf(
                PlaybackBottomAction.QUEUE,
                PlaybackBottomAction.LYRICS,
                PlaybackBottomAction.QUEUE,
            )

        settings.bottomActions = actions

        assertEquals(
            PlaybackBottomActionCodec.encode(
                listOf(PlaybackBottomAction.QUEUE, PlaybackBottomAction.LYRICS)
            ),
            prefs.values["auxio_playback_bottom_actions"],
        )
        assertEquals(
            listOf(PlaybackBottomAction.QUEUE, PlaybackBottomAction.LYRICS),
            settings.bottomActions,
        )
    }

    @Test
    fun `empty action selection cannot remove every action`() {
        settings.bottomActions = emptyList()

        assertEquals(PlaybackBottomAction.DEFAULT, settings.bottomActions)
    }

    @Test
    fun `action changes notify the playback listener`() {
        val listener = mockk<PlaybackSettings.Listener>(relaxed = true)
        settings.registerListener(listener)

        settings.onSharedPreferenceChanged(prefs, "auxio_playback_bottom_actions")

        verify(exactly = 1) { listener.onPlaybackLayoutChanged() }
    }
}

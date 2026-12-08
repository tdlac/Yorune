/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * PlaybackAccentTest.kt is part of Auxio.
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

package org.oxycblt.auxio.ui.accent

import android.content.res.ColorStateList
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test

class PlaybackAccentTest {
    @Before
    fun setUp() {
        mockkStatic(ColorStateList::class)
        every { ColorStateList.valueOf(any<Int>()) } returns mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        unmockkStatic(ColorStateList::class)
    }

    @Test
    fun `legacy progress indicator is recolored without reading the track color`() {
        val progress = mockk<LinearProgressIndicator>(relaxed = true)
        val accent = 0xFF7FB3FF.toInt()
        every { progress.indicatorColor } returns intArrayOf(PlaybackAccent.LEGACY_ACCENT)

        PlaybackAccent.apply(progress, accent, 0xFF102030.toInt())

        verify(exactly = 1) { progress.indicatorColor }
        verify(exactly = 1) { progress.setIndicatorColor(accent) }
        verify(exactly = 0) { progress.trackColor }
    }

    @Test
    fun `legacy track color alone does not make the progress indicator an accent role`() {
        val progress = mockk<LinearProgressIndicator>(relaxed = true)
        every { progress.indicatorColor } returns intArrayOf(0xFF445566.toInt())
        every { progress.trackColor } returns PlaybackAccent.LEGACY_ACCENT

        PlaybackAccent.apply(progress, 0xFF7FB3FF.toInt(), 0xFF102030.toInt())

        verify(exactly = 1) { progress.indicatorColor }
        verify(exactly = 0) { progress.setIndicatorColor(any<Int>()) }
        verify(exactly = 0) { progress.trackColor }
    }
}

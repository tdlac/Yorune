/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * VisualScaleTest.kt is part of Auxio.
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
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.R

class VisualScaleTest {
    private class FakePrefs : SharedPreferences by mockk(relaxed = true) {
        val values = linkedMapOf<String, Any?>()

        init {
            every { all } answers { values.toMap() }
            every { contains(any()) } answers { values.containsKey(arg<String>(0)) }
            every { getInt(any(), any()) } answers { values[arg(0)] as? Int ?: arg(1) }
            every { getBoolean(any(), any()) } answers { values[arg(0)] as? Boolean ?: arg(1) }
            every { edit() } answers
                {
                    val self = this@FakePrefs
                    mockk<SharedPreferences.Editor>(relaxed = true).also { editor ->
                        every { editor.putInt(any(), any()) } answers
                            {
                                self.values[arg(0)] = arg<Int>(1)
                                editor
                            }
                        every { editor.putBoolean(any(), any()) } answers
                            {
                                self.values[arg(0)] = arg<Boolean>(1)
                                editor
                            }
                        every { editor.remove(any()) } answers
                            {
                                self.values.remove(arg<String>(0))
                                editor
                            }
                        every { editor.apply() } answers { Unit }
                    }
                }
        }
    }

    private lateinit var prefs: FakePrefs
    private lateinit var context: Context
    private lateinit var uiSettings: UISettingsImpl

    @Before
    fun setUp() {
        prefs = FakePrefs()
        context = mockk()
        mockkStatic(PreferenceManager::class)
        every { context.applicationContext } returns context
        every { context.getString(any()) } answers
            {
                when (arg<Int>(0)) {
                    R.string.set_key_font_scale -> KEY_FONT_SCALE
                    R.string.set_key_corner_scale -> KEY_CORNER_SCALE
                    R.string.set_key_round_mode -> KEY_ROUND_MODE
                    else -> "unused_${arg<Int>(0)}"
                }
            }
        every { PreferenceManager.getDefaultSharedPreferences(context) } returns prefs
        uiSettings = UISettingsImpl(context)
    }

    @After
    fun tearDown() {
        unmockkStatic(PreferenceManager::class)
    }

    @Test
    fun `font scale codes round trip and reject unknown values`() {
        FontScale.entries.forEach { scale ->
            assertEquals(scale, FontScale.fromIntCode(scale.intCode))
            assertEquals(scale, FontScale.fromIntCodeOrDefault(scale.intCode))
        }
        assertNull(FontScale.fromIntCode(0))
        assertNull(FontScale.fromIntCode(-1))
        assertEquals(FontScale.DEFAULT, FontScale.fromIntCodeOrDefault(0xDEAD))
    }

    @Test
    fun `corner scale codes round trip and reject unknown values`() {
        CornerScale.entries.forEach { scale ->
            assertEquals(scale, CornerScale.fromIntCode(scale.intCode))
            assertEquals(scale, CornerScale.fromIntCodeOrDefault(scale.intCode))
        }
        assertNull(CornerScale.fromIntCode(0))
        assertNull(CornerScale.fromIntCode(-1))
        assertEquals(CornerScale.DEFAULT, CornerScale.fromIntCodeOrDefault(0xBEEF))
    }

    @Test
    fun `effectiveFontScale multiplies system and app scales with clamping`() {
        assertEquals(0.90f, effectiveFontScale(1.00f, FontScale.COMPACT), 1e-4f)
        assertEquals(1.00f, effectiveFontScale(1.00f, FontScale.DEFAULT), 1e-4f)
        assertEquals(1.08f, effectiveFontScale(1.00f, FontScale.MEDIUM), 1e-4f)
        assertEquals(1.15f, effectiveFontScale(1.00f, FontScale.LARGE), 1e-4f)

        // Respects system font scale multiplication inside [0.80, 1.50].
        assertEquals(1.38f, effectiveFontScale(1.20f, FontScale.LARGE), 1e-4f)
        assertEquals(0.855f, effectiveFontScale(0.95f, FontScale.COMPACT), 1e-4f)

        // Lower bound clamp at 0.80f (even for very small or zero system scale).
        assertEquals(0.80f, effectiveFontScale(0.85f, FontScale.COMPACT), 1e-4f)
        assertEquals(0.80f, effectiveFontScale(0.10f, FontScale.COMPACT), 1e-4f)
        assertEquals(0.80f, effectiveFontScale(0.00f, FontScale.DEFAULT), 1e-4f)

        // Upper bound clamp at 1.50f (prevents oversized UI under accessibility large fonts).
        assertEquals(1.50f, effectiveFontScale(1.40f, FontScale.LARGE), 1e-4f)
        assertEquals(1.50f, effectiveFontScale(2.00f, FontScale.DEFAULT), 1e-4f)

        // Non-finite inputs sanitize to 1.0f.
        assertEquals(1.15f, effectiveFontScale(Float.NaN, FontScale.LARGE), 1e-4f)
    }

    @Test
    fun `scaleRadius computes all four tiers and honors maxRadius clamp`() {
        val base = 20f
        assertEquals(0f, CornerScale.NONE.scaleRadius(base), 1e-4f)
        assertEquals(11f, CornerScale.SUBTLE.scaleRadius(base), 1e-4f)
        assertEquals(20f, CornerScale.DEFAULT.scaleRadius(base), 1e-4f)
        assertEquals(27f, CornerScale.ROUNDED.scaleRadius(base), 1e-4f)

        // Clamping by maxRadiusPx
        assertEquals(24f, CornerScale.ROUNDED.scaleRadius(base, maxRadiusPx = 24f), 1e-4f)
        assertEquals(0f, CornerScale.ROUNDED.scaleRadius(0f), 1e-4f)
        assertEquals(0f, CornerScale.ROUNDED.scaleRadius(-5f), 1e-4f)
        assertEquals(0f, CornerScale.DEFAULT.scaleRadius(base, maxRadiusPx = 0f), 1e-4f)
    }

    @Test
    fun `legacy round mode false falls back losslessly to CornerScale NONE`() {
        prefs.values[KEY_ROUND_MODE] = false

        assertEquals(CornerScale.NONE, uiSettings.cornerScale)
        assertFalse(uiSettings.roundMode)
    }

    @Test
    fun `legacy round mode true and fresh install default to CornerScale DEFAULT`() {
        // Fresh install: neither key exists
        assertEquals(CornerScale.DEFAULT, uiSettings.cornerScale)
        assertTrue(uiSettings.roundMode)

        // Legacy round mode explicitly true
        prefs.values[KEY_ROUND_MODE] = true
        assertEquals(CornerScale.DEFAULT, uiSettings.cornerScale)
        assertTrue(uiSettings.roundMode)
    }

    @Test
    fun `explicit corner scale takes precedence over legacy round mode`() {
        prefs.values[KEY_ROUND_MODE] = false
        prefs.values[KEY_CORNER_SCALE] = CornerScale.ROUNDED.intCode

        assertEquals(CornerScale.ROUNDED, uiSettings.cornerScale)
        assertTrue(uiSettings.roundMode)

        prefs.values[KEY_ROUND_MODE] = true
        prefs.values[KEY_CORNER_SCALE] = CornerScale.NONE.intCode

        assertEquals(CornerScale.NONE, uiSettings.cornerScale)
        assertFalse(uiSettings.roundMode)
    }

    @Test
    fun `migrate persists legacy round mode false into corner scale`() {
        prefs.values[KEY_ROUND_MODE] = false

        uiSettings.migrate()

        assertEquals(CornerScale.NONE.intCode, prefs.values[KEY_CORNER_SCALE])
        assertEquals(CornerScale.NONE, uiSettings.cornerScale)
    }

    @Test
    fun `corner scale change notifies round mode listener for widgets`() {
        val listener = mockk<UISettings.Listener>(relaxed = true)
        uiSettings.registerListener(listener)

        uiSettings.onSharedPreferenceChanged(prefs, KEY_CORNER_SCALE)

        verify(exactly = 1) { listener.onRoundModeChanged() }
    }

    @Test
    fun `VisualScalePrefs readFontScale works without Hilt and handles invalid values`() {
        assertEquals(FontScale.DEFAULT, VisualScalePrefs.readFontScale(context))

        prefs.values[KEY_FONT_SCALE] = FontScale.LARGE.intCode
        assertEquals(FontScale.LARGE, VisualScalePrefs.readFontScale(context))
        assertEquals(FontScale.LARGE, uiSettings.fontScale)

        prefs.values[KEY_FONT_SCALE] = 99999
        assertEquals(FontScale.DEFAULT, VisualScalePrefs.readFontScale(context))
    }

    private companion object {
        const val KEY_FONT_SCALE = "auxio_font_scale"
        const val KEY_CORNER_SCALE = "auxio_corner_scale"
        const val KEY_ROUND_MODE = "auxio_round_covers"
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * StatusBarScrollPlanTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarScrollPlanTest {

    @Test
    fun `short lyric does not scroll`() {
        val plan =
            computeStatusBarScrollPlan(
                textWidthPx = 240f,
                availableWidthPx = 300f,
                density = 3f,
                lineDurationMs = 4000L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 100,
            )
        assertFalse(plan.shouldScroll)
    }

    @Test
    fun `adaptive mode scrolls faster for shorter line duration and finishes before next line`() {
        val shortLine =
            computeStatusBarScrollPlan(
                textWidthPx = 700f,
                availableWidthPx = 340f,
                density = 3f,
                lineDurationMs = 3200L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 100,
            )
        val longLine =
            computeStatusBarScrollPlan(
                textWidthPx = 700f,
                availableWidthPx = 340f,
                density = 3f,
                lineDurationMs = 7500L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 100,
            )
        assertTrue(shortLine.shouldScroll)
        assertTrue(longLine.shouldScroll)
        assertTrue(shortLine.speedPxPerSec > longLine.speedPxPerSec)
        assertTrue(shortLine.headHoldMs + shortLine.scrollDurationMs <= 3200L)
        assertTrue(longLine.headHoldMs + longLine.scrollDurationMs <= 7500L)
    }

    @Test
    fun `manual speed slider scales both adaptive and fixed scroll speeds`() {
        val slowAdaptive =
            computeStatusBarScrollPlan(
                textWidthPx = 750f,
                availableWidthPx = 300f,
                density = 3f,
                lineDurationMs = 5000L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 60,
            )
        val fastAdaptive =
            computeStatusBarScrollPlan(
                textWidthPx = 750f,
                availableWidthPx = 300f,
                density = 3f,
                lineDurationMs = 5000L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 160,
            )
        assertTrue(fastAdaptive.speedPxPerSec > slowAdaptive.speedPxPerSec)

        val slowManual =
            computeStatusBarScrollPlan(
                textWidthPx = 750f,
                availableWidthPx = 300f,
                density = 3f,
                lineDurationMs = 5000L,
                adaptiveSpeed = false,
                scrollSpeedPercent = 60,
            )
        val fastManual =
            computeStatusBarScrollPlan(
                textWidthPx = 750f,
                availableWidthPx = 300f,
                density = 3f,
                lineDurationMs = 5000L,
                adaptiveSpeed = false,
                scrollSpeedPercent = 160,
            )
        assertTrue(fastManual.speedPxPerSec > slowManual.speedPxPerSec)
        assertTrue(fastManual.scrollDurationMs < slowManual.scrollDurationMs)
    }

    @Test
    fun `gentle overflow over long line glides smoothly instead of rushing early`() {
        val plan =
            computeStatusBarScrollPlan(
                textWidthPx = 840f,
                availableWidthPx = 720f,
                density = 3f,
                lineDurationMs = 5000L,
                adaptiveSpeed = true,
                scrollSpeedPercent = 100,
            )
        assertTrue(plan.shouldScroll)
        assertTrue(plan.scrollDurationMs >= 2000L)
        assertTrue(plan.headHoldMs + plan.scrollDurationMs <= 5000L)
    }

    @Test
    fun `status bar style keeps portrait and landscape layouts independent and resolves auto color`() {
        val base = StatusBarLyricsStyle.DEFAULT
        val updatedLand =
            base.withLayoutFor(
                landscape = true,
                layout =
                    StatusBarOrientationLayout(
                        position = StatusBarLyricPosition.RIGHT,
                        offsetXdp = 110,
                        offsetYdp = 6,
                        widthDp = 280,
                    ),
            )
        // Updating landscape must leave portrait untouched
        assertTrue(updatedLand.layoutFor(false) == base.layoutFor(false))
        assertTrue(updatedLand.layoutFor(true).widthDp == 280)
        assertTrue(updatedLand.layoutFor(true).position == StatusBarLyricPosition.RIGHT)

        // COLOR_AUTO resolves to dark text in light mode and white text in dark mode
        val autoStyle = base.copy(textColor = StatusBarLyricsStyle.COLOR_AUTO)
        assertTrue(autoStyle.resolveTextColor(isNightMode = false) == StatusBarLyricsStyle.AUTO_LIGHT_TEXT_COLOR)
        assertTrue(autoStyle.resolveTextColor(isNightMode = true) == android.graphics.Color.WHITE)
    }
}

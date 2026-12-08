/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncNotificationPolicyTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavSyncNotificationPolicyTest {
    @Test
    fun `throttles same-phase updates within 500ms but allows phase transitions and completion`() {
        var nowMs = 1000L
        val throttle = WebDavSyncNotificationThrottle(minUpdateIntervalMs = 500L) { nowMs }

        assertTrue(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Scanning(1, 10))))

        nowMs += 200L
        assertFalse(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Scanning(2, 20))))

        nowMs += 300L
        assertTrue(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Scanning(3, 30))))

        // Phase change bypasses throttle immediately
        nowMs += 50L
        assertTrue(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Comparing(1, 30))))

        // Same phase throttled again
        nowMs += 100L
        assertFalse(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Comparing(2, 30))))

        // Transition to Parsing passes immediately
        nowMs += 50L
        assertTrue(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Parsing(1, 10, 1))))

        // Terminal Completed state always passes immediately
        nowMs += 10L
        assertTrue(throttle.shouldNotify(WebDavSyncState.Completed(totalSongs = 30, updated = 10, unchanged = 20)))

        // Reset clears window
        throttle.reset()
        assertTrue(throttle.shouldNotify(WebDavSyncState.Indexing(WebDavSyncProgress.Scanning(0, 0))))
    }
}

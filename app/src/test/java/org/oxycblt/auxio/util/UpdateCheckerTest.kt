/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * UpdateCheckerTest.kt is part of Auxio.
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

package org.oxycblt.auxio.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun parseVersion_dropsPrefixAndSuffix() {
        assertEquals(listOf(1, 0, 0), parseVersion("v1.0.0"))
        assertEquals(listOf(1, 2, 3), parseVersion("V1.2.3"))
        assertEquals(listOf(2, 0, 1), parseVersion("2.0.1-DEBUG"))
        assertEquals(listOf(1, 5, 0), parseVersion("  v1.5.0+build.7  "))
    }

    @Test
    fun parseVersion_rejectsNonNumericComponents() {
        assertNull(parseVersion("1.x"))
        assertNull(parseVersion(""))
        assertNull(parseVersion("v"))
        assertNull(parseVersion("nightly"))
    }

    @Test
    fun isNewerVersion_comparesNumericallyAndHandlesShortVersions() {
        assertTrue(isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(isNewerVersion("v1.1.0", "1.0.9"))
        assertTrue(isNewerVersion("v2.0.0", "1.99.99"))
        assertTrue(isNewerVersion("v1.0.1", "1.0.0-DEBUG"))
        assertFalse(isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(isNewerVersion("v1.0.0", "1.0.1"))
        assertFalse(isNewerVersion("0.9.9", "1.0.0"))
        assertFalse(isNewerVersion("v1.0", "1.0.0"))
    }

    @Test
    fun isNewerVersion_neverOffersPreReleaseOrMalformedTags() {
        assertFalse(isNewerVersion("v1.1.0-rc1", "1.0.1"))
        assertFalse(isNewerVersion("v2.0.0-beta", "1.0.1"))
        assertFalse(isNewerVersion("v1.0.2-DEBUG", "1.0.1"))
        assertFalse(isNewerVersion("v1.0.x", "1.0.1"))
        assertFalse(isNewerVersion("nightly", "1.0.1"))
    }

    @Test
    fun parseTagFromRedirect_extractsTagsAndRejectsMalformedLocations() {
        assertEquals(
            "v1.0.2",
            UpdateChecker.parseTagFromRedirect(
                "https://github.com/tdlac/Yorune/releases/tag/v1.0.2"
            ),
        )
        assertEquals(
            "v2.0.0",
            UpdateChecker.parseTagFromRedirect(
                "https://github.com/tdlac/Yorune/releases/tag/v2.0.0?foo=bar"
            ),
        )
        assertNull(UpdateChecker.parseTagFromRedirect("https://github.com/tdlac/Yorune/releases"))
        assertNull(UpdateChecker.parseTagFromRedirect("https://github.com/tdlac/Yorune/releases/tag/"))
    }

    @Test
    fun shouldCheckForUpdates_throttlesWithinInterval() {
        val interval = 24L * 60 * 60 * 1000
        assertTrue(shouldCheckForUpdates(now = 10_000L, last = 0L, interval = interval))
        assertTrue(shouldCheckForUpdates(now = interval + 1, last = 1L, interval = interval))
        assertTrue(shouldCheckForUpdates(now = interval, last = 0L, interval = interval))
        assertFalse(shouldCheckForUpdates(now = interval - 1, last = 1L, interval = interval))
        assertFalse(shouldCheckForUpdates(now = 5_000L, last = 4_000L, interval = interval))
    }

    @Test
    fun selectApkAsset_prefersGithubApkAndKeepsValidDigest() {
        val assets =
            listOf(
                UpdateChecker.ReleaseAsset("notes.txt", "text/plain", "https://example.com/a", ""),
                UpdateChecker.ReleaseAsset(
                    "Yorune-1.1.0.apk",
                    "application/vnd.android.package-archive",
                    "https://github.com/tdlac/Yorune/releases/download/v1.1.0/Yorune-1.1.0.apk",
                    "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                ),
                UpdateChecker.ReleaseAsset(
                    "Yorune-debug.apk",
                    "application/vnd.android.package-archive",
                    "https://github.com/tdlac/Yorune/releases/download/v1.1.0/Yorune-debug.apk",
                    "sha256:bad",
                ),
            )
        val asset = UpdateChecker.selectApkAsset(assets)
        assertEquals(
            "https://github.com/tdlac/Yorune/releases/download/v1.1.0/Yorune-1.1.0.apk",
            asset?.first,
        )
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", asset?.second)
    }

    @Test
    fun selectApkAsset_rejectsNonGithubUrlsAndMissingApks() {
        assertNull(
            UpdateChecker.selectApkAsset(
                listOf(
                    UpdateChecker.ReleaseAsset(
                        "Yorune.apk",
                        "application/vnd.android.package-archive",
                        "https://mirror.example/Yorune.apk",
                        "",
                    )
                )
            )
        )
        assertNull(
            UpdateChecker.selectApkAsset(
                listOf(UpdateChecker.ReleaseAsset("notes.txt", "text/plain", "https://example.com", ""))
            )
        )
        assertNull(UpdateChecker.selectApkAsset(emptyList()))
    }
}

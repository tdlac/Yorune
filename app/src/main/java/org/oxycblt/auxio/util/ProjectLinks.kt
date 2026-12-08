/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ProjectLinks.kt is part of Auxio.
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

/**
 * Yorune's own project channels. Keep every external link here so that a repository move
 * only needs a single edit. The upstream link is kept solely for GPLv3 attribution and
 * is never presented as this project's source code.
 */
object ProjectLinks {
    const val SOURCE = "https://github.com/tdlac/Yorune"
    const val DOCUMENTATION = "https://github.com/tdlac/Yorune#readme"
    const val ISSUES = "https://github.com/tdlac/Yorune/issues"
    const val UPSTREAM_SOURCE = "https://github.com/OxygenCobalt/Auxio"
    const val GPL_V3 = "https://www.gnu.org/licenses/gpl-3.0.html"
    /** GitHub's public "latest release" endpoint, used only for the in-app update check. */
    const val RELEASES_API = "https://api.github.com/repos/tdlac/Yorune/releases/latest"
    /**
     * Browser-facing redirect to the latest release tag. Unlike the API, this is not subject to
     * the 60-requests-per-hour anonymous rate limit, so it can act as a fallback when the API is
     * throttled (common for users behind a shared NAT / VPN exit IP).
     */
    const val RELEASES_REDIRECT = "https://github.com/tdlac/Yorune/releases/latest"
    /** Human-facing releases page, opened when the user accepts an update. */
    const val RELEASES_PAGE = "https://github.com/tdlac/Yorune/releases/latest"
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SearchSorts.kt is part of Auxio.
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
 
package org.oxycblt.auxio.search

import org.oxycblt.auxio.list.sort.Sort

/**
 * The [Sort]s a search applied, one per section. Search results show six kinds of item in a single
 * list and the page has no sort controls of its own, so each row echoes its own section's basis.
 */
data class SearchSorts(
    val songs: Sort,
    val albums: Sort,
    val artists: Sort,
    val albumArtists: Sort,
    val genres: Sort,
    val playlists: Sort,
)

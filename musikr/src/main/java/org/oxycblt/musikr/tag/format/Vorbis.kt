/*
 * Copyright (c) 2024 Auxio Project
 * Modified by tdlac, 2026
 * Vorbis.kt is part of Auxio.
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
 
package org.oxycblt.musikr.tag.format

import org.oxycblt.musikr.util.positiveOrNull

/**
 * Parse an ID3v2-style position + total [String] field. These fields consist of a number and an
 * (optional) total value delimited by a /.
 *
 * @return The position value extracted from the string field, or null if:
 * - The position could not be parsed
 * - The position was zeroed AND the total value was not present/zeroed
 *
 * @see transformPositionField
 */
internal fun String.parseSlashPositionField() =
    split('/', limit = 2).let {
        val no = Regex("""\d+""").find(it[0])?.value?.toIntOrNull()
        val total = it.getOrNull(1)?.let { t -> Regex("""\d+""").find(t)?.value?.toIntOrNull() }
        transformPositionField(no, total)
    }

/**
 * Parse a vorbis-style position + total field. These fields consist of two fields for the position
 * and total numbers.
 *
 * @param pos The position value, or null if not present.
 * @param total The total value, if not present.
 * @return The position value extracted from the field, or null if:
 * - The position could not be parsed
 * - The position was zeroed AND the total value was not present/zeroed
 *
 * @see transformPositionField
 */
internal fun parseXiphPositionField(pos: String?, total: String?) =
    pos?.let { posStr ->
        val posInt = Regex("""\d+""").find(posStr)?.value?.toIntOrNull()
        val totalInt = total?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
        if (posInt != null && !posStr.contains('/')) {
            transformPositionField(posInt, totalInt)
        } else {
            posStr.parseSlashPositionField()
        }
    }

/**
 * Transform a raw position + total field into a position a way that tolerates placeholder values.
 *
 * @param pos The position value, or null if not present.
 * @param total The total value, if not present.
 * @return The position value extracted from the field, or null if:
 * - The position could not be parsed
 * - The position was zeroed AND the total value was not present/zeroed
 */
internal fun transformPositionField(pos: Int?, total: Int?) =
    if (pos != null && (pos > 0 || (total?.positiveOrNull() != null))) {
        pos
    } else {
        null
    }

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EqualizerConfig.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.equalizer

/**
 * Equalizer settings that survive being moved between audio outputs.
 *
 * Band levels are keyed by center frequency rather than band index, since the band layout belongs
 * to the audio output the effect is attached to and is not guaranteed to match between devices.
 * Levels are in millibels, which is what [android.media.audiofx.Equalizer] works in.
 */
data class EqualizerConfig(
    val enabled: Boolean = false,
    /** Index of the selected device preset, or null if the bands were adjusted by hand. */
    val presetIndex: Int? = null,
    /** Center frequency in Hz mapped to band level in millibels. */
    val levels: Map<Int, Int> = emptyMap(),
) {
    /** Levels for the given band center frequencies, flat for bands we have no saved value for. */
    fun levelsFor(centerFrequencies: List<Int>): List<Int> =
        centerFrequencies.map { levels[it] ?: 0 }

    fun encode(): String = buildString {
        append(KEY_VERSION).append('=').append(VERSION).append('\n')
        append(KEY_ENABLED).append('=').append(if (enabled) "1" else "0").append('\n')
        append(KEY_PRESET).append('=').append(presetIndex?.toString().orEmpty()).append('\n')
        append(KEY_BANDS).append('=')
        levels
            .filterKeys { it > 0 }
            .toSortedMap()
            .entries
            .joinTo(this, separator = ";") { "${it.key}:${it.value}" }
    }

    companion object {
        private const val VERSION = 1
        private const val KEY_VERSION = "v"
        private const val KEY_ENABLED = "e"
        private const val KEY_PRESET = "p"
        private const val KEY_BANDS = "b"

        fun decode(encoded: String?): EqualizerConfig {
            if (encoded.isNullOrBlank()) {
                return EqualizerConfig()
            }

            var enabled = false
            var presetIndex: Int? = null
            var levels: Map<Int, Int> = emptyMap()

            encoded.lineSequence().forEach { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) return@forEach
                val value = line.substring(separator + 1)
                when (line.substring(0, separator)) {
                    KEY_ENABLED -> enabled = value == "1" || value.equals("true", ignoreCase = true)
                    KEY_PRESET -> presetIndex = value.toIntOrNull()?.takeIf { it >= 0 }
                    KEY_BANDS -> levels = decodeLevels(value)
                }
            }

            return EqualizerConfig(enabled, presetIndex, levels)
        }

        private fun decodeLevels(encoded: String): Map<Int, Int> {
            val levels = mutableMapOf<Int, Int>()
            for (pair in encoded.split(';')) {
                val separator = pair.indexOf(':')
                if (separator <= 0) continue
                val frequency = pair.substring(0, separator).toIntOrNull() ?: continue
                val level = pair.substring(separator + 1).toIntOrNull() ?: continue
                if (frequency > 0) {
                    levels[frequency] = level
                }
            }
            return levels
        }
    }
}

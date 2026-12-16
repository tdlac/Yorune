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

import kotlin.math.ln
import kotlin.math.roundToInt
import org.oxycblt.auxio.R

/**
 * Curated ASMR / voice-oriented equalizer presets defined on a 5-point anchor curve
 * (60 Hz, 230 Hz, 910 Hz, 3.6 kHz, 14 kHz) in millibels, interpolated in log-frequency space
 * so they map cleanly onto any device's band layout (5-band, 7-band, 10-band, etc.).
 */
enum class AsmrEqualizerPreset(
    val id: String,
    val labelRes: Int,
    private val anchorMillibels: IntArray,
) {
    /** Gentle warmth and intimate mid-high presence for close whisper tracks. */
    WHISPER("whisper", R.string.lbl_eq_asmr_whisper, intArrayOf(-200, 100, 300, 400, 200)),
    /** Crisp vocal clarity with reduced low-end rumble. */
    CLEAR("clear", R.string.lbl_eq_asmr_clear, intArrayOf(-300, -100, 200, 450, 300)),
    /** Softened highs to tame sibilance during close ear-cleaning / licking. */
    SOFT("soft", R.string.lbl_eq_asmr_soft, intArrayOf(100, 200, 0, -250, -400)),
    /** Warm, cozy bedtime profile with mellow upper frequencies. */
    RELAX("relax", R.string.lbl_eq_asmr_relax, intArrayOf(250, 200, -100, -300, -350)),
    /** Centered voice focus that trims sub-bass and excess air. */
    FOCUS("focus", R.string.lbl_eq_asmr_focus, intArrayOf(-400, 0, 350, 250, -200));

    fun levelForHz(centerHz: Int): Int {
        val hz = centerHz.coerceAtLeast(20)
        if (hz <= ANCHOR_HZ.first()) return anchorMillibels.first()
        if (hz >= ANCHOR_HZ.last()) return anchorMillibels.last()
        for (i in 0 until ANCHOR_HZ.lastIndex) {
            val lo = ANCHOR_HZ[i]
            val hi = ANCHOR_HZ[i + 1]
            if (hz in lo..hi) {
                val t = (ln(hz.toDouble()) - ln(lo.toDouble())) / (ln(hi.toDouble()) - ln(lo.toDouble()))
                return (anchorMillibels[i] + t * (anchorMillibels[i + 1] - anchorMillibels[i])).roundToInt()
            }
        }
        return 0
    }

    companion object {
        private val ANCHOR_HZ = intArrayOf(60, 230, 910, 3600, 14000)

        fun fromId(id: String?): AsmrEqualizerPreset? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Equalizer settings that survive being moved between audio outputs.
 *
 * Band levels are keyed by center frequency rather than band index, since the band layout belongs
 * to the audio output the effect is attached to and is not guaranteed to match between devices.
 * Levels are in millibels, which is what [android.media.audiofx.Equalizer] works in.
 */
data class EqualizerConfig(
    val enabled: Boolean = false,
    /** Index of the selected device preset, or null if the bands were adjusted by hand or ASMR preset. */
    val presetIndex: Int? = null,
    /** ID of the selected built-in ASMR preset, or null if not active. */
    val asmrPresetId: String? = null,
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
        append(KEY_ASMR_PRESET).append('=').append(asmrPresetId.orEmpty()).append('\n')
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
        private const val KEY_ASMR_PRESET = "a"
        private const val KEY_BANDS = "b"

        fun decode(encoded: String?): EqualizerConfig {
            if (encoded.isNullOrBlank()) {
                return EqualizerConfig()
            }

            var enabled = false
            var presetIndex: Int? = null
            var asmrPresetId: String? = null
            var levels: Map<Int, Int> = emptyMap()

            encoded.lineSequence().forEach { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) return@forEach
                val value = line.substring(separator + 1)
                when (line.substring(0, separator)) {
                    KEY_ENABLED -> enabled = value == "1" || value.equals("true", ignoreCase = true)
                    KEY_PRESET -> presetIndex = value.toIntOrNull()?.takeIf { it >= 0 }
                    KEY_ASMR_PRESET -> asmrPresetId = AsmrEqualizerPreset.fromId(value.trim())?.id
                    KEY_BANDS -> levels = decodeLevels(value)
                }
            }

            return EqualizerConfig(enabled, presetIndex, asmrPresetId, levels)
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
